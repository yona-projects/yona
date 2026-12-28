package dev.yona.security

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * 연속 실패 횟수와 잠금 만료 시각을 저장하는 행이다(v2 추가, usersec-F12). [key]는 `2fa:<사용자 번호>`, `device:<사용자 번호>`,
 * `login:u<사용자 번호>`(계정이 없으면 `login:<소문자 입력>`)처럼 어디서 센 횟수인지를 나타낸다. `revoked:<지문>`은 로그아웃으로 폐기한 로그인 유지 쿠키이다([RememberMeCookies.revocationKey]). 서버를 다시 시작해도 잠금이 남게 DB에 둔다.
 *
 * @property key 기본 키
 * @property failures 잠금 전까지 연달아 틀린 횟수
 * @property lockedUntil 잠금이 풀리는 시각(에폭 밀리초). 잠겨 있지 않으면 0이거나, 횟수를 센 마지막 시도의 시각을 음수로 바꾼 값이다. 두 시각은 함께 필요한 때가 없고, 잠금을 확인하는 쪽은
 * 지금보다 큰지만 보므로 음수는 잠기지 않은 것이다
 */
@Entity
@Table(name = "attempt_record")
class AttemptRecord(
    @Id @Column(name = "attempt_key", length = 255)
    var key: String = "",
    var failures: Int = 0,
    @Column(name = "locked_until")
    var lockedUntil: Long = 0
)

/**
 * 확인하기 전에 예약해 둔 시도 하나이다([AttemptStore.reserve]).
 *
 * @property key 예약한 기록의 키
 * @property at 예약한 시각(에폭 밀리초)
 * @property before 예약하기 전의 [AttemptRecord.lockedUntil]. 앞선 실패가 있었으면 그 시각을 음수로 바꾼 값이고 없었으면 0이다
 */
class AttemptReservation internal constructor(val key: String, internal val at: Long, internal val before: Long)

/** [AttemptRecord] 저장소이다. */
interface AttemptRecordRepository : JpaRepository<AttemptRecord, String> {
    /** 행을 쓰기 잠금으로 읽는다. 같은 키의 동시 갱신이 서로 덮어쓰지 못하게 한다(보안 점검 M-4). */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select r from AttemptRecord r where r.key = :key")
    fun findForUpdate(@org.springframework.data.repository.query.Param("key") key: String): AttemptRecord?

    /** 기록을 지우고 지운 수를 돌려준다. 동시에 지우는 요청이 있어 이미 없으면 예외 없이 0이다. */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from AttemptRecord r where r.key = :key")
    fun deleteRow(@org.springframework.data.repository.query.Param("key") key: String): Int

    /** 만료 시각이 [now](에폭 밀리초)보다 앞선 폐기 기록을 지우고 지운 수를 돌려준다. 실패 횟수의 기록은 건드리지 않는다. */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from AttemptRecord r where r.key like 'revoked:%' and r.lockedUntil < :now")
    fun deleteRevokedBefore(@org.springframework.data.repository.query.Param("now") now: Long): Int
}

/**
 * [AttemptRecord]를 읽고 쓰는 저장소 래퍼이다. 모든 메서드가 호출한 요청과 별개의 트랜잭션에서 실행된다. 그래야 요청이 중간에 되돌아가도 실패 기록이
 * 남고, 같은 요청 안에서 기록한 뒤 다시 읽을 때 낡은 값을 보지 않는다.
 */
