package dev.yona.domain.pullrequest

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.PullRequestCommitState
import dev.yona.domain.enumeration.State
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * 풀 리퀘스트를 받는 브랜치와 병합해 보고 결과를 풀 리퀘스트에 반영한다. v1.6 `PullRequestMergingActor`와 `PullRequestActor.processPullRequestMerging`
 * (`app/actors/PullRequestActor.java`, `PullRequestMergingActor.java`), `PullRequestMergeResult`에 해당한다.
 *
 * 처리 순서:
 * 1. 병합 중(`isMerging`) 표시를 켠다.
 * 2. 보내는 브랜치를 가져와 병합한다. 충돌하지 않으면 병합 커밋과 병합 기준 커밋 번호(`mergedCommitIdFrom`, `mergedCommitIdTo`)를 저장한다.
 * 3. 가져올 커밋이 있으면 새 커밋을 `CURRENT`로 저장하고 더는 포함되지 않는 것은 `PRIOR`로 바꾼다. 새 커밋이 있으면 (새 풀 리퀘스트가 아닐 때) 커밋
 *    변경 알림을 내보내고 타임라인에 새 커밋 이벤트를 쌓고 리뷰어를 비운다.
 * 4. 가져올 커밋이 없으면 이미 반영된 것으로 보고 `MERGED`로 바꾼다. 이때 v1.6은 상태를 먼저 바꾼 뒤 "상태가 MERGED가 아니면" 이벤트를 쌓는 조건을
 *    걸어 이벤트가 쌓이지 않았다. v2는 이미 병합된 요청이 아니면 병합 이벤트와 병합 알림을 남긴다(C038, R-42-1).
 * 5. 충돌이 새로 생기거나 풀리면 병합 상태 알림과 타임라인 이벤트를 쌓는다.
 * 6. 병합 중 표시를 끈다.
 *
 * 처리 중 예외가 나면 로그를 남기고 병합 중 표시를 끈다(v1.6은 표시를 그대로 두어 화면이 계속 "병합 중"이었다, R-42-2).
 */
