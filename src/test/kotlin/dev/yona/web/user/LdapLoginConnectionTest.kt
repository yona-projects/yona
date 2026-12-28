package dev.yona.web.user

import com.zaxxer.hikari.HikariDataSource
import dev.yona.domain.ldap.LdapDirectory
import dev.yona.domain.ldap.LdapUser
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.support.TransactionSynchronizationManager
import javax.naming.CommunicationException
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * LDAP 서버를 기다리는 동안 로그인 요청이 데이터베이스 연결을 쥐지 않는지 검증한다. 쥐고 있으면 LDAP이 응답하지 않을 때 로그인 요청 몇 건으로 연결 풀이 바닥나
 * 로그인과 관계없는 화면까지 멈춘다. 시험이 트랜잭션을 열면 가려지므로 바깥 트랜잭션 없이 돌린다.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = ["yona.ldap.enabled=true", "yona.ldap.fallback-to-local-login=true"])
class LdapLoginConnectionTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var dataSource: DataSource
    @MockitoBean private lateinit var directory: LdapDirectory

    @AfterEach
    fun clear() { listOf("ldapconn", "ldapdown").forEach { id -> users.findByLoginId(id)?.let(users::delete) } }

    private fun login(session: MockHttpSession, id: String, password: String) =
        mockMvc.perform(post("/users/login").session(session).param("loginIdOrEmail", id).param("password", password)).andReturn().response

    /** LDAP을 부르는 시점에 트랜잭션이 열려 있는지와 쓰는 중인 연결 수이다. */
    private fun observed(): Pair<Boolean, Int> = TransactionSynchronizationManager.isActualTransactionActive() to dataSource.unwrap(HikariDataSource::class.java).hikariPoolMXBean.activeConnections

    @Test
    fun `LDAP을 부르는 동안 트랜잭션과 연결을 쥐지 않고 로그인은 그대로 된다`() {
        var seen: Pair<Boolean, Int>? = null
        Mockito.`when`(directory.authenticate("ldapconn", "pw")).thenAnswer { seen = observed(); LdapUser("연결", "ldapconn@corp.test", "ldapconn", "", "") }
        val session = MockHttpSession()
        assertEquals("/", login(session, "ldapconn", "pw").getHeader("Location"))
        assertEquals(false to 0, seen)
        assertNotNull(users.findByLoginId("ldapconn")!!.lang, "로그인하면 언어를 저장한다")
        assertEquals(200, mockMvc.perform(get("/user/editform").session(session)).andReturn().response.status)
    }

    @Test
    fun `LDAP에 연결하지 못해 로컬 비밀번호로 확인할 때도 같다`() {
        var seen: Pair<Boolean, Int>? = null
        val credentials = dev.yona.security.UserPasswordService().newCredentials("local-pw")
        users.save(dev.yona.domain.user.User(loginId = "ldapdown", name = "장애", email = "ldapdown@corp.test", state = dev.yona.domain.enumeration.UserState.ACTIVE, passwordSalt = credentials.salt, password = credentials.hash))
        Mockito.`when`(directory.authenticate("ldapdown", "local-pw")).thenAnswer { seen = observed(); throw CommunicationException("down") }
        val session = MockHttpSession()
        assertEquals("/", login(session, "ldapdown", "local-pw").getHeader("Location"))
        assertEquals(false to 0, seen)
        assertEquals(200, mockMvc.perform(get("/user/editform").session(session)).andReturn().response.status)
    }
}
