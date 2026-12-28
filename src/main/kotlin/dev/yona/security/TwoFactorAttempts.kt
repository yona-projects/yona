package dev.yona.security

import org.springframework.stereotype.Component
import java.time.Duration

/**
 * 연속 실패의 잠금을 관리한다. 처음에는 2단계 코드 입력(추가 개발 항목 X-2, `decisions.md` D-69)에만 썼고, 기기 코드 입력과
 * 로그인 비밀번호 입력에도 같은 규칙을 쓴다. [key]마다 연달아 [LIMIT]번 틀리면 [LOCK]동안 잠그고(잠긴 동안은 맞는 값도 받지 않는다),
 * 성공하면 횟수를 지운다. 마지막 시도로부터 [LOCK]이 지난 횟수는 잊는다. 횟수는 DB([AttemptRecord])에 둔다. 메모리에만 두면 서버를 다시 시작해 잠금을 풀 수 있기 때문이다(usersec-F12).
 * 비밀번호를 아는 사람이 일부러 틀려 사용자를 잠글 수 있지만 잠금은 짧고, 값을 맞히려는 시도를 막는 것이 더 중요하다.
 */
@Component
class TwoFactorAttempts(private val store: AttemptStore) {

    private var skewMillis = 0L

    /** 현재 시각(에폭 밀리초)이다. 시험이 시간을 앞당길 수 있다. */
    fun now(): Long = System.currentTimeMillis() + skewMillis

    internal fun advanceClock(by: Duration) { skewMillis += by.toMillis() }

    internal fun resetClock() { skewMillis = 0 }

    /** [key]가 지금 잠겨 있으면 `true`이다. */
    fun isLocked(key: String): Boolean = store.lockedUntil(key) > now()

    /** 실패를 기록한다. 한도에 닿으면 잠그고 `true`를 돌려준다(방금 잠겼다). */
    fun recordFailure(key: String): Boolean = retrying { store.fail(key, now(), LIMIT, LOCK.toMillis()) }

    /**
     * 확인하기 전에 시도를 예약한다. 허용하면 `true`, 잠겼거나 한도를 넘으면 `false`이다(보안 점검 M-4). 새 키를 동시에 처음 만드는 요청이 기본 키 충돌을
     * 내면 잠시 뒤 다시 읽어 센다.
     */
    fun reserve(key: String): Boolean = tryReserve(key) != null

    /** [reserve]와 같되 [release]로 되돌릴 수 있는 예약을 돌려준다. 허용하지 않으면 `null`이다. */
    fun tryReserve(key: String): AttemptReservation? = retrying { store.reserve(key, now(), LIMIT, LOCK.toMillis()) }

    /** 같은 키를 동시에 처음 만들어 기본 키가 충돌하거나 잠금 대기 시간을 넘으면 다시 시도한다. */
    private fun <T> retrying(action: () -> T): T {
        repeat(RESERVE_RETRIES) {
            try { return action() }
            catch (e: org.springframework.dao.DataIntegrityViolationException) { /* 같은 키를 동시에 처음 만들었다. 다시 읽는다 */ }
            // EntityManager로 직접 넣을 때의 중복 키 오류는 스프링 예외로 바뀌지 않고 JPA 예외로 온다
            catch (e: jakarta.persistence.PersistenceException) { /* 중복 키 */ }
            catch (e: org.springframework.dao.CannotAcquireLockException) { /* 잠금 대기 시간을 넘었다. 다시 시도한다 */ }
        }
        return action()
    }

    /** 예약한 시도가 틀린 것으로 확정되었을 때 부른다. 한도에 닿았으면 바로 잠그고 `true`를 돌려준다. */
    fun settleFailure(key: String): Boolean = store.lockIfExhausted(key, now(), LIMIT, LOCK.toMillis())

    /** 예약한 시도가 맞았지만 그 전의 실패는 남겨 두어야 할 때 부른다. 맞는 값을 누구나 만들 수 있으면 [clear]로 횟수를 지우는 일이 한도를 없앤다. */
    fun release(reservation: AttemptReservation) = store.release(reservation)

    /** 성공했거나 관리자가 풀었을 때 기록을 지운다. */
    fun clear(key: String) = store.clear(key)

    /** 2단계 코드 입력용 키이다. */
    private fun twoFactorKey(userId: Long) = "2fa:$userId"

    fun isLocked(userId: Long): Boolean = isLocked(twoFactorKey(userId))
    fun reserve(userId: Long): Boolean = reserve(twoFactorKey(userId))
    fun settleFailure(userId: Long): Boolean = settleFailure(twoFactorKey(userId))
    fun recordFailure(userId: Long): Boolean = recordFailure(twoFactorKey(userId))
    fun clear(userId: Long) = clear(twoFactorKey(userId))

    companion object {
        private const val RESERVE_RETRIES = 5

        const val LIMIT = 5
        val LOCK: Duration = Duration.ofMinutes(15)

        /** 비밀번호를 확인한 뒤 2단계를 마칠 수 있는 시간이다. */
        val PENDING_VALID: Duration = Duration.ofMinutes(10)
    }
}