@Service
class PullRequestMergeProcessor(
    private val pullRequests: PullRequestRepository,
    private val commits: PullRequestCommitRepository,
    private val merger: PullRequestMerger,
    private val events: PullRequestEventService,
    private val users: UserRepository,
    private val publisher: ApplicationEventPublisher,
    private val reviewService: PullRequestReviewService,
    private val entityManager: jakarta.persistence.EntityManager,
    private val mentions: dev.yona.domain.notification.MentionService
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 병합 중 표시를 켠다 (v1.6 `startMerge` 뒤 `update`). 별도 트랜잭션에서 커밋해 두어 검사가 오래 걸려도 화면이 병합 중임을 보여 준다. */
    @Transactional
    fun start(pullRequestId: Long) {
        val pullRequest = pullRequests.findById(pullRequestId).orElse(null)?.takeUnless { finished(it) } ?: return
        pullRequest.isMerging = true
        pullRequests.save(pullRequest)
    }

    /**
     * 검사 기록이 없는 기존 요청에, 앞선 검사가 저장소에 가져다 둔 커밋을 앞서 본 커밋으로 적는다. 검사는 저장소의 참조를 옮기는데 데이터베이스가 되돌려져도 참조는 돌아오지 않으므로,
     * 검사([process])를 시작하기 전에 따로 커밋해야 한다(A-714).
     */
    @Transactional
    fun rememberSource(pullRequestId: Long, newPullRequest: Boolean) {
        val pullRequest = pullRequests.findById(pullRequestId).orElse(null)?.takeIf { it.checkedCommitId == null } ?: return
        val seen = try {
            merger.fetchedSource(pullRequest)
        } catch (e: Exception) {
            log.warn("Failed to read the last checked commit of {}", pullRequest.id, e)
            null
        }
        // 방금 만든 요청은 아직 본 커밋도 승인도 없으므로 비워 둔다. 나머지는 알 수 없으면 어떤 커밋과도 다른 값을 두어 승인을 해제하게 한다
        if (seen == null && newPullRequest) return
        pullRequest.checkedCommitId = seen ?: UNKNOWN_SOURCE
        pullRequests.save(pullRequest)
    }

    /** 병합하면서 가져온 커밋을 저장한다. 병합이 대기 중인 검사보다 먼저 차례를 얻으면 그 검사는 병합된 요청을 건너뛰므로 여기서 남긴다(A-717). */
    @Transactional
    fun recordMerged(pullRequest: PullRequest, merged: List<dev.yona.repository.CommitInfo>) {
        if (merged.isNotEmpty()) saveCommits(pullRequest, merged)
    }

    /**
     * 병합 검사를 처리한다.
     *
     * @param newPullRequest 방금 만든 풀 리퀘스트이면 `true`. 새 커밋 알림을 내보내지 않는다
     */
    @Transactional
    fun process(pullRequestId: Long, senderId: Long, newPullRequest: Boolean) {
        val pullRequest = pullRequests.findById(pullRequestId).orElse(null) ?: return
        val sender = users.findById(senderId).orElse(null) ?: return
        // 차례를 기다리는 사이 병합되었으면 병합 결과와 받아들인 사람을 덮어쓰지 않는다(A-717)
        if (finished(pullRequest)) {
            pullRequest.isMerging = false
            pullRequests.save(pullRequest)
            return
        }
        try {
            handle(pullRequest, sender, newPullRequest)
        } catch (e: Exception) {
            log.error("Failed to check merging from {}", pullRequest.id, e)
            // 병합 중 표시를 꺼서 화면이 계속 "병합 중"으로 남지 않게 한다. v1.6은 그대로 두었다(R-42-2)
            pullRequest.isMerging = false
            pullRequests.save(pullRequest)
        }
    }

    private fun finished(pullRequest: PullRequest) = pullRequest.state == State.MERGED

    private fun handle(pullRequest: PullRequest, sender: User, newPullRequest: Boolean) {
        // 이 기록을 두기 전에 만든 요청은 앞선 검사가 저장소에 가져다 둔 커밋을 앞서 본 커밋으로 삼는다. 찾지 못하면 어떤 커밋과도 다른 값을 두어 승인을 해제한다. 아래에서 실패해도 남아 다음 검사가 견준다(A-714)
        if (pullRequest.checkedCommitId == null && !newPullRequest) {
            pullRequest.checkedCommitId = merger.fetchedSource(pullRequest) ?: UNKNOWN_SOURCE
        }
        val fromBranch = pullRequest.fromBranch
        val toBranch = pullRequest.toBranch
        val update = merger.update(pullRequest)
        // 추가 항목(X-28, D-41 7번): 리베이스 병합이 가능한지도 이 검사에서 함께 계산해 둔다. 계산에 실패하면 할 수 있는 것으로 둔다
        val rebaseBlocked = try {
            if (update.attempt.commits.isEmpty()) null else merger.rebaseBlocked(pullRequest)
        } catch (e: Exception) {
            log.warn("Failed to check the rebase availability of {}", pullRequest.id, e)
            null
        }

        // 저장소를 병합해 보는 동안 오래 걸릴 수 있다. 결과를 적기 전에 지금 값을 다시 읽고, 그사이 병합되었거나 브랜치가 바뀌었으면 이 결과는 쓰지 않는다. 브랜치를 바꾼 쪽이 검사를 새로 시작한다(A-717)
        mentions.prepare(pullRequest.body)
        entityManager.lockLatest(pullRequest)
        if (finished(pullRequest)) {
            pullRequest.isMerging = false
            pullRequests.save(pullRequest)
            return
        }
        if (pullRequest.fromBranch != fromBranch || pullRequest.toBranch != toBranch) return
        val oldMergeCommitId = pullRequest.mergedCommitIdTo
        val wasConflict = pullRequest.isConflict ?: false
        pullRequest.isConflict = update.attempt.conflict
        pullRequest.rebaseBlocked = rebaseBlocked
        update.mergeCommitId?.let {
            pullRequest.mergedCommitIdFrom = update.attempt.leftParent
            pullRequest.mergedCommitIdTo = it
        }
        pullRequests.save(pullRequest)

        if (update.attempt.commits.isNotEmpty()) {
            val newCommits = saveCommits(pullRequest, update.attempt.commits)
            if (newCommits.isNotEmpty()) {
                pullRequest.updated = Date()
                if (!newPullRequest) publisher.publishEvent(PullRequestChangedActivity(pullRequest, EventType.PULL_REQUEST_COMMIT_CHANGED, null, null, sender))
                events.addCommits(sender, pullRequest, newCommits, commitEventOldValue(oldMergeCommitId, pullRequest.mergedCommitIdTo))
            }
            // v1.6은 새 커밋이 들어오면 리뷰어를 모두 비운다. 추가 항목(X-12, D-35 5번)으로 프로젝트가 끌 수 있고(`isDismissingStaleApprovals`), 켜져 있으면
            // 현재 승인들을 사유와 함께 해제 처리한 뒤 보정 전의 옛 승인 집합도 비운다. 새 커밋이 없어도 끝이 앞선 검사와 다르면 승인한 코드가 아니다: 커밋을 강제 푸시로 없앴거나,
            // 앞선 검사가 커밋만 저장하고 실패한 것이다(A-714)
            val moved = pullRequest.checkedCommitId.let { it != null && it != update.attempt.rightParent }
            if ((newCommits.isNotEmpty() || moved) && pullRequest.toProject?.isDismissingStaleApprovals != false) {
                reviewService.dismissStaleApprovals(pullRequest)
                pullRequest.reviewers.clear()
            }
        } else if (pullRequest.state == State.CLOSED) {
            // 닫힌 요청은 브랜치를 바꾸었을 때 병합 결과만 새로 계산한다(R-43-3). 가져올 커밋이 없어도 닫힘 그대로이다
            pullRequest.isConflict = false
        } else {
            // v1.6은 상태를 MERGED로 바꾼 뒤 "상태가 MERGED가 아니면" 이벤트를 쌓는 조건을 걸어 이벤트와 알림이 한 번도 남지 않았다.
            // 병합 이벤트와 병합 알림을 남긴다(C038, R-42-1). 이미 병합된 요청은 여기까지 오지 않는다
            pullRequest.isConflict = false
            pullRequest.state = State.MERGED
            pullRequest.receiver = sender
            pullRequest.updated = Date()
            pullRequest.received = pullRequest.updated
            events.addMerge(sender, EventType.PULL_REQUEST_MERGED, State.MERGED, pullRequest)
            publisher.publishEvent(PullRequestChangedActivity(pullRequest, EventType.PULL_REQUEST_STATE_CHANGED, State.OPEN.state, State.MERGED.state, sender))
        }

        val conflict = pullRequest.isConflict == true
        if (!wasConflict && conflict) {
            publishMerge(pullRequest, State.CONFLICT, sender)
        }
        if (wasConflict && !conflict) {
            publishMerge(pullRequest, State.RESOLVED, sender)
        }

        // 여기까지 왔으면 새 커밋을 저장하고 승인도 해제했다. 중간에 실패하면 남기지 않아 받아들이기 전에 다시 검사한다(A-714)
        pullRequest.checkedCommitId = update.attempt.rightParent
        pullRequest.checkedToBranch = pullRequest.toBranch
        pullRequest.isMerging = false
        pullRequests.save(pullRequest)
    }

    private fun publishMerge(pullRequest: PullRequest, state: State, sender: User) {
        publisher.publishEvent(PullRequestChangedActivity(pullRequest, EventType.PULL_REQUEST_MERGED, null, state.state, sender))
        events.addMerge(sender, EventType.PULL_REQUEST_MERGED, state, pullRequest)
    }

    /**
     * 가져올 커밋 중 아직 `CURRENT`로 없는 것을 새로 저장하고, 더는 가져오지 않는 커밋은 `PRIOR`로 바꾼다 (v1.6 `saveCommits`).
     * 이미 `PRIOR`인 커밋이 다시 나타나면 v1.6은 되살리지 않고 새 행을 만들어 같은 커밋의 `PRIOR`와 `CURRENT` 행이 함께 남았다.
     * v2는 `PRIOR` 행을 `CURRENT`로 되돌리고 새 행을 만들지 않는다(R-42-6). 되살린 커밋도 새 커밋으로 알린다.
     */
    private fun saveCommits(pullRequest: PullRequest, gitCommits: List<dev.yona.repository.CommitInfo>): List<PullRequestCommit> {
        val existing = commits.findByPullRequestId(requireNotNull(pullRequest.id))
        val currentIds = existing.filter { it.state == PullRequestCommitState.CURRENT }.mapNotNull { it.commitId }.toSet()
        val prior = existing.filter { it.state == PullRequestCommitState.PRIOR }.associateBy { it.commitId }
        val revived = gitCommits.filter { it.id !in currentIds && it.id in prior }.map { git ->
            prior.getValue(git.id).also { it.state = PullRequestCommitState.CURRENT }.let { commits.save(it) }
        }
        val created = gitCommits.filter { it.id !in currentIds && it.id !in prior }.map {
            PullRequestCommit(
                pullRequest = pullRequest, commitId = it.id, commitShortId = it.shortId, commitMessage = it.message, authorEmail = it.authorEmail,
                authorDate = it.authorDate, created = Date(), state = PullRequestCommitState.CURRENT
            )
        }.map { commits.save(it) }
        val keep = gitCommits.map { it.id }.toSet()
        existing.filter { it.commitId !in keep && it.state == PullRequestCommitState.CURRENT }.forEach { it.state = PullRequestCommitState.PRIOR; commits.save(it) }
        return revived + created
    }

    private fun commitEventOldValue(oldMergeCommitId: String?, newMergeCommitId: String?): String? =
        if (oldMergeCommitId == null) null else oldMergeCommitId + PullRequestEventService.DELIMITER + newMergeCommitId

    private companion object {
        /** 앞선 검사가 본 커밋을 알 수 없다는 표시이다. */
        const val UNKNOWN_SOURCE = "unknown"
    }
}
