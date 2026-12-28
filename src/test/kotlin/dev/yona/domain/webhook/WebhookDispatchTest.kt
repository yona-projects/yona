package dev.yona.domain.webhook

import com.sun.net.httpserver.HttpServer
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.PullRequestReviewAction
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.enumeration.WebhookType
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueChangedActivity
import dev.yona.domain.issue.IssueCreatedActivity
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.notification.CommitsPushedActivity
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestChangedActivity
import dev.yona.domain.pullrequest.PullRequestCreatedActivity
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.PostReceiveJobs
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 웹훅 전송을 로컬 HTTP 서버로 받아 검증한다.
 *
 * 원본: `app/models/Webhook.java`, `app/models/NotificationEvent.java`(`webhookRequest…`).
 */
@Transactional
class WebhookDispatchTest : AbstractIntegrationTest() {

    @Autowired private lateinit var sender: WebhookSender

    @Test
    fun `인증 머리글 값의 끝에는 공백이 없다 (R-45-3)`() {
        assertEquals("token abc", sender.authorizationValue("abc"))
    }

    private class Received(val headers: Map<String, List<String>>, val body: String)

    @Autowired private lateinit var publisher: ApplicationEventPublisher
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var assignees: dev.yona.domain.issue.AssigneeRepository
    @Autowired private lateinit var messageSource: org.springframework.context.MessageSource
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var service: WebhookService
    @Autowired private lateinit var reviewService: dev.yona.domain.pullrequest.PullRequestReviewService
    @Autowired private lateinit var threads: WebhookThreadRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository

    private val mapper = JsonMapper.builder().build()
    private val received = CopyOnWriteArrayList<Received>()
    private lateinit var server: HttpServer
    private var respondWith = "{}"
    private var sequence = 0

    @BeforeEach
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/hook") { exchange ->
            received += Received(exchange.requestHeaders.toMap(), exchange.requestBody.readBytes().toString(Charsets.UTF_8))
            val bytes = respondWith.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @AfterEach
    fun stopServer() = server.stop(0)

    private val url get() = "http://127.0.0.1:${server.address.port}/hook"

