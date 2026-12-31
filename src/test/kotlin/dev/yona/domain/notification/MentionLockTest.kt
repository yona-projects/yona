package dev.yona.domain.notification

import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.audit.AuditChainHeadRepository
import dev.yona.domain.audit.AuditLogRepository
import dev.yona.domain.board.ExternalPosting
import dev.yona.domain.board.ExternalPostingService
import dev.yona.domain.board.PostForm
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.board.PostingService
import dev.yona.domain.enumeration.ReviewVerdict
import dev.yona.domain.enumeration.State
import dev.yona.domain.issue.ExternalIssue
import dev.yona.domain.issue.ExternalIssueService
import dev.yona.domain.issue.IssueService
import dev.yona.domain.issue.NewIssue
import dev.yona.domain.project.ProjectDeletionService
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.pullrequest.PullRequestForm
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.pullrequest.PullRequestReviewService
import dev.yona.domain.pullrequest.PullRequestService
import dev.yona.domain.pullrequest.PullRequestWorkflow
import dev.yona.domain.user.UserRepository
import dev.yona.markdown.MarkedEngine
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.ApiTokenSupport
import dev.yona.support.TeamTestSupport
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals

/**
 * 부른 사람을 읽으려고 본문을 변환하는 동안 프로젝트와 풀 리퀘스트의 행을 잠그고 있지 않은지 검증한다(로드맵 I-311). 변환은 본문에 따라 몇 초가 걸릴 수 있어, 잠근 채 변환하면 그동안 아무도 이슈를 만들지 못한다.
 * 다른 트랜잭션이 실제로 잠가 보아야 하므로 시험을 트랜잭션으로 감싸지 않고, 만든 행은 끝나면 지운다.
 */
@AutoConfigureMockMvc
class MentionLockTest : AbstractIntegrationTest() {

