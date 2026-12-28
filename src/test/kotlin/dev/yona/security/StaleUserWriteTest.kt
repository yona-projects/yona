package dev.yona.security

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 로그인과 요청 처리가 사용자의 열 하나를 바꾸면서, 읽은 뒤 다른 요청이 바꾼 잠금과 비밀번호를 옛 값으로 되돌리지 않는지 검증한다.
 * 시험 트랜잭션 안에서는 같은 엔티티를 함께 써서 결함이 가려지므로 트랜잭션 없이 부르고, 만든 사용자는 끝에 지운다.
 */
class StaleUserWriteTest : AbstractIntegrationTest() {

    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var completion: LoginCompletion
    @Autowired private lateinit var loginSession: LoginSessionService
    @Autowired private lateinit var properties: dev.yona.config.YonaProperties
    @Autowired private lateinit var ldap: dev.yona.domain.ldap.LdapAuthService
    @Autowired private lateinit var siteSettings: dev.yona.domain.site.SiteSettingService
    @Autowired private lateinit var siteAdmins: dev.yona.domain.user.SiteAdminRepository

    private val created = mutableListOf<Long>()

    @AfterEach
    fun clean() { SecurityContextHolder.clearContext(); LocaleContextHolder.resetLocaleContext(); users.deleteAllById(created) }

