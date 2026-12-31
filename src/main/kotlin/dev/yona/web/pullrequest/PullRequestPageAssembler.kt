package dev.yona.web.pullrequest

import dev.yona.security.SessionPermissions
import dev.yona.access.AccessControl
import dev.yona.domain.comment.CodeCommentThread
import dev.yona.domain.comment.CommentThread
import dev.yona.domain.comment.CommentThreadRepository
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.PullRequestCommitState
import dev.yona.domain.enumeration.PullRequestReviewAction
import dev.yona.domain.enumeration.ThreadState
import dev.yona.domain.project.Project
import dev.yona.domain.pullrequest.MergeMethod
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestChangesService
import dev.yona.domain.pullrequest.PullRequestCommit
import dev.yona.domain.pullrequest.PullRequestCommitRepository
import dev.yona.domain.pullrequest.PullRequestEvent
import dev.yona.domain.pullrequest.PullRequestEventRepository
import dev.yona.domain.pullrequest.PullRequestEventService
import dev.yona.domain.pullrequest.acceptable
import dev.yona.domain.pullrequest.allowedMergeMethods
import dev.yona.domain.pullrequest.defaultMergeMethodOrFirst
import dev.yona.domain.pullrequest.acceptableIgnoringReview
import dev.yona.domain.pullrequest.countedApprovals
import dev.yona.domain.pullrequest.effectiveVerdict
import dev.yona.domain.pullrequest.latestReviews
import dev.yona.domain.pullrequest.blockingRulesets
import dev.yona.domain.pullrequest.requiredReviewerCount
import dev.yona.domain.pullrequest.reviewBlocked
import dev.yona.domain.pullrequest.closed
import dev.yona.domain.pullrequest.disabledAcceptMessage
import dev.yona.domain.pullrequest.merged
import dev.yona.domain.pullrequest.open
import dev.yona.domain.pullrequest.reviewed
import dev.yona.domain.user.User
import dev.yona.domain.user.UserDisplay
import dev.yona.domain.user.UserLookup
import dev.yona.domain.user.UserRepository
import dev.yona.security.AvatarService
import dev.yona.util.SiteUrls
import dev.yona.util.UrlPaths
import dev.yona.web.TemplateHelper
import dev.yona.web.code.CodePageAssembler
import dev.yona.web.project.RepositoryUrls
import jakarta.servlet.http.HttpServletRequest
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.util.HtmlUtils

/**
 * 풀 리퀘스트 보기와 변경 화면의 값을 만든다. v1.6 `app/views/git/partial_info`, `partial_state`, `partial_branch`, `partial_pull_request_event`,
 * `partial_reviewlist`의 값 계산에 해당한다.
 */
