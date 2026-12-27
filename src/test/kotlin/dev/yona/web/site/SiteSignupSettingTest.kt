package dev.yona.web.site

import dev.yona.domain.audit.AuditLogRepository
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.site.SiteSetting
import dev.yona.domain.site.SiteSettingRepository
import dev.yona.domain.site.SiteSettingService
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 회원 가입 허용 설정(`decisions.md` D-157)을 검증한다: 끄면 가입 단추가 모두 사라지고 가입 화면과 가입 요청을 서버가 거절한다. SSO 전용 모드에서도 같다.
 */
@AutoConfigureMockMvc
@Transactional
class SiteSignupSettingTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var admins: SiteAdminRepository
    @Autowired private lateinit var settings: SiteSettingService
    @Autowired private lateinit var rows: SiteSettingRepository
    @Autowired private lateinit var auditLogs: AuditLogRepository

    private fun login(admin: Boolean): MockHttpSession {
        val salt = LegacyPasswordHasher.generateSalt()
        val name = "sus${System.nanoTime()}"
        val user = users.save(User(loginId = name, name = name, email = "$name@example.com", state = UserState.ACTIVE, createdDate = Date(), passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        if (admin) admins.save(SiteAdmin(admin = user))
        return MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", name).param("password", "1234")) }
    }

    private fun page(path: String, session: MockHttpSession? = null): Document =
        Jsoup.parse(mockMvc.perform(get(path).apply { session?.let { session(it) } }).andExpect(status().isOk).andReturn().response.contentAsString)

    private fun signup(loginId: String, session: MockHttpSession = MockHttpSession()) = mockMvc.perform(
        post("/users/signup").session(session).param("loginId", loginId).param("name", "n").param("email", "$loginId@example.com")
            .param("password", "Xk9#mQ2vLp").param("retypedPassword", "Xk9#mQ2vLp")
    )

    private fun assertClosed(loginId: String) {
        for (path in listOf("/", "/projects", "/users/loginform")) {
            assertEquals(0, page(path).select("a[href=/users/signupform]").size, "$path 에 가입 단추가 없다")
        }
        assertNotNull(page("/projects").selectFirst("a[href=/users/loginform]"), "로그인 단추는 남는다")
        mockMvc.perform(get("/users/signupform")).andExpect(status().isForbidden)
        val session = MockHttpSession()
        signup(loginId, session).andExpect(status().isForbidden)
        assertNull(users.findByLoginId(loginId), "계정을 만들지 않는다")
        assertEquals(0, page("/projects", session).select(".shell-user-dropdown").size, "로그인되지 않는다")
    }

    @Test
    fun `기본은 허용이고 가입 단추와 가입이 v1_6대로 동작한다`() {
        assertTrue(settings.signupEnabled()); assertTrue(settings.signupOpen())
        assertNotNull(page("/").selectFirst(".signup-btn a[href=/users/signupform]"))
        assertNotNull(page("/projects").selectFirst(".gnb-usermenu a[href=/users/signupform]"))
        assertNotNull(page("/projects").selectFirst("a[href=/users/signupform]:not(.ybtn)"), "로그인 창의 가입 링크")
        mockMvc.perform(get("/users/signupform")).andExpect(status().isOk)
        signup("sus-open").andExpect(status().isSeeOther)
        assertNotNull(users.findByLoginId("sus-open"))
    }

    @Test
    fun `끄면 가입 단추가 모두 사라지고 가입 화면과 요청을 403으로 거절한다`() {
        settings.setSignupEnabled(false)
        assertClosed("sus-closed")
    }

    @Test
    fun `SSO 전용 모드에서는 허용으로 두어도 가입할 수 없다`() {
        // 켤 때의 SSO 연결 확인(발견 문서 요청)은 SsoLoginPageTest가 검증하므로 여기서는 저장된 상태만 만든다
        rows.save(SiteSetting(SiteSettingService.SSO_ONLY, "true"))
        assertTrue(settings.signupEnabled()); assertFalse(settings.signupOpen())
        assertClosed("sus-sso")
    }

    @Test
    fun `관리자가 보안 화면에서 바꾸고 감사 기록이 남으며 일반 사용자는 바꾸지 못한다`() {
        val admin = login(admin = true)
        val box = page("/sites/security", admin).selectFirst("form#signup-settings-form input[name=enabled]")
        assertTrue(box!!.hasAttr("checked"))
        mockMvc.perform(post("/sites/security/signup").session(login(admin = false))).andExpect(status().isForbidden)
        assertTrue(settings.signupEnabled())
        mockMvc.perform(post("/sites/security/signup").session(admin)).andExpect(status().is3xxRedirection)
        assertFalse(settings.signupEnabled())
        assertFalse(page("/sites/security", admin).selectFirst("form#signup-settings-form input[name=enabled]")!!.hasAttr("checked"))
        assertEquals(1, auditLogs.findAll().count { it.action == "site.signup_enabled_changed" })
        mockMvc.perform(post("/sites/security/signup").session(admin).param("enabled", "true")).andExpect(status().is3xxRedirection)
        assertTrue(settings.signupOpen())
    }
}
