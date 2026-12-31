package dev.yona.web.board

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostingComment
import dev.yona.domain.board.PostingCommentRepository
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.issue.IssueLabelService
import dev.yona.domain.misc.UnwatchRepository
import dev.yona.domain.misc.WatchRepository
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.domain.user.UserDisplay
import dev.yona.domain.user.UserRepository
import dev.yona.markdown.MarkdownRenderer
import dev.yona.markdown.ProjectMarkdownRenderer
import dev.yona.repository.ProjectReadmeService
import dev.yona.security.AvatarService
import dev.yona.web.AttachmentListing
import dev.yona.web.TemplateHelper
import dev.yona.web.issue.ChildCommentView
import dev.yona.web.issue.CommentView
import dev.yona.web.issue.IssueFormOptions
import dev.yona.web.issue.IssueLabelTag
import dev.yona.web.issue.PersonView
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component

/** 게시글 보기 화면이 필요로 하는 값을 모은다. v1.6 `board/view.scala.html`, `partial_comments.scala.html`이 계산하던 값이다. */
@Component
class BoardViewAssembler(
    private val readmePosts: dev.yona.domain.board.ReadmePosts,
    private val postingComments: PostingCommentRepository,
    private val users: UserRepository,
    private val watches: WatchRepository,
    private val unwatches: UnwatchRepository,
    private val accessControl: AccessControl,
    private val avatars: AvatarService,
    private val markdown: ProjectMarkdownRenderer,
    private val rawMarkdown: MarkdownRenderer,
    private val attachmentListing: AttachmentListing,
    private val labelService: IssueLabelService,
    private val formOptions: IssueFormOptions,
    private val readme: ProjectReadmeService,
    private val helper: TemplateHelper,
    private val entityManager: EntityManager
) {

    fun assemble(project: Project, post: Posting, viewer: User?): PostDetail {
        val postId = requireNotNull(post.id)
        val resource = post.asResource()
        val lang = viewer?.lang
        // README 글은 저장소 README를 본문으로 보여 준다. 저장소에 README가 없으면 빈 본문이다 (v1.6 `StringUtils.defaultString(BareRepository.readREADME(project))`).
        val body = if (readmePosts.showsRepositoryFile(post)) readme.readFirstFound(project).orEmpty() else post.body.orEmpty()
        val author = post.authorLoginId?.let { users.findByLoginIdIgnoreCase(it) }
        val allComments = postingComments.findByPostingIdOrderByCreatedDateAscIdAsc(postId)
        val projectLabels = labelService.labels(project)
        // v1.6 글 보기는 post.labels.toList를 정렬 없이 그대로 쓴다(DB 순서, 번호순)
        val tags = post.labels.sortedBy { it.id }.map {
            IssueLabelTag(requireNotNull(it.id), it.category?.id, it.category?.name.orEmpty(), it.category?.isExclusive == true, it.name.orEmpty(), it.color.orEmpty())
        }
        val history = post.history
        return PostDetail(
            id = postId, number = post.number ?: 0, title = post.title.orEmpty(), body = body,
            bodyHtml = if (body.isEmpty()) null else markdown.render(body, project, lang),
            historyHtml = if (history.isNullOrEmpty()) null else rawMarkdown.sanitize(history),
            createdTitle = helper.dateString(post.createdDate), createdAgo = helper.agoOrDateString(post.createdDate),
            authorLoginId = post.authorLoginId, authorName = author?.name ?: post.authorName, authorAvatarUrl = author?.let { avatars.avatarUrl(it, 32) }.orEmpty(),
            viewerAnonymous = viewer == null,
            canUpdate = accessControl.isAllowed(viewer, resource, Operation.UPDATE), canEdit = readmePosts.canEdit(viewer, post), repositoryReadme = readmePosts.showsRepositoryFile(post), canDelete = accessControl.isAllowed(viewer, resource, Operation.DELETE),
            canWatch = accessControl.isAllowed(viewer, resource, Operation.WATCH), watching = viewer != null && isWatching(viewer, postId),
            canComment = accessControl.isResourceCreatable(viewer, resource, ResourceType.NONISSUE_COMMENT),
            labels = tags, labelGroups = formOptions.labelGroups(projectLabels), selectedLabelIds = LinkedHashSet(tags.map { it.id }),
            hasProjectLabels = projectLabels.isNotEmpty(), attachmentsJson = attachmentListing.fileListJson(ResourceType.BOARD_POST, postId),
            comments = commentViews(project, post, allComments, viewer), commentCount = allComments.size
        )
    }

    /** 댓글과 그 답글의 화면 값이다. 작성자, 아바타, 첨부, 메일로 온 댓글인지를 글 단위로 한 번에 읽어 댓글마다 조회하지 않는다. */
    private fun commentViews(project: Project, post: Posting, all: List<PostingComment>, viewer: User?): List<CommentView> {
        if (all.isEmpty()) return emptyList()
        val lang = viewer?.lang
        val (children, top) = all.partition { it.parentComment != null }
        val childrenOf = children.sortedBy { it.id }.groupBy { it.parentComment?.id }
        val topIds = top.map { requireNotNull(it.id) }
        val authorOf = users.lookupByLoginIds(top.map { it.authorLoginId })
        val childAuthors = children.mapNotNull { it.authorId }.distinct().chunked(IN_LIMIT).flatMap { users.findAllById(it) }.associateBy { it.id }
        val avatarUrls = avatars.avatarUrls(top.mapNotNull { authorOf(it.authorLoginId) })
        val files = attachmentListing.fileLists(ResourceType.NONISSUE_COMMENT, topIds)
        val byEmail = topIds.chunked(IN_LIMIT).flatMap { ids ->
            entityManager.createQuery("select o.resourceId from OriginalEmail o where o.resourceType = :t and o.resourceId in :ids", String::class.java)
                .setParameter("t", ResourceType.NONISSUE_COMMENT).setParameter("ids", ids.map { it.toString() }).resultList
        }.toSet()
        val canReply = accessControl.isResourceCreatable(viewer, post.asResource(), ResourceType.NONISSUE_COMMENT)
        return top.map { comment ->
            val resource = comment.asResource()
            val id = requireNotNull(comment.id)
            val author = authorOf(comment.authorLoginId)
            val replies = childrenOf[id].orEmpty()
            CommentView(
                id = id, author = author?.let { person(it, lang, avatarUrls[it.id].orEmpty()).copy(name = comment.authorName) } ?: PersonView(comment.authorLoginId, comment.authorName, comment.authorName.orEmpty(), comment.authorName.orEmpty(), "", null),
                createdTitle = helper.dateString(comment.createdDate), createdAgo = helper.agoOrDateString(comment.createdDate),
                contents = comment.contents.orEmpty(), contentsHtml = markdown.render(comment.contents.orEmpty(), project, lang),
                own = viewer != null && comment.authorLoginId == viewer.loginId,
                canRead = accessControl.isAllowed(viewer, resource, Operation.READ), canUpdate = accessControl.isAllowed(viewer, resource, Operation.UPDATE),
                canDelete = accessControl.isAllowed(viewer, resource, Operation.DELETE),
                voters = emptyList(), votedByMe = false, viewerAnonymous = viewer == null,
                attachmentsJson = attachmentListing.toJson(files[id]), attachments = files[id]?.get("attachments").orEmpty(), viaEmail = id.toString() in byEmail,
                childAnchorIds = replies.mapNotNull { it.id },
                children = replies.map { child ->
                    val childAuthor = child.authorId?.let(childAuthors::get)
                    ChildCommentView(
                        requireNotNull(child.id), markdown.render(child.contents.orEmpty(), project, lang), childAuthor?.loginId, childAuthor?.let { UserDisplay.pureName(it, lang) }.orEmpty(),
                        helper.dateString(child.createdDate), helper.agoOrDateString(child.createdDate), accessControl.isAllowed(viewer, child.asResource(), Operation.DELETE)
                    )
                },
                canReply = canReply
            )
        }
    }

    private fun person(user: User, lang: String?, avatarUrl: String) = PersonView(user.loginId, user.name, UserDisplay.of(user, lang), UserDisplay.pureName(user, lang), avatarUrl, user.email)

    private fun isWatching(viewer: User, postId: Long): Boolean {
        val userId = requireNotNull(viewer.id)
        return watches.existsByUserIdAndResourceTypeAndResourceId(userId, ResourceType.BOARD_POST, postId.toString()) &&
            !unwatches.existsByUserIdAndResourceTypeAndResourceId(userId, ResourceType.BOARD_POST, postId.toString())
    }

    private companion object {
        /** 한 질의에 넣는 값의 최대 개수이다. */
        const val IN_LIMIT = 1000
    }
}
