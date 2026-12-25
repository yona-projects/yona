package dev.yona.oauth2server

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.oauth2server.ClientCreation
import dev.yona.domain.oauth2server.OAuthClient
import dev.yona.domain.oauth2server.OAuthClientService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import tools.jackson.databind.json.JsonMapper
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 같은 인가 코드와 같은 갱신 토큰을 동시에 내밀어도 토큰이 두 번 이상 발급되지 않음을 검증한다
 * (Spring Security 권고 CVE-2026-59402, CVE-2026-59421에 대응하는 시험).
 *
 * 저장소는 조회한 뒤 저장하는 두 단계이지만 인가 한 건이 한 행이라 마지막에 쓴 토큰의 해시만 남는다. 그래서 동시에 온 요청이 토큰을 각각 발급해도
 * 하나를 넘는 토큰이 쓸 수 있는 상태로 남지 않는다. 이 시험은 그 성질이 깨지지 않음을 지킨다. 시험은 커밋이 필요해 트랜잭션 없이 돌리고, 쓴 자료는 고유한 이름을 쓴다.
 */
@AutoConfigureMockMvc
class OAuthTokenConcurrencyTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var clientService: OAuthClientService
    @Autowired private lateinit var authorizations: dev.yona.domain.oauth2server.OAuthAuthorizationRepository
    @Autowired private lateinit var consents: dev.yona.domain.oauth2server.OAuthConsentRepository
    @Autowired private lateinit var logs: dev.yona.domain.audit.AuditLogRepository
    @Autowired private lateinit var heads: dev.yona.domain.audit.AuditChainHeadRepository
    @Autowired private lateinit var transactions: org.springframework.transaction.PlatformTransactionManager
    @Autowired private lateinit var clients: dev.yona.domain.oauth2server.OAuthClientRepository

    /**
     * 이 시험은 트랜잭션 없이 커밋하므로 인가, 동의, 앱이 남는다. 다른 시험(`SiteOAuthAppsTest`, `OAuthAppsSettingsTest`)이
     * 전체 테이블이 비어 있다고 가정하고 건수를 확인하기 때문에, 시험이 끝나면 참조하는 쪽부터 모두 지운다.
     */
    @org.junit.jupiter.api.AfterEach
    fun clearOAuthRows() {
        authorizations.deleteAll()
        consents.deleteAll()
        clients.deleteAll()
        // 감사 기록의 건수를 세는 시험이 있어 이 시험이 남긴 기록도 지운다
        org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult { logs.deleteAllInBatch(); heads.deleteAllInBatch() }
    }

    private val json = JsonMapper()
    private val redirect = "https://app.example.com/callback"
    private val verifier = "a".repeat(64)
    private val threads = 8

    private fun user(): User {
        val tag = System.nanoTime(); val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "oc$tag", name = "oc$tag", email = "oc$tag@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun challenge(value: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))

    private fun query(location: String): Map<String, String> = location.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), StandardCharsets.UTF_8) }

    private fun approvedCode(owner: User, client: OAuthClient): String {
        val session = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", owner.loginId!!).param("password", "1234")) }
        val first = mockMvc.perform(get("/oauth2/authorize").session(session).queryParam("response_type", "code").queryParam("client_id", client.clientId!!).queryParam("scope", "read:user").queryParam("state", "xyz")
            .queryParam("redirect_uri", redirect).queryParam("code_challenge", challenge(verifier)).queryParam("code_challenge_method", "S256")).andReturn()
        var location = first.response.getHeader("Location")!!
        if (location.contains("/oauth2/consent")) {
            val done = mockMvc.perform(post("/oauth2/authorize").session(session).param("client_id", client.clientId!!).param("state", query(location)["state"]!!).param("scope", "read:user")).andReturn()
            location = done.response.getHeader("Location")!!
        }
        return query(location)["code"]!!
    }

    private fun exchange(client: OAuthClient, code: String): MvcResult = mockMvc.perform(
        post("/oauth2/token").param("grant_type", "authorization_code").param("code", code).param("redirect_uri", redirect).param("code_verifier", verifier).param("client_id", client.clientId!!)
    ).andReturn()

    private fun refresh(client: OAuthClient, token: String): MvcResult = mockMvc.perform(
        post("/oauth2/token").param("grant_type", "refresh_token").param("refresh_token", token).param("client_id", client.clientId!!)
    ).andReturn()

    /** [threads]개 요청을 장벽 앞에 세워 동시에 출발시키고 응답 상태를 모은다. */
    private fun concurrently(call: () -> MvcResult): List<Int> {
        val barrier = CyclicBarrier(threads)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            return (0 until threads).map { pool.submit<Int> { barrier.await(30, TimeUnit.SECONDS); call().response.status } }.map { it.get(120, TimeUnit.SECONDS) }
        } finally {
            pool.shutdown()
        }
    }

    private fun newClient(owner: User): OAuthClient =
        (clientService.create(owner, "동시성 앱", "", "", redirect, false, setOf("read:user")) as ClientCreation.Created).client

    @org.junit.jupiter.api.RepeatedTest(10)
    fun `같은 인가 코드를 동시에 내밀어도 토큰은 두 번 이상 발급되지 않는다`() {
        val owner = user(); val client = newClient(owner)
        val probe = exchange(client, approvedCode(owner, client))
        assertEquals(200, probe.response.status, "준비 단계: 한 번 쓰면 성공해야 한다: ${probe.response.contentAsString}")
        val code = approvedCode(owner, client)
        val statuses = concurrently { exchange(client, code) }
        assertTrue(statuses.count { it == 200 } <= 1, "토큰이 여러 번 발급됐다: $statuses")
        assertTrue(statuses.filter { it != 200 }.all { it == 400 }, "나머지는 invalid_grant이어야 한다: $statuses")
    }

    @org.junit.jupiter.api.RepeatedTest(10)
    fun `같은 갱신 토큰을 동시에 내밀어도 새 토큰은 두 번 이상 발급되지 않는다`() {
        val owner = user(); val client = newClient(owner)
        val first = json.readValue(exchange(client, approvedCode(owner, client)).response.contentAsString, Map::class.java)
        val statuses = concurrently { refresh(client, first["refresh_token"] as String) }
        assertTrue(statuses.count { it == 200 } <= 1, "갱신 토큰이 여러 번 쓰였다: $statuses")
        assertTrue(statuses.filter { it != 200 }.all { it == 400 }, "나머지는 invalid_grant이어야 한다: $statuses")
    }
}