@Component
class AttemptStore(
    private val records: AttemptRecordRepository, private val entityManager: jakarta.persistence.EntityManager, transactionManager: org.springframework.transaction.PlatformTransactionManager
) {

    private val separate = org.springframework.transaction.support.TransactionTemplate(transactionManager).apply { propagationBehavior = Propagation.REQUIRES_NEW.value() }

    /**
     * 읽어 온 행은 갱신하고, 없으면 새로 넣는다. 새 행은 `persist`로 넣어 같은 키를 동시에 처음 만들면 한쪽이 중복 키 오류를 받게 한다.
     * 병합(`saveAndFlush`)으로 넣으면 늦은 쪽이 먼저 들어간 행을 덮어써 횟수가 줄어든다(보안 점검 M-4).
     */
    private fun write(entry: AttemptRecord, isNew: Boolean) {
        if (isNew) { entityManager.persist(entry); entityManager.flush() } else records.saveAndFlush(entry)
    }

    /** [key]의 잠금 만료 시각(에폭 밀리초)이다. 기록이 없으면 0이다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    fun lockedUntil(key: String): Long = records.findById(key).orElse(null)?.lockedUntil ?: 0

    /**
     * 이어서 셀 수 없는 횟수를 0으로 되돌린다. 이미 풀린 잠금과, 마지막 시도로부터 [lockMillis]가 지난 횟수이다([TokenFailureLimiter]와 같은 규칙). 잊지 않으면 몇 달에 걸친 실패가 합쳐져
     * 한 번만 틀려도 잠긴다. 잠금 시간만큼 쉬어야 하므로 이 규칙으로 할 수 있는 시도는 잠금을 기다리는 것보다 많지 않다. 시각을 모르는 옛 기록(0)은 그대로 센다.
     */
    private fun forgetOld(entry: AttemptRecord, now: Long, lockMillis: Long) {
        val expiredLock = entry.lockedUntil in 1..now
        val oldAttempt = entry.lockedUntil < 0 && now + entry.lockedUntil >= lockMillis
        if (expiredLock || oldAttempt) { entry.failures = 0; entry.lockedUntil = 0 }
    }

    /** 실패를 하나 더하고, [limit]에 닿으면 [lockMillis] 동안 잠근 뒤 `true`를 돌려준다. 이미 풀린 잠금과 오래된 횟수는 먼저 지우고 센다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun fail(key: String, now: Long, limit: Int, lockMillis: Long): Boolean {
        val existing = records.findForUpdate(key)
        val entry = existing ?: AttemptRecord(key)
        forgetOld(entry, now, lockMillis)
        entry.failures++
        // 잠긴 동안의 실패는 잠금이 풀리는 시각을 지우지 않는다
        if (entry.lockedUntil <= 0) entry.lockedUntil = -now
        var locked = false
        if (entry.failures >= limit) { entry.lockedUntil = now + lockMillis; entry.failures = 0; locked = true }
        write(entry, existing == null)
        return locked
    }

    /**
     * 비밀번호나 코드를 확인하기 **전에** 시도를 하나 예약한다. 허용하지 않으면 `null`이다. 행을 잠그고 읽어 동시에 몰린 요청도 한도([limit])만큼만 통과한다.
     * 한도를 넘은 시도는 거절하고 [lockMillis] 동안 잠근다. 맞았을 때는 호출하는 쪽이 [clear]로 지운다. 확인한 뒤에 실패를 세던 방식은 확인이 끝나기 전에
     * 들어온 요청이 모두 잠금 검사를 통과해 병렬 요청으로 한도를 넘길 수 있었다(보안 점검 M-4).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun reserve(key: String, now: Long, limit: Int, lockMillis: Long): AttemptReservation? {
        val existing = records.findForUpdate(key)
        val entry = existing ?: AttemptRecord(key)
        if (entry.lockedUntil > now) return null
        forgetOld(entry, now, lockMillis)
        if (entry.failures >= limit) {
            entry.lockedUntil = now + lockMillis; entry.failures = 0
            write(entry, existing == null)
            return null
        }
        val before = entry.lockedUntil
        entry.failures++
        entry.lockedUntil = -now
        write(entry, existing == null)
        return AttemptReservation(key, now, before)
    }

    /**
     * [reservation]으로 예약한 시도를 되돌린다. 그 전에 센 실패는 그 시각과 함께 남는다. 시각을 되살리지 않으면 맞은 시도가 앞선 실패를 새것으로 만들어 [forgetOld]가 제때 잊지 못한다.
     * 예약한 뒤에 다른 시도가 있었으면 그 시도의 시각을 그대로 둔다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun release(reservation: AttemptReservation) {
        val entry = records.findForUpdate(reservation.key) ?: return
        if (entry.failures == 0) return
        entry.failures--
        if (entry.lockedUntil == -reservation.at) entry.lockedUntil = reservation.before
        records.saveAndFlush(entry)
    }

    /** 실패가 확정된 뒤 호출한다. 예약한 시도가 한도에 닿았으면 바로 [lockMillis] 동안 잠그고 `true`를 돌려준다(보안 점검 M-4). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun lockIfExhausted(key: String, now: Long, limit: Int, lockMillis: Long): Boolean {
        val entry = records.findForUpdate(key) ?: return false
        if (entry.lockedUntil > now || entry.failures < limit) return entry.lockedUntil > now
        entry.lockedUntil = now + lockMillis; entry.failures = 0
        records.saveAndFlush(entry)
        return true
    }

    /**
     * [key]를 [until](에폭 밀리초)까지 유효한 폐기 기록으로 남긴다. 로그아웃한 로그인 유지 쿠키를 막는 데 쓴다. 이미 폐기되어 있으면 할 일이 없다.
     * 같은 쿠키로 동시에 로그아웃하면 늦은 쪽이 중복 키 오류를 받는데, 먼저 온 쪽이 폐기한 것이므로 성공으로 본다.
     */
    fun revoke(key: String, until: Long) {
        fun revoked() = separate.execute { records.existsById(key) } == true
        if (revoked()) return
        try {
            separate.executeWithoutResult { write(AttemptRecord(key, 0, until), isNew = true) }
        } catch (e: org.springframework.dao.DataAccessException) {
            if (!revoked()) throw e
        } catch (e: jakarta.persistence.PersistenceException) {
            if (!revoked()) throw e
        }
    }

    /** 만료된 폐기 기록을 지우고 지운 수를 돌려준다. 기간이 지난 쿠키는 서명 확인에서 걸러지므로 더 둘 필요가 없다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun purgeRevoked(now: Long = System.currentTimeMillis()): Int = records.deleteRevokedBefore(now)

    /** [key]의 기록을 지운다. 같은 계정이 동시에 로그인에 성공하면 함께 지우므로, 이미 없어도 오류가 아니다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun clear(key: String) { records.deleteRow(key) }
}

/** 만료된 로그인 유지 쿠키의 폐기 기록을 하루에 한 번 지운다. 로그아웃할 때마다 한 행씩 쌓이기 때문이다. */
@Component
class RevokedCookiePurger(private val store: AttemptStore, private val jobs: dev.yona.observability.JobMetrics) {

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    @org.springframework.scheduling.annotation.Scheduled(initialDelay = 150_000, fixedRate = 86_400_000)
    fun scheduled() {
        try {
            val removed = jobs.run("revoked_cookie_purge") { store.purgeRevoked() }
            if (removed > 0) log.info("만료된 로그인 유지 쿠키의 폐기 기록을 {}건 지웠다", removed)
        } catch (e: Exception) {
            log.warn("로그인 유지 쿠키의 폐기 기록을 정리하지 못했다", e)
        }
    }
}
