package dev.yona.domain.pullrequest

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.State
import dev.yona.domain.user.User
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/** 풀 리퀘스트를 받아들인 결과이다. */
enum class AcceptResult {
    /** 병합했다. */
    MERGED,

    /** 충돌해서 병합하지 못했다. 요청은 그대로이다. */
    CONFLICT,

    /** 프로젝트가 허용하지 않은 병합 방식이다(추가 개발 항목 X-28). 아무것도 바꾸지 않았다. */
    METHOD_NOT_ALLOWED,

    /** 갱신 제한이 켜진 규칙 묶음이 병합을 막는다(추가 개발 항목 X-34, A-259). 요청은 그대로이다. */
    UPDATES_RESTRICTED,

    /** 리뷰어가 모자란다. 요청은 그대로이다. */
    NOT_REVIEWED,

    /** 같은 요청을 이미 병합하고 있다(단추를 두 번 누른 경우 등). 아무것도 바꾸지 않았다. */
    IN_PROGRESS,

    /** 같은 프로젝트의 다른 병합이나 병합 검사가 오래 걸려 차례가 오지 않았다. 아무것도 바꾸지 않았다. */
    BUSY,

    /** 보내는 브랜치가 없어 병합할 수 없다. 아무것도 바꾸지 않았다. */
    SOURCE_MISSING,

    /** 그사이 병합되었거나 닫혔다. 아무것도 바꾸지 않았다. */
    NOT_OPEN
}

/**
 * 풀 리퀘스트의 상태를 바꾸는 일(받아들이기, 닫기, 다시 열기)과 수정을 담당한다. v1.6 `PullRequestApp.accept`, `close`, `open`, `editPullRequest`와
 * `PullRequest.merge`, `close`, `reopen`, `updateWith`, `deleteFromBranch`, `restoreFromBranch`
 * (`app/controllers/PullRequestApp.java:384-560`, `app/models/PullRequest.java`)에 해당한다. 권한 확인은 호출하는 쪽이 한다.
 */
