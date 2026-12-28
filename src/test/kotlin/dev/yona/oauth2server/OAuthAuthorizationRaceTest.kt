package dev.yona.oauth2server

import dev.yona.domain.audit.AuditChainHeadRepository
import dev.yona.domain.audit.AuditLogRepository
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.oauth2server.ClientCreation
import dev.yona.domain.oauth2server.OAuthAuthorizationRepository
import dev.yona.domain.oauth2server.OAuthAuthorizedAppsService
import dev.yona.domain.oauth2server.OAuthClientRepository
import dev.yona.domain.oauth2server.OAuthClientService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2RefreshToken
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 인가를 읽은 뒤 저장하기 전에 다른 요청이 그 인가를 바꾸거나 지운 경우를 검증한다. 취소한 인가가 되살아나거나 같은 토큰으로 두 번 발급되면 안 되고,
 * 재사용된 갱신 토큰이 동시에 와도 서버 오류가 나면 안 된다. 시험은 커밋이 필요해 트랜잭션 없이 돌리고, 만든 행은 끝나면 지운다.
 */
class OAuthAuthorizationRaceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: YonaOAuth2AuthorizationService
    @Autowired private lateinit var registered: RegisteredClientRepository
    @Autowired private lateinit var clientService: OAuthClientService
    @Autowired private lateinit var clients: OAuthClientRepository
    @Autowired private lateinit var rows: OAuthAuthorizationRepository
    @Autowired private lateinit var apps: OAuthAuthorizedAppsService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var logs: AuditLogRepository
    @Autowired private lateinit var heads: AuditChainHeadRepository
    @Autowired private lateinit var transactions: PlatformTransactionManager

    private lateinit var owner: User
    private lateinit var id: String
    private var clientRowId = 0L
    private lateinit var firstRefresh: String

    @BeforeEach
    fun authorize() {
        val tag = System.nanoTime()
        owner = users.save(User(loginId = "or$tag", name = "or$tag", email = "or$tag@example.com", state = UserState.ACTIVE))
        val client = (clientService.create(owner, "경합 앱", "", "", "https://app.example.com/callback", false, setOf("read:user")) as ClientCreation.Created).client
        clientRowId = client.id!!
        id = UUID.randomUUID().toString()
        firstRefresh = "refresh-${UUID.randomUUID()}"
        val base = OAuth2Authorization.withRegisteredClient(registered.findById(clientRowId.toString())!!).id(id).principalName(owner.id.toString())
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).authorizedScopes(setOf("read:user")).build()
        service.save(issue(base, firstRefresh))
    }

    @AfterEach
    fun clear() {
        rows.deleteAll(); clients.deleteAll(); users.delete(owner)
        // 감사 기록의 건수를 세는 시험이 있어 이 시험이 남긴 기록도 지운다
        TransactionTemplate(transactions).executeWithoutResult { logs.deleteAllInBatch(); heads.deleteAllInBatch() }
    }

    /** [from]에 새 액세스 토큰과 갱신 토큰([refresh])을 넣는다. 토큰 엔드포인트가 발급할 때 하는 일이다. */
    private fun issue(from: OAuth2Authorization, refresh: String = "refresh-${UUID.randomUUID()}", access: String = "access-${UUID.randomUUID()}"): OAuth2Authorization {
        val now = Instant.now()
        return OAuth2Authorization.from(from)
            .token(OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, access, now, now.plusSeconds(600), setOf("read:user")))
            .token(OAuth2RefreshToken(refresh, now, now.plusSeconds(6000))).build()
    }

    private fun load(refresh: String = firstRefresh) = assertNotNull(service.findByToken(refresh, OAuth2TokenType.REFRESH_TOKEN))

    private fun assertInvalidGrant(call: () -> Unit) = assertEquals("invalid_grant", assertFailsWith<OAuth2AuthenticationException> { call() }.error.errorCode)

    @Test
    fun `갱신하는 도중에 사용자가 앱 접근을 취소하면 인가가 되살아나지 않는다`() {
        val loaded = load()
        assertTrue(apps.revoke(owner, clientRowId))
        assertInvalidGrant { service.save(issue(loaded, access = "access-revived")) }
        assertNull(rows.findById(id).orElse(null))
        assertNull(service.findByToken("access-revived", OAuth2TokenType.ACCESS_TOKEN))
    }

    @Test
    fun `같은 갱신 토큰으로 읽은 두 요청 중 먼저 저장한 쪽만 발급한다`() {
        val a = load(); val b = load()
        service.save(issue(a, access = "access-winner"))
        assertInvalidGrant { service.save(issue(b, access = "access-loser")) }
        assertNotNull(service.findByToken("access-winner", OAuth2TokenType.ACCESS_TOKEN))
        assertNull(service.findByToken("access-loser", OAuth2TokenType.ACCESS_TOKEN))
    }

    @RepeatedTest(10)
    fun `같은 갱신 토큰으로 읽은 여러 요청이 동시에 저장하면 정확히 하나만 발급한다`() {
        val threads = 8; val barrier = CyclicBarrier(threads); val pool = Executors.newFixedThreadPool(threads)
        val loaded = (1..threads).map { load() }
        val issued = try {
            loaded.mapIndexed { i, authorization ->
                pool.submit<String?> {
                    barrier.await(30, TimeUnit.SECONDS)
                    try { service.save(issue(authorization, access = "access-$id-$i")); "access-$id-$i" } catch (e: OAuth2AuthenticationException) { assertEquals("invalid_grant", e.error.errorCode); null }
                }
            }.mapNotNull { it.get(60, TimeUnit.SECONDS) }
        } finally { pool.shutdownNow() }
        assertEquals(1, issued.size, "먼저 저장한 하나만 발급되어야 한다: $issued")
        assertNotNull(service.findByToken(issued.single(), OAuth2TokenType.ACCESS_TOKEN))
    }

    @Test
    fun `갱신하는 도중에 토큰이 폐기되면 새 토큰을 발급하지 않는다`() {
        val refreshing = load(); val revoking = load()
        service.save(OAuth2Authorization.from(revoking).invalidate(revoking.refreshToken!!.token).build())
        assertInvalidGrant { service.save(issue(refreshing)) }
        assertTrue(load().refreshToken!!.isInvalidated)
    }

    @Test
    fun `토큰을 폐기하는 도중에 갱신되어도 폐기가 이기고, 이미 지워졌으면 조용히 끝난다`() {
        val revoking = load(); val late = load()
        service.save(issue(load(), access = "access-rotated"))
        service.save(OAuth2Authorization.from(revoking).invalidate(revoking.refreshToken!!.token).build())
        assertNull(service.findByToken("access-rotated", OAuth2TokenType.ACCESS_TOKEN))
        apps.revoke(owner, clientRowId)
        service.save(OAuth2Authorization.from(late).invalidate(late.refreshToken!!.token).build())
        assertNull(rows.findById(id).orElse(null))
    }

    @Test
    fun `발급한 요청이 같은 값의 재사용을 알아채고 방금 발급한 토큰을 취소하면 취소한 상태로 남는다`() {
        val issued = issue(load(), refresh = "refresh-new-$id", access = "access-new-$id")
        service.save(issued)
        // Spring Security는 발급하는 도중에 같은 토큰이 또 왔으면 저장한 인가를 다시 읽지 않고 그대로 취소해 저장한다
        service.save(OAuth2Authorization.from(issued).invalidate(issued.refreshToken!!.token).build())
        val left = load("refresh-new-$id")
        assertTrue(left.refreshToken!!.isInvalidated); assertTrue(left.accessToken!!.isInvalidated)
    }

    @Test
    fun `이미 지운 인가를 다시 지워도 오류가 나지 않는다`() {
        val a = load()
        service.remove(a); service.remove(a)
        assertNull(rows.findById(id).orElse(null))
    }

    @RepeatedTest(20)
    fun `이미 쓴 갱신 토큰이 동시에 여러 번 와도 오류 없이 거절하고 기록은 한 번만 남긴다`() {
        service.save(issue(load()))
        val before = reuseCount()
        val threads = 8; val barrier = CyclicBarrier(threads); val pool = Executors.newFixedThreadPool(threads)
        try {
            (1..threads).map { pool.submit<OAuth2Authorization?> { barrier.await(30, TimeUnit.SECONDS); service.findByToken(firstRefresh, OAuth2TokenType.REFRESH_TOKEN) } }
                .forEach { assertNull(it.get(60, TimeUnit.SECONDS)) }
        } finally { pool.shutdownNow() }
        assertNull(rows.findById(id).orElse(null))
        assertEquals(before + 1, reuseCount())
    }

    private fun reuseCount() = logs.findAll().count { it.action == "oauth.refresh_reuse_detected" }
}
