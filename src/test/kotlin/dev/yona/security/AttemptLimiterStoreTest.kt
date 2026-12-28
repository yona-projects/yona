package dev.yona.security

import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration

/**
 * 실패 횟수와 잠금이 DB에 저장되는지 검증한다(usersec-F12, 선생님 결정 2026-11-11). 메모리에만 두면 서버를 다시 시작해 잠금을 풀 수 있었다.
 * 한 서버의 시험 안에서 "다시 시작"은 새 [TwoFactorAttempts] 객체를 만들어 같은 저장소를 읽는 것으로 흉내 낸다.
 */
class AttemptLimiterStoreTest : AbstractIntegrationTest() {

    @Autowired private lateinit var attempts: TwoFactorAttempts
    @Autowired private lateinit var records: AttemptRecordRepository
    @Autowired private lateinit var purger: RevokedCookiePurger
    @Autowired private lateinit var store: AttemptStore
    @Autowired private lateinit var transactions: org.springframework.transaction.PlatformTransactionManager

    @Test
    fun `한도에 닿으면 잠금이 DB에 남고 새 객체도 잠긴 것으로 본다`() {
        val key = "test:store-1"
        repeat(TwoFactorAttempts.LIMIT - 1) { assertFalse(attempts.recordFailure(key)) }
        assertTrue(attempts.recordFailure(key))
        assertTrue(records.findById(key).get().lockedUntil > attempts.now())
        val restarted = TwoFactorAttempts(store)
        assertTrue(restarted.isLocked(key), "다시 시작해도 잠금이 남아야 한다")
        attempts.clear(key)
        assertFalse(TwoFactorAttempts(store).isLocked(key))
    }

    @Test
    fun `잠금 시간이 지나면 풀리고 횟수는 다시 센다`() {
        val key = "test:store-2"
        repeat(TwoFactorAttempts.LIMIT) { attempts.recordFailure(key) }
        assertTrue(attempts.isLocked(key))
        attempts.advanceClock(Duration.ofMinutes(16))
        try {
            assertFalse(attempts.isLocked(key))
            assertFalse(attempts.recordFailure(key))
            assertEquals(1, records.findById(key).get().failures)
        } finally { attempts.resetClock(); attempts.clear(key) }
    }

    @Test
    fun `사용자 번호로 부르는 기존 메서드는 같은 저장소의 2fa 키를 쓴다`() {
        attempts.clear(4242L)
        repeat(TwoFactorAttempts.LIMIT) { attempts.recordFailure(4242L) }
        assertTrue(records.findById("2fa:4242").get().lockedUntil > 0)
        attempts.clear(4242L)
    }

    @Test
    fun `시도는 비밀번호를 확인하기 전에 예약해 한도만큼만 허용하고 그 뒤는 잠근다 (보안 점검 M-4)`() {
        val key = "test:reserve-1"
        repeat(TwoFactorAttempts.LIMIT) { assertTrue(attempts.reserve(key), "${it + 1}번째 시도는 허용한다") }
        assertFalse(attempts.reserve(key), "한도를 넘으면 거절하고 잠근다")
        assertTrue(attempts.isLocked(key))
        attempts.clear(key)
    }

