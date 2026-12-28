package dev.yona.domain.project

import org.junit.jupiter.api.Test
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 이름 잠금이 트랜잭션이 끝날 때까지 유지되고, 저장소를 되돌리는 일보다 나중에 풀리는지 검증한다(A-708). */
class ProjectNameLocksTest {

    private val locks = ProjectNameLocks()

    private fun complete() {
        val registered = TransactionSynchronizationManager.getSynchronizations()
        TransactionSynchronizationManager.clearSynchronization()
        registered.forEach { it.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK) }
    }

    @Test
    fun `같은 이름은 앞의 트랜잭션이 되돌리기까지 마친 뒤에 잠긴다`() {
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        TransactionSynchronizationManager.initSynchronization()
        locks.holdUntilCompletion("alice", "app", "other")
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun getOrder() = 0
            override fun afterCompletion(status: Int) { Thread.sleep(100); order += "되돌림" }
        })
        val second = CompletableFuture.runAsync {
            TransactionSynchronizationManager.initSynchronization()
            locks.holdUntilCompletion("Alice", "APP"); order += "두 번째"; complete()
        }
        assertFailsWith<TimeoutException> { second.get(200, TimeUnit.MILLISECONDS) }
        complete(); second.get(5, TimeUnit.SECONDS)
        assertEquals(listOf("되돌림", "두 번째"), order)
    }

    @Test
    fun `트랜잭션 밖에서는 쓰지 못한다`() {
        assertFailsWith<IllegalStateException> { locks.holdUntilCompletion("a", "b") }
    }
}
