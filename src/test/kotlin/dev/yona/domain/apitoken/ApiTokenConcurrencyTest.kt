package dev.yona.domain.apitoken

import dev.yona.domain.audit.AuditRecorder
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.twofactor.KnownDevice
import dev.yona.domain.twofactor.KnownDeviceRepository
import dev.yona.domain.twofactor.KnownDeviceService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.Date
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * 토큰 인증이 행을 읽은 뒤 마지막 사용 시각을 쓰기 전에 다른 트랜잭션이 토큰을 바꾸는 경우를 검증한다(08-6). 두 트랜잭션이 실제로 커밋해야 하므로 바깥 트랜잭션을 두지 않는다.
 */
class ApiTokenConcurrencyTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: ApiTokenService
    @Autowired private lateinit var tokens: ApiTokenRepository
    @Autowired private lateinit var devices: KnownDeviceRepository
    @Autowired private lateinit var knownDevices: KnownDeviceService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var entityManager: EntityManager
    @Autowired private lateinit var audit: AuditRecorder
    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    private lateinit var user: User

    @BeforeEach
    fun prepare() {
        val stamp = System.nanoTime()
        user = users.save(User(loginId = "tc$stamp", name = "tc", email = "tc$stamp@example.com", state = UserState.ACTIVE))
    }

    @AfterEach
    fun clean() {
        tokens.deleteAll(tokens.findByUserIdOrderByCreatedDateDescIdDesc(user.id!!))
        devices.deleteAll(devices.findByUserIdOrderByLastUsedDateDescIdDesc(user.id!!))
        users.deleteById(user.id!!)
    }

    /** 다른 스레드의 트랜잭션에서 [action]을 끝까지 커밋한다. */
    private fun elsewhere(action: () -> Unit) { CompletableFuture.runAsync(action).get(20, TimeUnit.SECONDS) }

    /** 토큰을 읽은 직후에 [between]을 다른 트랜잭션으로 커밋하고 인증을 이어 간다. */
    private fun authenticateWhile(value: String, between: () -> Unit): ApiToken? {
        val interleaved = object : ApiTokenRepository by tokens {
            override fun findByTokenHash(tokenHash: String): ApiToken? = tokens.findByTokenHash(tokenHash).also { elsewhere(between) }
        }
        val racing = ApiTokenService(interleaved, users, entityManager, audit)
        return TransactionTemplate(transactionManager).execute { racing.authenticate(value) }
    }

    @Test
    fun `인증하는 사이에 다시 만든 토큰을 옛 값으로 되돌리지 않는다`() {
        val old = service.create(user, "a", setOf("repo"), null) as TokenCreation.Created
        var fresh: String? = null
        val result = authenticateWhile(old.value) { fresh = (service.regenerate(user, old.token.id!!, null) as TokenCreation.Created).value }
        assertNull(service.authenticate(old.value), "옛 값은 다시 유효해지지 않는다")
        assertNotNull(service.authenticate(fresh!!), "새 값은 유효하다")
        assertNull(result, "이미 바뀐 값의 인증은 실패이다")
    }

    @Test
    fun `인증하는 사이에 지운 토큰은 오류가 아니라 인증 실패이다`() {
        val old = service.create(user, "a", setOf("repo"), null) as TokenCreation.Created
        assertNull(authenticateWhile(old.value) { service.delete(user, old.token.id!!) })
    }

    @Test
    fun `이름을 바꾸는 사이에 다시 만든 토큰을 옛 값으로 되돌리지 않는다`() {
        val old = service.create(user, "a", setOf("repo"), null) as TokenCreation.Created
        var fresh: String? = null
        TransactionTemplate(transactionManager).executeWithoutResult {
            val loaded = tokens.findById(old.token.id!!).get()
            elsewhere { fresh = (service.regenerate(user, old.token.id!!, null) as TokenCreation.Created).value }
            service.update(user, loaded.id!!, "바꿈", setOf("repo"))
        }
        assertNull(service.authenticate(old.value)); assertNotNull(service.authenticate(fresh!!))
        assertEquals("바꿈", tokens.findById(old.token.id!!).get().name)
    }

    @Test
    fun `기기를 확인하는 사이에 지운 기기는 오류가 아니라 모르는 기기이다`() {
        val token = knownDevices.issue(user, "노트북", "127.0.0.1")
        val interleaved = object : KnownDeviceRepository by devices {
            override fun findByTokenHash(tokenHash: String): KnownDevice? =
                devices.findByTokenHash(tokenHash).also { found -> elsewhere { knownDevices.remove(user, found!!.id!!) } }
        }
        val racing = KnownDeviceService(interleaved)
        assertFalse(TransactionTemplate(transactionManager).execute { racing.isKnown(user, token) }!!)
    }
}
