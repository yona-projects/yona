package dev.yona.web.project

import dev.yona.support.selectFirst
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.enumeration.WebhookType
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.domain.webhook.WebhookRepository
import dev.yona.domain.webhook.WebhookService
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 웹훅 설정(목록, 등록, 삭제)을 검증한다.
 *
 * 원본: `app/controllers/ProjectApp.java`(`webhooks`, `newWebhook`, `deleteWebhook`), `app/views/project/webhooks.scala.html`, `partial_webhooks_list.scala.html`.
 */
@AutoConfigureMockMvc
@Transactional
class WebhookSettingsTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var messageSource: org.springframework.context.MessageSource
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var webhooks: WebhookRepository
    @Autowired private lateinit var service: WebhookService

    private var sequence = 0

    private fun user(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "wh$n", name = "이름wh$n", email = "wh$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }

    private fun project(): Project {
        val n = ++sequence
        val p = projects.save(Project(owner = "who$n", name = "whp$n", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        menuSettings.save(ProjectMenuSetting(project = p, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        return p
    }

    private fun manager(p: Project): MockHttpSession {
        val u = user()
        projectUsers.save(ProjectUser(user = u, project = p, role = roles.findById(RoleType.MANAGER.id).get()))
        return login(u)
    }

    @Test
    fun `웹훅이 없으면 안내가 나오고 목록에는 폼이 없이 추가 링크만 있다(A-545)`() {
        val p = project(); val session = manager(p)
        val doc = Jsoup.parse(mockMvc.perform(get("/${p.owner}/${p.name}/webhooks").session(session)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertNotNull(doc.selectFirst("#webhooksList .error-wrap"))
        assertNull(doc.selectFirst("form#formNewWebhook"), "등록 폼은 따로 화면이다")
        assertEquals("/${p.owner}/${p.name}/webhooks/new", doc.selectFirst("a#webhook-new")!!.attr("href"))
        assertEquals("Add webhook", doc.selectFirst("a#webhook-new")!!.text())
        assertTrue(doc.select("#webhooksList button[data-request-method=delete]").isEmpty())
    }

    @Test
    fun `새 웹후크 화면은 등록 폼과 취소 링크가 있고 사이드바는 웹후크가 활성이다(A-545)`() {
        val p = project(); val session = manager(p)
        val doc = Jsoup.parse(mockMvc.perform(get("/${p.owner}/${p.name}/webhooks/new").session(session)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals("/${p.owner}/${p.name}/webhooks", doc.selectFirst("form#formNewWebhook")!!.attr("action"))
        assertEquals(listOf("SIMPLE", "DETAIL_SLACK", "DETAIL_HANGOUT_CHAT", "JSON"), doc.select("input[name=webhookType]").map { it.attr("value") })
        assertEquals("SIMPLE", doc.selectFirst("input[name=webhookType][checked]")!!.attr("value"))
        assertEquals("/${p.owner}/${p.name}/webhooks", doc.selectFirst("a#webhook-cancel")!!.attr("href"))
        assertTrue(doc.selectFirst("nav.shell-sidebar a.nav-link[href\$=/webhooks]")!!.hasClass("active"))
        assertNull(doc.selectFirst("#webhooksList"), "목록은 따로 화면이다")
    }

    @Test
    fun `새 웹후크 화면은 수정 권한이 없으면 볼 수 없다(A-545)`() {
        val p = project()
        mockMvc.perform(get("/${p.owner}/${p.name}/webhooks/new").session(login(user()))).andExpect(status().isForbidden)
    }

    @Test
    fun `등록 폼은 옵션마다 이름과 설명을 보여 주고 주소, 토큰, 푸시 포함의 도움말이 있다(A-544)`() {
        val p = project(); val session = manager(p)
        val doc = Jsoup.parse(mockMvc.perform(get("/${p.owner}/${p.name}/webhooks/new").session(session)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals("Message format", doc.selectFirst(".webhook-type-legend")?.text())
        val options = doc.select("label.webhook-type-option")
        assertEquals(listOf("SIMPLE", "DETAIL_SLACK", "DETAIL_HANGOUT_CHAT", "JSON"), options.map { it.selectFirst("input[name=webhookType]")!!.attr("value") })
        assertEquals(listOf("Messenger (Only text)", "Slack (Meta)", "Google Chat (Thread)", "Continuous Integration tool (Only push event)"), options.map { it.selectFirst(".webhook-type-name")!!.text() })
        val desc = options.map { it.selectFirst(".webhook-type-desc")!!.text() }
        assertTrue("only a \"text\" line" in desc[0], desc[0])
        assertTrue("\"attachments\"" in desc[1] && "color" in desc[1], desc[1])
        assertTrue("\"thread\"" in desc[2] && "new thread" in desc[2], desc[2])
        assertTrue("push events only" in desc[3] && "never receives issue" in desc[3], desc[3])
        val url = doc.selectFirst("input[name=payloadUrl]")!!
        assertEquals("webhookPayloadUrlHelp", url.attr("aria-describedby"))
        assertTrue("POST" in doc.selectFirst("#webhookPayloadUrlHelp")!!.text() && "customKey=value" in doc.selectFirst("#webhookPayloadUrlHelp")!!.text())
        assertEquals("webhookSecretHelp", doc.selectFirst("input[name=secret]")!!.attr("aria-describedby"))
        assertTrue("Authorization: token" in doc.selectFirst("#webhookSecretHelp")!!.text())
        assertTrue("one-line text" in doc.selectFirst("#gitPushHelp")!!.text())
    }

    @Test
    fun `웹후크 검증 문구는 오타 없이 자기 문구만 담는다(A-547)`() {
        val ko = java.util.Locale.of("ko", "KR")
        assertEquals("Payload URL은 필수 항목입니다.", messageSource.getMessage("project.webhook.payloadUrl.empty", null, ko))
        assertEquals("Payload URL이 너무 깁니다. (최대 2000글자)", messageSource.getMessage("project.webhook.payloadUrl.tooLong", null, ko))
        assertEquals("보안 토큰이 너무 깁니다. (최대 250글자)", messageSource.getMessage("project.webhook.secret.tooLong", null, ko))
    }

    @Test
    fun `수정 권한이 없으면 볼 수 없다`() {
        val p = project()
        mockMvc.perform(get("/${p.owner}/${p.name}/webhooks").session(login(user()))).andExpect(status().isForbidden)
        mockMvc.perform(post("/${p.owner}/${p.name}/webhooks").session(login(user())).param("payloadUrl", "http://x")).andExpect(status().isForbidden)
    }

    @Test
    fun `등록하면 목록으로 이동하고 기본값이 채워진다`() {
        val p = project(); val session = manager(p)
        mockMvc.perform(post("/${p.owner}/${p.name}/webhooks").session(session).param("payloadUrl", "http://example.com/hook")).andExpect(status().isSeeOther).andExpect(redirectedUrl("/${p.owner}/${p.name}/webhooks"))
        val hook = webhooks.findByProjectId(p.id!!).single()
        assertEquals("http://example.com/hook", hook.payloadUrl); assertEquals("", hook.secret); assertEquals(false, hook.gitPush); assertEquals(WebhookType.SIMPLE, hook.webhookType); assertNotNull(hook.createdAt)
        val doc = Jsoup.parse(mockMvc.perform(get("/${p.owner}/${p.name}/webhooks").session(session)).andReturn().response.contentAsString)
        val row = doc.selectFirst(".list-item")!!
        assertEquals("http://example.com/hook", row.selectFirst("h6.truncate")!!.text())
        assertEquals("NONE", row.select("h6")[1].text()); assertEquals("SIMPLE", row.select("h6")[2].text())
        assertEquals("/${p.owner}/${p.name}/webhooks/${hook.id}", row.selectFirst("button[data-request-method=delete]")!!.attr("data-request-uri"))
    }

    @Test
    fun `토큰, 형식, 푸시 포함 값을 저장한다`() {
        val p = project()
        mockMvc.perform(post("/${p.owner}/${p.name}/webhooks").session(manager(p)).param("payloadUrl", "http://h").param("secret", "abc").param("webhookType", "JSON").param("gitPush", "on")).andExpect(status().isSeeOther)
        val hook = webhooks.findByProjectId(p.id!!).single()
        assertEquals("abc", hook.secret); assertEquals(WebhookType.JSON, hook.webhookType); assertEquals(true, hook.gitPush)
    }

    @Test
    fun `검증 오류는 JSON이 아니라 쓰던 폼에 항목마다 번역된 이유를 보이고 입력한 값을 남긴다`() {
        // v1.6은 `{"payloadUrl":["..."]}`를 문장처럼 적은 오류 화면을 보였다
        val p = project(); val session = manager(p)
        fun rejected(vararg values: Pair<String, String>) = Jsoup.parse(
            mockMvc.perform(post("/${p.owner}/${p.name}/webhooks").session(session).header("Accept-Language", "ko-KR").apply { values.forEach { (k, v) -> param(k, v) } })
                .andExpect(status().isBadRequest).andReturn().response.contentAsString
        ).also { assertTrue("{\"" !in it.selectFirst("#formNewWebhook")!!.text() && "Invalid value" !in it.text() && "This field is required" !in it.text(), it.text()) }
        val invalid = rejected("payloadUrl" to "ftp://h/x", "secret" to "비밀", "webhookType" to "JSON", "gitPush" to "on")
        assertEquals("http나 https로 시작하는 주소를 입력하십시오.", invalid.selectFirst("#webhookPayloadUrlError")!!.text())
        assertEquals("ftp://h/x", invalid.selectFirst("input[name=payloadUrl]")!!.attr("value")); assertEquals("비밀", invalid.selectFirst("input[name=secret]")!!.attr("value"))
        assertEquals("JSON", invalid.selectFirst("input[name=webhookType][checked]")!!.attr("value")); assertTrue(invalid.selectFirst("#gitPush")!!.hasAttr("checked"))
        assertEquals("true", invalid.selectFirst("input[name=payloadUrl]")!!.attr("aria-invalid"))
        assertEquals("Payload URL은 필수 항목입니다.", rejected("payloadUrl" to "").selectFirst("#webhookPayloadUrlError")!!.text())
        val long = rejected("payloadUrl" to "http://h", "secret" to "s".repeat(251))
        assertEquals("보안 토큰이 너무 깁니다. (최대 250글자)", long.selectFirst("#webhookSecretError")!!.text()); assertTrue(long.select("#webhookPayloadUrlError").isEmpty())
        assertEquals(1, rejected("payloadUrl" to "http://h", "webhookType" to "NOPE").select("#webhookTypeError").size)
        assertTrue(webhooks.findByProjectId(p.id!!).isEmpty())
    }

    @Test
    fun `보낼 주소가 없거나 너무 길면 400이고 만들지 않는다`() {
        val p = project(); val session = manager(p)
        mockMvc.perform(post("/${p.owner}/${p.name}/webhooks").session(session).param("payloadUrl", "")).andExpect(status().isBadRequest)
        mockMvc.perform(post("/${p.owner}/${p.name}/webhooks").session(session).param("payloadUrl", "x".repeat(2001))).andExpect(status().isBadRequest)
        mockMvc.perform(post("/${p.owner}/${p.name}/webhooks").session(session).param("payloadUrl", "http://h").param("secret", "s".repeat(251))).andExpect(status().isBadRequest)
        assertTrue(webhooks.findByProjectId(p.id!!).isEmpty())
    }

    @Test
    fun `웹훅을 지우고 없는 번호나 다른 프로젝트의 웹훅은 404이다`() {
        val p = project(); val other = project(); val session = manager(p)
        val mine = service.create(p, "http://a", null, false, null); val theirs = service.create(other, "http://b", null, false, null)
        mockMvc.perform(delete("/${p.owner}/${p.name}/webhooks/${theirs.id}").session(session)).andExpect(status().isNotFound)
        mockMvc.perform(delete("/${p.owner}/${p.name}/webhooks/${mine.id}").session(session)).andExpect(status().isOk)
        assertNull(webhooks.findById(mine.id!!).orElse(null)); assertNotNull(webhooks.findById(theirs.id!!).orElse(null))
        mockMvc.perform(delete("/${p.owner}/${p.name}/webhooks/99999").session(session)).andExpect(status().isNotFound)
    }

    @Test
    fun `http와 https가 아니거나 서버 이름이 없는 주소는 400이고 만들지 않는다 (07-29)`() {
        val p = project(); val session = manager(p)
        for (url in listOf("ftp://h/x", "file:///etc/passwd", "javascript:alert(1)", "hook", "http://", "http:///path", "http://h h/", "http://my_host/hook")) {
            mockMvc.perform(post("/${p.owner}/${p.name}/webhooks").session(session).param("payloadUrl", url)).andExpect(status().isBadRequest)
        }
        assertTrue(webhooks.findByProjectId(p.id!!).isEmpty())
        for (url in listOf("HTTPS://hooks.example.com/a?b=c", "http://10.0.0.5:8080/hook")) {
            mockMvc.perform(post("/${p.owner}/${p.name}/webhooks").session(session).param("payloadUrl", url)).andExpect(status().isSeeOther)
        }
    }
}
