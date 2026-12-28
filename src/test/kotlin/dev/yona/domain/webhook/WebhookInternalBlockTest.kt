package dev.yona.domain.webhook

import com.sun.net.httpserver.HttpServer
import dev.yona.domain.audit.AuditLogRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.enumeration.WebhookType
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.site.SiteSetting
import dev.yona.domain.site.SiteSettingRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import io.micrometer.core.instrument.MeterRegistry
import org.jsoup.Jsoup
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 웹훅이 서버의 내부 주소로 가지 못하게 막는 사이트 설정을 검증한다. 기본은 꺼져 있어 내부 주소로도 보낸다. */
@AutoConfigureMockMvc
@Transactional
@ExtendWith(OutputCaptureExtension::class)
class WebhookInternalBlockTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var admins: SiteAdminRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: dev.yona.domain.project.ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var webhooks: WebhookRepository
    @Autowired private lateinit var service: WebhookService
    @Autowired private lateinit var sender: WebhookSender
    @Autowired private lateinit var settings: SiteSettingRepository
    @Autowired private lateinit var auditLogs: AuditLogRepository
    @Autowired private lateinit var tokens: dev.yona.domain.apitoken.ApiTokenRepository
    @Autowired private lateinit var registry: MeterRegistry

    private val received = CopyOnWriteArrayList<String>()
    private lateinit var server: HttpServer
    private var sequence = 0

    @BeforeEach
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/hook") { e -> received += e.requestBody.readBytes().decodeToString(); e.sendResponseHeaders(200, -1); e.close() }
        server.start()
    }

    @AfterEach
    fun stopServer() = server.stop(0)

    private val url get() = "http://127.0.0.1:${server.address.port}/hook?token=hook-secret"

    private fun block() { settings.saveAndFlush(SiteSetting("security.webhook-block-internal", "true")) }

    private fun user(): User {
        val salt = LegacyPasswordHasher.generateSalt(); val name = "wib${++sequence}"
        return users.save(User(loginId = name, name = name, email = "$name@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User) = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }

    private fun managed(): Pair<Project, User> {
        val project = projects.save(Project(owner = "wibo${++sequence}", name = "wibp$sequence", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        menuSettings.save(dev.yona.domain.project.ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        return project to user().also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MANAGER.id).get())) }
    }

    private fun blocked() = registry.find("yona.webhook.sent").tag("result", "blocked").counter()?.count() ?: 0.0

    @Test
    fun `기본은 꺼져 있어 내부 주소를 등록하고 그 주소로 보낸다`() {
        val (project, manager) = managed()
        mockMvc.perform(post("/${project.owner}/${project.name}/webhooks").session(login(manager)).param("payloadUrl", url)).andExpect(status().isSeeOther)
        sender.send(webhooks.findByProjectId(project.id!!).single(), """{"n":1}""")
        assertEquals(listOf("""{"n":1}"""), received.toList())
    }

    @Test
    fun `켜면 내부 주소의 등록을 화면과 REST에서 이유와 함께 거절한다`() {
        block()
        val (project, manager) = managed(); val session = login(manager)
        val token = "wib-token${System.nanoTime()}".also { dev.yona.support.ApiTokenSupport.grant(tokens, manager, it) }
        for (address in listOf(url, "http://localhost/hook", "http://10.0.0.5:8080/internal", "http://[::1]/hook", "https://169.254.169.254/latest")) {
            val page = mockMvc.perform(post("/${project.owner}/${project.name}/webhooks").session(session).param("payloadUrl", address)).andExpect(status().isBadRequest).andReturn().response.contentAsString
            assertTrue("internal network" in page, page)
            val body = mockMvc.perform(post("/-_-api/v1/owners/${project.owner}/projects/${project.name}/hooks").header("Authorization", "token $token").contentType("application/json").content("""{"payloadUrl":"$address"}"""))
                .andExpect(status().isBadRequest).andReturn().response.contentAsString
            assertTrue("internal" in body, body)
        }
        assertTrue(webhooks.findByProjectId(project.id!!).isEmpty())
        mockMvc.perform(post("/${project.owner}/${project.name}/webhooks").session(session).param("payloadUrl", "http://8.8.8.8/hook")).andExpect(status().isSeeOther)
    }

    @Test
    fun `켜기 전에 등록한 내부 주소로도 보내지 않고 막은 기록을 남긴다`(output: CapturedOutput) {
        val (project, _) = managed()
        val hook = service.create(project, url, null, false, WebhookType.SIMPLE)
        block()
        val before = blocked()
        sender.send(hook, "{}")
        assertTrue(received.isEmpty(), "내부 주소로 요청이 가지 않는다")
        assertEquals(before + 1, blocked())
        val line = output.all.lines().single { "[Webhook] Blocked" in it }
        assertTrue("webhook ${hook.id}" in line && "127.0.0.1" in line, line)
        assertFalse("hook-secret" in line, "주소의 질의에는 비밀 값이 있을 수 있다")
    }

    @Test
    fun `관리자가 보안 화면에서 바꾸고 감사 기록이 남으며 일반 사용자는 바꾸지 못한다`() {
        val admin = login(user().also { admins.save(SiteAdmin(admin = it)) })
        fun box() = assertNotNull(Jsoup.parse(mockMvc.perform(get("/sites/security").session(admin)).andExpect(status().isOk).andReturn().response.contentAsString).selectFirst("form#webhook-settings-form input[name=blockInternal]"))
        fun value() = settings.findById("security.webhook-block-internal").orElse(null)?.value
        assertFalse(box().hasAttr("checked"))
        mockMvc.perform(post("/sites/security/webhook").session(login(user())).param("blockInternal", "true")).andExpect(status().isForbidden)
        assertEquals(null, value())
        repeat(2) { mockMvc.perform(post("/sites/security/webhook").session(admin).param("blockInternal", "true")).andExpect(status().isSeeOther) }
        assertEquals("true", value()); assertTrue(box().hasAttr("checked"))
        assertEquals(1, auditLogs.findAll().count { it.action == "site.webhook_block_internal_changed" }, "바뀔 때만 남긴다")
        mockMvc.perform(post("/sites/security/webhook").session(admin)).andExpect(status().isSeeOther)
        assertEquals("false", value())
        assertEquals(2, auditLogs.findAll().count { it.action == "site.webhook_block_internal_changed" })
    }
}
