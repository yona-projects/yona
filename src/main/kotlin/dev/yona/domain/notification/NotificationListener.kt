package dev.yona.domain.notification

import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostingCommentActivity
import dev.yona.domain.board.PostingCreatedActivity
import dev.yona.domain.board.PostingDeletedActivity
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.board.PostingUpdatedActivity
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.RequestState
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueChangedActivity
import dev.yona.domain.issue.IssueCommentActivity
import dev.yona.domain.issue.IssueCreatedActivity
import dev.yona.domain.issue.IssueDeletedActivity
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.comment.CodeCommentThread
import dev.yona.domain.comment.NonRangedCodeCommentThread
import dev.yona.domain.comment.ReviewCommentedActivity
import dev.yona.domain.comment.ReviewThreadStateActivity
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestChangedActivity
import dev.yona.domain.pullrequest.PullRequestCommitRepository
import dev.yona.domain.pullrequest.PullRequestCreatedActivity
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/**
 * 애플리케이션 활동(D-14)을 받아 알림 이벤트를 만든다. v1.6 `NotificationEvent`의 `after…` 메서드들이 하던 일이다. 활동을 일으킨 요청과 같은
 * 스레드, 같은 트랜잭션에서 실행한다(v1.6도 요청 안에서 이벤트를 저장하고 메일은 스케줄러가 나중에 보낸다).
 *
 * 제목은 새 글이면 `[프로젝트] 제목 (번호)`, 답이나 변경이면 앞에 `Re: `를 붙인다. 이슈 번호에는 `#`이 붙는다. 웹훅은 `WebhookListener`가 같은 활동을 받아 따로 보낸다.
 */
