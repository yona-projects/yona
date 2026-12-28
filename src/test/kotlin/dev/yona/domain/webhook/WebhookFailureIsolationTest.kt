package dev.yona.domain.webhook

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.WebhookType
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.Webhook
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestCreatedActivity
import dev.yona.domain.user.User
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 웹훅의 실패가 요청에 영향을 주지 않는지와 로그에 비밀이 남지 않는지를 바깥 트랜잭션 없이 검증한다. 만든 데이터는 시험이 끝나면 지운다. */
class WebhookFailureIsolationTest : AbstractIntegrationTest() {

    @Autowired private lateinit var listener: WebhookListener
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var webhooks: WebhookRepository
    @Autowired private lateinit var sender: WebhookSender
    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    private val cleanups = mutableListOf<() -> Unit>()

    @AfterEach
    fun cleanUp() = cleanups.asReversed().forEach { it() }

    private fun project() = projects.save(Project(owner = "whf", name = "p${System.nanoTime()}", vcs = "GIT", projectScope = ProjectScope.PUBLIC)).also { p -> cleanups += { projects.deleteById(p.id!!) } }

    @Test
    fun `본문을 만들다 예외가 나도 요청의 변경은 커밋된다`() {
        val project = project()
        TransactionTemplate(transactionManager).executeWithoutResult {
            projects.findById(project.id!!).get().overview = "바뀐 설명"
            // 받는 프로젝트가 없는 풀 리퀘스트라 본문을 만들 수 없다
            listener.onPullRequestCreated(PullRequestCreatedActivity(PullRequest(title = "요청", number = 1), User(loginId = "whf", name = "보낸이")))
        }
        assertEquals("바뀐 설명", projects.findById(project.id!!).get().overview)
    }

    @Autowired private lateinit var comments: dev.yona.domain.comment.ReviewCommentService
    @Autowired private lateinit var threads: dev.yona.domain.comment.CommentThreadRepository
    @Autowired private lateinit var reviewComments: dev.yona.domain.comment.ReviewCommentRepository
    @Autowired private lateinit var pullRequests: dev.yona.domain.pullrequest.PullRequestRepository
    @Autowired private lateinit var users: dev.yona.domain.user.UserRepository
    @Autowired private lateinit var dataSource: javax.sql.DataSource
    @Autowired private lateinit var entityManagerFactory: jakarta.persistence.EntityManagerFactory

    @Test
    fun `저장소를 열 수 없어 스레드의 주소를 만들지 못해도 리뷰 댓글은 저장된다`() {
        val rows = dev.yona.support.CommittedRows(dataSource, entityManagerFactory); cleanups += { rows.deleteNew() }
        val tag = System.nanoTime(); val author = users.save(User(loginId = "whr$tag", name = "whr", email = "whr$tag@example.com", state = dev.yona.domain.enumeration.UserState.ACTIVE))
        // 읽을 수 없는 종류의 저장소이다. 디렉터리만 없으면 커밋이 없는 것으로 보고 예외가 나지 않는다
        val project = projects.save(Project(owner = "whr$tag", name = "norepo", vcs = "UNKNOWN", projectScope = ProjectScope.PUBLIC))
        val pull = pullRequests.save(PullRequest(title = "요청", number = 1, state = dev.yona.domain.enumeration.State.OPEN, contributor = author, toProject = project, fromProject = project, fromBranch = "refs/heads/a", toBranch = "refs/heads/master", mergedCommitIdFrom = "a".repeat(40), mergedCommitIdTo = "b".repeat(40)))
        val thread = threads.save(dev.yona.domain.comment.CodeCommentThread(prevCommitId = "c".repeat(40), commitId = "d".repeat(40), path = "a.txt", startLine = 1).also { it.project = project; it.pullRequest = pull; it.state = dev.yona.domain.enumeration.ThreadState.OPEN; it.createdDate = Date(); it.authorId = author.id; it.authorLoginId = author.loginId })
        val saved = TransactionTemplate(transactionManager).execute { comments.commentOnPullRequest(projects.findById(project.id!!).get(), pullRequests.findById(pull.id!!).get(), null, author, "답글", thread.id, null).id!! }!!
        assertTrue(reviewComments.existsById(saved))
    }

    @Test
    fun `본문과 주소의 비밀을 로그에 남기지 않는다`() {
        val hook = webhooks.save(Webhook(project = project(), payloadUrl = "http://127.0.0.1:1/services/hook?key=url-secret", webhookType = WebhookType.SIMPLE, createdAt = Date())).also { h -> cleanups += { webhooks.deleteById(h.id!!) } }
        val logger = org.slf4j.LoggerFactory.getLogger(WebhookSender::class.java) as ch.qos.logback.classic.Logger
        val level = logger.level
        val appender = ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>().also { it.start() }
        logger.level = ch.qos.logback.classic.Level.INFO; logger.addAppender(appender)
        try { sender.send(hook, """{"text":"비공개 이슈 본문"}""") } finally { logger.detachAppender(appender); logger.level = level }
        val lines = appender.list.map { it.formattedMessage }
        assertFalse(lines.any { "비공개 이슈 본문" in it }, "본문이 로그에 남았다: $lines")
        assertFalse(lines.any { "url-secret" in it }, "주소의 비밀이 로그에 남았다: $lines")
        assertTrue(lines.any { "Request failed at given payload URL: http://127.0.0.1:1" in it }, "실패한 주소의 호스트는 남긴다: $lines")
    }
}
