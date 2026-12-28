package dev.yona.domain.pullrequest

import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/**
 * 풀 리퀘스트의 병합 검사([PullRequestMergeProcessor])를 뒤에서 시작한다. 받는 프로젝트마다 한 번에 하나만 돌고, 다음 검사는 앞선 검사가 커밋된 뒤에 시작한다(A-717).
 *
 * 같은 요청의 두 검사가 함께 돌면 둘 다 새 커밋이 없는 것을 보고 같은 커밋을 두 번 저장한다. 병합 계산은 어차피 받는 저장소마다 하나씩 도므로([GitPullRequestBackend]) 프로젝트 단위로
 * 기다리게 한다. 트랜잭션을 열기 전에 기다려, 밀린 검사가 데이터베이스 연결을 모두 차지하지 않게 한다.
 */
@Component
class PullRequestCheckRunner(private val runner: BackgroundJobRunner, private val processor: PullRequestMergeProcessor, private val pullRequests: PullRequestRepository) {

    private val locks = ConcurrentHashMap<Long, ReentrantLock>()

    /** 요청 하나를 검사한다. 병합 중 표시를 먼저 켠다. 방금 만든 요청이면 [newPullRequest]를 켜서 새 커밋 알림을 내보내지 않는다. */
    fun check(pullRequestId: Long, senderId: Long, newPullRequest: Boolean = false) =
        run("merging of pull request $pullRequestId", listOf(pullRequestId), senderId, newPullRequest)

    /** 여러 요청을 차례로 검사한다. 모든 요청의 병합 중 표시를 먼저 켜며, 검사는 요청마다 트랜잭션이 따로이다. 비어 있으면 아무 일도 하지 않는다. */
    fun checkAll(description: String, pullRequestIds: Collection<Long>, senderId: Long) {
        if (pullRequestIds.isNotEmpty()) run(description, pullRequestIds.distinct(), senderId, false)
    }

    private fun run(description: String, ids: List<Long>, senderId: Long, newPullRequest: Boolean) {
        val start = BackgroundJobRunner.Step { ids.forEach { processor.start(it) } }
        runner.run(description, listOf(start) + ids.map { id -> BackgroundJobRunner.Step({ inTurn(id, it) }) { processor.process(id, senderId, newPullRequest) } })
    }

    private fun inTurn(pullRequestId: Long, action: () -> Unit) {
        val projectId = pullRequests.findToProjectIdById(pullRequestId) ?: return action()
        val lock = locks.computeIfAbsent(projectId) { ReentrantLock() }
        lock.lock()
        try { action() } finally { lock.unlock() }
    }
}