@Component
class NotificationListener(
    private val events: NotificationEvents,
    private val receivers: NotificationReceivers,
    private val issues: IssueRepository,
    private val postings: PostingRepository,
    private val users: UserRepository,
    private val watches: dev.yona.domain.misc.WatchRepository,
    private val unwatches: dev.yona.domain.misc.UnwatchRepository,
    private val pullRequestCommits: PullRequestCommitRepository,
    private val messages: org.springframework.context.MessageSource,
    private val siteUrls: dev.yona.util.SiteUrls,
    private val history: dev.yona.repository.CommitHistoryService,
    private val mentionService: MentionService,
    private val teams: dev.yona.domain.team.TeamDirectory,
    private val reviewCommentRepository: dev.yona.domain.comment.ReviewCommentRepository,
    private val membership: dev.yona.access.MembershipReader
) {

    // --- 이슈 ---

    @EventListener
    fun onIssueCreated(activity: IssueCreatedActivity) {
        val issue = activity.issue
        events.add(issueNote(activity.actor, issue, EventType.NEW_ISSUE, newTitle(issue), null, issue.body, receivers.forNewIssue(issue, activity.actor)))
    }

    @EventListener
    fun onIssueChanged(activity: IssueChangedActivity) {
        val issue = activity.issue
        val actor = activity.actor ?: return
        val title = replyTitle(issue)
        fun note(receivers: Collection<User>) = issueNote(actor, issue, activity.type, title, activity.oldValue, activity.newValue, receivers)
        when (activity.type) {
            EventType.ISSUE_STATE_CHANGED, EventType.ISSUE_MILESTONE_CHANGED -> events.add(note(receivers.mandatoryForIssue(issue, activity.type, actor)))
            EventType.ISSUE_ASSIGNEE_CHANGED -> events.add(note(receivers.forAssigneeChanged(issue, activity.oldValue, actor)))
            EventType.ISSUE_BODY_CHANGED -> events.add(note(receivers.forBodyChanged(issue, events.mergedOldValue(ResourceType.ISSUE_POST, requireNotNull(issue.id).toString(), activity.type, actor, activity.oldValue).orEmpty(), actor)))
            EventType.ISSUE_MOVED -> events.add(note(activity.receivers.orEmpty()))
            EventType.ISSUE_SHARER_CHANGED -> {
                // 초안은 작성자만 보므로 공유자에게 제목을 알리지 않는다. 더할 때는 읽기 권한으로 걸러지지만 뺄 때는 거르지 않는다(A-711)
                if (issue.isDraft == true) return
                val sharer = (activity.newValue?.takeIf { it.isNotBlank() } ?: activity.oldValue)?.let { users.findByLoginIdIgnoreCase(it) }
                events.addWithoutSkip(note(listOfNotNull(sharer)))
            }
            // 라벨 변경은 받는 사람이 없어 저장하지 않는다(v1.6 `receivers = null`).
            EventType.ISSUE_LABEL_CHANGED -> events.addWithoutSkip(note(emptyList()))
            else -> Unit
        }
    }

    @EventListener
    fun onIssueDeleted(activity: IssueDeletedActivity) {
        val issue = issues.findByProjectIdAndNumber(activity.projectId, activity.issueNumber)
        val project = issue?.project ?: return
        val title = "[${project.name}] ${activity.title} (#${activity.issueNumber})"
        events.add(
            NewNotification(activity.actor, ResourceType.PROJECT, activity.projectId.toString(), EventType.RESOURCE_DELETED, title, activity.body, activity.actor.loginId, receivers.forDeletedIssue(issue, activity.actor))
        )
    }

    @EventListener
    fun onIssueComment(activity: IssueCommentActivity) {
        val comment = activity.comment
        val issue = comment.issue ?: return
        val type = if (activity.created) EventType.NEW_COMMENT else EventType.COMMENT_UPDATED
        events.add(
            NewNotification(
                activity.actor, ResourceType.ISSUE_COMMENT, requireNotNull(comment.id).toString(), type, replyTitle(issue), activity.previousContents, comment.contents,
                receivers.forIssueComment(issue, comment.authorId, comment.contents.orEmpty(), comment.parentComment, type, activity.actor).let { all ->
                    if (activity.mentionedSince == null) all else onlyCalled(all, ResourceType.ISSUE_COMMENT, requireNotNull(comment.id).toString(), type, activity.actor, activity.mentionedSince, comment.contents)
                }
            )
        )
    }

    // --- 글 ---

    @EventListener
    fun onPostingCreated(activity: PostingCreatedActivity) {
        val posting = activity.posting
        events.add(postingNote(activity.actor, posting, EventType.NEW_POSTING, null, posting.body, receivers.forPosting(posting, activity.actor)))
    }

    @EventListener
    fun onPostingUpdated(activity: PostingUpdatedActivity) {
        val posting = activity.posting
        val id = requireNotNull(posting.id).toString()
        val before = events.mergedOldValue(ResourceType.BOARD_POST, id, EventType.POSTING_BODY_CHANGED, activity.actor, activity.oldBody)
        val all = receivers.forPostingBodyChanged(posting, before.orEmpty(), activity.actor)
        val chosen = if (!activity.mentionedOnly) all else {
            onlyCalled(all, ResourceType.BOARD_POST, id, EventType.POSTING_BODY_CHANGED, activity.actor, before, posting.body)
        }
        events.add(postingNote(activity.actor, posting, EventType.POSTING_BODY_CHANGED, activity.oldBody, posting.body, chosen))
    }

    /** [all] 가운데 [before]에서 [after]로 고치며 새로 부른 사람만 남긴다. 모두에게 알린 앞의 수정과 합쳐지면 그 알림을 받기로 한 사람도 남긴다. */
    private fun onlyCalled(all: Collection<User>, resource: ResourceType, id: String, type: EventType, actor: User, before: String?, after: String?): List<User> {
        val kept = events.mergedReceivers(resource, id, type, actor).mapTo(HashSet()) { it.id }
        val called = receivers.newlyMentioned(before, after, actor).mapTo(HashSet()) { it.id }
        return all.filter { it.id in kept || it.id in called }
    }

    @EventListener
    fun onPostingDeleted(activity: PostingDeletedActivity) {
        val posting = postings.findByProjectIdAndNumber(activity.projectId, activity.number) ?: return
        val project = posting.project ?: return
        events.add(
            NewNotification(
                activity.actor, ResourceType.PROJECT, activity.projectId.toString(), EventType.RESOURCE_DELETED, "[${project.name}] ${activity.title} (${activity.number})",
                activity.body, activity.actor.loginId, receivers.forPosting(posting, activity.actor)
            )
        )
    }

    @EventListener
    fun onPostingComment(activity: PostingCommentActivity) {
        val comment = activity.comment
        val posting = comment.posting ?: return
        val type = if (activity.created) EventType.NEW_COMMENT else EventType.COMMENT_UPDATED
        events.add(
            NewNotification(
                activity.actor, ResourceType.NONISSUE_COMMENT, requireNotNull(comment.id).toString(), type, "Re: ${postingTitle(posting)}", activity.previousContents, comment.contents,
                receivers.forPostingComment(posting, comment.authorId, comment.contents.orEmpty(), comment.parentComment, type, activity.actor).let { all ->
                    if (activity.mentionedSince == null) all else onlyCalled(all, ResourceType.NONISSUE_COMMENT, requireNotNull(comment.id).toString(), type, activity.actor, activity.mentionedSince, comment.contents)
                }
            )
        )
    }

    // --- 프로젝트 ---

    @EventListener
    fun onCommitsPushed(activity: CommitsPushedActivity) {
        val project = activity.project
        val locale = java.util.Locale.getDefault()
        val title = if (activity.refNames.size == 1) {
            messages.getMessage("notification.pushed.commits.to", arrayOf<Any>(project.name.orEmpty(), activity.commits.size, activity.refNames[0]), locale)
        } else {
            messages.getMessage("notification.pushed.commits", arrayOf<Any>(project.name.orEmpty(), activity.commits.size), locale)
        }
        events.add(
            NewNotification(
                activity.sender, ResourceType.PROJECT, requireNotNull(project.id).toString(), EventType.NEW_COMMIT, title, null, newCommitsMessage(activity),
                receivers.forProjectCommits(project, EventType.NEW_COMMIT, activity.sender)
            )
        )
    }

    /** 새 커밋 알림의 본문이다. 커밋 목록(코드 블록)과 푸시한 브랜치 링크 목록이다 (v1.6 `newCommitsMessage`). */
    private fun newCommitsMessage(activity: CommitsPushedActivity): String {
        val locale = java.util.Locale.getDefault()
        val builder = StringBuilder()
        if (activity.commits.isNotEmpty()) {
            builder.append("### ").append(messages.getMessage("notification.pushed.newcommits", null, locale)).append("\n```\n")
            activity.commits.forEach { builder.append(it.shortId).append(' ').append(it.shortMessage).append('\n') }
            builder.append("```\n\n")
        }
        if (activity.refNames.isNotEmpty()) {
            builder.append("### ").append(messages.getMessage("notification.pushed.branches", null, locale)).append('\n')
            val project = activity.project
            activity.refNames.forEach { ref ->
                builder.append('[').append(ref).append("](").append(siteUrls.path("${dev.yona.util.UrlPaths.projectPath(project.owner, project.name)}/commits/${dev.yona.util.UrlPaths.routeSegment(ref)}/")).append(")\n")
            }
        }
        return builder.toString()
    }

    // --- 코드 리뷰 ---

    /**
     * 코드 리뷰 댓글 알림이다. 풀 리퀘스트의 댓글은 본문에서 멘션된 사용자와 풀 리퀘스트 수신자(구독자, 본문의 멘션)가, 커밋의 댓글은 커밋 구독자와 댓글에서 멘션된
     * 사용자가 받는다. 댓글 작성자는 뺀다 (v1.6 `forNewComment`, `forNewCommitComment`).
     */
    @EventListener
    fun onReviewCommented(activity: ReviewCommentedActivity) {
        val comment = activity.comment
        val pullRequest = activity.pullRequest
        val receivers = LinkedHashMap<Long, User>()
        fun add(list: Collection<User>) = list.forEach { u -> u.id?.let { receivers.putIfAbsent(it, u) } }
        add(mentionService.mentionedUsers(comment.contents.orEmpty()))
        val title: String
        if (pullRequest != null) {
            title = "Re: " + pullRequestTitle(pullRequest)
            add(this.receivers.forPullRequest(pullRequest, activity.actor))
        } else {
            val project = requireNotNull(comment.thread?.project)
            val commit = requireNotNull(history.commit(project, requireNotNull(activity.commitId)))
            title = "Re: [${project.name}] ${commit.shortMessage} (${commit.shortId})"
            add(this.receivers.commitWatchers(project, commit.id, commit.authorEmail, true))
        }
        // 댓글을 쓴 사람은 받지 않는다.
        receivers.remove(comment.authorId ?: activity.actor.id)
        events.add(NewNotification(activity.actor, ResourceType.REVIEW_COMMENT, requireNotNull(comment.id).toString(), EventType.NEW_REVIEW_COMMENT, title, null, comment.contents, receivers.values))
    }

    /**
     * Subversion 커밋에 코멘트를 달았을 때의 알림이다. 커밋 작성자, 이 커밋에 코멘트를 단 사용자, 프로젝트와 커밋 구독자, 본문에서 멘션된 사용자가
     * 받고 작성자는 뺀다 (v1.6 `forNewSVNCommitComment`).
     */
    @EventListener
    fun onCommitCommented(activity: dev.yona.domain.comment.CommitCommentedActivity) {
        val comment = activity.comment
        val project = requireNotNull(comment.project)
        val commit = requireNotNull(history.commit(project, requireNotNull(comment.commitId)))
        val watchers = LinkedHashMap<Long, User>()
        (this.receivers.svnCommitWatchers(project, requireNotNull(comment.commitId), commit.authorName, true) + mentionService.mentionedUsers(comment.contents.orEmpty()))
            .forEach { u -> u.id?.let { watchers.putIfAbsent(it, u) } }
        watchers.remove(activity.author.id)
        events.add(
            NewNotification(
                activity.author, ResourceType.COMMIT_COMMENT, requireNotNull(comment.id).toString(), EventType.NEW_COMMENT,
                "Re: [${project.name}] ${commit.shortMessage} (${commit.shortId})", null, comment.contents, watchers.values
            )
        )
    }

    /** 코드 리뷰 스레드를 열거나 닫았을 때의 알림이다. 풀 리퀘스트의 구독자나 커밋의 구독자가 받고 바꾼 사람은 뺀다 (v1.6 `afterStateChanged(ThreadState, CommentThread)`). */
    @EventListener
    fun onReviewThreadState(activity: ReviewThreadStateActivity) {
        val thread = activity.thread
        val pullRequest = thread.pullRequest
        val title: String
        val receivers: Set<User>
        if (pullRequest != null) {
            title = "Re: " + pullRequestTitle(pullRequest)
            receivers = this.receivers.pullRequestWatchers(pullRequest)
        } else {
            val project = requireNotNull(thread.project)
            val commitId = (thread as? CodeCommentThread)?.commitId ?: (thread as NonRangedCodeCommentThread).commitId
            val commit = requireNotNull(history.commit(project, requireNotNull(commitId)))
            title = "Re: [${project.name}] ${commit.shortMessage} (${commit.shortId})"
            receivers = this.receivers.commitWatchers(project, commit.id, commit.authorEmail, true)
        }
        events.add(
            NewNotification(
                activity.actor, ResourceType.COMMENT_THREAD, requireNotNull(thread.id).toString(), EventType.REVIEW_THREAD_STATE_CHANGED, title,
                activity.previous.name, thread.state?.name, receivers.filter { it.id != activity.actor.id }
            )
        )
    }

    // --- 풀 리퀘스트 ---

    @EventListener
    fun onPullRequestCreated(activity: PullRequestCreatedActivity) {
        val pullRequest = activity.pullRequest
        events.add(pullRequestNote(activity.actor, pullRequest, EventType.NEW_PULL_REQUEST, pullRequestTitle(pullRequest), null, pullRequest.body, receivers.forPullRequestWithRelatedAuthors(pullRequest, activity.actor)))
    }

    @EventListener
    fun onPullRequestChanged(activity: PullRequestChangedActivity) {
        val pullRequest = activity.pullRequest
        val actor = activity.actor
        val title = "Re: " + pullRequestTitle(pullRequest)
        when (activity.type) {
            EventType.PULL_REQUEST_STATE_CHANGED ->
                events.add(pullRequestNote(actor, pullRequest, activity.type, title, activity.oldValue, activity.newValue, receivers.forPullRequest(pullRequest, actor)))
            EventType.PULL_REQUEST_COMMIT_CHANGED ->
                events.add(pullRequestNote(actor, pullRequest, activity.type, title, null, currentCommitsMessage(pullRequest), receivers.forPullRequest(pullRequest, actor)))
            EventType.PULL_REQUEST_ASSIGNEE_CHANGED ->
                events.add(pullRequestNote(actor, pullRequest, activity.type, title, activity.oldValue, activity.newValue, receivers.forPullRequestAssigneeChanged(pullRequest, activity.oldValue, actor)))
            // 본문을 고치며 새로 멘션된 사용자에게만 알린다. 구독자에게는 v1.6처럼 알리지 않는다(D-174)
            EventType.PULL_REQUEST_BODY_CHANGED -> {
                val before = events.mergedOldValue(ResourceType.PULL_REQUEST, requireNotNull(pullRequest.id).toString(), activity.type, actor, activity.oldValue)
                events.add(pullRequestNote(actor, pullRequest, activity.type, title, activity.oldValue, activity.newValue, receivers.newlyMentioned(before, activity.newValue, actor)))
            }
            // 추가 항목 X-27(D-37): 리뷰 요청은 요청받은 사람이나 팀의 구성원에게만 알린다(취소는 알림이 없다)
            EventType.PULL_REQUEST_REVIEW_REQUESTED ->
                events.add(pullRequestNote(actor, pullRequest, activity.type, title, activity.oldValue, activity.newValue, receivers.forPullRequestReviewRequested(pullRequest, requestedPeople(activity.newValue.orEmpty(), pullRequest), actor)))
            // 추가 항목 X-12(D-35): 리뷰 판정 제출과 해제. 해제는 해제된 리뷰어에게도 알린다
            EventType.PULL_REQUEST_REVIEW_SUBMITTED -> {
                // 임시 저장 리뷰(X-26, D-38)의 줄 댓글이 함께 공개되면 줄 댓글마다가 아니라 이 알림 하나로 보낸다. 요약 글과 줄 댓글에서 멘션된 사용자도 받는다(D-172)
                val published = if (activity.publishedCommentIds.isEmpty()) emptyList() else reviewCommentRepository.findAllById(activity.publishedCommentIds).sortedBy { it.id }
                val mentioned = (listOf(activity.newValue.orEmpty()) + published.map { it.contents.orEmpty() }).flatMap { mentionService.mentionedUsers(it) }.filter { it.id != actor.id }
                val summary = published.joinToString("\n") { publishedLine(it) }
                val body = listOfNotNull(activity.newValue?.takeIf { it.isNotBlank() }, summary.takeIf { it.isNotBlank() }).joinToString("\n\n")
                events.add(pullRequestNote(actor, pullRequest, activity.type, title, activity.oldValue, body.ifEmpty { null }, receivers.forPullRequestReview(pullRequest, actor).plus(mentioned).distinctBy { it.id }))
            }
            EventType.PULL_REQUEST_REVIEW_DISMISSED ->
                events.add(pullRequestNote(actor, pullRequest, activity.type, title, activity.oldValue, activity.newValue, receivers.forPullRequestReview(pullRequest, actor, activity.oldValue?.let { users.findByLoginId(it) })))
            EventType.PULL_REQUEST_MERGED -> {
                val merged = activity.newValue == "merged"
                events.add(
                    pullRequestNote(
                        actor, pullRequest, activity.type, title, null, activity.newValue,
                        if (merged) receivers.forPullRequestWithRelatedAuthors(pullRequest, actor) else receivers.forPullRequest(pullRequest, actor)
                    )
                )
            }
            else -> Unit
        }
    }

    /**
     * 작성자 승인을 세지 않는 새 규칙 때문에 병합 요건을 잃은 열린 요청을 작성자와 프로젝트 관리자에게 알린다(추가 항목 X-12, `decisions.md` D-35 13번).
     * 시스템이 보내는 안내라 보낸 사람은 작성자로 두고 받는 사람은 작성자와 관리자이다.
     */
    @EventListener
    fun onReviewRuleNotice(activity: dev.yona.domain.pullrequest.PullRequestReviewRuleNoticeActivity) {
        val pullRequest = activity.pullRequest
        val author = pullRequest.contributor ?: return
        val managers = managersOf(requireNotNull(pullRequest.toProject?.id))
        events.add(
            pullRequestNote(author, pullRequest, EventType.PULL_REQUEST_REVIEW_RULE_NOTICE, "Re: " + pullRequestTitle(pullRequest), null, null, (managers + author).distinctBy { it.id })
        )
    }

    /** 리뷰를 요청받은 [target](로그인 ID나 `조직/팀`)이 가리키는 사람이다. 팀이면 작성자를 뺀 활성 구성원이고, 팀의 멘션 알림 설정은 보지 않는다. */
    private fun requestedPeople(target: String, pullRequest: PullRequest): List<User> =
        if ('/' in target) pullRequest.teamReviewRequests.filter { it.path == target }.flatMap { teams.members(it) }.mapNotNull { it.user }.filter { it.state == dev.yona.domain.enumeration.UserState.ACTIVE && it.id != pullRequest.contributor?.id }
        else listOfNotNull(users.findByLoginId(target))

    /** 새 커밋 알림의 본문이다. 현재 커밋을 작성일 내림차순으로 `짧은 해시 짧은 메시지` 줄로 나열한다 (v1.6 `newPullRequestCommitChangedMessage`). */
    private fun currentCommitsMessage(pullRequest: PullRequest): String {
        val builder = StringBuilder("### ").append(messages.getMessage("notification.pullrequest.current.commits", null, java.util.Locale.getDefault())).append("\n")
        pullRequestCommits.findByPullRequestId(requireNotNull(pullRequest.id))
            .filter { it.state == dev.yona.domain.enumeration.PullRequestCommitState.CURRENT }.sortedByDescending { it.authorDate }
            .forEach { builder.append(it.commitShortId).append(' ').append(it.commitMessage.orEmpty().substringBefore('\n')).append('\n') }
        return builder.toString()
    }

    /** 함께 공개된 줄 댓글 한 줄의 요약이다: `[파일:줄] 첫 줄(80자까지)`. */
    private fun publishedLine(comment: dev.yona.domain.comment.ReviewComment): String {
        val thread = comment.thread
        val location = when (thread) {
            is dev.yona.domain.comment.CodeCommentThread -> thread.path.orEmpty() + (thread.startLine?.let { ":$it" } ?: "")
            is dev.yona.domain.comment.NonRangedCodeCommentThread -> thread.path.orEmpty()
            else -> ""
        }
        val first = comment.contents.orEmpty().lineSequence().firstOrNull().orEmpty().let { if (it.length > 80) it.take(80) + "..." else it }
        return if (location.isEmpty()) first else "[$location] $first"
    }

    private fun pullRequestNote(sender: User, pullRequest: PullRequest, type: EventType, title: String, old: String?, new: String?, receivers: Collection<User>) =
        NewNotification(sender, ResourceType.PULL_REQUEST, requireNotNull(pullRequest.id).toString(), type, title, old, new, receivers)

    private fun pullRequestTitle(pullRequest: PullRequest) = "[${pullRequest.toProject?.name}] ${pullRequest.title} (#${pullRequest.number})"

    /** 프로젝트를 관리하는 사람이다. 등록된 관리자가 앞이고 관리 팀으로 들어온 사람이 뒤이다. */
    private fun managersOf(projectId: Long): List<User> =
        (users.findUsersByProjectRole(projectId, RoleType.MANAGER.id) + membership.projectTeamUsers(projectId, dev.yona.domain.team.TeamPermission.ADMIN)).distinctBy { it.id }

    // --- 가입 신청 ---

    @EventListener
    fun onProjectMemberRequest(event: ProjectMemberRequestEvent) {
        val project = event.project
        val sender = event.actor ?: event.user
        val projectId = requireNotNull(project.id)
        // 프로젝트를 구독 중인(구독을 해제하지 않은) 관리자만 받는다 (v1.6 `getReceivers(project)`). 관리 팀의 사람도 관리자이다(D-173).
        val managers = managersOf(projectId).filter { manager ->
            val managerId = requireNotNull(manager.id)
            watches.existsByUserIdAndResourceTypeAndResourceId(managerId, ResourceType.PROJECT, projectId.toString()) &&
                !unwatches.existsByUserIdAndResourceTypeAndResourceId(managerId, ResourceType.PROJECT, projectId.toString())
        }
        enrollNote(sender, ResourceType.PROJECT, requireNotNull(project.id).toString(), event.user, event.state, managers, EventType.MEMBER_ENROLL_REQUEST, EventType.MEMBER_ENROLL_ACCEPT,
            "notification.member.request.title", "notification.member.request.cancel.title", "notification.member.request.accept.title", project.name.orEmpty())
    }

    @EventListener
    fun onOrganizationMemberRequest(event: OrganizationMemberRequestEvent) {
        val organization = event.organization
        val sender = event.actor ?: event.user
        val admins = users.findUsersByOrganizationRole(requireNotNull(organization.id), RoleType.ORG_ADMIN.id)
        enrollNote(sender, ResourceType.ORGANIZATION, requireNotNull(organization.id).toString(), event.user, event.state, admins, EventType.ORGANIZATION_MEMBER_ENROLL_REQUEST, EventType.ORGANIZATION_MEMBER_ENROLL_ACCEPT,
            "notification.organization.member.request.title", "notification.member.request.cancel.title", "notification.member.request.accept.title", organization.name.orEmpty())
    }

    /**
     * 가입 신청, 취소, 수락 알림을 만든다. 수락과 거절이면 처리한 사용자를 수신자에서 빼고 신청한 사용자를 더한다. 신청과 취소는 서로의 이전 값이다.
     * 거절은 v1.6처럼 제목과 이전 값이 없다.
     */
    private fun enrollNote(
        sender: User, type: ResourceType, resourceId: String, applicant: User, state: RequestState, base: Collection<User>, requestType: EventType, acceptType: EventType,
        requestTitleKey: String, cancelTitleKey: String, acceptTitleKey: String, name: String
    ) {
        val receivers = LinkedHashSet(base)
        if (state == RequestState.ACCEPT || state == RequestState.REJECT) { receivers.removeIf { it.id == sender.id }; receivers.add(applicant) }
        val locale = org.springframework.context.i18n.LocaleContextHolder.getLocale()
        val title = { key: String -> messages.getMessage(key, arrayOf<Any>(name, applicant.loginId.orEmpty()), locale) }
        val (eventType, eventTitle, old) = when (state) {
            RequestState.REQUEST -> Triple(requestType, title(requestTitleKey), RequestState.CANCEL.name)
            RequestState.CANCEL -> Triple(requestType, title(cancelTitleKey), RequestState.REQUEST.name)
            RequestState.ACCEPT -> Triple(acceptType, title(acceptTitleKey), RequestState.REQUEST.name)
            else -> Triple(requestType, null, null)
        }
        events.add(NewNotification(sender, type, resourceId, eventType, eventTitle, old, state.name, receivers))
    }

    // --- 도우미 ---

    private fun issueNote(sender: User, issue: Issue, type: EventType, title: String, old: String?, new: String?, receivers: Collection<User>) =
        NewNotification(sender, ResourceType.ISSUE_POST, requireNotNull(issue.id).toString(), type, title, old, new, receivers)

    private fun postingNote(sender: User, posting: Posting, type: EventType, old: String?, new: String?, receivers: Collection<User>) =
        NewNotification(sender, ResourceType.BOARD_POST, requireNotNull(posting.id).toString(), type, postingTitle(posting), old, new, receivers)

    private fun newTitle(issue: Issue) = "[${issue.project?.name}] ${issue.title} (#${issue.number})"

    private fun replyTitle(issue: Issue) = "Re: " + newTitle(issue)

    private fun postingTitle(posting: Posting) = "[${posting.project?.name}] ${posting.title} (${posting.number})"
}
