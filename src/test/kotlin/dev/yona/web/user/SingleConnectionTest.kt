package dev.yona.web.user

import com.zaxxer.hikari.HikariDataSource
import dev.yona.domain.audit.AuditChainHeadRepository
import dev.yona.domain.audit.AuditLogRepository
import dev.yona.domain.deviceauth.DeviceAuthorizationService
import dev.yona.domain.deviceauth.DeviceStart
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.Email
import dev.yona.domain.user.EmailRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.AttemptRecordRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.security.PasswordResetTokens
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.CommittedRows
import jakarta.persistence.EntityManagerFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import java.time.Instant
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/**
 * 로그인과 계정 요청이 DB 연결을 한 번에 하나만 쥐는지 검증한다(A-756). 트랜잭션이 연결을 쥔 채 별도 트랜잭션으로 시도 횟수나 감사 기록을 쓰면 요청 하나가 연결을 두 개 쥔다.
 * 그러면 연결 풀의 크기만큼 동시에 요청이 올 때 서로 기다리며 연결 제한 시간까지 멈춘다. 연결 풀을 하나로 줄이면 그런 요청은 혼자 와도 실패하므로 동시에 보내지 않고도 드러난다.
 */
@AutoConfigureMockMvc
class SingleConnectionTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var emails: EmailRepository
    @Autowired private lateinit var devices: DeviceAuthorizationService
    @Autowired private lateinit var tokens: PasswordResetTokens
    @Autowired private lateinit var attempts: AttemptRecordRepository
    @Autowired private lateinit var logs: AuditLogRepository
    @Autowired private lateinit var heads: AuditChainHeadRepository
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var entityManagerFactory: EntityManagerFactory

    private val stamp = System.nanoTime()
    private lateinit var rows: CommittedRows
    private lateinit var user: User
    private val pool get() = dataSource.unwrap(HikariDataSource::class.java)
    private var size = 0
    private var timeout = 0L

    @BeforeEach
    fun shrinkPool() {
        clearLogs()
        rows = CommittedRows(dataSource, entityManagerFactory)
        val salt = LegacyPasswordHasher.generateSalt()
        user = users.save(User(loginId = "one$stamp", name = "하나", email = "one$stamp@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        size = pool.maximumPoolSize; timeout = pool.connectionTimeout
        pool.hikariConfigMXBean.maximumPoolSize = 1; pool.hikariConfigMXBean.connectionTimeout = 1_000
        pool.hikariPoolMXBean.softEvictConnections()
    }

    @AfterEach
    fun restorePool() {
        pool.hikariConfigMXBean.maximumPoolSize = size; pool.hikariConfigMXBean.connectionTimeout = timeout
        attempts.deleteAllByIdInBatch(listOf("login", "password-change", "password-reset").map { "$it:u${user.id}" } + "device:${user.id}"); rows.deleteNew(); clearLogs()
    }

    private fun clearLogs() { logs.deleteAllInBatch(); heads.deleteAllInBatch() }

    private fun send(request: MockHttpServletRequestBuilder, session: MockHttpSession = MockHttpSession()) = mockMvc.perform(request.session(session)).andReturn().response

    private fun login(password: String = "1234", session: MockHttpSession = MockHttpSession()) =
        send(post("/users/login").param("loginIdOrEmail", user.loginId!!).param("password", password).param("rememberMe", "true"), session)

    private fun session() = MockHttpSession().also { assertEquals("/", login(session = it).getHeader("Location")) }

    private fun actions() = logs.findAll().sortedBy { it.id }.map { it.action }

    @Test
    fun `비밀번호 로그인과 실패와 로그아웃`() {
        login("wrong"); login(); val session = session()
        send(get("/users/logout"), session)
        assertEquals(listOf("auth.login_failure", "auth.login_success", "auth.login_success", "auth.logout"), actions())
        assertFalse(attempts.existsById("login:u${user.id}"), "성공하면 횟수를 지운다")
    }

    @Test
    fun `가입과 이메일 확인 링크`() {
        val token = "%010d".format(Instant.now().epochSecond) + "1".repeat(40)
        val email = emails.save(Email(user = user, email = "link$stamp@example.com", valid = false, token = token))
        assertEquals(303, send(post("/user/email/confirm/${email.id}/$token")).status)
        assertEquals(303, send(post("/users/signup").param("loginId", "two$stamp").param("name", "둘").param("email", "two$stamp@example.com").param("password", "Xk9#mQ2v").param("retypedPassword", "Xk9#mQ2v")).status)
        assertEquals(2, actions().count { it == "auth.login_success" })
    }

    @Test
    fun `비밀번호 변경`() {
        val session = session()
        assertEquals(400, send(post("/user/resetPassword").param("oldPassword", "wrong").param("password", "Xk9#mQ2v").param("retypedPassword", "Xk9#mQ2v"), session).status)
        assertEquals("/users/loginform", send(post("/user/resetPassword").param("oldPassword", "1234").param("password", "Xk9#mQ2v").param("retypedPassword", "Xk9#mQ2v"), session).getHeader("Location"))
        assertEquals("/", login("Xk9#mQ2v").getHeader("Location"))
    }

    @Test
    fun `현재 비밀번호를 다섯 번 틀리면 맞는 비밀번호도 429이다`() {
        val session = session()
        fun change(old: String) = send(post("/user/resetPassword").param("oldPassword", old).param("password", "Xk9#mQ2v").param("retypedPassword", "Xk9#mQ2v"), session).status
        assertEquals(List(5) { 400 }, List(5) { change("wrong") })
        assertEquals(429, change("1234")); assertEquals("/", login("1234").getHeader("Location"), "비밀번호는 그대로이다")
    }

    @Test
    fun `비밀번호 재설정`() {
        assertEquals(200, send(post("/lostPassword").param("loginId", user.loginId!!).param("emailAddress", user.email!!)).status)
        val token = tokens.issue(user.loginId!!)
        assertEquals(200, send(post("/resetPassword").param("hashString", token).param("password", "Xk9#mQ2v").param("retypedPassword", "Xk9#mQ2v")).status)
        assertEquals("/", login("Xk9#mQ2v").getHeader("Location"))
        assertFalse(attempts.existsById("password-reset:u${user.id}"), "재설정하면 횟수를 지운다")
    }

    @Test
    fun `기기 코드의 확인과 승인과 거절`() {
        val session = session()
        fun code() = (devices.start("laptop", listOf("repo")) as DeviceStart.Issued).code.userCode
        val first = code()
        assertEquals(400, send(get("/users/device").param("user_code", "BCDF-GHJK"), session).status)
        assertEquals(200, send(get("/users/device").param("user_code", first), session).status)
        assertEquals(200, send(post("/users/device/approve").param("user_code", first), session).status)
        assertEquals(200, send(post("/users/device/deny").param("user_code", code()), session).status)
        assertEquals(1, assertNotNull(attempts.findById("device:${user.id}").orElse(null)).failures, "틀린 횟수는 맞은 뒤에도 남는다")
    }
}