@Service
class PullRequestWorkflow(
    private val mentions: dev.yona.domain.notification.MentionService,
    private val pullRequests: PullRequestRepository,
    private val merger: PullRequestMerger,
    private val checks: PullRequestCheckRunner,
    private val processor: PullRequestMergeProcessor,
    private val events: PullRequestEventService,
    private val service: PullRequestService,
    private val branches: PullRequestBranchService,
    private val publisher: ApplicationEventPublisher,
    private val pushedBranches: dev.yona.domain.project.PushedBranchRepository,
    private val issueCloser: PullRequestIssueCloser,
    private val threads: dev.yona.domain.comment.CommentThreadRepository,
    private val metrics: dev.yona.observability.CollaborationMetrics,
    private val signatureCheck: PullRequestSignatureCheck,
    private val reviewService: PullRequestReviewService,
    private val entityManager: jakarta.persistence.EntityManager,
    transactionManager: org.springframework.transaction.PlatformTransactionManager
) {

    private val transaction = org.springframework.transaction.support.TransactionTemplate(transactionManager)

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    /**
     * 요청을 받아들여 받는 브랜치에 병합한다. [method]로 병합 방식을 고르고(추가 항목 X-28, `decisions.md` D-41) 비우면 프로젝트의 기본 방식이다. 받는 브랜치의 규칙이 요구하는 조건이 모자라면 아무것도 하지 않는다.
     * 충돌하면 병합하지 않고 표시만 끈다. 병합하면 상태를 `MERGED`로 바꾸고 병합 기준 커밋을 저장하며 상태 변경 알림과 타임라인을 남긴 뒤, 같은 브랜치와 관련된
     * 다른 요청의 병합 검사를 다시 시작한다. 병합한 뒤에는 제목, 본문, 커밋 메시지에서 `closes #번호`로 가리킨 이슈를 닫는다([PullRequestIssueCloser], X-11).
     *
     * 병합 중 표시는 조건을 모두 확인한 뒤에 켜고, 병합하지 못하거나 예외가 나면 끈다(`refactoring-backlog.md` R-76). 표시를 다른 요청이 바로 볼 수 있어야 하고 병합이 오래 걸리는
     * 동안 데이터베이스 연결과 행 잠금을 쥐지 않아야 하므로 이 메서드에는 일부러 트랜잭션을 걸지 않는다. 결과를 적는 짧은 트랜잭션만 따로 연다.
     */
    fun accept(
        pullRequest: PullRequest, accepter: User, canBypass: (List<dev.yona.domain.project.Ruleset>) -> Boolean = { false }, method: MergeMethod? = null, commitTitle: String? = null, commitMessage: String? = null
    ): AcceptResult {
        // 병합 중 표시는 저장만 하고 아무도 확인하지 않아, 두 번 누르면 두 번 병합하고 알림도 두 번 보냈다(A-696). 표시는 병합 검사도 켜고 끄므로 여기서 따로 막는다
        mentions.prepare(pullRequest.body)
        val id = requireNotNull(pullRequest.id)
        val result = if (!accepting.add(id)) AcceptResult.IN_PROGRESS else try {
            // 넘겨받은 요청은 앞선 병합이나 검사가 끝나기 전에 읽은 것일 수 있다. 차례가 온 뒤에 상태를 확인하고 요청을 다시 읽어, 그사이 바뀐 승인과 브랜치와 제목을 따른다
            checks.exclusively(requireNotNull(pullRequest.toProject?.id)) {
                val current = if (pullRequests.findStateById(id) == State.OPEN) transaction.execute { pullRequests.findById(id).orElse(null)?.also { org.hibernate.Hibernate.initialize(it.reviewHistory) } } else null
                if (current == null) AcceptResult.NOT_OPEN
                else if (!useFullTargetName(current)) AcceptResult.CONFLICT
                else acceptInternal(current, accepter, canBypass, method, commitTitle, commitMessage)
            } ?: AcceptResult.BUSY
        } finally {
            accepting.remove(id)
        }
        return result.also { metrics.merge(it.name) }
    }

    /** 받는 브랜치를 전체 이름으로 바꿔 둔다. 옛 데이터에는 짧은 이름이 있을 수 있다. 받는 브랜치가 없으면 `false`이다. */
    private fun useFullTargetName(pullRequest: PullRequest): Boolean {
        val full = branches.canonical(requireNotNull(pullRequest.toProject), pullRequest.toBranch) ?: return false
        if (pullRequest.toBranch != full) pullRequest.toBranch = full
        return true
    }

    /**
     * 보내는 브랜치의 지금 끝을 병합 검사가 이미 보았으면 그 커밋이다. 검사가 돌고 있거나, 끝까지 마친 검사가 본 커밋이나 받는 브랜치가 지금과 다르면 `null`이고 검사를 시작한다.
     * 넘겨받은 [pullRequest]의 승인과 견주는 것이므로 검사 기록도 다시 조회하지 않고 같은 엔티티의 값을 쓴다.
     */
    private fun checkedSource(pullRequest: PullRequest, accepter: User): String? {
        if (checks.isPending(requireNotNull(pullRequest.id))) return null
        fun short(branch: String?) = branch.orEmpty().removePrefix("refs/heads/")
        val tip = merger.sourceTip(pullRequest)
        if (tip != null && tip == pullRequest.checkedCommitId && short(pullRequest.checkedToBranch) == short(pullRequest.toBranch)) return tip
        checks.check(requireNotNull(pullRequest.id), requireNotNull(accepter.id))
        return null
    }

    private fun markMerging(pullRequest: PullRequest, merging: Boolean) {
        pullRequest.isMerging = merging
        pullRequests.updateMerging(requireNotNull(pullRequest.id), merging)
    }

    /** 지금 받아들이고 있는 요청의 번호이다. */
    private val accepting = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    private fun acceptInternal(
        pullRequest: PullRequest, accepter: User, canBypass: (List<dev.yona.domain.project.Ruleset>) -> Boolean, method: MergeMethod?, commitTitle: String?, commitMessage: String?
    ): AcceptResult {
        val toProject = requireNotNull(pullRequest.toProject)
        // 추가 항목(X-28, D-41): 방식을 정하지 않으면 프로젝트의 기본 방식이다. 허용하지 않은 방식은 아무것도 바꾸기 전에 거절한다
        // 받는 브랜치의 규칙이 선형 이력을 요구하면 병합 커밋은 빠진다(X-33, D-45)
        fun rulesWith(moves: List<dev.yona.domain.vcs.MovedRef>) = (pullRequest.rulesets + moves.flatMap { toProject.rulesetsFor(it.ref) }).distinct()
        var chosen = method ?: pullRequest.defaultMergeMethodOrFirst()
        var moves = merger.alsoMoves(pullRequest, chosen)
        if (method == null && chosen !in pullRequest.allowedMergeMethods(rulesWith(moves))) {
            // 방식을 고르지 않았으면 함께 움직이는 브랜치의 규칙까지 지키는 방식을 고른다. 함께 움직이는 브랜치는 방식에 따라 다르다
            chosen = pullRequest.defaultMergeMethodOrFirst(rulesWith(moves))
            moves = merger.alsoMoves(pullRequest, chosen)
        }
        val rules = rulesWith(moves)
        // 새 커밋의 승인 해제는 푸시 뒤의 병합 검사가 한다. 검사가 끝나기 전에 병합하면 보지 않은 커밋이 옛 승인으로 들어간다(A-714)
        if (merger.sourceTip(pullRequest) == null) return AcceptResult.SOURCE_MISSING
        val source = if (rules.isEmpty()) null else checkedSource(pullRequest, accepter) ?: return AcceptResult.IN_PROGRESS
        if (chosen !in pullRequest.allowedMergeMethods(rules)) return AcceptResult.METHOD_NOT_ALLOWED
        // 추가 항목(X-12, D-35 11번): 프로젝트 관리자와 사이트 관리자는 리뷰어 수와 변경 요청에 막혀도 병합할 수 있다(`canBypass`)
        // 추가 항목(X-32, D-42): 받는 브랜치에 보호 규칙이 있을 때만 승인 수와 변경 요청으로 막는다
        // 추가 항목(X-34, D-46): 규칙 묶음이 켠 조건(승인 수, 변경 요청, 열린 대화)이 남아 있으면 막는다. 막고 있는 규칙 묶음을 모두 우회할 수 있는 사용자만 통과한다
        val openConversations = threads.countByPullRequestIdAndState(requireNotNull(pullRequest.id), dev.yona.domain.enumeration.ThreadState.OPEN).toInt()
        // 함께 움직이는 브랜치가 지금 끝의 후손이 아니게 되면 강제 푸시와 같으므로 강제 푸시를 막는 규칙도 따진다
        val forced = moves.filter { it.type == dev.yona.domain.vcs.RefUpdateType.FORCE_UPDATE }.flatMap { move -> toProject.rulesetsFor(move.ref).filter { it.blockForcePushes == true } }
        val blocking = (pullRequest.blockingRulesets(openConversations, signatureCheck.unverifiedCount(pullRequest, rules), rules) + forced).distinct()
        if (blocking.isNotEmpty() && !canBypass(blocking)) return if (blocking.any { it.restrictUpdates == true || it in forced }) AcceptResult.UPDATES_RESTRICTED else AcceptResult.NOT_REVIEWED

        // 병합 조건을 모두 확인한 뒤에 병합 중 표시를 먼저 저장한다(v1.6처럼 병합하는 동안 표시가 보이게 한다). v1.6은 표시를 먼저 저장해 조건에 막혀 돌아가거나 병합 중 예외가 나면 표시가 남아
        // 요청이 병합 중으로 굳었다. 선생님이 개선을 승인했다(`refactoring-backlog.md` R-76, 2026-11-02): 조건에 막힌 경로는 표시를 저장하지 않고, 병합기가 예외를 던지면 표시를 거둔다
        markMerging(pullRequest, true)

        val result = try {
            merger.merge(pullRequest, MergePerson(accepter.name.orEmpty(), accepter.email.orEmpty()), chosen, commitTitle, commitMessage, source)
        } catch (e: SourceMovedException) {
            markMerging(pullRequest, false)
            checks.check(requireNotNull(pullRequest.id), requireNotNull(accepter.id))
            return AcceptResult.IN_PROGRESS
        } catch (e: Exception) {
            markMerging(pullRequest, false)
            throw e
        }
        markMerging(pullRequest, false)
        if (result == null) {
            return AcceptResult.CONFLICT
        }

        val received = Date()
        fun complete(target: PullRequest) {
            target.fromBranch = pullRequest.fromBranch
            target.toBranch = pullRequest.toBranch
            target.mergedCommitIdFrom = result.attempt.leftParent
            target.mergedCommitIdTo = requireNotNull(result.mergeCommitId)
            target.isMerging = false
            target.isConflict = false
            target.state = State.MERGED
            target.received = received
            target.updated = received
            target.receiver = accepter
        }
        complete(pullRequest)
        // 병합하는 동안 제목이나 브랜치를 고쳤을 수 있다. 지금 저장된 요청을 잠그고 병합 결과와 실제로 병합한 브랜치만 적는다
        val saved = requireNotNull(transaction.execute {
            (pullRequests.findById(requireNotNull(pullRequest.id)).orElse(null) ?: pullRequest).also(entityManager::lockLatest).also(::complete).also { pullRequests.save(it) }
        })
        // 병합하는 동안 고친 제목과 본문으로 알리고 이슈를 닫는다
        pullRequest.title = saved.title
        pullRequest.body = saved.body
        try {
            processor.recordMerged(pullRequest, result.attempt.commits)
        } catch (e: Exception) {
            // 병합은 끝났다. 알림과 이슈 닫기까지 건너뛰지 않는다
            log.error("Failed to record the merged commits of {}", pullRequest.id, e)
        }
        publisher.publishEvent(PullRequestChangedActivity(pullRequest, EventType.PULL_REQUEST_STATE_CHANGED, State.OPEN.state, State.MERGED.state, accepter))
        events.addState(accepter, pullRequest, State.MERGED, chosen)
        issueCloser.closeReferenced(pullRequest, accepter)
        recheckRelated(toProject.id!!, listOf(requireNotNull(pullRequest.toBranch)) + moves.map { it.ref }, requireNotNull(accepter.id))
        return AcceptResult.MERGED
    }

    /** 요청을 닫는다. 받은 사람은 닫은 사람이다. 상태 변경 알림과 타임라인을 남긴다. 그사이 병합되었거나 닫혔으면 아무것도 하지 않고 `false`이다. */
    @Transactional
    fun close(pullRequest: PullRequest, actor: User): Boolean {
        mentions.prepare(pullRequest.body)
        entityManager.lockLatest(pullRequest)
        if (!pullRequest.open) return false
        val before = pullRequest.state ?: State.OPEN
        change(pullRequest, State.CLOSED, actor)
        record(pullRequest, before, State.CLOSED, actor)
        return true
    }

    /**
     * 닫힌 요청을 다시 연다. 병합됐거나 이미 열린 요청이면 `false`이다. 이전 승인은 해제하고(프로젝트가 끄지 않은 경우), 열고 나면 병합 검사를 다시 시작한다.
     */
    @Transactional
    fun reopen(pullRequest: PullRequest, actor: User): Boolean {
        mentions.prepare(pullRequest.body)
        entityManager.lockLatest(pullRequest)
        if (pullRequest.merged || pullRequest.open) return false
        val before = pullRequest.state ?: State.CLOSED
        change(pullRequest, State.OPEN, actor)
        // v1.6 `PullRequest.reopen`은 `PushedBranch.removeByPullRequestFrom`을 불러 보내는 쪽의 최근 푸시 브랜치 기록을 지운다.
        pushedBranches.findFirstByProjectIdAndName(requireNotNull(pullRequest.fromProject?.id), requireNotNull(pullRequest.fromBranch))?.let { pushedBranches.delete(it) }
        record(pullRequest, before, State.OPEN, actor)
        // 닫힌 사이에 바뀐 내용을 이전 승인으로 오인하지 않도록, 새 커밋이 들어왔을 때와 같이 승인을 해제한다(C183, v1.6은 다시 열어도 리뷰어를 두었다).
        if (pullRequest.toProject?.isDismissingStaleApprovals != false) {
            reviewService.dismissStaleApprovals(pullRequest)
            pullRequest.reviewers.clear()
        }
        val id = requireNotNull(pullRequest.id)
        val actorId = requireNotNull(actor.id)
        checks.check(id, actorId)
        return true
    }

    /**
     * 제목, 본문, 브랜치를 고친다. 이슈 언급 이벤트는 지우고 새 제목과 본문으로 다시 남긴다. 본문이 바뀌면 새로 멘션된 사용자에게 알린다(D-174). v1.6 `updateWith`는 브랜치가 바뀌어도 병합 검사를
     * 다시 하지 않아 충돌과 병합 가능 표시가 낡았다. 브랜치가 바뀌면 다시 열기처럼 병합 검사를 다시 시작한다(R-43-3).
     *
     * 병합된 요청의 브랜치는 무엇을 병합했는지의 기록이므로 바꾸려 하면 아무것도 고치지 않고 `false`이다(A-717). 제목과 본문은 고칠 수 있다.
     * `null`인 항목은 바꾸지 않는다. 잠근 뒤의 값으로 채우므로 그사이 다른 사람이 고친 값을 되돌리지 않는다.
     */
    @Transactional
    fun update(pullRequest: PullRequest, newTitle: String?, newBody: String?, newFromBranch: String?, newToBranch: String?, actor: User): Boolean {
        mentions.prepare(newBody, pullRequest.body)
        entityManager.lockLatest(pullRequest)
        val title = newTitle ?: pullRequest.title
        val body = newBody ?: pullRequest.body
        // 받는 브랜치마다 요구하는 승인이 다르고 보내는 브랜치마다 코드가 다르므로, 다른 브랜치로 받은 승인은 쓰지 않는다(A-713). 짧은 이름을 전체 이름으로 바꾼 것은 같은 브랜치이다
        fun changed(old: String?, new: String) = old.orEmpty().removePrefix("refs/heads/") != new.removePrefix("refs/heads/")
        // 병합된 요청의 이름은 적힌 모양까지 그대로 둔다
        if (pullRequest.merged && ((newFromBranch != null && changed(pullRequest.fromBranch, newFromBranch)) || (newToBranch != null && changed(pullRequest.toBranch, newToBranch)))) return false
        val fromBranch = newFromBranch?.takeUnless { pullRequest.merged } ?: pullRequest.fromBranch.orEmpty()
        val toBranch = newToBranch?.takeUnless { pullRequest.merged } ?: pullRequest.toBranch.orEmpty()
        val branchChanged = pullRequest.fromBranch.orEmpty() != fromBranch || pullRequest.toBranch.orEmpty() != toBranch
        if (changed(pullRequest.toBranch, toBranch) || changed(pullRequest.fromBranch, fromBranch)) {
            reviewService.dismissApprovalsForNewBranches(pullRequest)
            pullRequest.reviewers.clear()
        }
        val oldBody = pullRequest.body.orEmpty()
        service.deleteIssueEvents(pullRequest)
        pullRequest.toBranch = toBranch
        pullRequest.fromBranch = fromBranch
        pullRequest.title = title
        pullRequest.body = body
        pullRequest.updated = Date()
        pullRequests.save(pullRequest)
        service.addIssueEvents(pullRequest)
        if (oldBody != body.orEmpty()) publisher.publishEvent(PullRequestChangedActivity(pullRequest, EventType.PULL_REQUEST_BODY_CHANGED, oldBody, body.orEmpty(), actor))
        if (branchChanged) {
            val id = requireNotNull(pullRequest.id)
            val actorId = requireNotNull(actor.id)
            checks.check(id, actorId)
        }
        return true
    }

    /**
     * 병합된 요청의 보내는 브랜치를 지우고 마지막 커밋 번호를 요청에 남긴다. 지웠으면 `true`이다. 병합하지 않은 요청이거나 지울 수 없는 브랜치이면 아무것도 바꾸지 않는다.
     * 같은 저장소 안의 요청은 병합하기 전에도 받는 저장소에 머리 커밋이 있어 [PullRequestBranchService.canDelete]만으로는 걸러지지 않는다. v1.6은 지우지 못하면
     * `lastCommitId`를 비웠는데, 이미 지운 브랜치를 다시 지우면 되살릴 커밋을 잃으므로 그대로 둔다.
     */
    @Transactional
    fun deleteFromBranch(pullRequest: PullRequest): Boolean {
        if (!pullRequest.merged) return false
        pullRequest.lastCommitId = branches.delete(pullRequest) ?: return false
        pullRequests.save(pullRequest)
        return true
    }

    /** 지워진 보내는 브랜치를 마지막 커밋에서 되살린다. 되살렸으면 `true`이고, 브랜치가 그대로 있거나 마지막 커밋을 모르면 아무것도 하지 않는다. */
    @Transactional
    fun restoreFromBranch(pullRequest: PullRequest): Boolean {
        if (!branches.canRestore(pullRequest)) return false
        branches.restore(pullRequest)
        return true
    }

    private fun change(pullRequest: PullRequest, state: State, actor: User) {
        pullRequest.state = state
        pullRequest.received = Date()
        pullRequest.updated = pullRequest.received
        pullRequest.receiver = actor
        pullRequests.save(pullRequest)
    }

    private fun record(pullRequest: PullRequest, before: State, after: State, actor: User) {
        publisher.publishEvent(PullRequestChangedActivity(pullRequest, EventType.PULL_REQUEST_STATE_CHANGED, before.state, after.state, actor))
        events.addFromNotification(pullRequest, actor, EventType.PULL_REQUEST_STATE_CHANGED, before.state, after.state)
    }

    /**
     * 병합으로 [branches]가 바뀌었으므로 그 브랜치와 관련된 다른 요청의 병합 검사를 다시 한다 (v1.6 `RelatedPullRequestMergingActor`). Mercurial은 이름표로 병합해도 `default`의 끝이 함께
     * 움직일 수 있어 브랜치가 여럿일 수 있다.
     */
    private fun recheckRelated(projectId: Long, branches: List<String>, accepterId: Long) {
        val ids = branches.distinct().flatMap { pullRequests.findRelated(projectId, it) }.mapNotNull { it.id }.distinct()
        checks.checkAll("merging of pull requests related to ${branches.distinct().joinToString()}", ids, accepterId)
    }
}
