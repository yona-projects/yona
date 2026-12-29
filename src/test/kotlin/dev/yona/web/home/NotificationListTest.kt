package dev.yona.web.home

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.notification.NotificationEvent
import dev.yona.domain.notification.NotificationEventRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 홈의 알림 목록(`GET /notifications`)과 더 보기(`GET /notification`)를 검증한다.
 *
 * 원본: `app/views/index/partial_notifications.scala.html`, `app/controllers/NotificationApp.java`,
 * `NotificationEvent.findByReceiver`(`app/models/NotificationEvent.java:1612`).
 */
@AutoConfigureMockMvc
@Transactional
class NotificationListTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var events: NotificationEventRepository
    @Autowired private lateinit var entityManager: jakarta.persistence.EntityManager
    @Autowired private lateinit var messageSource: org.springframework.context.MessageSource

    private var sequence = 0

    private fun user(loginId: String = "nl${++sequence}"): User {
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = loginId, name = "이름$loginId", email = "$loginId@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession {
        val session = MockHttpSession()
        mockMvc.perform(post("/users/login").session(session).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
        return session
    }

    private fun issue(author: User): Issue {
        val p = projects.save(Project(owner = "nlo${++sequence}", name = "nlp$sequence", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        return issues.save(Issue(project = p, number = 3, title = "제목", body = "본문", state = State.OPEN, authorId = author.id, authorLoginId = author.loginId, authorName = author.name, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
    }

    private fun event(sender: User, receiver: User, issue: Issue, type: EventType, old: String?, new: String?, ago: Long = 0, title: String = "[p] 제목 (#3)") =
        events.save(NotificationEvent(title = title, senderId = sender.id, created = Date(System.currentTimeMillis() - ago), resourceType = ResourceType.ISSUE_POST, resourceId = issue.id.toString(), eventType = type, oldValue = old, newValue = new, receivers = mutableSetOf(receiver)))

    private fun page(path: String, session: MockHttpSession): Document =
        Jsoup.parse(mockMvc.perform(get(path).session(session)).andExpect(status().isOk).andReturn().response.contentAsString)

    @Test
    fun `알림이 없으면 없음 안내를 보여 주고 더 보기는 없다`() {
        val me = user()
        val doc = page("/notifications", login(me))
        assertNotNull(doc.selectFirst("ul.notification-wrap .warning-none"))
        assertNull(doc.selectFirst("#notification-more"))
    }

    @Test
    fun `알림 항목은 아이콘, 제목 링크, 본문, 보낸 사람을 보여 준다`() {
        val me = user(); val sender = user("sender1"); val i = issue(sender)
        event(sender, me, i, EventType.NEW_ISSUE, null, "첫 줄\n둘째 줄")
        val doc = page("/notifications", login(me))
        val item = doc.selectFirst("ul.notification-wrap li.notification-stream")!!
        assertEquals("yobicon-list-alt", item.selectFirst(".stream-type i")?.className())
        assertTrue(item.selectFirst(".stream-type")!!.hasClass("list-alt"))
        val link = item.selectFirst(".stream-info .title a")!!
        assertEquals("[p] 제목 (#3)", link.text())
        assertEquals("/${i.project!!.owner}/${i.project!!.name}/issue/3", link.attr("href"))
        assertEquals(1, item.selectFirst(".message")!!.select("br").size)
        assertEquals("첫 줄 둘째 줄", item.selectFirst(".message")!!.text())
        assertEquals("/sender1", item.selectFirst(".meta a.author")?.attr("href"))
        assertEquals("이름sender1", item.selectFirst(".meta a.author")?.text())
        assertTrue(item.selectFirst(".meta")!!.text().contains("@sender1"))
        assertNotNull(item.selectFirst(".meta .ago"))
    }

    @Test
    fun `본문은 서버 기본 언어가 아니라 로그인한 사용자의 언어로 만든다 (R-35, v1_6은 Lang_defaultLang이었다)`() {
        val savedDefault = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.US)
        try {
            val sender = user(); val i = issue(sender)
            // 로그인하면 언어가 요청의 언어로 저장되므로, 로그인한 뒤에 언어를 정한다
            val korean = user(); val koreanSession = login(korean)
            korean.lang = "ko-KR"; users.save(korean)
            event(sender, korean, i, EventType.ISSUE_STATE_CHANGED, "open", "closed")
            val message = page("/notifications", koreanSession).selectFirst("li.notification-stream .message")!!.text()
            assertEquals(messageSource.getMessage("notification.issue.closed", null, java.util.Locale.KOREA), message)
            // 언어를 정하지 않은 사용자는 서버 기본 언어를 쓴다
            val plain = user(); val plainSession = login(plain)
            plain.lang = null; users.save(plain)
            event(sender, plain, i, EventType.ISSUE_STATE_CHANGED, "open", "closed")
            assertEquals(messageSource.getMessage("notification.issue.closed", null, java.util.Locale.US), page("/notifications", plainSession).selectFirst("li.notification-stream .message")!!.text())
        } finally { java.util.Locale.setDefault(savedDefault) }
    }

    @Test
    fun `종류와 새 값에 따라 아이콘이 달라진다`() {
        val me = user(); val s = user(); val i = issue(s)
        event(s, me, i, EventType.ISSUE_STATE_CHANGED, "open", "closed", 5000)
        event(s, me, i, EventType.NEW_COMMENT, "", "댓글", 4000)
        event(s, me, i, EventType.ISSUE_ASSIGNEE_CHANGED, null, "x", 3000)
        event(s, me, i, EventType.RESOURCE_DELETED, "본문", "x", 2000)
        val types = page("/notifications", login(me)).select("li.notification-stream .stream-type").map { it.className() }
        assertEquals(listOf("stream-type megaphone", "stream-type friends changed", "stream-type comment2", "stream-type list-alt closed"), types)
    }

    @Test
    fun `본문 변경과 댓글 수정은 Edit 표시를 쓴다`() {
        for (event in listOf(EventType.ISSUE_BODY_CHANGED, EventType.COMMENT_UPDATED)) {
            val me = user(); val s = user(); val i = issue(s)
            event(s, me, i, event, "a", "b")
            val type = page("/notifications", login(me)).select("li.notification-stream .stream-type").single()
            assertEquals("stream-type updated", type.className(), event.name)
            assertEquals("Edit", type.text(), event.name)
        }
    }

    @Test
    fun `이동할 곳이 없으면 제목만 보여 준다`() {
        val me = user(); val s = user(); val i = issue(s)
        val e = event(s, me, i, EventType.NEW_ISSUE, null, "x")
        e.resourceId = "9999999"; events.save(e)
        val title = page("/notifications", login(me)).selectFirst("li.notification-stream .title")!!
        assertEquals("[p] 제목 (#3)", title.text())
        assertNull(title.selectFirst("a"))
    }

    @Test
    fun `알림은 최신순이고 스무 개를 넘으면 더 보기가 나온다`() {
        val me = user(); val s = user(); val i = issue(s)
        (1..25).forEach { n -> event(s, me, i, EventType.NEW_ISSUE, null, "n$n", ago = (30 - n) * 1000L, title = "알림$n") }
        val session = login(me)
        val doc = page("/notifications", session)
        val titles = doc.select("li.notification-stream .title").map { it.text() }
        assertEquals(20, titles.size)
        assertEquals("알림25", titles.first())
        assertNotNull(doc.selectFirst("#notification-more"))

        val more = Jsoup.parse(mockMvc.perform(get("/notification").param("from", "20").param("limit", "20").session(session)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals(listOf("알림5", "알림4", "알림3", "알림2", "알림1"), more.select("li.notification-stream .title").map { it.text() })
    }

    @Test
    fun `더 보기 스크립트가 요청하는 주소는 그대로 호출할 수 있다 (엔티티가 글자로 남으면 400이다)`() {
        val me = user(); val s = user(); val i = issue(s)
        (1..21).forEach { n -> event(s, me, i, EventType.NEW_ISSUE, null, "n$n", ago = (30 - n) * 1000L, title = "알림$n") }
        val session = login(me)
        val script = page("/notifications", session).select("script").joinToString("\n") { it.data() }
        // 주소는 컨텍스트 경로를 붙이려고 `"/notification" + "?from=..."` 두 조각이다(shell-F28)
        val parts = Regex("yona\\.http\\.get\\(\"([^\"]*/notification)\"\\s*\\+\\s*\"(\\?[^\"]*)\"").find(script)
        val url = parts?.let { it.groupValues[1].replace("\\/", "/") + it.groupValues[2] }
        assertNotNull(url, "더 보기 스크립트에서 주소를 찾지 못했다")
        assertTrue(!url.contains("&amp;"), "주소에 &amp;가 글자로 남았다: $url")
        // 스크립트가 만든 주소 그대로 호출하면 성공하고 나머지 한 개가 돌아온다
        val more = Jsoup.parse(mockMvc.perform(get(url).session(session)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals(listOf("알림1"), more.select("li.notification-stream .title").map { it.text() })
    }

    @Test
    fun `다른 사람의 알림은 보이지 않는다`() {
        val me = user(); val other = user(); val s = user(); val i = issue(s)
        event(s, other, i, EventType.NEW_ISSUE, null, "x")
        assertNotNull(page("/notifications", login(me)).selectFirst(".warning-none"))
    }

    @Test
    fun `로그인하지 않아도 더 보기는 오류 없이 빈 목록을 돌려준다`() {
        val result = mockMvc.perform(get("/notification").param("from", "0").param("limit", "20")).andExpect(status().isOk).andReturn().response
        assertTrue(Jsoup.parse(result.contentAsString).select("li.notification-stream").isEmpty())
    }

    @Test
    fun `지금 읽을 수 없는 대상의 알림은 보이지 않고 그 앞의 알림은 더 보기로 읽는다`() {
        val me = user(); val sender = user(); val open = issue(sender); val closed = issue(sender); val session = login(me)
        event(sender, me, open, EventType.NEW_ISSUE, null, "옛 본문", ago = 60_000)
        repeat(20) { event(sender, me, closed, EventType.NEW_ISSUE, null, "비밀 본문") }
        closed.project!!.projectScope = ProjectScope.PRIVATE; projects.save(closed.project!!)
        for (path in listOf("/notifications", "/notification?from=0&limit=20")) {
            val doc = page(path, session); assertEquals(0, doc.select("li.notification-stream").size, path); assertTrue("비밀 본문" !in doc.html()); assertNotNull(doc.selectFirst("#notification-more"), path)
        }
        assertEquals(listOf("옛 본문"), page("/notification?from=20&limit=20", session).select("li.notification-stream .message").map { it.text() })
        // 공유를 해제했다는 알림은 읽을 권한을 잃은 사람에게 알리는 것이다
        event(sender, me, closed, EventType.ISSUE_SHARER_CHANGED, me.loginId, null)
        assertEquals(1, page("/notifications", session).select("li.notification-stream").size)
    }

    @Test
    fun `새 커밋 알림은 코드를 볼 수 없게 되면 보이지 않고 알림이 늘어도 구성원을 되풀이해 읽지 않는다`() {
        val me = user(); val sender = user(); val project = issue(sender).project!!; val session = login(me)
        fun commit() = events.save(NotificationEvent(title = "푸시", senderId = sender.id, created = Date(), resourceType = ResourceType.PROJECT, resourceId = project.id.toString(), eventType = EventType.NEW_COMMIT, newValue = "비밀 커밋", receivers = mutableSetOf(me)))
        commit(); assertTrue("비밀 커밋" in page("/notifications", session).html())
        project.isCodeAccessibleMemberOnly = true; projects.save(project)
        assertTrue("비밀 커밋" !in page("/notifications", session).html())
        val pull = entityManager.merge(dev.yona.domain.pullrequest.PullRequest(title = "요청", toProject = project, fromProject = project, toBranch = "refs/heads/master", fromBranch = "refs/heads/f", contributor = sender, created = Date(), updated = Date(), state = State.OPEN, number = 1))
        entityManager.persist(dev.yona.domain.project.ProjectUser(user = me, project = project, role = entityManager.find(dev.yona.domain.user.Role::class.java, dev.yona.domain.enumeration.RoleType.MEMBER.id)))
        fun memberReads(count: Int): Int {
            repeat(count) { events.save(NotificationEvent(title = "요청", senderId = sender.id, created = Date(), resourceType = ResourceType.PULL_REQUEST, resourceId = pull.id.toString(), eventType = EventType.NEW_PULL_REQUEST, newValue = "본문", receivers = mutableSetOf(me))) }
            entityManager.flush(); entityManager.clear()
            return dev.yona.support.QueryCounter.record { assertTrue(page("/notifications", session).select("li.notification-stream").size >= count) }.count { "project_user" in it.lowercase() }
        }
        val few = memberReads(1); assertEquals(few, memberReads(8))
    }
}
