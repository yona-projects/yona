package dev.yona.domain.pullrequest

import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * 풀 리퀘스트의 병합 검사([PullRequestMergeProcessor])를 뒤에서 시작한다. 받는 프로젝트마다 한 번에 하나만 돌고, 다음 검사는 앞선 검사가 커밋된 뒤에 시작한다(A-717).
 *
 * 같은 요청의 두 검사가 함께 돌면 둘 다 새 커밋이 없는 것을 보고 같은 커밋을 두 번 저장한다. 병합 계산은 어차피 받는 저장소마다 하나씩 도므로([GitPullRequestBackend]) 프로젝트 단위로
 * 기다리게 한다. 트랜잭션을 열기 전에 기다려, 밀린 검사가 데이터베이스 연결을 모두 차지하지 않게 한다.
 */
@Component
class PullRequestCheckRunner(private val runner: BackgroundJobRunner, private val processor: PullRequestMergeProcessor, private val pullRequests: PullRequestRepository) {

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    private val locks = ConcurrentHashMap<Long, ReentrantLock>()

    /** 요청 번호별로 돌고 있거나 기다리는 검사의 수이다. */
    private val pending = ConcurrentHashMap<Long, Int>()

    /** 요청 하나를 검사한다. 병합 중 표시를 먼저 켠다. 방금 만든 요청이면 [newPullRequest]를 켜서 새 커밋 알림을 내보내지 않는다. */
    fun check(pullRequestId: Long, senderId: Long, newPullRequest: Boolean = false) =
        run("merging of pull request $pullRequestId", listOf(pullRequestId), senderId, newPullRequest)

    /** 여러 요청을 차례로 검사한다. 모든 요청의 병합 중 표시를 먼저 켜며, 검사는 요청마다 트랜잭션이 따로이다. 비어 있으면 아무 일도 하지 않는다. */
    fun checkAll(description: String, pullRequestIds: Collection<Long>, senderId: Long) {
        if (pullRequestIds.isNotEmpty()) run(description, pullRequestIds.distinct(), senderId, false)
    }

    private fun run(description: String, ids: List<Long>, senderId: Long, newPullRequest: Boolean) {
        val start = BackgroundJobRunner.Step({ mark ->
            ids.forEach { pending.merge(it, 1, Int::plus) }
            try { mark() } catch (e: Exception) { log.error("Failed to mark pull requests as merging: {}", ids, e) }
        }) { ids.forEach { processor.start(it) } }
        runner.run(description, listOf(start) + ids.map { id -> BackgroundJobRunner.Step({ check -> isolated(id) { inTurn(id) { processor.rememberSource(id, newPullRequest); check() } } }) { processor.process(id, senderId, newPullRequest) } })
    }

    /**
     * 프로젝트의 병합 검사가 돌지 않는 동안 [action]을 실행한다. 병합과 검사가 함께 돌면 나중에 저장한 쪽이 다른 쪽의 상태를 덮어쓴다. [acceptWaitMillis]를 기다려도 차례가 오지 않으면
     * 실행하지 않고 `null`이다.
     */
    fun <T : Any> exclusively(projectId: Long, action: () -> T): T? {
        val lock = lockOf(projectId)
        if (!lock.tryLock(acceptWaitMillis, TimeUnit.MILLISECONDS)) return null
        return try { action() } finally { lock.unlock() }
    }

    /** [pullRequestId]번 요청의 검사가 이 서버에서 돌고 있거나 차례를 기다리고 있으면 `true`이다. 저장된 병합 중 표시는 서버가 멈추면 남으므로 이것으로 판단한다. */
    fun isPending(pullRequestId: Long): Boolean = pending.containsKey(pullRequestId)

    /** 요청 하나의 실패가 나머지 요청의 검사를 막지 않게 한다. 실패한 검사의 트랜잭션은 되돌려지므로 병합 중 표시를 따로 끈다. */
    private fun isolated(id: Long, check: () -> Unit) {
        try {
            check()
        } catch (e: Exception) {
            log.error("Failed to check merging of pull request {}", id, e)
            try { pullRequests.updateMerging(id, false) } catch (e: Exception) { log.error("Failed to clear the merging mark of pull request {}", id, e) }
        } finally {
            pending.computeIfPresent(id) { _, count -> if (count > 1) count - 1 else null }
        }
    }

    private fun inTurn(pullRequestId: Long, action: () -> Unit) {
        val projectId = pullRequests.findToProjectIdById(pullRequestId) ?: return action()
        val lock = lockOf(projectId)
        lock.lock()
        try { action() } finally { lock.unlock() }
    }

    private fun lockOf(projectId: Long) = locks.computeIfAbsent(projectId) { ReentrantLock(true) }

    /** 받아들이기가 돌고 있는 검사를 기다리는 최대 시간(밀리초)이다. */
    internal var acceptWaitMillis = 20_000L
}
