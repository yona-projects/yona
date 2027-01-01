package dev.yona.domain.board

import dev.yona.domain.issue.IssueHistory
import dev.yona.domain.issue.IssueService
import dev.yona.domain.issue.TitleHeadService
import dev.yona.domain.misc.AttachmentService
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.notification.MentionService
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import jakarta.persistence.EntityManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * 게시글 폼에서 받은 값이다.
 *
 * @property notice 공지로 올릴지
 * @property readme README 글로 올릴지
 */
data class PostForm(val title: String, val body: String, val notice: Boolean, val readme: Boolean)

/**
 * 게시글의 작성, 수정, 삭제를 담당한다. v1.6 `BoardApp.newPost`, `editPost`, `deletePost`와 `AbstractPostingApp.editPosting`,
 * `AbstractPosting.save/update/delete`에 해당한다. 권한 확인은 호출하는 쪽이 한다.
 */
@Service
class PostingService(
    private val readmePosts: ReadmePosts,
    private val postings: PostingRepository,
    private val postingComments: PostingCommentRepository,
    private val titleHeads: TitleHeadService,
    private val mentions: MentionService,
    private val attachments: AttachmentService,
    private val issueService: IssueService,
    private val publisher: ApplicationEventPublisher,
    private val entityManager: EntityManager
) {

    /**
     * 프로젝트의 마지막 게시글 번호를 하나 올리고 새 번호를 돌려준다 (v1.6 `Project.increaseLastPostingNumber`).
     * 카운터가 가장 큰 게시글 번호보다 작으면 그 번호로 먼저 바로잡는다 (v1.6 `isLastPostingNumberCorrect`, `getLastPostingNumber`). 개수와 비교하지 않는 까닭은 [IssueService.nextIssueNumber]와 같다.
     */
    @Transactional
    fun nextNumber(project: Project): Long {
        val id = requireNotNull(project.id)
        entityManager.createQuery(
            "update Project p set p.lastPostingNumber = coalesce((select max(g.number) from Posting g where g.project.id = p.id), 0) " +
                "where p.id = :id and coalesce(p.lastPostingNumber, 0) < (select coalesce(max(g2.number), 0) from Posting g2 where g2.project.id = p.id)"
        ).setParameter("id", id).executeUpdate()
        entityManager.createQuery("update Project p set p.lastPostingNumber = coalesce(p.lastPostingNumber, 0) + 1 where p.id = :id").setParameter("id", id).executeUpdate()
        entityManager.flush()
        val number = entityManager.createQuery("select p.lastPostingNumber from Project p where p.id = :id", java.lang.Long::class.java).setParameter("id", id).singleResult.toLong()
        entityManager.find(Project::class.java, id)?.let { entityManager.refresh(it) }
        return number
    }

    /** 게시글을 저장한다. 번호를 받고 제목 머리말 개수와 멘션을 맞추며 [PostingCreatedActivity]를 발행한다. */
    @Transactional
    fun create(project: Project, author: User, form: PostForm): Posting {
        val now = Date()
        val posting = postings.save(
            Posting(
                project = project, number = nextNumber(project), title = form.title, body = form.body, authorId = author.id, authorLoginId = author.loginId, authorName = author.name,
                notice = form.notice, readme = form.readme, numOfComments = 0, createdDate = now, updatedDate = now
            )
        )
        titleHeads.save(project, form.title)
        mentions.update(ResourceType.BOARD_POST, requireNotNull(posting.id).toString(), form.body)
        publisher.publishEvent(PostingCreatedActivity(posting, author))
        return posting
    }

    /**
     * 게시글을 고친다. 본문이 바뀌었으면 변경 이력을 앞에 쌓고, 제목 머리말 개수와 멘션을 새 값에 맞춘다.
     * [notifyMail]이 켜져 있거나 [editor]가 작성자가 아니면 [PostingUpdatedActivity]를 발행한다. `readme` 표시는 폼 값을 따른다.
     * 그렇지 않아도 [notifyMentioned]가 켜져 있고 본문이 바뀌었으면 새로 멘션된 사용자에게만 알린다. 알릴지 고르는 상자가 없는 REST와 README 글의 수정 화면이 쓴다(D-174, I-723).
     *
     * @param oldBody 바뀌기 전에 보이던 본문이다. 저장소의 README를 보이는 글은 저장된 본문과 다르므로 부르는 쪽이 준다(I-719)
     */
    @Transactional
    fun update(posting: Posting, editor: User, form: PostForm, notifyMail: Boolean, notifyMentioned: Boolean = false, oldBody: String = posting.body.orEmpty()): Posting {
        val oldTitle = posting.title
        val now = Date()
        if (oldBody != form.body) posting.history = IssueHistory.entry(oldBody, form.body, editor, now) + posting.history.orEmpty()
        posting.title = form.title
        posting.body = form.body
        posting.notice = form.notice
        posting.readme = form.readme
        posting.updatedDate = now
        posting.updatedByAuthorId = editor.id
        val notifyAll = notifyMail || posting.authorLoginId != editor.loginId
        if (notifyAll || (notifyMentioned && oldBody != form.body)) publisher.publishEvent(PostingUpdatedActivity(posting, oldBody, editor, mentionedOnly = !notifyAll))
        posting.numOfComments = postingComments.countByPostingId(requireNotNull(posting.id)).toInt()
        postings.save(posting)
        mentions.update(ResourceType.BOARD_POST, posting.id.toString(), form.body)
        titleHeads.save(requireNotNull(posting.project), form.title)
        titleHeads.delete(requireNotNull(posting.project), oldTitle)
        return posting
    }

    /**
     * 글의 라벨을 [newLabels]로 바꾼다 (v1.6 `BoardApi.updatePostLabel`). v1.6은 `save()`로 저장해 멘션 기록이 다시 맞춰지고 제목 머리말 개수가 한 번 더
     * 늘었다. 멘션 맞춤은 그대로 두고 머리말 개수는 늘리지 않는다(R-29).
     */
    @Transactional
    fun replaceLabels(posting: Posting, newLabels: Set<dev.yona.domain.issue.IssueLabel>) {
        posting.labels.clear()
        posting.labels.addAll(newLabels)
        posting.numOfComments = postingComments.countByPostingId(requireNotNull(posting.id)).toInt()
        postings.save(posting)
        // 제목은 바뀌지 않았으므로 제목 머리말 개수를 늘리지 않는다. v1.6은 저장할 때마다 한 번씩 늘렸다(R-29)
        mentions.update(ResourceType.BOARD_POST, posting.id.toString(), posting.body.orEmpty())
    }

    /**
     * 글의 라벨을 [newLabels]로 바꾸기만 한다(외부 REST, X-29b). 웹 화면이 쓰는 [replaceLabels]와 달리 글의 댓글 수를 다시 세지 않고 멘션 기록도 맞추지 않는다.
     */
    @Transactional
    fun setLabels(posting: Posting, newLabels: Set<dev.yona.domain.issue.IssueLabel>) {
        posting.labels.clear()
        posting.labels.addAll(newLabels)
        postings.save(posting)
    }

    /**
     * README 글의 표시를 풀고 그때 보이던 [shown]을 글의 본문으로 저장한다. 표시가 있는 동안 본문은 저장소의 파일이라 저장된 본문은 옛것일 수 있다(I-723). 댓글 수를 다시 세고 멘션 기록을 맞춘다.
     * 제목은 바뀌지 않았으므로 제목 머리말 개수는 늘리지 않는다. v1.6은 저장할 때마다 한 번씩 늘렸다(R-29).
     *
     * @param shown 저장소를 바꾸기 전에 읽은 본문이다
     */
    @Transactional
    fun unmarkReadme(posting: Posting, shown: String?) {
        posting.body = shown
        posting.readme = false
        posting.numOfComments = postingComments.countByPostingId(requireNotNull(posting.id)).toInt()
        postings.save(posting)
        mentions.update(ResourceType.BOARD_POST, posting.id.toString(), posting.body.orEmpty())
    }

    /** 본문만 바꾼다(체크리스트 갱신). 이력과 이벤트를 남기지 않고 수정 시각도 바꾸지 않는다. 댓글 수를 다시 세고 멘션을 맞춘다. */
    @Transactional
    fun replaceBody(posting: Posting, body: String) {
        posting.body = body
        posting.numOfComments = postingComments.countByPostingId(requireNotNull(posting.id)).toInt()
        postings.save(posting)
        mentions.update(ResourceType.BOARD_POST, posting.id.toString(), body)
    }

    /** 저장소를 아직 바꾸지 않았을 때 README 글의 표시를 푼다. 지금 보이는 내용을 저장한다. */
    @Transactional
    fun unmarkReadme(posting: Posting) = unmarkReadme(posting, readmePosts.body(posting))

    /** README로 표시된 글 가운데 [number]가 아닌 글이다. 없으면 `null`이다 (v1.6 `BoardApp.unmarkAnotherReadmePostingIfExists`). */
    @Transactional(readOnly = true)
    fun otherReadme(project: Project, number: Long): Posting? = postings.findFirstByProjectIdAndReadmeTrue(requireNotNull(project.id))?.takeIf { it.number != number }

    /**
     * 게시글을 지운다. 댓글(첨부와 알림 이벤트 포함), 제목 머리말 개수, 글의 첨부와 알림 이벤트를 지운다. [PostingDeletedActivity]를 발행한다.
     * 글과 댓글의 멘션 기록도 지운다. v1.6은 남겼다([refactoring-backlog.md] R-24).
     */
    @Transactional
    fun delete(posting: Posting, actor: User) {
        val id = requireNotNull(posting.id)
        val project = requireNotNull(posting.project)
        publisher.publishEvent(PostingDeletedActivity(requireNotNull(project.id), posting.number ?: 0, posting.title, posting.body, actor))
        val comments = postingComments.findByPostingIdOrderByCreatedDateAscIdAsc(id)
        comments.forEach { it.parentComment = null }
        entityManager.flush()
        comments.forEach { comment ->
            val commentId = requireNotNull(comment.id)
            attachments.deleteAll(ResourceType.NONISSUE_COMMENT, commentId)
            issueService.deleteResourceRelations(ResourceType.NONISSUE_COMMENT, commentId.toString())
            mentions.deleteAll(ResourceType.NONISSUE_COMMENT, commentId.toString())
            entityManager.remove(comment)
        }
        titleHeads.delete(project, posting.title)
        attachments.deleteAll(ResourceType.BOARD_POST, id)
        issueService.deleteResourceRelations(ResourceType.BOARD_POST, id.toString())
        mentions.deleteAll(ResourceType.BOARD_POST, id.toString())
        // 최근 본 기록의 게시글 번호에는 외래 키가 없어 함께 지워지지 않는다. 남으면 사람마다 정해진 기록 수를 차지한다
        entityManager.createQuery("delete from RecentIssue r where r.postingId = :id").setParameter("id", id).executeUpdate()
        entityManager.flush()
        posting.labels.clear()
        postings.delete(posting)
        postings.flush()
    }
}
