package dev.yona.domain.ldap

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * 이메일 기반 LDAP 로그인과 가입 승인제의 규칙이다. 원본: `LdapService.guessedUser`, `UserApp.createUserDelegate`, `createNewUser(String, LdapUser)`.
 */
@TestPropertySource(properties = ["yona.ldap.enabled=true", "yona.ldap.use-email-base-login=true", "yona.ldap.fallback-to-local-login=true", "yona.signup.require-admin-confirm=true"])
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Transactional
class LdapEmailLoginTest : AbstractIntegrationTest() {

    @Autowired private lateinit var ldap: LdapAuthService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var mockMvc: org.springframework.test.web.servlet.MockMvc
    @MockitoBean private lateinit var directory: LdapDirectory

    private fun local(email: String, loginId: String): User {
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = loginId, name = loginId, email = email, state = UserState.ACTIVE, createdDate = Date(), passwordSalt = salt, password = LegacyPasswordHasher.hash("pw", salt)))
    }

    @Test
    fun `로그인 ID로 입력해도 그 사용자의 이메일로 인증한다`() {
        local("mailer@corp.test", "mailer")
        Mockito.`when`(directory.authenticate("mailer@corp.test", "pw")).thenReturn(LdapUser("메일러", "mailer@corp.test", "mailer", "", ""))
        assertEquals("mailer", ldap.authenticate("mailer", "pw").user?.loginId)
    }

    @Test
    fun `대표 이메일을 바꾼 사용자도 로그인 ID로 입력하면 LDAP의 이메일로 인증한다`() {
        val user = local("moved@corp.test", "moved")
        Mockito.`when`(directory.authenticate("moved@corp.test", "pw")).thenReturn(LdapUser("이동", "moved@corp.test", "moved", "", ""))
        assertEquals("moved", ldap.authenticate("moved", "pw").user?.loginId)
        user.email = "moved@home.test"; users.saveAndFlush(user)
        assertEquals("moved", ldap.authenticate("moved", "pw").user?.loginId)
    }

    @Test
    fun `디렉터리의 이메일이 바뀌면 대표 이메일로도 한 번 더 인증한다`() {
        val user = local("alice@old.test", "alice")
        Mockito.`when`(directory.authenticate("alice@old.test", "pw")).thenReturn(LdapUser("앨리스", "alice@old.test", "alice", "", ""))
        assertEquals("alice", ldap.authenticate("alice", "pw").user?.loginId)
        user.email = "alice@new.test"; users.saveAndFlush(user)
        Mockito.`when`(directory.authenticate("alice@old.test", "pw")).thenThrow(javax.naming.AuthenticationException("없는 사용자"))
        Mockito.`when`(directory.authenticate("alice@new.test", "pw")).thenReturn(LdapUser("앨리스", "alice@new.test", "alice", "", ""))
        assertEquals("alice", ldap.authenticate("alice", "pw").user?.loginId)
        // 새 이메일도 이어져 다음부터는 바로 찾는다
        assertEquals("alice", ldap.authenticate("alice", "pw").user?.loginId)
    }

    @Test
    fun `앞 이메일을 LDAP이 거부했으면 다음 이메일에서 연결이 끊겨도 로컬 비밀번호로 폴백하지 않는다`() {
        val user = local("bob@old.test", "bob") // 로컬 비밀번호는 pw이다
        Mockito.`when`(directory.authenticate("bob@old.test", "ldap-pw")).thenReturn(LdapUser("밥", "bob@old.test", "bob", "", ""))
        assertEquals("bob", ldap.authenticate("bob", "ldap-pw").user?.loginId)
        user.email = "bob@new.test"; users.saveAndFlush(user)
        Mockito.`when`(directory.authenticate("bob@old.test", "pw")).thenThrow(javax.naming.AuthenticationException("틀린 비밀번호"))
        Mockito.`when`(directory.authenticate("bob@new.test", "pw")).thenThrow(javax.naming.CommunicationException("시간 초과"))
        val result = ldap.authenticate("bob", "pw")
        assertNull(result.user); assertEquals(mapOf("warning" to "user.login.invalid"), result.flash)
    }

    @Test
    fun `앞 이메일의 사용자가 LDAP에 없다고 답했으면 다음 이메일에서 연결이 끊겨도 폴백하지 않는다`() {
        val user = local("eve@old.test", "eve") // 로컬 비밀번호는 pw이다
        Mockito.`when`(directory.authenticate("eve@old.test", "ldap-pw")).thenReturn(LdapUser("이브", "eve@old.test", "eve", "", ""))
        assertEquals("eve", ldap.authenticate("eve", "ldap-pw").user?.loginId)
        user.email = "eve@new.test"; users.saveAndFlush(user)
        Mockito.`when`(directory.authenticate("eve@old.test", "pw")).thenReturn(null)
        Mockito.`when`(directory.authenticate("eve@new.test", "pw")).thenThrow(javax.naming.CommunicationException("시간 초과"))
        assertNull(ldap.authenticate("eve", "pw").user)
    }

    @Test
    fun `대표 이메일이 빈 사용자는 입력한 로그인 ID로 인증한다`() {
        local("", "blankmail")
        Mockito.`when`(directory.authenticate("blankmail", "pw")).thenReturn(LdapUser("빈메일", "blank@corp.test", "blankmail", "", ""))
        ldap.authenticate("blankmail", "pw")
        Mockito.verify(directory).authenticate("blankmail", "pw")
    }

    @Test
    fun `로컬에 없으면 입력한 값 그대로 인증하고 로그인 ID는 이메일의 앞부분으로 만든다`() {
        Mockito.`when`(directory.authenticate("someone", "pw")).thenReturn(LdapUser("누군가", "different.name@corp.test", "ldaplogin", "", ""))
        val result = ldap.authenticate("someone", "pw")
        // 가입 승인제이므로 만들어지되 잠기고 로그인시키지 않는다.
        assertNull(result.user)
        assertEquals("user.signup.requested", result.flash["info"])
        assertEquals(UserState.LOCKED, assertNotNull(users.findByLoginId("different.name")).state)
    }

    @Test
    fun `이메일이 없으면 로그인 ID를 만들 수 없어 500이 아니라 로그인 실패이다 (R-60-5)`() {
        Mockito.`when`(directory.authenticate("nomail", "pw")).thenReturn(LdapUser("무메일", "", "nomail", "", ""))
        val result = ldap.authenticate("nomail", "pw")
        kotlin.test.assertNull(result.user)
        kotlin.test.assertEquals(mapOf("warning" to "user.login.invalid"), result.flash)
    }

    @Test
    fun `가입 승인 대기 안내와 인증 실패 안내가 함께 남는다`() {
        Mockito.`when`(directory.authenticate("pending", "pw")).thenReturn(LdapUser("대기", "pending@corp.test", "pending", "", ""))
        val result = mockMvc.perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/users/login").param("loginIdOrEmail", "pending").param("password", "pw")
        ).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isSeeOther).andReturn()
        assertEquals("user.signup.requested", result.flashMap["info"])
        assertEquals("user.login.invalid", result.flashMap["warning"])
    }
}
