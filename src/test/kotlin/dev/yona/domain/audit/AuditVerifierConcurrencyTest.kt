package dev.yona.domain.audit

import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 사슬을 검증하는 동안 다른 요청이 기록을 더하거나 보존 처리가 앞부분을 지워도 온전한 사슬을 변조로 판정하지 않는지 검증한다. 다른 트랜잭션의 커밋이 보여야 하므로 바깥 트랜잭션 없이 돌린다.
 */
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-audit-verify", "yona.audit-file-enabled=false"])
class AuditVerifierConcurrencyTest : AbstractIntegrationTest() {

    @Autowired private lateinit var recorder: AuditRecorder
    @Autowired private lateinit var retention: AuditRetention
    @Autowired private lateinit var logs: AuditLogRepository
    @Autowired private lateinit var heads: AuditChainHeadRepository
    @Autowired private lateinit var transactionManager: PlatformTransactionManager
    @Autowired private lateinit var verifier: AuditVerifier
    @Autowired private lateinit var query: AuditQueryService
    @Autowired private lateinit var entityManager: jakarta.persistence.EntityManager

    private val tx by lazy { TransactionTemplate(transactionManager) }

    @AfterEach
    fun cleanUp() {
        recorder.clock = System::currentTimeMillis
        tx.executeWithoutResult { logs.deleteAllInBatch(); heads.deleteAllInBatch() }
        File("build/tmp/it-audit-verify").deleteRecursively()
    }

    private fun record(action: String, ageDays: Long = 0) {
        recorder.clock = { System.currentTimeMillis() - ageDays * 86_400_000L }
        tx.executeWithoutResult { recorder.record(AuditEvent(action)) }
        recorder.clock = System::currentTimeMillis
    }

    /** 기록을 처음 읽기 직전에 [interference]를 한 번 실행하는 저장소로 검증한다. */
    private fun verifyWhile(interference: () -> Unit): AuditVerification {
        var pending: (() -> Unit)? = interference
        val racing = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AuditLogRepository::class.java)) { _, method, args ->
            if (method.name.startsWith("findByIdGreaterThan")) pending?.let { pending = null; it() }
            try { method.invoke(logs, *args.orEmpty()) } catch (e: InvocationTargetException) { throw e.targetException }
        } as AuditLogRepository
        return AuditVerifier(racing, heads, entityManager).verify()
    }

    @Test
    fun `검증하는 동안 더해진 기록이 있어도 온전하다`() {
        record("first"); record("second")
        val result = verifyWhile { record("while-verifying") }
        assertTrue(result.ok, result.toString()); assertEquals(2, result.checked, "처음에 읽은 끝까지만 검증한다")
    }

    @Test
    fun `검증하는 동안 보존 처리가 앞부분을 지워도 온전하다`() {
        record("old", ageDays = 100); record("keep")
        val result = verifyWhile { retention.purge(retentionDays = 30) }
        assertTrue(result.ok, result.toString())
    }

    @Test
    fun `끝 기록을 지운 변조는 그대로 찾아낸다`() {
        record("first"); record("second")
        tx.executeWithoutResult { logs.deleteById(logs.findAll().maxOf { it.id }) }
        val result = verifyWhile { }
        assertFalse(result.ok); assertEquals("head", result.reason)
    }

    @Test
    fun `끝 행까지 함께 지워 끝 기록을 감춘 변조도 찾아낸다`() {
        record("first"); record("second")
        tx.executeWithoutResult { logs.deleteById(logs.findAll().maxOf { it.id }); heads.deleteAllInBatch() }
        val result = verifyWhile { }
        assertFalse(result.ok); assertEquals("head", result.reason)
        tx.executeWithoutResult { logs.deleteAllInBatch() }
        assertTrue(verifyWhile { }.ok, "기록이 하나도 없으면 온전하다")
    }

    @Test
    fun `끝 행이 사라져도 남은 기록의 마지막 번호에서 이어 기록한다`() {
        record("first"); record("second")
        val last = logs.findAll().maxOf { it.id }
        tx.executeWithoutResult { heads.deleteAllInBatch() }
        record("third")
        assertEquals(last + 2, logs.findAll().single { it.action == "third" }.id, "끝 행을 다시 만든 기록 다음이다")
        assertTrue(verifyWhile { }.ok)
        tx.executeWithoutResult { heads.deleteAllInBatch() }
        recorder.prepareHead()
        assertEquals(last + 3, heads.findById(1L).get().lastId)
        record("fourth"); assertTrue(verifyWhile { }.ok)
    }

    @Test
    fun `보존 처리로 앞부분을 지운 뒤 끝 행이 사라져도 남은 사슬은 온전하다`() {
        record("old", ageDays = 100); record("keep")
        retention.purge(retentionDays = 30)
        tx.executeWithoutResult { heads.deleteAllInBatch() }
        record("next")
        val result = verifyWhile { }
        assertTrue(result.ok, result.toString()); assertEquals(4, result.checked, "keep, audit.purged, audit.chain_rebuilt, next")
    }

    @Test
    fun `검증과 내보내기는 읽은 기록을 영속성 컨텍스트에 쌓아 두지 않는다`() {
        repeat(3) { record("many$it") }
        tx.executeWithoutResult {
            assertTrue(verifier.verify().ok)
            query.stream(AuditFilter(), AuditScope.Site, 10) { }
            assertEquals(0, entityManager.unwrap(org.hibernate.Session::class.java).statistics.entityCount)
        }
    }

    @Test
    fun `끝 기록과 끝 행을 함께 지우면 끝 행을 다시 만든 일이 기록과 검증 결과에 남는다`() {
        for (restart in listOf(false, true)) {
            record("first"); record("second"); record("erased")
            val erased = logs.findAll().maxOf { it.id }; val first = logs.findAll().minOf { it.id }
            tx.executeWithoutResult { logs.deleteById(erased); heads.deleteAllInBatch() }
            if (restart) recorder.prepareHead() else record("login")
            val rebuilt = logs.findAll().single { it.action == "audit.chain_rebuilt" }
            assertEquals(erased, rebuilt.id); assertEquals(AuditActorType.SYSTEM, rebuilt.actorType)
            assertTrue("\"fromId\":$first" in rebuilt.details!! && "\"toId\":${erased - 1}" in rebuilt.details!!, rebuilt.details)
            record("later"); assertTrue(verifyWhile { }.ok)
            tx.executeWithoutResult { logs.deleteAllInBatch(); heads.deleteAllInBatch() }
        }
        // 기록이 하나도 없는 새 사이트는 다시 만든 것이 아니다
        recorder.prepareHead(); record("only"); assertEquals(listOf("only"), logs.findAll().map { it.action })
    }
}