    /** v1.6 해시를 가진 사용자이다. 돌려주는 엔티티는 어느 영속성 컨텍스트에도 속하지 않는다. */
    private fun user(): User {
        val tag = System.nanoTime(); val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "stale$tag", name = "stale", email = "stale$tag@example.com", state = UserState.ACTIVE, lang = "en-US", passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt))).also { created += it.id!! }
    }

    /** 관리자가 그 사이 잠그고 비밀번호를 다시 정한 상태로 만든다. */
    private fun lockAndReset(id: Long) { users.findById(id).get().let { it.state = UserState.LOCKED; it.password = "reset-by-admin"; users.save(it) } }

    private fun reset(id: Long) { users.findById(id).get().let { it.password = "reset-by-admin"; users.save(it) } }

    private fun assertOnlyLanguageChanged(id: Long) {
        val now = users.findById(id).get()
        assertEquals(UserState.LOCKED to "reset-by-admin", now.state to now.password, "잠금과 재설정이 남아야 한다"); assertEquals("ko-KR", now.lang)
    }

    @Test
    fun `선호 언어를 바꿀 때 그 사이의 잠금과 비밀번호 재설정을 되돌리지 않는다`() {
        val stale = user(); lockAndReset(stale.id!!); LocaleContextHolder.setLocale(Locale.KOREA)
        val current = mock(CurrentUserProvider::class.java); `when`(current.get()).thenReturn(CurrentUser(stale))
        PreferredLanguageInterceptor(current, users).preHandle(MockHttpServletRequest().also { it.addHeader("Accept-Language", "ko-KR") }, MockHttpServletResponse(), Any())
        assertOnlyLanguageChanged(stale.id!!); assertEquals("ko-KR", stale.lang, "이 요청에서도 새 언어를 쓴다")
    }

    @Test
    fun `로그인을 끝낼 때 그 사이의 비밀번호 재설정을 되돌리지 않는다`() {
        val stale = user(); reset(stale.id!!); LocaleContextHolder.setLocale(Locale.KOREA)
        assertTrue(completion.complete(MockHttpServletRequest(), MockHttpServletResponse(), stale, rememberMe = false, twoFactorVerified = true))
        val now = users.findById(stale.id!!).get(); assertEquals(listOf(UserState.ACTIVE, "reset-by-admin", "ko-KR"), listOf(now.state, now.password, now.lang))
    }

    /** 비밀번호, 2단계 코드, SSO를 확인한 뒤에 잠긴 경우이다. 어느 입구도 읽어 둔 사용자의 상태만 믿으면 안 된다. */
    @Test
    fun `읽은 뒤에 잠기거나 지워진 사용자는 로그인시키지 않는다`() {
        for (state in listOf(UserState.LOCKED, UserState.DELETED)) {
            val stale = user(); users.findById(stale.id!!).get().let { it.state = state; users.save(it) }
            val request = MockHttpServletRequest(); val response = MockHttpServletResponse()
            assertFalse(completion.complete(request, response, stale, rememberMe = true, twoFactorVerified = true), "$state")
            assertFalse(loginSession.start(request, response, stale, twoFactorVerified = true, viaSso = true), "$state")
            assertNull(request.getSession(false)); assertEquals(0, response.cookies.size); assertEquals("en-US", users.findById(stale.id!!).get().lang)
        }
    }

    /** v1.6부터 `n4user.state`는 비어 있을 수 있고, 그런 사용자는 잠기지 않은 것으로 본다. */
    @Test
    fun `상태가 비어 있는 사용자는 로그인하고 없는 사용자는 로그인하지 못한다`() {
        val target = user(); users.findById(target.id!!).get().let { it.state = null; users.save(it) }
        assertTrue(loginSession.start(MockHttpServletRequest(), MockHttpServletResponse(), users.findById(target.id!!).get()))
        assertFalse(loginSession.start(MockHttpServletRequest(), MockHttpServletResponse(), User(id = Long.MAX_VALUE, loginId = "gone")))
    }

    @Test
    fun `해시를 새 방식으로 바꿀 때 그 사이 다시 정한 비밀번호를 옛 비밀번호로 되돌리지 않는다`() {
        val target = user()
        val passwords = object : UserPasswordService() {
            override fun matches(user: User, raw: String): Boolean = super.matches(user, raw).also { lockAndReset(user.id!!) }
        }
        YonaPasswordAuthenticationProvider(users, properties, ldap, passwords, siteSettings, siteAdmins).authenticate(UsernamePasswordAuthenticationToken.unauthenticated(target.loginId!!, "1234"))
        val now = users.findById(target.id!!).get(); assertEquals(UserState.LOCKED to "reset-by-admin", now.state to now.password)
    }

    @Test
    fun `다른 요청이 바꾸지 않았으면 해시를 새 방식으로 바꿔 저장한다`() {
        val target = user()
        YonaPasswordAuthenticationProvider(users, properties, ldap, UserPasswordService(), siteSettings, siteAdmins).authenticate(UsernamePasswordAuthenticationToken.unauthenticated(target.loginId!!, "1234"))
        assertTrue(users.findById(target.id!!).get().password!!.startsWith("\$argon2id\$"))
    }

    @Autowired private lateinit var transactions: org.springframework.transaction.PlatformTransactionManager

    @Test
    fun `트랜잭션 안에서 읽은 사용자로 로그인을 끝내도 그 사이의 비밀번호 재설정을 되돌리지 않는다`() {
        val id = user().id!!; LocaleContextHolder.setLocale(Locale.KOREA)
        val separate = org.springframework.transaction.support.TransactionTemplate(transactions).also { it.propagationBehavior = org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW }
        org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult {
            val managed = users.findById(id).get()
            separate.executeWithoutResult { lockAndReset(id) }
            assertFalse(loginSession.start(MockHttpServletRequest(), MockHttpServletResponse(), managed, twoFactorVerified = true), "같은 트랜잭션에서 읽어 둔 값이 아니라 지금 값을 본다")
            separate.executeWithoutResult { users.findById(id).get().let { it.state = UserState.ACTIVE; users.save(it) } }
            completion.complete(MockHttpServletRequest(), MockHttpServletResponse(), managed, rememberMe = false, twoFactorVerified = true)
        }
        val now = users.findById(id).get(); assertEquals(listOf(UserState.ACTIVE, "reset-by-admin", "ko-KR"), listOf(now.state, now.password, now.lang))
    }
}