    /** 동시 실행은 시점에 따라 우연히 통과할 수 있어 여러 번 되풀이한다. */
    @org.junit.jupiter.api.RepeatedTest(10)
    fun `동시에 몰려도 허용하는 시도는 한도를 넘지 않는다 (보안 점검 M-4, 병렬 요청으로 횟수 제한을 넘던 결함)`() {
        val key = "test:reserve-parallel"
        val threads = 24
        val start = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
        try {
            val results = (1..threads).map { pool.submit<Boolean> { start.await(); attempts.reserve(key) } }
            start.countDown()
            val allowed = results.count { it.get(30, java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals(TwoFactorAttempts.LIMIT, allowed)
        } finally {
            pool.shutdownNow()
            attempts.clear(key)
        }
    }

    @org.junit.jupiter.api.RepeatedTest(20)
    fun `같은 계정으로 동시에 로그인에 성공해 기록을 함께 지워도 오류가 나지 않는다`() {
        val key = "test:clear-parallel"
        attempts.recordFailure(key)
        val threads = 8
        val start = java.util.concurrent.CyclicBarrier(threads)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
        try {
            (1..threads).map { pool.submit { start.await(30, java.util.concurrent.TimeUnit.SECONDS); attempts.clear(key) } }.forEach { it.get(30, java.util.concurrent.TimeUnit.SECONDS) }
            assertFalse(records.existsById(key))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `쓰기 잠금으로 읽은 행은 커밋할 때까지 다른 트랜잭션이 잠금으로 읽지 못한다 (Cubrid 방언이 for update를 빼먹던 결함)`() {
        val key = "test:row-lock"
        attempts.recordFailure(key)
        val template = org.springframework.transaction.support.TransactionTemplate(transactions)
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val waiting = template.execute {
                val held = records.findForUpdate(key)!!
                val other = pool.submit<Int> { template.execute { records.findForUpdate(key)!!.failures } }
                org.junit.jupiter.api.Assertions.assertThrows(java.util.concurrent.TimeoutException::class.java, { other.get(1, java.util.concurrent.TimeUnit.SECONDS) }, "잠금을 쥔 동안은 기다려야 한다")
                held.failures = 3
                records.saveAndFlush(held)
                other
            }!!
            assertEquals(3, waiting.get(30, java.util.concurrent.TimeUnit.SECONDS), "기다린 뒤에는 커밋된 값을 읽어야 한다")
        } finally {
            pool.shutdownNow()
            attempts.clear(key)
        }
    }

    @org.junit.jupiter.api.RepeatedTest(20)
    fun `같은 쿠키로 동시에 로그아웃해 함께 폐기해도 오류가 나지 않는다`(repetition: org.junit.jupiter.api.RepetitionInfo) {
        val key = "revoked:parallel-${repetition.currentRepetition}"; val until = System.currentTimeMillis() + 60_000; val threads = 8
        val start = java.util.concurrent.CyclicBarrier(threads); val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
        try {
            (1..threads).map { pool.submit { start.await(30, java.util.concurrent.TimeUnit.SECONDS); store.revoke(key, until) } }.forEach { it.get(30, java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals(until, store.lockedUntil(key))
        } finally { pool.shutdownNow(); store.clear(key) }
    }

    @Test
    fun `정리 작업은 만료된 폐기 기록만 지우고 유효한 폐기와 실패 횟수는 남긴다`() {
        val now = System.currentTimeMillis()
        store.revoke("revoked:old", now - 1000); store.revoke("revoked:live", now + 60_000); attempts.recordFailure("test:purge")
        try {
            purger.scheduled()
            assertFalse(records.existsById("revoked:old")); assertTrue(records.existsById("revoked:live")); assertTrue(records.existsById("test:purge"))
        } finally { store.clear("revoked:live"); attempts.clear("test:purge") }
    }

    @Test
    fun `마지막 시도로부터 잠금 시간이 지난 횟수는 잊는다`() {
        val key = "test:expiry"
        try {
            repeat(TwoFactorAttempts.LIMIT - 1) { assertFalse(attempts.recordFailure(key)); attempts.advanceClock(Duration.ofMinutes(14)) }
            assertEquals(TwoFactorAttempts.LIMIT - 1, records.findById(key).get().failures, "잠금 시간 안에 이어진 실패는 쌓인다")
            assertFalse(attempts.isLocked(key))
            attempts.advanceClock(Duration.ofMinutes(2))
            assertFalse(attempts.recordFailure(key), "오래된 실패와 합치지 않는다"); assertEquals(1, records.findById(key).get().failures)
            attempts.clear(key)
            repeat(TwoFactorAttempts.LIMIT) { assertTrue(attempts.reserve(key)); attempts.advanceClock(Duration.ofMinutes(16)) }
            assertTrue(attempts.reserve(key), "드물게 한 시도는 한도에 닿지 않는다"); assertEquals(1, records.findById(key).get().failures)
        } finally { attempts.resetClock(); attempts.clear(key) }
    }

    @Test
    fun `맞은 시도를 되돌려도 남은 실패의 시각은 그대로이고 시각을 모르는 옛 기록은 다음 시도부터 센다`() {
        val key = "test:expiry-release"
        try {
            attempts.reserve(key); attempts.advanceClock(Duration.ofMinutes(10)); attempts.release(attempts.tryReserve(key)!!); assertEquals(1, records.findById(key).get().failures)
            // 맞은 시도에서는 6분이 지났을 뿐이지만 틀린 시도에서는 16분이 지났으므로 그 실패를 잊는다
            attempts.advanceClock(Duration.ofMinutes(6)); val only = attempts.tryReserve(key)!!; assertEquals(1, records.findById(key).get().failures)
            attempts.release(only); assertEquals(0, records.findById(key).get().failures); assertFalse(attempts.isLocked(key))
            // 확인하는 사이에 다른 시도가 틀렸으면 그 시각을 옛것으로 되돌리지 않는다
            attempts.recordFailure(key); attempts.advanceClock(Duration.ofMinutes(10)); val slow = attempts.tryReserve(key)!!; attempts.advanceClock(Duration.ofMinutes(4)); attempts.recordFailure(key); attempts.release(slow)
            attempts.advanceClock(Duration.ofMinutes(5)); attempts.recordFailure(key); assertEquals(3, records.findById(key).get().failures)
            records.saveAndFlush(AttemptRecord(key, 3, 0)); attempts.reserve(key); assertEquals(4, records.findById(key).get().failures)
        } finally { attempts.resetClock(); attempts.clear(key) }
    }
}