    private fun user(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "wd$n", name = "이름wd$n", email = "wd$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun project(): Project {
        val n = ++sequence
        val p = projects.save(Project(owner = "wdo$n", name = "wdp$n", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        menuSettings.save(ProjectMenuSetting(project = p, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        return p
    }

    private fun issue(p: Project) = issues.save(Issue(project = p, number = 7, title = "제목", body = "내용", state = State.OPEN, createdDate = Date()))

    private fun json(index: Int = 0) = mapper.readTree(received[index].body)

    private fun tools.jackson.databind.JsonNode.items() = (0 until size()).map { get(it) }

    @Test
    fun `새 이슈는 간단한 형식에 글만 보낸다`() {
        val p = project(); val sender = user(); service.create(p, url, "abc", false, WebhookType.SIMPLE)
        publisher.publishEvent(IssueCreatedActivity(issue(p), sender))
        assertEquals(1, received.size)
        val message = json().path("text").asString("")
        assertTrue(message.startsWith("[${p.name}] ${sender.name} "), message)
        assertTrue(message.endsWith(" <http://localhost:9000/${p.owner}/${p.name}/issue/7|#7: 제목>"), message)
        assertTrue(json().path("attachments").isMissingNode)
        assertEquals(listOf("token abc"), received[0].headers["Authorization"])  // 서버가 값의 끝 공백을 잘라 낸다
        assertEquals(listOf("Yona-Hookshot"), received[0].headers["User-agent"])
        assertEquals(listOf("application/json; charset=utf-8"), received[0].headers["Content-type"]) // Play WS가 문자열 본문을 보낼 때 붙이는 값이다
    }

    @Test
    fun `토큰이 비어 있으면 인증 헤더를 보내지 않는다`() {
        val p = project(); service.create(p, url, "", false, WebhookType.SIMPLE)
        publisher.publishEvent(IssueCreatedActivity(issue(p), user()))
        assertTrue(received[0].headers["Authorization"] == null)
    }

    @Test
    fun `슬랙 형식은 첨부에 본문과 항목을 담는다`() {
        val p = project(); service.create(p, url, null, false, WebhookType.DETAIL_SLACK)
        publisher.publishEvent(IssueChangedActivity(issue(p), EventType.ISSUE_STATE_CHANGED, "open", "closed", user()))
        val attachment = json().path("attachments").get(0)
        assertEquals("내용", attachment.path("text").asString(""))
        assertTrue(attachment.path("fields").items().any { it.path("value").asString("") == "OPEN" })
        assertTrue(json().path("text").asString("").contains(" <http://localhost:9000/${p.owner}/${p.name}/issue/7|#7: 제목>"))
        assertEquals("", attachment.path("color").asString(""))
    }

    @Test
    fun `슬랙 첨부의 담당자 항목은 제목이 있고 담당자가 없으면 빠진다 (R-45-4, v1_6은 제목이 빈 항목이었다)`() {
        val p = project(); service.create(p, url, null, false, WebhookType.DETAIL_SLACK)
        val assignee = assignees.save(dev.yona.domain.issue.Assignee(user = user(), project = p))
        val withAssignee = issue(p).also { it.assignee = assignee; issues.save(it) }
        publisher.publishEvent(IssueChangedActivity(withAssignee, EventType.ISSUE_STATE_CHANGED, "open", "closed", user()))
        val fields = json(0).path("attachments").get(0).path("fields").items()
        val field = fields.single { it.path("value").asString("") == assignee.user!!.name }
        assertEquals(messageSource.getMessage("issue.assignee", null, java.util.Locale.getDefault()), field.path("title").asString(""))
        assertTrue(fields.none { it.path("title").asString("").isEmpty() })

        publisher.publishEvent(IssueChangedActivity(issues.save(Issue(project = p, number = 8, title = "담당자 없음", body = "내용", state = State.OPEN, createdDate = Date())), EventType.ISSUE_STATE_CHANGED, "open", "closed", user()))
        val noAssigneeFields = json(1).path("attachments").get(0).path("fields").items()
        assertEquals(listOf(messageSource.getMessage("issue.state", null, java.util.Locale.getDefault())), noAssigneeFields.map { it.path("title").asString("") })
    }

    @Test
    fun `푸시 본문의 커밋 시각은 24시간제이고 커밋 주소 끝에 공백이 없다 (R-45-2, v1_6은 12시간제와 끝 공백이었다)`() {
        val p = project(); val sender = user()
        service.create(p, url, null, true, WebhookType.JSON)
        val afternoon = java.time.LocalDateTime.of(2023, 11, 14, 15, 30, 20).atZone(java.time.ZoneId.systemDefault())
        val commit = dev.yona.domain.vcs.PushedCommit("b".repeat(40), "bbbbbbb", "요약", "요약", "작성자", "a@example.com", "커미터", "c@example.com", Date.from(afternoon.toInstant()))
        publisher.publishEvent(CommitsPushedActivity(p, sender, listOf(commit), listOf("refs/heads/master")))
        val node = json().path("commits").get(0)
        assertEquals(java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ").format(Date.from(afternoon.toInstant())), node.path("timestamp").asString(""))
        assertTrue(node.path("timestamp").asString("").contains("T15:30:20"), node.path("timestamp").asString(""))
        assertEquals("http://localhost:9000/${p.owner}/${p.name}/commit/${"b".repeat(40)}", node.path("url").asString(""))
    }

    @Test
    fun `구글 챗 형식은 응답의 스레드를 저장하고 다음 알림에 담는다`() {
        val p = project(); service.create(p, url, null, false, WebhookType.DETAIL_HANGOUT_CHAT)
        val issue = issue(p)
        respondWith = """{"thread":{"name":"spaces/A/threads/B"}}"""
        publisher.publishEvent(IssueCreatedActivity(issue, user()))
        assertTrue(json().path("thread").path("name").isMissingNode)
        val saved = threads.findAll().single()
        assertEquals("spaces/A/threads/B", saved.threadId); assertEquals(ResourceType.ISSUE_POST, saved.resourceType); assertEquals(issue.id.toString(), saved.resourceId)
        publisher.publishEvent(IssueChangedActivity(issue, EventType.ISSUE_STATE_CHANGED, "open", "closed", user()))
        assertEquals("spaces/A/threads/B", json(1).path("thread").path("name").asString(""))
        assertEquals(1, threads.count())
    }

    @Test
    fun `새 커밋이 없는 푸시도 지속적 통합 형식에는 빈 커밋 목록으로 보낸다`() {
        val p = project(); val sender = user()
        service.create(p, url, null, true, WebhookType.JSON)
        // 브랜치 삭제 푸시: v1.6 NotificationEvent.webhookRequest는 커밋 수와 관계없이 JSON 형식에 보낸다
        publisher.publishEvent(CommitsPushedActivity(p, sender, emptyList(), listOf("refs/heads/gone")))
        val body = json()
        assertEquals(listOf("refs/heads/gone"), body.path("ref").items().map { it.asString("") })
        assertEquals(0, body.path("commits").size())
        assertTrue(body.path("head_commit").isNull)
    }

    @Test
    fun `푸시 본문의 sender는 사이트 관리자 여부를 site_admin에 담는다`() {
        val p = project(); val sender = user(); val admin = user()
        siteAdmins.save(SiteAdmin(admin = admin))
        service.create(p, url, null, true, WebhookType.JSON)
        publisher.publishEvent(CommitsPushedActivity(p, sender, emptyList(), listOf("refs/heads/a")))
        publisher.publishEvent(CommitsPushedActivity(p, admin, emptyList(), listOf("refs/heads/b")))
        // v1.6 Webhook.buildSenderJSON: site_admin = sender.isSiteManager()
        assertEquals(false, json(0).path("sender").path("site_admin").asBoolean(true))
        assertEquals(true, json(1).path("sender").path("site_admin").asBoolean(false))
    }

    @Test
    fun `지속적 통합 형식은 푸시만 받고 다른 형식은 푸시를 켠 경우에만 한 줄을 받는다`() {
        val p = project(); val sender = user()
        service.create(p, url, null, true, WebhookType.JSON)
        publisher.publishEvent(IssueCreatedActivity(issue(p), sender))
        assertTrue(received.isEmpty())
        val commit = dev.yona.domain.vcs.PushedCommit("a".repeat(40), "aaaaaaa", "요약", "요약\n\n설명", "작성자", "a@example.com", "커미터", "c@example.com", Date(1_700_000_000_000L))
        publisher.publishEvent(CommitsPushedActivity(p, sender, listOf(commit), listOf("refs/heads/master")))
        val body = json()
        assertEquals(listOf("refs/heads/master"), body.path("ref").items().map { it.asString("") })
        assertEquals("a".repeat(40), body.path("commits").get(0).path("id").asString(""))
        assertEquals("http://localhost:9000/${p.owner}/${p.name}/commit/${"a".repeat(40)}", body.path("commits").get(0).path("url").asString(""))
        assertEquals(body.path("commits").get(0), body.path("head_commit"))
        assertEquals(sender.loginId, body.path("sender").path("login").asString("")); assertEquals(sender.email, body.path("pusher").path("email").asString(""))
        assertEquals(p.name, body.path("repository").path("name").asString("")); assertEquals(false, body.path("repository").path("private").asBoolean())

        received.clear()
        service.create(p, url, null, false, WebhookType.SIMPLE)
        publisher.publishEvent(CommitsPushedActivity(p, sender, listOf(commit), listOf("refs/heads/master")))
        assertEquals(1, received.size)
        assertTrue(received.single().body.contains("\"ref\""))

        received.clear()
        service.create(p, url, null, true, WebhookType.SIMPLE)
        publisher.publishEvent(CommitsPushedActivity(p, sender, listOf(commit), listOf("refs/heads/master")))
        assertEquals(2, received.size)
        val simple = received.single { it.body.contains("\"text\"") }
        assertTrue(simple.body.contains("refs/heads/master"), simple.body)
    }

    @Test
    fun `풀 리퀘스트는 생성, 새 커밋, 닫기, 다시 열기, 병합, 리뷰를 보낸다 (R-45-1, v1_6은 새 커밋과 닫기와 다시 열기를 보내지 않았다)`() {
        val p = project(); val sender = user()
        service.create(p, url, null, false, WebhookType.DETAIL_SLACK)
        val pr = pullRequests.save(PullRequest(title = "요청", body = "본문", toProject = p, fromProject = p, toBranch = "refs/heads/master", fromBranch = "refs/heads/dev", contributor = sender, state = State.OPEN, number = 3))
        publisher.publishEvent(PullRequestCreatedActivity(pr, sender))
        assertTrue(json(0).path("text").asString("").endsWith("|#3: 요청>"))
        assertEquals(listOf("refs/heads/dev", "refs/heads/master"), json(0).path("attachments").get(0).path("fields").items().drop(1).map { it.path("value").asString("") })
        publisher.publishEvent(PullRequestChangedActivity(pr, EventType.PULL_REQUEST_STATE_CHANGED, "open", "closed", sender))
        assertEquals(2, received.size)
        publisher.publishEvent(PullRequestChangedActivity(pr, EventType.PULL_REQUEST_STATE_CHANGED, "closed", "open", sender))
        publisher.publishEvent(PullRequestChangedActivity(pr, EventType.PULL_REQUEST_COMMIT_CHANGED, null, null, sender))
        assertEquals(4, received.size)
        publisher.publishEvent(PullRequestChangedActivity(pr, EventType.PULL_REQUEST_STATE_CHANGED, "open", "merged", sender))
        publisher.publishEvent(PullRequestChangedActivity(pr, EventType.PULL_REQUEST_REVIEW_SUBMITTED, "APPROVED", null, sender))
        assertEquals(6, received.size)
        assertNotNull(json(5).path("text").asString(""))
    }

    @Test
    fun `풀 리퀘스트 담당자 변경은 웹훅을 보내고 라벨 변경은 보내지 않는다 (X-14)`() {
        val p = project(); val sender = user()
        service.create(p, url, null, false, WebhookType.SIMPLE)
        val pr = pullRequests.save(PullRequest(title = "요청", body = "본문", toProject = p, fromProject = p, toBranch = "refs/heads/master", fromBranch = "refs/heads/dev", contributor = sender, state = State.OPEN, number = 5))
        publisher.publishEvent(PullRequestChangedActivity(pr, EventType.PULL_REQUEST_LABEL_CHANGED, null, "분류 - 이름 #ccc", sender))
        assertEquals(0, received.size, "라벨 변경은 웹훅을 보내지 않는다")
        publisher.publishEvent(PullRequestChangedActivity(pr, EventType.PULL_REQUEST_ASSIGNEE_CHANGED, null, sender.loginId, sender))
        assertEquals(1, received.size)
        val text = json(0).path("text").asString("")
        assertTrue(text.contains("#5: 요청"), text)
        assertTrue(text.contains(sender.name!!), text)
    }

    @Test
    fun `풀 리퀘스트 리뷰 요청은 웹훅을 보내고 요청 취소는 보내지 않는다 (X-27)`() {
        val p = project(); val sender = user()
        service.create(p, url, null, false, WebhookType.SIMPLE)
        val pr = pullRequests.save(PullRequest(title = "요청", body = "본문", toProject = p, fromProject = p, toBranch = "refs/heads/master", fromBranch = "refs/heads/dev", contributor = sender, state = dev.yona.domain.enumeration.State.OPEN, number = 6))
        publisher.publishEvent(PullRequestChangedActivity(pr, EventType.PULL_REQUEST_REVIEW_UNREQUESTED, sender.loginId, null, sender))
        assertEquals(0, received.size, "요청 취소는 웹훅을 보내지 않는다")
        publisher.publishEvent(PullRequestChangedActivity(pr, EventType.PULL_REQUEST_REVIEW_REQUESTED, null, sender.loginId, sender))
        assertEquals(1, received.size)
        assertTrue(json(0).path("text").asString("").contains("#6: 요청"))
    }

    @Test
    fun `리뷰 판정 제출과 해제는 웹훅을 보내고 새 커밋으로 인한 시스템 해제는 보내지 않는다 (X-12)`() {
        val p = project(); val sender = user(); val reviewer = user()
        service.create(p, url, null, false, WebhookType.SIMPLE)
        val pr = pullRequests.save(PullRequest(title = "요청", body = "본문", toProject = p, fromProject = p, toBranch = "refs/heads/master", fromBranch = "refs/heads/dev", contributor = sender, state = State.OPEN, number = 5, created = java.util.Date()))
        reviewService.submit(pr, reviewer, dev.yona.domain.enumeration.ReviewVerdict.APPROVED, null)
        assertEquals(1, received.size)
        val text = json(0).path("text").asString("")
        assertTrue(text.contains("#5: 요청") && text.contains(reviewer.name!!), text)
        reviewService.dismiss(pr, pr.reviewHistory.single(), sender, "철회")
        assertEquals(2, received.size)
        reviewService.submit(pr, reviewer, dev.yona.domain.enumeration.ReviewVerdict.APPROVED, null)
        assertEquals(3, received.size)
        reviewService.dismissStaleApprovals(pr)
        assertEquals(3, received.size, "시스템 해제는 웹훅을 보내지 않는다")
    }

    @Test
    fun `연결할 수 없는 주소여도 요청은 실패하지 않는다`() {
        val p = project()
        service.create(p, "http://127.0.0.1:1/none", null, false, WebhookType.SIMPLE)
        publisher.publishEvent(IssueCreatedActivity(issue(p), user()))
        assertTrue(received.isEmpty())
    }

    @Autowired private lateinit var properties: dev.yona.config.YonaProperties
    @Autowired private lateinit var webhooks: WebhookRepository
    @Autowired private lateinit var transactionManager: org.springframework.transaction.PlatformTransactionManager
    @Autowired private lateinit var metrics: dev.yona.observability.CollaborationMetrics
    @Autowired private lateinit var siteSettings: dev.yona.domain.site.SiteSettingService

    @Test
    fun `변경이 커밋된 뒤에 보내고 되돌린 변경은 보내지 않는다`() {
        val webhook = service.create(project(), url, null, false, WebhookType.SIMPLE)
        val async = WebhookSender(properties.copy(backgroundAsync = true), threads, webhooks, transactionManager, metrics, siteSettings)
        val transaction = org.springframework.transaction.support.TransactionTemplate(transactionManager).apply { propagationBehavior = org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW }
        transaction.executeWithoutResult { async.send(webhook, """{"n":"되돌림"}"""); it.setRollbackOnly() }
        transaction.executeWithoutResult { async.send(webhook, """{"n":"커밋"}"""); Thread.sleep(300); assertEquals(0, received.size, "커밋 전에는 보내지 않는다") }
        val end = System.nanoTime() + 5_000_000_000L
        while (received.isEmpty() && System.nanoTime() < end) Thread.sleep(20)
        Thread.sleep(200)
        assertEquals(listOf("""{"n":"커밋"}"""), received.map { it.body })
    }

    @Test
    fun `응답을 조금씩 흘리는 서버와의 연결은 정해진 시간이 지나면 끊는다`() {
        val closed = java.util.concurrent.CountDownLatch(1)
        server.createContext("/drip") { e ->
            e.requestBody.readBytes(); e.sendResponseHeaders(200, 0)
            try { repeat(60) { e.responseBody.write('a'.code); e.responseBody.flush(); Thread.sleep(100) } } catch (stop: java.io.IOException) { closed.countDown() }
        }
        val webhook = service.create(project(), url.replace("/hook", "/drip"), null, false, WebhookType.SIMPLE)
        val async = WebhookSender(properties.copy(backgroundAsync = true), threads, webhooks, transactionManager, metrics, siteSettings).also { it.requestTimeout = java.time.Duration.ofSeconds(1) }
        org.springframework.transaction.support.TransactionTemplate(transactionManager).apply { propagationBehavior = org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW }
            .executeWithoutResult { async.send(webhook, "{}") }
        assertTrue(closed.await(5, java.util.concurrent.TimeUnit.SECONDS), "연결이 그대로 남아 있다")
    }

    @Test
    fun `슬랙 문법에서 뜻이 있는 글자는 제목과 이름과 첨부에서 엔티티로 바꾼다`() {
        val p = project()
        val sender = users.save(user().also { it.name = "<!here> 이름" })
        service.create(p, url, null, true, WebhookType.SIMPLE); service.create(p, url, null, true, WebhookType.DETAIL_SLACK)
        val title = "<!channel> A&B <https://evil.example|로그인>"
        val issue = issues.save(Issue(project = p, number = 9, title = title, body = "<!channel> 본문", state = State.OPEN, createdDate = Date()))
        val pr = pullRequests.save(PullRequest(title = title, body = "<!channel> 본문", toProject = p, fromProject = p, toBranch = "refs/heads/master", fromBranch = "refs/heads/a<b", contributor = sender, state = State.OPEN, number = 3))
        publisher.publishEvent(IssueCreatedActivity(issue, sender))
        publisher.publishEvent(PullRequestCreatedActivity(pr, sender))
        service.pullRequestComment(EventType.NEW_REVIEW_COMMENT, sender, pr, "/a/b/pullRequest/3#comment-1")
        publisher.publishEvent(CommitsPushedActivity(p, sender, emptyList(), listOf("refs/heads/a<!channel>")))
        assertEquals(8, received.size)
        for (body in received.map { it.body }) {
            assertTrue("<!" !in body && "<https://evil" !in body, body)
        }
        val escaped = "&lt;!channel&gt; A&amp;B &lt;https://evil.example|로그인&gt;>"
        assertEquals(6, received.count { mapper.readTree(it.body).path("text").asString("").endsWith(escaped) }, received.joinToString("\n") { it.body })
    }

    @Test
    fun `구글 챗 형식의 본문은 그대로 보낸다`() {
        val p = project(); service.create(p, url, null, false, WebhookType.DETAIL_HANGOUT_CHAT)
        publisher.publishEvent(IssueCreatedActivity(issues.save(Issue(project = p, number = 9, title = "A&B > C", state = State.OPEN, createdDate = Date())), user()))
        assertTrue(json().path("text").asString("").endsWith("|#9: A&B > C>"), received[0].body)
    }

    @Test
    fun `응답에 스레드 이름이 없으면 저장하지 않고 나중에 온 이름을 저장한다`() {
        val p = project(); service.create(p, url, null, false, WebhookType.DETAIL_HANGOUT_CHAT)
        val issue = issue(p)
        publisher.publishEvent(IssueCreatedActivity(issue, user()))
        assertEquals(0, threads.count())
        respondWith = """{"thread":{"name":"spaces/A/threads/C"}}"""
        publisher.publishEvent(IssueChangedActivity(issue, EventType.ISSUE_STATE_CHANGED, "open", "closed", user()))
        assertTrue(json(1).path("thread").path("name").isMissingNode, received[1].body)
        assertEquals("spaces/A/threads/C", threads.findAll().single().threadId)
    }

    @Test
    fun `끝없이 보내는 응답은 정해진 크기까지만 읽는다`() {
        val sent = java.util.concurrent.atomic.AtomicLong()
        val finished = java.util.concurrent.CountDownLatch(1)
        server.createContext("/endless") { exchange ->
            exchange.requestBody.readBytes(); exchange.sendResponseHeaders(200, 0)
            try {
                val block = ByteArray(1 shl 20) { 'a'.code.toByte() }
                while (sent.get() < 64L shl 20) { exchange.responseBody.write(block); sent.addAndGet(block.size.toLong()) }
            } catch (e: java.io.IOException) { /* 받는 쪽이 끊었다 */ } finally { finished.countDown(); exchange.close() }
        }
        val p = project(); service.create(p, url.replace("/hook", "/endless"), null, false, WebhookType.SIMPLE)
        publisher.publishEvent(IssueCreatedActivity(issue(p), user()))
        assertTrue(finished.await(20, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue(sent.get() < 32L shl 20, "응답을 ${sent.get()}바이트까지 읽었다")
    }
}