    @MockitoSpyBean private lateinit var engine: MarkedEngine
    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var tokens: ApiTokenRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var postings: PostingRepository
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var issueService: IssueService
    @Autowired private lateinit var externalIssues: ExternalIssueService
    @Autowired private lateinit var postingService: PostingService
    @Autowired private lateinit var externalPostings: ExternalPostingService
    @Autowired private lateinit var pullRequestService: PullRequestService
    @Autowired private lateinit var workflow: PullRequestWorkflow
    @Autowired private lateinit var reviews: PullRequestReviewService
    @Autowired private lateinit var menuSettings: dev.yona.domain.project.ProjectMenuSettingRepository
    @Autowired private lateinit var assignees: dev.yona.domain.pullrequest.PullRequestAssigneeService
    @Autowired private lateinit var reviewComments: dev.yona.domain.comment.ReviewCommentService
    @Autowired private lateinit var threads: dev.yona.domain.comment.CommentThreadRepository
    @Autowired private lateinit var labels: dev.yona.domain.issue.IssueLabelService
    @Autowired private lateinit var issues: dev.yona.domain.issue.IssueRepository
    @Autowired private lateinit var deletion: ProjectDeletionService
    @Autowired private lateinit var logs: AuditLogRepository
    @Autowired private lateinit var heads: AuditChainHeadRepository
    @Autowired private lateinit var em: EntityManager
    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Test
    fun `본문을 변환하는 동안 다른 요청이 프로젝트와 풀 리퀘스트를 바꿀 수 있다`() {
        val transactions = TransactionTemplate(transactionManager); val project = given.project(); val author = given.manager(project); val called = given.manager(project); val pr = given.pullRequest(project, author)
        val converted = LinkedHashSet<String>(); val blocked = LinkedHashSet<String>()
        fun free() = runCatching {
            CompletableFuture.runAsync {
                transactions.executeWithoutResult { projects.lockById(project.id!!); em.createQuery("update PullRequest p set p.number = p.number where p.id = :id").setParameter("id", pr.id).executeUpdate(); em.createQuery("update Issue i set i.number = i.number where i.project.id = :id").setParameter("id", project.id).executeUpdate(); em.createQuery("update IssueLabel l set l.name = l.name where l.project.id = :id").setParameter("id", project.id).executeUpdate() }
            }.get(1500, TimeUnit.MILLISECONDS)
        }.isSuccess
        doAnswer { call ->
            val source = call.getArgument<String>(0)
            if ("표시-" in source) { converted += source.substringAfter("표시-"); if (!free()) blocked += source.substringAfter("표시-") }
            call.callRealMethod()
        }.`when`(engine).render(anyString())
        fun body(name: String) = "@${called.loginId} 표시-$name"
        try {
            issueService.create(project, author, NewIssue("이슈", body("이슈"), null, false, null, null, null, emptySet()))
            externalIssues.create(project, author, ExternalIssue("이슈", body("REST 이슈"), State.OPEN, null, null, null, null, null, emptyList(), null), notify = true)
            postingService.create(project, author, PostForm("글", body("글"), false, false))
            val imported = externalPostings.create(project, author, ExternalPosting("글", body("REST 글"), null, null, null))
            transactions.executeWithoutResult { postings.findById(imported.id!!).get().body = body("가져온 글") }
            transactions.executeWithoutResult { externalIssues.importFromPosting(postings.findById(imported.id!!).get()) }
            pullRequestService.create(PullRequestForm("요청", body("풀 리퀘스트"), project, project, "refs/heads/other", "refs/heads/master"), author)
            transactions.executeWithoutResult { workflow.update(pullRequests.findById(pr.id!!).get(), null, body("고친 풀 리퀘스트"), null, null, author) }
            menuSettings.save(dev.yona.domain.project.ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
            val issueIds = transactions.execute { listOf("가중치", "일괄 첫째 이슈", "일괄 둘째 이슈").map { name -> given.issue(project, author).also { it.body = body(name); issues.save(it) }.id!! } }!!
            transactions.executeWithoutResult { issueService.adjustWeight(issues.findById(issueIds[0]).get(), 1) }
            mockMvc.perform(post("/${project.owner}/${project.name}/issues").session(signedIn(author)).param("issues[0].id", issueIds[1].toString()).param("issues[1].id", issueIds[2].toString()).param("state", "CLOSED")).andExpect(status().is3xxRedirection)
            val labelId = transactions.execute {
                val label = labels.createLabel(project, "bug", "#ff0000", "종류", false)!!
                for (name in listOf("라벨을 지운 첫째 이슈", "라벨을 지운 둘째 이슈")) given.issue(project, author).also { it.body = body(name); it.labels += label; issues.save(it) }
                label.id!!
            }!!
            transactions.executeWithoutResult { issueService.deleteLabel(em.find(dev.yona.domain.issue.IssueLabel::class.java, labelId)) }
            fun described(name: String) = pullRequests.findById(pr.id!!).get().also { it.body = body(name); em.flush() }
            fun onPullRequest(name: String, act: (dev.yona.domain.pullrequest.PullRequest) -> Unit) { transactions.executeWithoutResult { described(name) }; transactions.executeWithoutResult { act(pullRequests.findById(pr.id!!).get()) } }
            onPullRequest("닫은 풀 리퀘스트") { workflow.close(it, called) }; onPullRequest("다시 연 풀 리퀘스트") { workflow.reopen(it, called) }; onPullRequest("담당자를 정한 풀 리퀘스트") { assignees.set(it, called, author) }
            val thread = transactions.execute { reviewComments.commentOnPullRequest(project, pullRequests.findById(pr.id!!).get(), "a".repeat(40), author, "첫 댓글", null, null).thread!!.id!! }!!
            onPullRequest("답글을 단 풀 리퀘스트") { reviewComments.commentOnPullRequest(project, it, null, called, "답글", thread, null) }; onPullRequest("메일로 답한 풀 리퀘스트") { reviewComments.commentByMail(threads.findById(thread).get(), called, "메일 답글") }
            transactions.executeWithoutResult { reviews.submit(pullRequests.findById(pr.id!!).get(), called, ReviewVerdict.COMMENTED, "@${author.loginId} 표시-리뷰") }
            val token = "lock${author.id}"; ApiTokenSupport.grant(tokens, author, token)
            for (kind in listOf("issues", "posts")) {
                val items = listOf("첫째", "둘째").joinToString(",") { """{"title":"$it","body":"${body("일괄 $kind $it")}"}""" }
                mockMvc.perform(post("/-_-api/v1/owners/${project.owner}/projects/${project.name}/$kind").header("Authorization", "token $token").contentType("application/json").content("""{"$kind":[$items]}""")).andExpect(status().isCreated)
            }
            assertEquals(emptySet(), blocked); assertEquals(22, converted.size, "$converted")
        } finally {
            transactions.executeWithoutResult { deletion.delete(projects.findById(project.id!!).get()) }
            transactions.executeWithoutResult { tokens.deleteAll(tokens.findAll().filter { it.user?.id == author.id }) }
            users.deleteAll(users.findAll().filter { it.loginId!!.startsWith("tm") }); transactions.executeWithoutResult { logs.deleteAllInBatch(); heads.deleteAllInBatch() }
        }
    }

    private fun signedIn(user: dev.yona.domain.user.User) = org.springframework.mock.web.MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", TeamTestSupport.PASSWORD)) }
}
