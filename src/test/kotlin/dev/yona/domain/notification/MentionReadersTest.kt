package dev.yona.domain.notification

import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostingComment
import dev.yona.domain.board.PostingCommentActivity
import dev.yona.domain.board.PostingCreatedActivity
import dev.yona.domain.board.PostingDeletedActivity
import dev.yona.domain.board.PostingUpdatedActivity
import dev.yona.domain.comment.IssueComment
import dev.yona.domain.comment.ReviewCommentService
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.State
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueChangedActivity
import dev.yona.domain.issue.IssueCommentActivity
import dev.yona.domain.issue.IssueCreatedActivity
import dev.yona.domain.issue.IssueDeletedActivity
import dev.yona.domain.project.Project
import dev.yona.domain.comment.CodeRange
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestCreatedActivity
import dev.yona.domain.enumeration.ReviewVerdict
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.user.User
import dev.yona.support.GitTestSupport
import dev.yona.repository.RepositoryService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.annotation.Transactional
import java.io.File
import java.util.Date
import kotlin.test.assertEquals

/** 읽을 수 있는 사람과 없는 사람이 함께 든 팀을 불렀을 때 어느 경로에서나 읽을 수 있는 사람만 받는지 검증한다(로드맵 I-11, `architecture/team-stage-5.md` 4절). */
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-mention-readers"])
class MentionReadersTest : AbstractIntegrationTest() {

    @Autowired private lateinit var publisher: ApplicationEventPublisher
    @Autowired private lateinit var notifications: NotificationEventRepository
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var reviewComments: ReviewCommentService
    @Autowired private lateinit var reviews: dev.yona.domain.pullrequest.PullRequestReviewService
    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var project: Project
    private lateinit var author: User
    private lateinit var reader: User
    private lateinit var teamless: User
    private lateinit var body: String

    /** `call` 팀에는 프로젝트를 읽는 사람과 읽지 못하는 사람이 있다. 팀 자신은 프로젝트에 권한이 없다. */
    @BeforeEach
    fun prepare() {
        val organization = given.organization(); project = given.project(organization); author = given.manager(project); reader = given.teammate(organization, project, READ); teamless = given.orgUser(organization)
        given.team(organization, "call").also { given.put(it, reader); given.put(it, teamless) }; body = "@${organization.name}/call 확인"
    }

    @AfterEach
    fun clean() { File("build/tmp/it-mention-readers").deleteRecursively() }

    /** [act]가 만든 알림을 받은 사람 가운데 팀에 든 사람이다. */
    private fun receivers(act: () -> Unit): Set<String?> {
        val before = notifications.findAll().map { it.id }.toSet(); act(); entityManager.flush()
        val made = notifications.findAll().filter { it.id !in before }; assertEquals(1, made.size)
        return made.single().receivers.map { it.loginId }.toSet() intersect setOf(reader.loginId, teamless.loginId)
    }

    private fun issue(text: String = "본문") = given.issue(project, author).also { it.body = text; it.numOfComments = 0; it.weight = 0 }
    private fun comment(issue: Issue, text: String, parent: IssueComment? = null) =
        IssueComment(contents = text, createdDate = Date(), authorId = author.id, authorLoginId = author.loginId, authorName = author.name, issue = issue, projectId = project.id!!, parentComment = parent).also { entityManager.persist(it) }
    private fun posting(number: Long, text: String) = Posting(
        project = project, number = number, title = "글", body = text, authorId = author.id, authorLoginId = author.loginId, authorName = author.name, notice = false, readme = false, numOfComments = 0, createdDate = Date(), updatedDate = Date()
    ).also { entityManager.persist(it) }

    @Test
    fun `이슈의 알림은 읽을 수 있는 구성원에게만 간다`() {
        val expected = setOf(reader.loginId)
        val made = issue(body); assertEquals(expected, receivers { publisher.publishEvent(IssueCreatedActivity(made, author)) }, "새 이슈")
        val edited = issue(body); assertEquals(expected, receivers { publisher.publishEvent(IssueChangedActivity(edited, EventType.ISSUE_BODY_CHANGED, "전", body, author)) }, "본문 수정")
        val plain = issue(); val first = comment(plain, body); assertEquals(expected, receivers { publisher.publishEvent(IssueCommentActivity(first, null, true, author)) }, "댓글")
        val other = issue(); val parent = comment(other, body); val reply = comment(other, "답", parent); assertEquals(expected, receivers { publisher.publishEvent(IssueCommentActivity(reply, null, true, author)) }, "부모 댓글에서 부른 한 줄 댓글")
        val gone = issue(body); assertEquals(expected, receivers { publisher.publishEvent(IssueDeletedActivity(project.id!!, gone.number!!, gone.title, gone.body, author)) }, "삭제")
    }

    @Test
    fun `글의 알림은 읽을 수 있는 구성원에게만 간다`() {
        val expected = setOf(reader.loginId)
        val made = posting(1, body); assertEquals(expected, receivers { publisher.publishEvent(PostingCreatedActivity(made, author)) }, "새 글")
        val plain = posting(2, "글"); val comment = PostingComment(contents = body, createdDate = Date(), authorId = author.id, authorLoginId = author.loginId, authorName = author.name, posting = plain, projectId = project.id!!).also { entityManager.persist(it) }
        assertEquals(expected, receivers { publisher.publishEvent(PostingCommentActivity(comment, null, true, author)) }, "글 댓글")
        val edited = posting(4, body); assertEquals(expected, receivers { publisher.publishEvent(PostingUpdatedActivity(edited, "전", author)) }, "글 수정")
        val gone = posting(3, body); assertEquals(expected, receivers { publisher.publishEvent(PostingDeletedActivity(project.id!!, 3, gone.title, gone.body, author)) }, "글 삭제")
    }

    @Test
    fun `풀 리퀘스트와 줄 댓글의 알림은 코드를 볼 수 있는 구성원에게만 간다`() {
        repositories.createRepository(project); GitTestSupport.pushCommits(repositories, project, GitTestSupport.TestCommit("기반", mapOf("a.txt" to "1\n2\n3\n".toByteArray())))
        val head = repositories.openGitRepository(project).use { it.resolve("refs/heads/master").name }
        fun request(number: Long, text: String) = PullRequest(
            toProject = project, fromProject = project, number = number, title = "요청", body = text, contributor = author, state = State.OPEN, toBranch = "refs/heads/master", fromBranch = "refs/heads/feature", mergedCommitIdFrom = head, mergedCommitIdTo = head
        ).also { entityManager.persist(it) }
        val made = request(1, body); assertEquals(setOf(reader.loginId), receivers { publisher.publishEvent(PullRequestCreatedActivity(made, author)) }, "새 풀 리퀘스트")
        val plain = request(2, "본문"); assertEquals(setOf(reader.loginId), receivers { reviewComments.commentOnPullRequest(project, plain, null, author, body, null, RANGE) }, "줄 댓글")
        val reviewed = request(3, "본문"); assertEquals(setOf(reader.loginId), receivers { reviews.submit(reviewed, author, ReviewVerdict.COMMENTED, body) }, "리뷰의 요약 글")
        assertEquals(setOf(reader.loginId), receivers { reviewComments.commentOnCommit(project, head, author, body, null, null) }, "커밋 댓글")
    }

    private companion object { val RANGE = CodeRange("a.txt", dev.yona.domain.enumeration.Side.B, 2, 0, dev.yona.domain.enumeration.Side.B, 2, 1) }
}
