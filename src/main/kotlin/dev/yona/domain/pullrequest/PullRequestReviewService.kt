package dev.yona.domain.pullrequest

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ReviewVerdict
import dev.yona.domain.enumeration.State
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/** 리뷰 판정 제출 결과이다. */
enum class ReviewResult {
    /** 저장했다 */
    SUBMITTED,

    /** 작성자는 자기 풀 리퀘스트를 승인하거나 변경을 요청할 수 없다 */
    AUTHOR_NOT_ALLOWED,

    /** 승인과 변경 요청은 열린 풀 리퀘스트에만 할 수 있다 */
    NOT_OPEN,

    /** 댓글과 변경 요청은 본문이 필요하다 */
    BODY_REQUIRED,

    /** 보내는 브랜치에 리뷰어가 보지 않았을 수 있는 새 커밋이 있어 판정을 저장하지 않았다(A-714) */
    SOURCE_CHANGED
}

/** 리뷰 해제 결과이다. */
enum class DismissResult { DISMISSED, NOT_FOUND, ALREADY_DISMISSED, MESSAGE_REQUIRED }

/**
 * 풀 리퀘스트 리뷰 판정을 제출하고 해제한다. v1.6 `ReviewApp.review`, `unreview`(`app/controllers/ReviewApp.java`)의 "리뷰 완료와 취소"를
 * GitHub 방식의 리뷰(Comment, Approve, Request changes) 하나로 합쳤다(추가 개발 항목 X-12, `decisions.md` D-35). 권한 확인은 호출하는 쪽이 한다.
 */
