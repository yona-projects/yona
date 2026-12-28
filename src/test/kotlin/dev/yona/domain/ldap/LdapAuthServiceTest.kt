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
import javax.naming.AuthenticationException
import javax.naming.CommunicationException
import javax.naming.NamingException
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * LDAP 인증 결과를 로컬 사용자와 맞추는 규칙을 검증한다. 원본: `UserApp.authenticateWithLdap`, `createNewUser(String, LdapUser)`
 * (`app/controllers/UserApp.java:1156-1200`).
 */
@TestPropertySource(properties = ["yona.ldap.enabled=true", "yona.ldap.fallback-to-local-login=true"])
@Transactional
class LdapAuthServiceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var ldap: LdapAuthService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var credentials: dev.yona.domain.user.UserCredentialRepository
    @Autowired private lateinit var authenticator: dev.yona.security.LocalAuthenticator
    @MockitoBean private lateinit var directory: LdapDirectory

    private var sequence = 0

    private fun ldapUser(login: String = "ldap${++sequence}", email: String = "$login@corp.test", name: String = "엘디", department: String = "", english: String = "") =
        LdapUser(name, email, login, department, english)

    private fun local(email: String, loginId: String, password: String = "old-pw", state: UserState = UserState.ACTIVE): User {
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = loginId, name = "예전 이름", email = email, state = state, createdDate = Date(), passwordSalt = salt, password = LegacyPasswordHasher.hash(password, salt)))
    }

    @Test
    fun `처음 로그인하면 LDAP 로그인 ID와 입력한 비밀번호로 로컬 사용자를 만든다`() {
        val found = ldapUser(login = "newldap", name = "새 사용자", department = "개발")
        Mockito.`when`(directory.authenticate("newldap", "pw1")).thenReturn(found)
        val result = ldap.authenticate("newldap", "pw1")
        val user = assertNotNull(result.user)
        assertEquals("newldap", user.loginId)
        assertEquals("새 사용자 [개발]", user.name)
        assertEquals("newldap@corp.test", user.email)
        assertEquals(UserState.ACTIVE, user.state)
        assertTrue(dev.yona.security.UserPasswordService().matches(user, "pw1"))
        assertEquals(false, user.isGuest)
    }

    @Test
    fun `같은 이메일의 사용자가 있으면 이름과 영문 이름을 갱신하고 로컬 비밀번호는 바꾸지 않는다 (R-60-8, v1_6은 비밀번호가 다르면 바꿨다)`() {
        val existing = local("same@corp.test", "samelocal", password = "old-pw")
        Mockito.`when`(directory.authenticate("sameldap", "new-pw")).thenReturn(ldapUser(login = "sameldap", email = "same@corp.test", name = "바뀐 이름", english = "Changed"))
        val user = assertNotNull(ldap.authenticate("sameldap", "new-pw").user)
        assertEquals(existing.id, user.id)
        assertEquals("바뀐 이름", user.name)
        assertEquals("Changed", user.englishName)
        assertTrue(LegacyPasswordHasher.matches("old-pw", user.passwordSalt!!, user.password!!), "LDAP으로 로그인해도 로컬 비밀번호는 그대로이다")
        assertEquals("samelocal", user.loginId)
    }

    @Test
    fun `영문 이름이 비어 있으면 기존 영문 이름을 그대로 둔다`() {
        val existing = local("keep-en@corp.test", "keepen")
        existing.englishName = "Keep"
        users.save(existing)
        Mockito.`when`(directory.authenticate("keepen", "old-pw")).thenReturn(ldapUser(login = "keepen", email = "keep-en@corp.test"))
        assertEquals("Keep", ldap.authenticate("keepen", "old-pw").user?.englishName)
    }

    @Test
    fun `통신 오류이면 로컬 비밀번호로 다시 시도한다`() {
        local("fb@corp.test", "fallbackuser", password = "local-pw")
        Mockito.`when`(directory.authenticate("fallbackuser", "local-pw")).thenThrow(CommunicationException("down"))
        Mockito.`when`(directory.authenticate("fallbackuser", "wrong")).thenThrow(CommunicationException("down"))
        assertEquals("fallbackuser", ldap.authenticate("fallbackuser", "local-pw").user?.loginId)
        assertNull(ldap.authenticate("fallbackuser", "wrong").user)
    }

    @Test
    fun `LDAP이 인증을 거부하면 로컬 비밀번호가 맞아도 폴백하지 않는다 (보안 점검 M-5, v1_6은 폴백해 해지된 사용자가 계속 로그인했다)`() {
        local("fb2@corp.test", "fallbackuser2", password = "local-pw")
        Mockito.`when`(directory.authenticate("fallbackuser2", "local-pw")).thenThrow(AuthenticationException("bad"))
        val result = ldap.authenticate("fallbackuser2", "local-pw")
        assertNull(result.user)
        assertEquals(mapOf("warning" to "user.login.invalid"), result.flash)
    }

    @Test
    fun `LDAP에서 사용자를 찾지 못해도 로컬 비밀번호로 폴백하지 않는다 (보안 점검 M-5)`() {
        local("fb3@corp.test", "fallbackuser3", password = "local-pw")
        Mockito.`when`(directory.authenticate("fallbackuser3", "local-pw")).thenReturn(null)
        val result = ldap.authenticate("fallbackuser3", "local-pw")
        assertNull(result.user)
        assertEquals(mapOf("warning" to "user.login.invalid"), result.flash)
    }

    @Test
    fun `이메일로 입력해도 로컬 폴백이 이메일로 찾는다 (R-60-7, v1_6은 로그인 ID로만 찾았다)`() {
        local("byemail@corp.test", "byemailuser", password = "local-pw")
        Mockito.`when`(directory.authenticate("byemail@corp.test", "local-pw")).thenThrow(CommunicationException("down"))
        assertEquals("byemailuser", ldap.authenticate("byemail@corp.test", "local-pw").user?.loginId)
    }

    @Test
    fun `로컬 폴백은 활성이 아닌 계정은 받지 않는다 (R-60-7)`() {
        local("lk@corp.test", "lockedfb", password = "local-pw", state = UserState.LOCKED)
        local("dl@corp.test", "deletedfb", password = "local-pw", state = UserState.DELETED)
        Mockito.`when`(directory.authenticate("lockedfb", "local-pw")).thenThrow(CommunicationException("down"))
        Mockito.`when`(directory.authenticate("deletedfb", "local-pw")).thenThrow(CommunicationException("down"))
        assertNull(ldap.authenticate("lockedfb", "local-pw").user)
        assertNull(ldap.authenticate("deletedfb", "local-pw").user)
    }

    @Test
    fun `그 밖의 이름 오류는 실패이고 폴백하지 않는다`() {
        local("other@corp.test", "otheruser", password = "local-pw")
        Mockito.`when`(directory.authenticate("otheruser", "local-pw")).thenThrow(NamingException("x"))
        assertNull(ldap.authenticate("otheruser", "local-pw").user)
    }

    @Test
    fun `바인드는 됐지만 찾은 사용자가 없으면 500이 아니라 로그인 실패이다 (C001, R-60-4)`() {
        Mockito.`when`(directory.authenticate("ghost", "pw")).thenReturn(null)
        val result = ldap.authenticate("ghost", "pw")
        assertNull(result.user)
        assertEquals(mapOf("warning" to "user.login.invalid"), result.flash)
    }

    @Test
    fun `로그인 ID도 이메일도 없는 LDAP 사용자는 500이 아니라 로그인 실패이다 (R-60-5)`() {
        Mockito.`when`(directory.authenticate("blank", "pw")).thenReturn(ldapUser(login = "", email = ""))
        val result = ldap.authenticate("blank", "pw")
        assertNull(result.user)
        assertEquals(mapOf("warning" to "user.login.invalid"), result.flash)
    }

    @Test
    fun `이메일이 없는 LDAP 사용자도 로그인 ID가 있으면 이메일 없이 만든다`() {
        Mockito.`when`(directory.authenticate("nomail", "pw")).thenReturn(ldapUser(login = "nomail", email = ""))
        val user = assertNotNull(ldap.authenticate("nomail", "pw").user)
        assertEquals("nomail", user.loginId)
        assertEquals("", user.email)
    }

    @Test
    fun `로그인 ID를 다른 로컬 사용자가 이미 쓰고 있으면 500이 아니라 겹치지 않는 로그인 ID로 만든다 (R-60-9)`() {
        val existing = local("other-mail@corp.test", "taken")
        Mockito.`when`(directory.authenticate("taken", "pw")).thenReturn(ldapUser(login = "taken", email = "taken@corp.test"))
        val created = assertNotNull(ldap.authenticate("taken", "pw").user)
        users.flush()
        assertEquals("taken-yona", created.loginId)
        assertEquals("taken", existing.loginId)
    }

    @Test
    fun `이메일이 없는 LDAP 사용자는 다시 로그인해도 같은 계정으로 들어간다`() {
        val login = "nomail${System.nanoTime()}"
        fun signIn(id: String = login) = ldap.also { Mockito.`when`(directory.authenticate(id, "pw")).thenReturn(ldapUser(login = login, email = "", name = "김")) }.authenticate(id, "pw").user!!
        val first = signIn(); assertEquals(first.id, signIn().id); assertEquals(first.id, signIn(login.uppercase()).id)
        // 로컬에서 먼저 만든 같은 로그인 ID의 계정에는 붙이지 않는다
        val taken = local("taken-$login@example.com", "taken-$login")
        Mockito.`when`(directory.authenticate("taken-$login", "pw")).thenReturn(ldapUser(login = "taken-$login", email = "", name = "이"))
        val other = ldap.authenticate("taken-$login", "pw").user!!; kotlin.test.assertNotEquals(taken.id, other.id)
        assertEquals(other.id, ldap.authenticate("taken-$login", "pw").user!!.id)
    }

    @Test
    fun `대소문자만 다른 로컬 계정이 있으면 새 로그인 ID를 만들고 기존 계정은 그대로이다 (08-5)`() {
        val existing = local("casekim@other.test", "casekim")
        Mockito.`when`(directory.authenticate("CaseKim", "pw")).thenReturn(ldapUser(login = "CaseKim", email = "kim2@corp.test"))
        val user = assertNotNull(ldap.authenticate("CaseKim", "pw").user)
        assertEquals("CaseKim-yona", user.loginId)
        assertEquals("casekim", users.findById(existing.id!!).get().loginId)
        assertEquals(existing.id, users.findByLoginIdIgnoreCase("casekim")?.id)
    }

    @Test
    fun `LDAP 로그인 ID가 예약어이거나 형식에 맞지 않으면 쓸 수 있는 로그인 ID로 바꿔 만든다 (08-5)`() {
        fun created(login: String, email: String = "x${++sequence}@corp.test"): String {
            Mockito.`when`(directory.authenticate(login, "pw")).thenReturn(ldapUser(login = login, email = email))
            return ldap.authenticate(login, "pw").user!!.loginId!!
        }
        assertEquals("users-yona", created("users"))
        assertEquals("hong-gil-dong", created("hong gil/dong"))
        assertEquals("backup.mail", created("???", "backup.mail@corp.test"))
        assertEquals("-keep-", created("-keep-"), "형식에 맞는 로그인 ID는 그대로 쓴다")
    }

    @Test
    fun `LDAP의 이름에 태그가 있으면 갱신할 때도 정화하고 없으면 그대로 저장한다`() {
        local("xss@corp.test", "xsslocal", password = "old-pw")
        Mockito.`when`(directory.authenticate("xssldap", "pw")).thenReturn(ldapUser(login = "xssldap", email = "xss@corp.test", name = "홍길동<img src=x onerror=alert(1)>", english = "Hong<script>alert(1)</script>"))
        val user = assertNotNull(ldap.authenticate("xssldap", "pw").user)
        assertEquals("홍길동", user.name)
        assertEquals("Hong", user.englishName)
        // 태그가 없는 이름은 그대로 둔다. 정화하면 `&`가 `&amp;`로 바뀌어 화면에 그대로 보인다
        Mockito.`when`(directory.authenticate("xssldap", "pw")).thenReturn(ldapUser(login = "xssldap", email = "xss@corp.test", name = "홍길동 [R&D팀]", english = "Hong \"Gil\" & Co"))
        val plain = assertNotNull(ldap.authenticate("xssldap", "pw").user); assertEquals("홍길동 [R&D팀]" to "Hong \"Gil\" & Co", plain.name to plain.englishName)
    }

    @Test
    fun `이름은 처음 만들 때와 그 뒤 로그인에서 같은 방식으로 저장한다`() {
        for ((login, name, department, expected) in listOf(listOf("rnd", "홍길동", "R&D", "홍길동 [R&D]"), listOf("tagged", "김<b>철수</b>&", "", null))) {
            Mockito.`when`(directory.authenticate(login!!, "pw")).thenReturn(ldapUser(login = login, name = name!!, department = department!!))
            val first = assertNotNull(ldap.authenticate(login, "pw").user).name
            val second = assertNotNull(ldap.authenticate(login, "pw").user).name
            assertEquals(second, first, "두 번째 로그인에서 이름이 바뀌지 않는다")
            expected?.let { assertEquals(it, first) }
        }
    }

    @Test
    fun `연결은 되었지만 LDAP이 다른 오류를 내면 로그에 연결 실패라고 적지 않는다`() {
        val logger = org.slf4j.LoggerFactory.getLogger(LdapAuthService::class.java) as ch.qos.logback.classic.Logger
        val appender = ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>().also { it.start(); logger.addAppender(it) }
        try {
            Mockito.`when`(directory.authenticate("misconfigured", "pw")).thenThrow(NamingException("LDAP 조회용 계정으로 사용자를 찾지 못했습니다"))
            ldap.authenticate("misconfigured", "pw")
            val message = appender.list.single { it.level == ch.qos.logback.classic.Level.ERROR }.formattedMessage
            assertTrue("connect" !in message && "조회용 계정" in message, message)
        } finally { logger.detachAppender(appender) }
    }

    @Test
    fun `디렉터리의 이름이 열보다 길면 자르고 이메일이 길면 로그인 실패로 답한다`() {
        val long = "가".repeat(300)
        Mockito.`when`(directory.authenticate("longname", "pw")).thenReturn(ldapUser(login = "longname", name = long, english = "e".repeat(300)))
        val created = assertNotNull(ldap.authenticate("longname", "pw").user); users.flush(); assertEquals("가".repeat(255), created.name)
        val again = assertNotNull(ldap.authenticate("longname", "pw").user); users.flush(); assertEquals("가".repeat(255) to "e".repeat(255), again.name to again.englishName)
        Mockito.`when`(directory.authenticate("longmail", "pw")).thenReturn(ldapUser(login = "longmail", email = "a".repeat(250) + "@corp.test"))
        val refused = ldap.authenticate("longmail", "pw"); assertNull(refused.user); assertEquals(mapOf("warning" to "user.login.invalid"), refused.flash)
        val longId = "i".repeat(300)
        Mockito.`when`(directory.authenticate("longid", "pw")).thenReturn(ldapUser(login = longId, email = ""))
        assertNull(ldap.authenticate("longid", "pw").user); users.flush()
    }

    @Test
    fun `삭제된 계정에 연결된 LDAP 사용자는 계정을 고치지 않고 삭제된 계정으로 거절한다`() {
        val login = "gone${System.nanoTime()}"; local("$login@example.com", login)
        Mockito.`when`(directory.authenticate(login, "pw")).thenReturn(ldapUser(login = login, email = "", name = "김"))
        val linked = assertNotNull(ldap.authenticate(login, "pw").user); assertEquals("$login-yona", linked.loginId)
        linked.name = "[DELETED]김"; linked.state = UserState.DELETED; users.save(linked)
        assertEquals(dev.yona.security.LoginResult.Deleted, authenticator.authenticate(login, "pw"))
        assertEquals("[DELETED]김", users.findById(linked.id!!).get().name)
    }

    @Test
    fun `대표 이메일을 바꾼 뒤에도 같은 계정으로 로그인한다`() {
        val login = "moved${System.nanoTime()}"
        Mockito.`when`(directory.authenticate(login, "pw")).thenReturn(ldapUser(login = login, email = "$login@corp.test"))
        val created = assertNotNull(ldap.authenticate(login, "pw").user)
        created.email = "$login@home.test"; users.saveAndFlush(created)
        assertEquals(created.id, assertNotNull(ldap.authenticate(login, "pw").user).id)
    }

    @Test
    fun `연결이 없던 계정은 다음 LDAP 로그인에서 연결을 남기고 겹쳐 쌓지 않는다`() {
        val login = "old${System.nanoTime()}"; val existing = local("$login@corp.test", login)
        Mockito.`when`(directory.authenticate(login, "pw")).thenReturn(ldapUser(login = login, email = "$login@corp.test"))
        repeat(2) { assertEquals(existing.id, assertNotNull(ldap.authenticate(login, "pw").user).id) }
        assertEquals(1, credentials.findActiveByProvider(LdapAuthService.LDAP_PROVIDER, login).size)
        existing.email = "$login@home.test"; users.saveAndFlush(existing)
        assertEquals(existing.id, assertNotNull(ldap.authenticate(login, "pw").user).id)
    }

    @Test
    fun `로그인 ID를 물려받은 다른 사람은 앞사람의 계정에 들어가지 않는다`() {
        val login = "reused${System.nanoTime()}"
        Mockito.`when`(directory.authenticate(login, "old")).thenReturn(ldapUser(login = login, email = "$login.old@corp.test"))
        Mockito.`when`(directory.authenticate(login, "new")).thenReturn(ldapUser(login = login, email = "$login.new@corp.test"))
        val before = assertNotNull(ldap.authenticate(login, "old").user); val after = assertNotNull(ldap.authenticate(login, "new").user)
        assertTrue(before.id != after.id); assertEquals("$login.new@corp.test", after.email)
        assertEquals(before.id to after.id, ldap.authenticate(login, "old").user?.id to ldap.authenticate(login, "new").user?.id, "그 뒤에도 각자의 계정이다")
    }

    @Test
    fun `대표 이메일을 바꾼 뒤 다른 사람이 앞의 회사 주소로 가입해도 자기 계정으로 로그인한다`() {
        val login = "kept${System.nanoTime()}"
        Mockito.`when`(directory.authenticate(login, "pw")).thenReturn(ldapUser(login = login, email = "$login@corp.test"))
        val mine = assertNotNull(ldap.authenticate(login, "pw").user); mine.email = "$login@home.test"; users.saveAndFlush(mine)
        local("$login@corp.test", "other$login")
        assertEquals(mine.id, ldap.authenticate(login, "pw").user?.id)
    }

    @Test
    fun `이메일 없이 만든 계정에 나중에 디렉터리의 이메일이 생기면 같은 계정에 그 이메일을 적는다`() {
        val login = "later${System.nanoTime()}"
        Mockito.`when`(directory.authenticate(login, "pw")).thenReturn(ldapUser(login = login, email = ""))
        val created = assertNotNull(ldap.authenticate(login, "pw").user)
        Mockito.`when`(directory.authenticate(login, "pw")).thenReturn(ldapUser(login = login, email = "$login@corp.test"))
        assertEquals(created.id, ldap.authenticate(login, "pw").user?.id)
        assertEquals("$login@corp.test", credentials.findActiveByProvider(LdapAuthService.LDAP_PROVIDER, login).single().email)
    }

    @Test
    fun `이메일이 빈 연결보다 이메일로 찾은 자기 계정이 먼저이다`() {
        val login = "ops${System.nanoTime()}"
        Mockito.`when`(directory.authenticate(login, "old")).thenReturn(ldapUser(login = login, email = ""))
        val before = assertNotNull(ldap.authenticate(login, "old").user); val mine = local("$login@corp.test", "mine$login")
        Mockito.`when`(directory.authenticate(login, "new")).thenReturn(ldapUser(login = login, email = "$login@corp.test"))
        assertEquals(mine.id, ldap.authenticate(login, "new").user?.id); assertEquals(mine.id, ldap.authenticate(login, "new").user?.id)
        assertEquals(null, credentials.findByUserId(before.id!!).single().email, "앞사람의 연결은 그대로이다")
    }

    @Test
    fun `이메일이 적힌 연결이 있는데 LDAP이 이메일을 주지 않으면 새 계정을 만들지 않고 거절한다`() {
        val login = "lost${System.nanoTime()}"
        Mockito.`when`(directory.authenticate(login, "pw")).thenReturn(ldapUser(login = login, email = "$login@corp.test"))
        assertNotNull(ldap.authenticate(login, "pw").user); val count = users.count()
        Mockito.`when`(directory.authenticate(login, "pw")).thenReturn(ldapUser(login = login, email = ""))
        val result = ldap.authenticate(login, "pw")
        assertEquals(null, result.user); assertEquals(mapOf("warning" to "user.login.invalid"), result.flash); assertEquals(count, users.count())
    }

    @Test
    fun `열보다 긴 LDAP의 이메일은 연결에 적지 않는다`() {
        val login = "long${System.nanoTime()}"
        Mockito.`when`(directory.authenticate(login, "pw")).thenReturn(ldapUser(login = login, email = ""))
        val created = assertNotNull(ldap.authenticate(login, "pw").user)
        Mockito.`when`(directory.authenticate(login, "pw")).thenReturn(ldapUser(login = login, email = "a".repeat(250) + "@corp.test"))
        assertEquals(created.id, ldap.authenticate(login, "pw").user?.id); users.flush()
        assertEquals(null, credentials.findByUserId(created.id!!).single().email)
    }

    @Test
    fun `이메일로 찾은 계정이 이메일 없이 남긴 연결의 주인이면 그 연결에 이메일을 적어 물려받은 사람을 막는다`() {
        val login = "fill${System.nanoTime()}"
        Mockito.`when`(directory.authenticate(login, "pw")).thenReturn(ldapUser(login = login, email = ""))
        val mine = assertNotNull(ldap.authenticate(login, "pw").user); mine.email = "$login@corp.test"; users.saveAndFlush(mine)
        Mockito.`when`(directory.authenticate(login, "pw")).thenReturn(ldapUser(login = login, email = "$login@corp.test"))
        assertEquals(mine.id, ldap.authenticate(login, "pw").user?.id)
        assertEquals(listOf("$login@corp.test"), credentials.findActiveByProvider(LdapAuthService.LDAP_PROVIDER, login).map { it.email })
        Mockito.`when`(directory.authenticate(login, "heir")).thenReturn(ldapUser(login = login, email = "$login.heir@corp.test"))
        assertTrue(mine.id != assertNotNull(ldap.authenticate(login, "heir").user).id)
    }
}
