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
        return AuditVerifier(racing, heads).verify()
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
}