@Service
class PullRequestReviewService(
    private val mentions: dev.yona.domain.notification.MentionService,
    private val pullRequests: PullRequestRepository,
    private val reviews: PullRequestReviewRepository,
    private val users: UserRepository,
    private val events: PullRequestEventService,
    private val publisher: org.springframework.context.ApplicationEventPublisher,
    private val reviewRequests: PullRequestReviewRequestService,
    private val pendingReader: dev.yona.domain.comment.PendingReviewReader,
    private val pendingReview: dev.yona.domain.comment.PendingReviewService,
    private val merger: PullRequestMerger,
    // 병합 검사가 이 서비스로 승인을 해제하므로 서로를 바로 주입할 수 없다
    private val checks: org.springframework.beans.factory.ObjectProvider<PullRequestCheckRunner>,
    private val entityManager: jakarta.persistence.EntityManager
) {

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    companion object {
        /** 새 커밋으로 시스템이 승인을 해제할 때 쓰는 사유이다. 화면은 해제한 사람이 없으면 이 값 대신 현지화한 문구를 보인다. */
        const val STALE_REASON = "New commits were pushed"

        /** 보내거나 받는 브랜치가 바뀌어 시스템이 해제한 사유이다. 화면은 이 값이면 사용자 언어의 문구로 바꿔 보인다. */
        const val NEW_BRANCHES_REASON = "The branches of the pull request were changed"
    }

    /**
     * 리뷰 판정을 제출한다(추가 개발 항목 X-12, `decisions.md` D-35). 권한 확인은 호출하는 쪽이 한다.
     * 작성자는 승인과 변경 요청을 할 수 없고(댓글은 가능), 승인과 변경 요청은 열린 요청에만 하며, 댓글과 변경 요청은 본문이 필요하다.
     * 저장하면 리뷰어별 최신 판정에 맞게 승인 집합(`pull_request_reviewers`)을 고치고 타임라인 이벤트를 남긴다.
     *
     * 새 커밋의 승인을 해제하는 병합 검사와 엇갈리지 않게 요청의 행을 잠그고 다시 읽는다. 새 커밋이 오면 승인을 해제하는 프로젝트에서는 [pullRequest]를 읽은 뒤에 새 커밋의
     * 검사가 끝났거나 아직 검사하지 않은 커밋이 있으면 승인을 저장하지 않는다(A-714). 검사하지 않은 커밋이 있으면 검사를 시작하므로, 끝난 뒤에 다시 승인할 수 있다.
     *
     * @param seenCommitId 리뷰어가 화면에서 본 커밋([PullRequest.checkedCommitId])이다. 지금 검사한 커밋과 다르면 승인과 변경 요청을 저장하지 않고 [ReviewResult.SOURCE_CHANGED]이다. 비어 있으면 견주지
     *   않는다. 의견([ReviewVerdict.COMMENTED])은 코드에 대한 판정이 아니므로 견주지 않는다
     */
    @Transactional
    fun submit(pullRequest: PullRequest, reviewer: User, verdict: ReviewVerdict, contents: String?, seenCommitId: String? = null): ReviewResult {
        val seen = pullRequest.checkedCommitId
        mentions.prepare(contents)
        lockLatest(pullRequest)
        val author = pullRequest.contributor?.id == reviewer.id
        if (author && verdict != ReviewVerdict.COMMENTED) return ReviewResult.AUTHOR_NOT_ALLOWED
        if (verdict != ReviewVerdict.COMMENTED && pullRequest.state != State.OPEN) return ReviewResult.NOT_OPEN
        // 임시 저장 리뷰(X-26, D-38)의 줄 댓글이 하나라도 있으면 요약 본문 없이도 제출할 수 있다
        if (verdict != ReviewVerdict.APPROVED && contents.isNullOrBlank() && pendingReader.count(pullRequest, reviewer) == 0L) return ReviewResult.BODY_REQUIRED
        if (verdict != ReviewVerdict.COMMENTED && !seenCommitId.isNullOrBlank() && seenCommitId != pullRequest.checkedCommitId) return ReviewResult.SOURCE_CHANGED
        if (verdict == ReviewVerdict.APPROVED && sourceChanged(pullRequest, seen, reviewer)) return ReviewResult.SOURCE_CHANGED
        val review = reviews.save(
            PullRequestReview(
                pullRequest = pullRequest, authorId = reviewer.id, authorLoginId = reviewer.loginId, verdict = verdict,
                contents = contents?.takeIf { it.isNotBlank() }, createdDate = Date()
            )
        )
        pullRequest.reviewHistory.add(review)
        // 내 임시 줄 댓글을 함께 공개한다. 알림은 줄 댓글마다가 아니라 아래의 리뷰 알림 하나로 묶어 보낸다
        val publishedComments = pendingReview.publish(pullRequest, reviewer)
        // 리뷰를 제출하면 그 사람의 대기 중인 리뷰 요청은 말없이 지운다(추가 개발 항목 X-27, D-37)
        reviewRequests.fulfil(pullRequest, reviewer)
        syncApprovers(pullRequest)
        events.addReviewSubmitted(reviewer, pullRequest, review)
        // 알림과 웹훅은 구독자와 작성자에게 알린다(이전 값은 판정 이름, 새 값은 본문)
        publisher.publishEvent(PullRequestChangedActivity(pullRequest, EventType.PULL_REQUEST_REVIEW_SUBMITTED, verdict.name, review.contents, reviewer, publishedComments))
        return ReviewResult.SUBMITTED
    }

    /**
     * 리뷰를 해제한다. 해제한 리뷰는 댓글로 본다. 사유가 필요하고 다른 풀 리퀘스트의 리뷰나 이미 해제한 리뷰는 해제할 수 없다.
     * 권한(쓰기 권한자)은 호출하는 쪽이 확인한다.
     */
    @Transactional
    fun dismiss(pullRequest: PullRequest, review: PullRequestReview, actor: User, message: String?): DismissResult {
        if (review.pullRequest?.id != pullRequest.id) return DismissResult.NOT_FOUND
        lockLatest(pullRequest)
        if (review.dismissedDate != null) return DismissResult.ALREADY_DISMISSED
        if (message.isNullOrBlank()) return DismissResult.MESSAGE_REQUIRED
        review.dismissedDate = Date(); review.dismissedByLoginId = actor.loginId; review.dismissedReason = message
        reviews.save(review)
        syncApprovers(pullRequest)
        events.addReviewDismissed(actor, pullRequest, review)
        // 이전 값은 해제된 리뷰어의 로그인 ID, 새 값은 사유이다. 해제된 리뷰어도 알림을 받는다. 새 커밋으로 인한 시스템 해제는 알리지 않는다
        publisher.publishEvent(PullRequestChangedActivity(pullRequest, EventType.PULL_REQUEST_REVIEW_DISMISSED, review.authorLoginId, message, actor))
        return DismissResult.DISMISSED
    }

    /**
     * 새 커밋이 올라와 현재 승인을 모두 해제한다(프로젝트 설정 `isDismissingStaleApprovals`가 켜진 경우 호출한다). 해제한 사람은 비우고 사유는 [STALE_REASON]이다.
     * 변경 요청과 댓글은 해제하지 않는다. 해제한 승인 수를 돌려준다.
     */
    @Transactional
    fun dismissStaleApprovals(pullRequest: PullRequest): Int = dismissApprovals(pullRequest, STALE_REASON)

    /**
     * 보내거나 받는 브랜치가 바뀌어 현재 승인을 모두 해제한다(A-713). 새 커밋과 달리 프로젝트 설정과 상관없이 해제한다. 해제한 사람은 비우고 사유는 [NEW_BRANCHES_REASON]이다.
     * 변경 요청과 댓글은 해제하지 않는다. 해제한 승인 수를 돌려준다.
     */
    @Transactional
    fun dismissApprovalsForNewBranches(pullRequest: PullRequest): Int = dismissApprovals(pullRequest, NEW_BRANCHES_REASON)

    /** 요청의 행을 잠그고 다시 읽는다. 앞서 읽어 둔 리뷰도 다시 읽어, 그사이 해제된 승인을 되살리지 않는다. */
    private fun lockLatest(pullRequest: PullRequest) {
        if (!entityManager.contains(pullRequest)) return
        entityManager.lockLatest(pullRequest)
        pullRequest.reviewHistory.forEach(entityManager::refresh)
    }

    /** 잠그기 전에 본 검사 기록이 [seen]인 리뷰어가 보지 않았을 수 있는 커밋이 있는지이다. 검사하지 않은 커밋이 있으면 검사를 시작한다. */
    private fun sourceChanged(pullRequest: PullRequest, seen: String?, reviewer: User): Boolean {
        if (pullRequest.toProject?.isDismissingStaleApprovals == false) return false
        val checked = pullRequest.checkedCommitId
        if (seen != null && seen != checked) return true
        // 검사 기록이 없으면 첫 검사가 승인을 해제할지 정한다
        if (checked == null) return false
        val tip = try {
            merger.sourceTip(pullRequest)
        } catch (e: Exception) {
            log.warn("Failed to read the source branch of {}", pullRequest.id, e)
            null
        }
        if (tip == null || tip == checked) return false
        val id = requireNotNull(pullRequest.id)
        if (!checks.getObject().isPending(id)) checks.getObject().check(id, requireNotNull(reviewer.id))
        return true
    }

    private fun dismissApprovals(pullRequest: PullRequest, reason: String): Int {
        val approvals = pullRequest.latestReviews.values.filter { it.effectiveVerdict == ReviewVerdict.APPROVED }
        approvals.forEach {
            it.dismissedDate = Date(); it.dismissedByLoginId = null; it.dismissedReason = reason
            reviews.save(it)
            events.addReviewDismissed(null, pullRequest, it)
        }
        if (approvals.isNotEmpty()) syncApprovers(pullRequest)
        return approvals.size
    }

    /**
     * 승인 집합을 리뷰어별 최신 판정에 맞춘다. 판정 이력이 있는 리뷰어만 다루며(보정 전의 옛 행은 건드리지 않는다) 작성자는 넣지 않는다.
     */
    private fun syncApprovers(pullRequest: PullRequest) {
        val latest = pullRequest.latestReviews
        val approverIds = latest.filterValues { it.effectiveVerdict == ReviewVerdict.APPROVED }.keys.filterNotNull().filter { it != pullRequest.contributor?.id }.toSet()
        pullRequest.reviewers.removeAll { it.id != null && latest.containsKey(it.id) && it.id !in approverIds }
        approverIds.filter { id -> pullRequest.reviewers.none { it.id == id } }.forEach { id -> users.findById(id).ifPresent { pullRequest.reviewers.add(it) } }
        pullRequests.save(pullRequest)
    }
}
