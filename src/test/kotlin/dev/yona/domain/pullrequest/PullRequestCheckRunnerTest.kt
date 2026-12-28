package dev.yona.domain.pullrequest

import dev.yona.config.YonaProperties
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 병합 검사가 한 번에 하나만 돌고, 차례를 기다리는 동안 데이터베이스 연결을 잡지 않는 것을 검증한다(A-717). */
class PullRequestCheckRunnerTest {

    /** 열려 있는 트랜잭션 수를 센다. */
    private class CountingTransactions : AbstractPlatformTransactionManager() {
        val open = AtomicInteger()
        override fun doGetTransaction() = Any()
        override fun doBegin(transaction: Any, definition: TransactionDefinition) { open.incrementAndGet() }
        override fun doCommit(status: DefaultTransactionStatus) { Thread.sleep(50); open.decrementAndGet() }
        override fun doRollback(status: DefaultTransactionStatus) { open.decrementAndGet() }
    }

    @Test
    fun `같은 프로젝트의 병합 검사는 하나씩 돌고 기다리는 검사는 트랜잭션을 열지 않는다 (A-717)`() {
        val transactions = CountingTransactions(); val processor = mock(PullRequestMergeProcessor::class.java)
        val running = AtomicInteger(); val most = AtomicInteger(); val opened = AtomicInteger(); val done = CountDownLatch(4)
        fun answer(id: Long) = doAnswer {
            most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            Thread.sleep(400) // 다른 검사가 모두 차례를 기다리게 한다
            opened.accumulateAndGet(transactions.open.get(), ::maxOf); running.decrementAndGet(); done.countDown()
        }.`when`(processor).process(id, 9, false)
        answer(1); answer(2)
        val runner = BackgroundJobRunner(YonaProperties(backgroundAsync = true), transactions, io.micrometer.core.instrument.simple.SimpleMeterRegistry())
        val checks = PullRequestCheckRunner(runner, processor, mock(PullRequestRepository::class.java))
        repeat(2) { checks.check(1, 9); checks.check(2, 9) }
        assertTrue(done.await(20, TimeUnit.SECONDS))
        assertEquals(1, most.get()); assertEquals(1, opened.get())
    }
}