@Component
class PullRequestPageAssembler(
    private val accessControl: AccessControl,
    private val permissions: SessionPermissions,
    private val threads: CommentThreadRepository,
    private val commits: PullRequestCommitRepository,
    private val merger: dev.yona.domain.pullrequest.PullRequestMerger,
    private val eventRepository: PullRequestEventRepository,
    private val changes: PullRequestChangesService,
    private val reviewLinks: dev.yona.domain.comment.ReviewLinks,
    private val users: UserRepository,
    private val labelService: dev.yona.domain.issue.IssueLabelService,
    private val userLookup: UserLookup,
    private val avatars: AvatarService,
    private val teams: dev.yona.domain.team.TeamDirectory,
    private val reviewRequests: dev.yona.domain.pullrequest.PullRequestReviewRequestService,
    private val organizationViews: dev.yona.web.organization.OrganizationViewFactory,
    private val repositoryUrls: RepositoryUrls,
    private val messages: MessageSource,
    private val helper: TemplateHelper,
    private val siteUrls: SiteUrls,
    private val markdown: dev.yona.markdown.ProjectMarkdownRenderer,
    private val reviewRepository: dev.yona.domain.pullrequest.PullRequestReviewRepository,
    private val pendingReader: dev.yona.domain.comment.PendingReviewReader,
    private val signatureBadges: dev.yona.web.code.SignatureBadges,
    private val signatureCheck: dev.yona.domain.pullrequest.PullRequestSignatureCheck
) {

    fun baseUrl(pullRequest: PullRequest): String {
        val project = requireNotNull(pullRequest.toProject)
        return siteUrls.path("${UrlPaths.projectPath(project.owner, project.name)}/pullRequest/${pullRequest.number}")
    }

    /**
     * 변경 화면에서 커밋 하나를 골랐을 때 보이는 작성자 정보이다 (v1.6 `viewChanges`의 `commitInfo`).
     * 작성자 이메일로 사용자를 찾으면 사용자 아바타와 이름, 못 찾으면 이메일의 Gravatar와 커밋의 이름이다. Git 커밋의 이메일은 비어 있어도 이메일 분기이다.
     */
    fun commitInfo(commit: dev.yona.repository.CommitInfo): Map<String, Any?> {
        val author = userLookup.findByEmail(commit.authorEmail)
        return linkedMapOf(
            "known" to (author != null), "authorHref" to author?.let { siteUrls.path("/${it.loginId}") }, "authorName" to (author?.name ?: commit.authorName),
            "avatarUrl" to (author?.let { avatars.avatarUrl(it) } ?: avatars.gravatarUrl(commit.authorEmail, AVATAR_SIZE)),
            "ago" to helper.agoOrDateString(commit.authorDate), "agoTitle" to helper.dateString(commit.authorDate), "message" to commit.message,
            "signature" to signatureBadges.of(commit)
        )
    }

    /** 공통 머리 영역이다. [activeTab]은 `overview` 또는 `changes`이다. */
    fun header(pullRequest: PullRequest, viewer: User?, activeTab: String): PullRequestHeader {
        val project = requireNotNull(pullRequest.toProject)
        val base = baseUrl(pullRequest)
        val resource = dev.yona.access.ProjectResource(requireNotNull(pullRequest.id).toString(), dev.yona.domain.enumeration.ResourceType.PULL_REQUEST, project, authorId = pullRequest.contributor?.id)
        val canAccept = accessControl.isAllowed(viewer, resource, Operation.ACCEPT)
        val conflict = pullRequest.isConflict == true
        val stateName = (pullRequest.state ?: dev.yona.domain.enumeration.State.OPEN).state

        // 추가 항목(X-33, D-45): 승인은 GitHub처럼 항상 할 수 있고, 규칙이 켠 병합 조건만 병합을 막는다
        val openConversations = threads.countByPullRequestIdAndState(requireNotNull(pullRequest.id), ThreadState.OPEN).toInt()
        val unverified = signatureCheck.unverifiedCount(pullRequest)
        val reviewers = if (canAccept) {
            ReviewerArea(
                labelHtml = text("pullRequest.review.participants", pullRequest.countedApprovals),
                avatarsHtml = pullRequest.reviewers.filter { it.id != pullRequest.contributor?.id }.joinToString("") { avatarLink(it) },
                reviewUrl = if (pullRequest.open) "$base#review-form" else null,
                reviewButtonSuccess = !pullRequest.reviewed
            )
        } else null

        val accept = if (canAccept) {
            if (pullRequest.acceptable(openConversations, unverified)) mergeButton(pullRequest, project, "$base/accept", null)
            // 추가 항목(X-12, D-35 11번): 프로젝트 관리자와 사이트 관리자는 리뷰 조건에 막힌 요청도 병합할 수 있다
            else if (pullRequest.reviewBlocked(openConversations, unverified) && pullRequest.acceptableIgnoringReview && accessControl.canBypass(viewer, project, pullRequest.blockingRulesets(openConversations, unverified))) mergeButton(pullRequest, project, "$base/accept", text("pullRequest.review.bypass.note"))
            else {
                val (key, args) = pullRequest.disabledAcceptMessage(unverified)
                AcceptButton("$base/accept", false, text(key, *args))
            }
        } else null

        return PullRequestHeader(
            number = requireNotNull(pullRequest.number), title = pullRequest.title.orEmpty(), ago = helper.agoOrDateString(pullRequest.created), agoTitle = helper.dateString(pullRequest.created),
            badgeClass = if (conflict) "badge-issue-conflict" else "badge-issue-$stateName", badgeKey = if (conflict) "pullRequest.state.conflict" else "pullRequest.state.$stateName",
            reviewers = reviewers, accept = accept, overviewUrl = base, changesUrl = "$base/changes",
            openThreadCount = threads.countByPullRequestIdAndState(requireNotNull(pullRequest.id), ThreadState.OPEN), activeTab = activeTab
        )
    }

    /**
     * 개요 화면의 리뷰 영역이다(추가 개발 항목 X-12, `decisions.md` D-35). 리뷰어별 최신 판정 줄과 판정 폼으로 이루어진다.
     * 폼은 로그인한 사용자에게만 보이고, 승인과 변경 요청은 받아들일 권한이 있는 작성자 아닌 사람이 열린 요청에만 고를 수 있다.
     */
    fun reviewArea(pullRequest: PullRequest, viewer: User?, canAccept: Boolean, canEdit: Boolean = false): ReviewAreaView {
        val project = requireNotNull(pullRequest.toProject)
        val base = baseUrl(pullRequest)
        // 리뷰 요청이 대기 중인 사람은 최신 판정 줄 대신 "대기 중" 줄로 보인다(다시 요청하면 이전 판정이 가려진다, GitHub 방식)
        val pendingIds = pullRequest.reviewRequests.mapNotNull { it.id }.toSet()
        val canRequest = canEdit && pullRequest.open; val canCancelTeam = canRequest && reviewRequests.teamsVisibleTo(pullRequest, viewer)
        val pendingRows = pullRequest.reviewRequests.sortedBy { it.id }.map { user ->
            PendingReviewRow(user.loginId.orEmpty(), user.name.orEmpty(), siteUrls.path("/${user.loginId}"), avatars.avatarUrl(user), if (canRequest) "$base/reviewRequests/${user.loginId}/delete" else null)
        } + pullRequest.teamReviewRequests.sortedBy { it.path.lowercase() }.map { team ->
            val organization = requireNotNull(team.organization)
            PendingReviewRow(
                team.path, team.path, if (teams.visibleTo(organization, viewer)) siteUrls.path(UrlPaths.teamPath(organization.name, team.name)) else null, organizationViews.of(organization).logoUrl,
                if (canCancelTeam) "$base/teamReviewRequests/${team.id}/delete" else null
            )
        }
        val reviews = pullRequest.latestReviews.values.filter { it.authorId !in pendingIds }.sortedWith(compareBy({ it.createdDate }, { it.id }))
        val reviewers = users.findAllById(reviews.mapNotNull { it.authorId }).associateBy { it.id }
        // 프로젝트에 속하지 않은 사람도 공개 프로젝트에서는 의견을 남긴다. 그런 사람에게는 요청할 수 없다(I-286)
        val requestable = if (canRequest) reviewRequests.candidateIds(pullRequest, reviewers.values.toList()) else emptySet()
        val rows = reviews.map { review ->
            val reviewer = reviewers[review.authorId]
            val verdict = review.effectiveVerdict ?: dev.yona.domain.enumeration.ReviewVerdict.COMMENTED
            ReviewerRow(
                loginId = review.authorLoginId.orEmpty(), name = reviewer?.name ?: review.authorLoginId.orEmpty(), href = siteUrls.path("/${review.authorLoginId}"),
                avatarUrl = reviewer?.let { avatars.avatarUrl(it) } ?: dev.yona.security.AvatarService.DEFAULT_AVATAR_URL, verdict = verdict.name, dismissed = review.dismissedDate != null,
                dismissedReason = review.dismissedReason, systemDismissed = review.dismissedDate != null && review.dismissedByLoginId == null, branchesChanged = review.dismissedReason == dev.yona.domain.pullrequest.PullRequestReviewService.NEW_BRANCHES_REASON,
                dismissUrl = if (canAccept && review.dismissedDate == null && review.verdict != dev.yona.domain.enumeration.ReviewVerdict.COMMENTED) "$base/reviews/${review.id}/dismissals" else null,
                ago = helper.agoOrDateString(review.createdDate), agoTitle = helper.dateString(review.createdDate),
                rerequestUrl = if (review.authorId in requestable) "$base/reviewRequests" else null
            )
        }
        val pendingComments = if (viewer != null) pendingReader.count(pullRequest, viewer) else 0L
        val author = viewer != null && viewer.id == pullRequest.contributor?.id
        val options = if (viewer == null) emptyList() else buildList {
            add(dev.yona.domain.enumeration.ReviewVerdict.COMMENTED.name)
            if (canAccept && !author && pullRequest.open) { add(dev.yona.domain.enumeration.ReviewVerdict.APPROVED.name); add(dev.yona.domain.enumeration.ReviewVerdict.CHANGES_REQUESTED.name) }
        }
        return ReviewAreaView(
            rows = rows, formUrl = if (viewer != null) "$base/reviews" else null, verdictOptions = options,
            countText = if (pullRequest.requiredReviewerCount > 0) text("pullRequest.review.count", pullRequest.countedApprovals, pullRequest.requiredReviewerCount) else null,
            authorNote = pullRequest.requiredReviewerCount > 0 && pullRequest.reviewers.any { it.id == pullRequest.contributor?.id },
            pending = pendingRows, requestUrl = if (canRequest) "$base/reviewRequests" else null, candidatesUrl = if (canRequest) "$base/reviewRequestCandidates" else null,
            pendingCount = pendingComments, discardUrl = if (pendingComments > 0) "$base/pendingReview/discard" else null, changesUrl = "$base/changes", checkedCommitId = pullRequest.checkedCommitId
        )
    }

    fun contributor(pullRequest: PullRequest): ContributorView {
        val user = requireNotNull(pullRequest.contributor)
        return ContributorView(siteUrls.path("/${user.loginId}"), avatars.avatarUrl(user), user.name.orEmpty(), user.loginId.orEmpty())
    }

    fun branchInfo(pullRequest: PullRequest): BranchInfoView {
        val from = requireNotNull(pullRequest.fromProject)
        val to = requireNotNull(pullRequest.toProject)
        fun code(project: Project, branch: String) = siteUrls.path("${UrlPaths.projectPath(project.owner, project.name)}/code/${UrlPaths.routeSegment(branch)}")  // 역방향 라우트는 경로가 비면 끝에 `/`가 없다
        return BranchInfoView(
            siteUrls.path("/${from.owner}"), from.owner.orEmpty(), siteUrls.path(UrlPaths.projectPath(from.owner, from.name)), from.name.orEmpty(), code(from, pullRequest.fromBranch.orEmpty()),
            CodePageAssembler.branchItemName(pullRequest.fromBranch.orEmpty()),
            siteUrls.path("/${to.owner}"), to.owner.orEmpty(), siteUrls.path(UrlPaths.projectPath(to.owner, to.name)), to.name.orEmpty(), code(to, pullRequest.toBranch.orEmpty()),
            CodePageAssembler.branchItemName(pullRequest.toBranch.orEmpty())
        )
    }

    /**
     * 보내는 브랜치를 지우거나 되살릴 수 있는지 판단한다. 받는 프로젝트에서 요청을 고칠 수 있는 사람이거나, 요청을 보낸 사람이 자기 포크(보내는 프로젝트)의 구성원이고 그 코드를 볼 수 있는 경우이다.
     * 화면의 단추와 요청이 같은 규칙을 쓴다(I-544). v1.6은 앞쪽만 허용해, 받는 프로젝트의 구성원이 아닌 보낸 사람에게는 단추가 보이는데도 눌러 보면 403이었다(pullrequest-F5). 권한이 넓어지는 범위는 자기 포크의 브랜치로 한정된다.
     */
    fun mayManageFromBranch(pullRequest: PullRequest, user: User?): Boolean {
        if (user == null) return false
        val to = requireNotNull(pullRequest.toProject)
        val resource = dev.yona.access.ProjectResource(requireNotNull(pullRequest.id).toString(), dev.yona.domain.enumeration.ResourceType.PULL_REQUEST, to, authorId = pullRequest.contributor?.id)
        if (accessControl.isAllowed(user, resource, dev.yona.domain.enumeration.Operation.UPDATE)) return true
        val from = pullRequest.fromProject ?: return false
        return user.id == pullRequest.contributor?.id && (permissions.siteManager(user.id) || permissions.projectMember(user.id, from.id)) && !accessControl.isCodeHidden(user, from)
    }

    /** 상태 조각이다. [canDelete], [canRestore]는 병합된 요청의 보낸 브랜치 삭제, 복원 가능 여부이다. */
    fun state(pullRequest: PullRequest, viewer: User?, canDelete: Boolean, canRestore: Boolean, request: HttpServletRequest): PullRequestStateView {
        val base = baseUrl(pullRequest)
        val to = requireNotNull(pullRequest.toProject)
        val isContributor = viewer != null && viewer.id == pullRequest.contributor?.id
        if (pullRequest.isMerging == true) return PullRequestStateView("merging", null, null, null, null)
        if (pullRequest.merged) {
            val receiver = pullRequest.receiver
            val view = receiver?.let { ReceiverView(siteUrls.path("/${it.loginId}"), avatars.avatarUrl(it, RECEIVER_AVATAR), it.name.orEmpty(), it.loginId.orEmpty()) }
            val actions = if (isContributor && mayManageFromBranch(pullRequest, viewer)) {
                BranchActions(if (canDelete) "$base/deletefrombranch" else null, if (canRestore) "$base/restorefrombranch" else null, pullRequest.fromBranch.orEmpty())
            } else null
            return PullRequestStateView("merged", null, view, receiver?.let { text("pullRequest.merged.the.pullrequest", it.name, siteUrls.path("/${it.loginId}")) }, actions)
        }
        if (pullRequest.closed) return PullRequestStateView("none", null, null, null, null)
        if (pullRequest.isConflict == false) return PullRequestStateView("safe", null, null, null, null)
        val help = if (isContributor) {
            // v1.6는 인수를 거꾸로 넘겨 (프로젝트 번호, 사용자 번호) 구성원 여부를 봐 구성원이어도 로그인 ID가 주소에 들어가지 않았다(C122, R-43-1)
            val member = permissions.projectMember(viewer?.id, to.id)
            ConflictHelp(
                CodePageAssembler.branchItemName(pullRequest.fromBranch.orEmpty()), CodePageAssembler.branchItemName(pullRequest.toBranch.orEmpty()),
                repositoryUrls.urlFor(to, request, if (member) viewer?.loginId else null).orEmpty(), base
            )
        } else null
        return PullRequestStateView("conflict", help, null, null, null)
    }

    /** 타임라인이다. 새 풀 리퀘스트 이벤트처럼 화면에 나오지 않는 종류는 뺀다. */
    fun timeline(pullRequest: PullRequest): List<TimelineEvent> {
        val events = eventRepository.findByPullRequestIdOrderByCreatedAscIdAsc(requireNotNull(pullRequest.id))
        val context = timelineContext(pullRequest, events)
        return events.mapNotNull { event(pullRequest, it, context) }
    }

    /** 타임라인의 이벤트들이 가리키는 사용자, 리뷰, 커밋, 라벨이다. 이벤트마다 따로 조회하지 않도록 한 번에 읽어 둔다. */
    private class TimelineContext(
        val users: Map<String, User>, val avatarUrls: Map<Long, String>, val reviews: Map<Long, dev.yona.domain.pullrequest.PullRequestReview>, val commits: Map<Long, PullRequestCommit>,
        val authors: Map<String, User>, val labels: List<dev.yona.domain.issue.IssueLabel>
    )

    private fun timelineContext(pullRequest: PullRequest, events: List<PullRequestEvent>): TimelineContext {
        fun of(vararg types: EventType) = events.filter { it.eventType in types }
        val named = of(EventType.PULL_REQUEST_ASSIGNEE_CHANGED, EventType.PULL_REQUEST_REVIEW_REQUESTED, EventType.PULL_REQUEST_REVIEW_UNREQUESTED).flatMap { listOf(it.oldValue, it.newValue) } +
            of(EventType.PULL_REQUEST_REVIEW_DISMISSED).map { it.oldValue }
        val people = (events.map { it.senderLoginId } + named).filterNotNull().distinct().chunked(1000).flatMap { users.findByLoginIdIn(it) }
        val reviewIds = of(EventType.PULL_REQUEST_REVIEW_SUBMITTED, EventType.PULL_REQUEST_REVIEW_DISMISSED).mapNotNull { it.newValue?.toLongOrNull() }.distinct()
        val commitIds = of(EventType.PULL_REQUEST_COMMIT_CHANGED).flatMap { it.newValue.orEmpty().split(PullRequestEventService.DELIMITER) }.mapNotNull { it.toLongOrNull() }.distinct()
        val commitRows = commitIds.chunked(1000).flatMap { commits.findAllById(it) }
        val authors = userLookup.findAllByEmail(commitRows.map { it.authorEmail })
        return TimelineContext(
            people.associateBy { it.loginId.orEmpty() }, avatars.avatarUrls(people + authors.values), reviewIds.chunked(1000).flatMap { reviewRepository.findAllById(it) }.associateBy { requireNotNull(it.id) },
            commitRows.associateBy { requireNotNull(it.id) }, authors,
            if (of(EventType.PULL_REQUEST_LABEL_CHANGED).isEmpty()) emptyList() else labelService.labels(requireNotNull(pullRequest.toProject))
        )
    }

    private fun event(pullRequest: PullRequest, event: PullRequestEvent, context: TimelineContext): TimelineEvent? {
        fun userHtml(login: String?) = userHtml(login?.let { context.users[it] }, login, context)
        val user = userHtml(event.senderLoginId)
        val ago = helper.agoOrDateString(event.created)
        val agoTitle = helper.dateString(event.created)
        val id = requireNotNull(event.id)
        val to = requireNotNull(pullRequest.toProject)
        val new = event.newValue
        return when (event.eventType) {
            EventType.PULL_REQUEST_REVIEW_STATE_CHANGED ->
                if (new == PullRequestReviewAction.DONE.name) TimelineEvent(id, "changed", "pullRequest.review", text("notification.pullrequest.reviewed", user), ago, agoTitle, null, emptyList())
                else TimelineEvent(id, "changed", "pullRequest.unreview", text("notification.pullrequest.unreviewed", user), ago, agoTitle, null, emptyList())
            EventType.PULL_REQUEST_STATE_CHANGED ->
                if (new == "merged") {
                    val link = commitLink(to, pullRequest.mergedCommitIdTo.orEmpty())
                    TimelineEvent(id, new, "pullRequest.event.$new", text("pullRequest.event.message.$new" + (event.oldValue?.takeIf { it == "squash" || it == "rebase" }?.let { ".$it" } ?: ""), user, link), ago, agoTitle, null, emptyList())
                } else TimelineEvent(id, new.orEmpty(), "pullRequest.event.$new", text("pullRequest.event.message.$new", user), ago, agoTitle, null, emptyList())
            EventType.PULL_REQUEST_MERGED ->
                // 보낼 커밋이 이미 받는 브랜치에 있어 병합된 것이면 병합 커밋이 없으므로 그 커밋을 가리킨다. 충돌과 해결의 문구에는 커밋이 없다
                TimelineEvent(id, new.orEmpty(), "pullRequest.event.$new", text("pullRequest.event.message.$new", user, commitLink(to, (pullRequest.checkedCommitId ?: pullRequest.mergedCommitIdTo).orEmpty())), ago, agoTitle, null, emptyList())
            EventType.PULL_REQUEST_COMMIT_CHANGED -> {
                val compare = event.oldValue?.split(PullRequestEventService.DELIMITER)?.let { siteUrls.path("${UrlPaths.projectPath(to.owner, to.name)}/compare/${it[0]}..${it[1]}") }
                TimelineEvent(id, "changed", "pullRequest.event.commit", text("pullRequest.event.message.commit", user), ago, agoTitle, compare, commitsOf(pullRequest, event, context))
            }
            // 추가 항목 X-14(D-34): 담당자와 라벨 변경
            EventType.PULL_REQUEST_ASSIGNEE_CHANGED -> {
                val assigned = event.newValue
                val target = (assigned ?: event.oldValue)?.let { userHtml(it) }.orEmpty()
                TimelineEvent(id, "changed", "pullRequest.event.assignee", text(if (assigned != null) "pullRequest.event.message.assigned" else "pullRequest.event.message.unassigned", user, target), ago, agoTitle, null, emptyList())
            }
            EventType.PULL_REQUEST_LABEL_CHANGED -> {
                val adding = event.oldValue.isNullOrBlank() && !event.newValue.isNullOrBlank()
                val box = dev.yona.web.issue.LabelEventBoxes.render(if (adding) event.newValue else event.oldValue, context.labels)
                TimelineEvent(id, if (adding) "label-added" else "label-deleted", if (adding) "issue.event.label.added.title" else "issue.event.label.deleted.title", text(if (adding) "issue.event.label.added" else "issue.event.label.deleted", user, box), ago, agoTitle, null, emptyList())
            }
            // 추가 항목 X-27(D-37): 리뷰를 요청했거나 요청을 취소했다
            EventType.PULL_REQUEST_REVIEW_REQUESTED, EventType.PULL_REQUEST_REVIEW_UNREQUESTED -> {
                val requested = event.eventType == EventType.PULL_REQUEST_REVIEW_REQUESTED
                val name = if (requested) event.newValue else event.oldValue
                // 값에 `/`가 있으면 팀이다(X-44). 나중에 이름이 바뀌거나 지워질 수 있으므로 그때의 이름을 글자로만 보인다
                if (name != null && '/' in name) return TimelineEvent(id, "changed", "pullRequest.event.reviewRequest", text(if (requested) "pullRequest.event.message.teamReviewRequested" else "pullRequest.event.message.teamReviewUnrequested", user, HtmlUtils.htmlEscape(name)), ago, agoTitle, null, emptyList())
                val target = name?.let { userHtml(it) }.orEmpty()
                TimelineEvent(id, "changed", "pullRequest.event.reviewRequest", text(if (requested) "pullRequest.event.message.reviewRequested" else "pullRequest.event.message.reviewUnrequested", user, target), ago, agoTitle, null, emptyList())
            }
            // 추가 항목 X-12(D-35): 리뷰 판정을 제출했거나 해제했다
            EventType.PULL_REQUEST_REVIEW_SUBMITTED -> {
                val review = new?.toLongOrNull()?.let(context.reviews::get)
                val verdict = (event.oldValue ?: review?.verdict?.name).orEmpty().lowercase()
                TimelineEvent(
                    // 승인은 v1.6 리뷰 완료 이벤트와 같은 문구와 상태 이름을 쓴다(선생님 지시 2026-10-29). 다른 판정은 새 문구이다
                    id, "review-$verdict", if (verdict == "approved") "pullRequest.review" else "pullRequest.review.state.$verdict",
                    if (verdict == "approved") text("notification.pullrequest.reviewed", user) else text("pullRequest.event.message.review.$verdict", user), ago, agoTitle, null, emptyList(),
                    bodyHtml = review?.contents?.takeIf { it.isNotBlank() }?.let { markdown.render(it, to) }
                )
            }
            EventType.PULL_REQUEST_REVIEW_DISMISSED -> {
                val review = new?.toLongOrNull()?.let(context.reviews::get)
                val target = event.oldValue?.let { userHtml(it) }.orEmpty()
                val system = event.senderLoginId == null
                TimelineEvent(
                    id, "review-dismissed", "pullRequest.review.state.dismissed",
                    if (system) text(if (review?.dismissedReason == dev.yona.domain.pullrequest.PullRequestReviewService.NEW_BRANCHES_REASON) "pullRequest.event.message.review.dismissed.branches" else "pullRequest.event.message.review.dismissed.stale", target) else text("pullRequest.event.message.review.dismissed", user, target), ago, agoTitle, null, emptyList(),
                    bodyHtml = if (system) null else review?.dismissedReason?.takeIf { it.isNotBlank() }?.let { HtmlUtils.htmlEscape(it) }
                )
            }
            EventType.PULL_REQUEST_REVIEW_RULE_NOTICE ->
                TimelineEvent(id, "review-notice", "pullRequest.review.state.notice", text("pullRequest.review.rule.notice"), ago, agoTitle, null, emptyList())
            else -> null
        }
    }

    private fun commitLink(project: Project, commit: String): String =
        "<a class=\"link\" href=\"${siteUrls.path("${UrlPaths.projectPath(project.owner, project.name)}/commit/$commit")}\" title=\"${HtmlUtils.htmlEscape(text("code.showCommit"))}\">${commit.take(dev.yona.domain.vcs.VcsType.of(project.vcs)?.shortIdLength ?: SHORT_ID)}</a>"

    private fun commitsOf(pullRequest: PullRequest, event: PullRequestEvent, context: TimelineContext): List<TimelineCommit> {
        val to = requireNotNull(pullRequest.toProject)
        return event.newValue.orEmpty().split(PullRequestEventService.DELIMITER).mapNotNull { it.toLongOrNull()?.let(context.commits::get) }
            .sortedByDescending { it.created }.map { commit ->
                val author = commit.authorEmail?.let(context.authors::get)
                val message = commit.commitMessage.orEmpty()
                val short = message.split("\n")[0]
                val url = siteUrls.path("${UrlPaths.projectPath(to.owner, to.name)}/pullRequest/${pullRequest.number}/changes/${commit.commitId}")
                TimelineCommit(
                    commitUrl = url, shortId = commit.commitShortId.orEmpty(), outdated = commit.state == PullRequestCommitState.PRIOR,
                    authorHref = author?.let { siteUrls.path("/${it.loginId}") }, authorName = author?.name,
                    avatarUrl = author?.let { context.avatarUrls[it.id] } ?: avatars.gravatarUrl(commit.authorEmail, AVATAR_SIZE), authorEmail = commit.authorEmail.orEmpty(),
                    date = helper.agoOrDateString(commit.authorDate), dateTitle = helper.dateString(commit.authorDate), shortMessageHtml = HtmlUtils.htmlEscape(short),
                    hasMore = message.split("\n").dropLastWhile { it.isEmpty() }.size > 1, moreHtml = HtmlUtils.htmlEscape(message.replace(short + "\n", ""))
                )
            }
    }

    /** 변경 화면 오른쪽의 리뷰 카드이다. 스레드의 첫 댓글을 내용으로 쓴다. */
    fun cards(threadList: List<CommentThread>): List<PullRequestReviewCard> = threadList.map { thread ->
        val first = thread.reviewComments.minByOrNull { it.createdDate ?: java.util.Date(0) }
        val author = thread.authorLoginId?.let { users.findByLoginId(it) }
        PullRequestReviewCard(
            href = threadUrl(thread), state = (thread.state ?: ThreadState.OPEN).name.lowercase(), outdated = (thread as? CodeCommentThread)?.let { changes.isOutdated(it) } == true,
            content = first?.contents.orEmpty(), commentCount = (if (thread.reviewComments.size > 1) thread.reviewComments.size else 0), ago = helper.agoOrDateString(thread.createdDate),
            agoTitle = helper.dateString(thread.createdDate), avatarUrl = author?.let { avatars.avatarUrl(it) }.orEmpty(), authorName = thread.authorName
        )
    }

    /** 스레드가 보이는 화면 주소와 `#thread-번호`이다 (v1.6 `urlToCommentThread`). */
    fun threadUrl(thread: CommentThread): String = reviewLinks.thread(thread)

    /** 변경 내용의 커밋 선택 상자에 나올 현재 커밋 목록이다. */
    fun commitChoices(pullRequest: PullRequest): List<CommitChoice> {
        val to = requireNotNull(pullRequest.toProject)
        return commits.findByPullRequestId(requireNotNull(pullRequest.id)).filter { it.state == PullRequestCommitState.CURRENT }.map {
            CommitChoice(it.commitId.orEmpty(), it.commitShortId.orEmpty(), it.commitMessage.orEmpty().split("\n")[0], siteUrls.path("${UrlPaths.projectPath(to.owner, to.name)}/pullRequest/${pullRequest.number}/changes/${it.commitId}"))
        }
    }

    /**
     * 병합 단추와 방식 선택 목록이다(추가 개발 항목 X-28, `decisions.md` D-41). 프로젝트가 허용한 방식만 보이고, 지금 할 수 없는 방식은 이유와 함께 막는다.
     * 단추는 기본 방식을 쓰되 기본 방식을 할 수 없으면 할 수 있는 첫 방식을 쓰고, 하나도 할 수 없으면 막힌 단추이다.
     */
    private fun mergeButton(pullRequest: PullRequest, project: dev.yona.domain.project.Project, url: String, bypassNote: String?): AcceptButton {
        // 확인 칸에 미리 채울 기본 제목과 본문의 재료이다. 현재 커밋의 첫 줄을 최근 것이 앞이 되게 모은다
        val shorts = commits.findByPullRequestId(requireNotNull(pullRequest.id)).filter { it.state == PullRequestCommitState.CURRENT }
            .sortedByDescending { it.authorDate }.map { it.commitMessage.orEmpty().lineSequence().firstOrNull().orEmpty() }
        if (merger.targetMissing(pullRequest)) return AcceptButton(url, false, text("pullRequest.merge.target.missing"), bypassNote)
        val mergeCommitBlocked = merger.mergeCommitBlocked(pullRequest)
        val options = pullRequest.allowedMergeMethods().sortedBy { it.ordinal }.map { method ->
            val (defaultTitle, defaultMessage) = merger.defaults(pullRequest, method, shorts)
            val reason = when {
                method == MergeMethod.REBASE && pullRequest.rebaseBlocked != null -> text("pullRequest.merge.rebase.${pullRequest.rebaseBlocked}")
                method == MergeMethod.MERGE && mergeCommitBlocked -> text("pullRequest.merge.merge.topic")
                else -> null
            }
            MergeMethodOption(
                method.code, text("project.merge.${method.code}"), reason == null, reason,
                if (method == MergeMethod.MERGE) text("pullRequest.merge") else text("project.merge.${method.code}"), text("pullRequest.merge.desc.${method.code}"), defaultTitle, defaultMessage
            )
        }
        val default = pullRequest.defaultMergeMethodOrFirst().code
        if (options.isEmpty()) return AcceptButton(url, false, text("pullRequest.not.acceptable.because.no.merge.method"), bypassNote)
        val chosen = options.firstOrNull { it.code == default && it.available } ?: options.firstOrNull { it.available }
            ?: return AcceptButton(url, false, options.firstNotNullOfOrNull { it.reason }, bypassNote, methods = options, defaultMethod = default)
        val label = if (chosen.code == MergeMethod.MERGE.code) text("pullRequest.merge") else chosen.label
        return AcceptButton(if (chosen.code == default) url else "$url?method=${chosen.code}", true, null, bypassNote, label, options, chosen.code)
    }

    /** 화면에 직접 쓰는 아바타 이미지의 주소이다. 이 서버의 이미지에는 하위 경로 접두어를 붙이고 외부(Gravatar) 주소는 그대로 둔다. */
    private fun avatarSrc(url: String): String = if (url.startsWith("/")) siteUrls.path(url) else url

    private fun avatarLink(user: User): String =
        "<a href=\"${siteUrls.path("/${user.loginId}")}\" class=\"usf-group\" data-bs-toggle=\"tooltip\" data-bs-placement=\"top\" title=\"${HtmlUtils.htmlEscape(user.name.orEmpty())}\">" +
            "<img src=\"${avatarSrc(avatars.avatarUrl(user))}\" class=\"avatar-wrap small\"></a>"

    private fun userHtml(user: User?, loginId: String?, context: TimelineContext): String {
        if (user == null) return "Anonymous"
        val id = HtmlUtils.htmlEscape(loginId.orEmpty())
        val href = siteUrls.path("/$loginId")
        val name = HtmlUtils.htmlEscape(UserDisplay.of(user, LocaleContextHolder.getLocale().toLanguageTag()))
        return "<a href=\"$href\" class=\"usf-group\" data-bs-toggle=\"tooltip\" data-bs-placement=\"top\" title=\"$id\"><img src=\"${avatarSrc(context.avatarUrls[user.id].orEmpty())}\" class=\"avatar-wrap small\"></a>" +
            "\n        <a href=\"$href\" class=\"usf-group\" data-bs-toggle=\"tooltip\" data-bs-placement=\"top\" title=\"$id\">\n            <strong>$name</strong>\n        </a>"
    }

    private fun text(key: String, vararg args: Any?): String = messages.getMessage(key, args.map { it ?: "null" }.toTypedArray(), key, LocaleContextHolder.getLocale()).orEmpty()

    private companion object {
        const val SHORT_ID = 7
        const val AVATAR_SIZE = 32
        const val RECEIVER_AVATAR = 64
    }
}
