package dev.yona.web.user

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.comment.CommentThreadRepository
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserDisplay
import dev.yona.domain.user.UserRepository
import dev.yona.security.AvatarService
import dev.yona.web.TemplateHelper
import dev.yona.web.issue.IssueListAssembler
import dev.yona.web.project.ProjectViewContext
import dev.yona.web.project.ProjectViewFactory
import org.springframework.stereotype.Component
import java.text.SimpleDateFormat
import java.time.Clock
import java.time.LocalDate
import java.util.Date
import java.util.Locale

/**
 * 사용자 페이지의 프로필 상자와 활동 탭(이슈, 풀 리퀘스트, 프로젝트)에 담을 값을 만든다. v1.6 `UserApp.userInfo`의 조회와
 * `app/views/user/view.scala.html`, `partial_issues`, `partial_pullRequests`, `partial_projectlist`가 템플릿 안에서 하던 조회를 묶은 것이다.
 *
 * 활동은 보는 사람이 프로젝트를 읽을 수 있을 때만 담는다. 같은 프로젝트의 권한 검사는 한 번만 한다.
 */
@Component
class UserPageAssembler(
    private val accessControl: AccessControl,
    private val permissions: dev.yona.security.SessionPermissions,
    private val recent: dev.yona.domain.user.RecentActivityQueries,
    private val memberships: dev.yona.access.MembershipReader,
    private val projectUsers: ProjectUserRepository,
    private val teams: dev.yona.domain.team.TeamDirectory,
    private val users: UserRepository,
    private val siteAdmins: SiteAdminRepository,
    private val commentThreads: CommentThreadRepository,
    private val issueItems: IssueListAssembler,
    private val projectViews: ProjectViewFactory,
    private val avatars: AvatarService,
    private val helper: TemplateHelper,
    private val clock: Clock,
    private val nullUser: dev.yona.web.NullUserDisplay
) {

    /** 프로필 상자의 값이다. [viewer]는 보는 사람이고 익명이면 `null`이다. */
    fun profile(user: User, viewer: User?, showEmail: Boolean): UserProfileView = UserProfileView(
        loginId = user.loginId.orEmpty(), name = user.name.orEmpty(), englishName = user.englishName,
        email = if (showEmail) user.email else null,
        avatarUrl = avatars.avatarUrl(user, AVATAR_SIZE), guest = user.isGuest == true,
        siteManager = siteAdmins.existsByAdminId(requireNotNull(user.id)), locked = user.state == UserState.LOCKED, // 삭제한 사용자에는 붙이지 않는다(v1.6은 붙였다, R-52-4)
        
        since = user.createdDate?.let { SimpleDateFormat("MMM dd, yyyy", Locale.US).format(it) }.orEmpty(),
        ownPage = viewer != null && viewer.loginId == user.loginId
    )

    /**
     * 활동 탭의 값이다. 사이트가 프로젝트 목록을 숨기고(`hideProjectListing`) 보는 사람이 익명이면 모두 비어 있다.
     *
     * 이슈와 풀 리퀘스트는 최근에 갱신한 것부터 각각 [MAX_ITEMS]개까지만 담고, 더 있으면 잘렸다고 알린다.
     *
     * @param daysAgo 이슈와 풀 리퀘스트를 거슬러 올라갈 일수
     */
    fun activity(user: User, viewer: User?, daysAgo: Int, hidden: Boolean): UserActivity {
        if (hidden) return UserActivity(emptyList(), emptyList(), emptyList())
        val allowed = HashMap<Long, Boolean>()
        fun readable(project: Project?): Boolean = project != null &&
            allowed.getOrPut(requireNotNull(project.id)) { accessControl.isAllowed(viewer, project.asResource(), Operation.READ) }

        val userId = requireNotNull(user.id)
        // v1.6 `JodaDateUtil.before(days)`: 오늘 0시에서 달력으로 N일 전 0시이다(현재 시각에서 24시간 x N이 아니다)
        val since = Date.from(LocalDate.now(clock).minusDays(daysAgo.toLong()).atStartOfDay(clock.zone).toInstant())
        // 팀으로만 들어간 프로젝트는 그 조직의 팀을 볼 수 있는 사람에게만 보인다. 그러지 않으면 조직 밖의 사람이 누가 팀에 있는지 안다(I-273)
        val registered = memberships.registeredProjectIds(userId)
        val memberProjects = memberships.projectsOf(userId).filter { readable(it) && (it.id in registered || viewer?.id == userId || teams.visibleIn(it, viewer)) }
            .sortedWith(PROJECT_ORDER)
        // v1.6은 초안을 거르지 않아 남이 쓴 초안도 이슈 건수에 들어갔다(R-48-1). 본인 초안은 열림과 닫힘 어느 목록에도 나오지 않는데
        // 건수에만 들어가 배지와 목록 합이 어긋났다(user-F10). 초안은 건수에서도 모두 뺀다. 초안은 프로젝트의 초안 목록에서 본다.
        // 잘렸는지 알 수 있도록 하나 더 읽는다. 읽기 조건은 질의에 있고 여기서는 사이트의 익명 접근 설정까지 한 번 더 확인한다
        val recentIssues = recent.issues(userId, since, viewer, MAX_ITEMS + 1).filter { readable(it.project) }
        val recentPullRequests = recent.pullRequests(userId, since, viewer, MAX_ITEMS + 1).filter { readable(it.toProject) }
        return UserActivity(
            issueRows(recentIssues.take(MAX_ITEMS), viewer), pullRequestRows(recentPullRequests.take(MAX_ITEMS), viewer), memberProjects.map { projectRow(it, user, viewer) },
            issuesTruncated = recentIssues.size > MAX_ITEMS, pullRequestsTruncated = recentPullRequests.size > MAX_ITEMS
        )
    }

    /**
     * 이슈를 사용자 페이지와 내 이슈가 쓰는 줄로 만든다. 다른 사람의 초안도 담는다.
     *
     * @param viewer 보는 사람. 없으면 익명이다
     */
    fun issueRows(list: List<Issue>, viewer: User?): List<UserIssueRow> {
        val items = issueItems.assemble(null, list, viewer, includeOthersDrafts = true).associateBy { it.id }
        val language = viewer?.lang
        // 줄마다 작성자와 프로젝트의 메뉴 설정을 따로 읽지 않게 한 번에 읽거나 프로젝트마다 한 번만 읽는다
        val authorOf = users.lookupByLoginIds(list.map { it.authorLoginId })
        val views = HashMap<Long, ProjectViewContext>()
        return list.mapNotNull { issue ->
            val item = items[issue.id] ?: return@mapNotNull null
            val project = requireNotNull(issue.project)
            val author = authorOf(issue.authorLoginId)
            val changed = issue.createdDate != issue.updatedDate
            UserIssueRow(
                item = item, owner = project.owner.orEmpty(), project = project.name.orEmpty(), open = issue.state == State.OPEN, closed = issue.state == State.CLOSED,
                authorLoginId = author?.loginId ?: dev.yona.web.NullUserDisplay.LOGIN_ID,
                authorPureName = if (author == null) nullUser.name() else author.takeIf { !it.name.isNullOrEmpty() }?.let { UserDisplay.pureName(it, language) },
                assigneePureName = issue.assignee?.user?.let { UserDisplay.pureName(it, language) },
                milestoneVisible = issue.milestone != null && views.getOrPut(requireNotNull(project.id)) { projectViews.of(project) }.menuSetting.milestone == true,
                timeTitle = if (changed) "Last Updated ${helper.dateString(issue.updatedDate)}" else "Created at ${helper.dateString(issue.createdDate)}",
                timeText = helper.agoOrDateString(if (changed) issue.updatedDate else issue.createdDate),
                dueDateString = issue.dueDate?.let { SimpleDateFormat("yyyy-MM-dd").format(it) }
            )
        }
    }

    private fun pullRequestRows(list: List<PullRequest>, viewer: User?): List<UserPullRequestRow> {
        val threadCounts = list.mapNotNull { it.id }.chunked(IN_LIMIT).flatMap { commentThreads.countByPullRequests(it) }.associate { it[0] as Long to it[1] as Long }
        val logos = HashMap<Long, String>()
        val avatarUrls = avatars.avatarUrls(list.flatMap { listOfNotNull(it.receiver, it.assignees.firstOrNull()) })
        return list.map { request ->
            val project = requireNotNull(request.toProject)
            pullRequestRow(request, viewer, logos.getOrPut(requireNotNull(project.id)) { projectViews.of(project).logoUrl }, threadCounts[request.id] ?: 0, avatarUrls)
        }
    }

    private fun pullRequestRow(request: PullRequest, viewer: User?, logoUrl: String, threadCount: Long, avatarUrls: Map<Long, String>): UserPullRequestRow {
        val project = requireNotNull(request.toProject)
        val contributor = request.contributor
        val conflict = request.isConflict == true
        val state = request.state?.name?.lowercase().orEmpty()
        val receiver = request.receiver
        val assignee = request.assignees.firstOrNull()
        return UserPullRequestRow(
            projectOwner = project.owner.orEmpty(), projectName = project.name.orEmpty(), projectLogoUrl = logoUrl,
            number = request.number ?: 0, title = request.title.orEmpty(), conflict = conflict,
            stateKey = if (conflict) "pullRequest.state.conflict" else "pullRequest.state.$state", stateClass = if (conflict) "conflict" else state,
            contributorLoginId = contributor?.loginId.orEmpty(),
            contributorName = contributor?.takeIf { !it.name.isNullOrEmpty() }?.let { UserDisplay.of(it, viewer?.lang) },
            createdTitle = helper.dateString(request.created), createdText = helper.agoOrDateString(request.created),
            threadCount = threadCount,
            receiverLoginId = receiver?.loginId, receiverName = receiver?.name, receiverAvatarUrl = receiver?.let { avatarUrls[it.id] },
            labels = dev.yona.web.pullrequest.labelTagsOf(request), assigneeLoginId = assignee?.loginId, assigneeName = assignee?.name,
            assigneeAvatarUrl = assignee?.let { avatarUrls[it.id] }
        )
    }

    private fun projectRow(project: Project, pageUser: User, viewer: User?): UserProjectRow {
        val view = projectViews.of(project)
        val original = view.original
        val projectId = requireNotNull(project.id)
        return UserProjectRow(
            owner = project.owner.orEmpty(), name = project.name.orEmpty(), logoUrl = view.logoUrl,
            private = project.isPrivate(), publicScope = project.isPublic(),
            originalOwner = original?.owner, originalName = original?.name, overview = project.overview,
            memberCount = projectUsers.findMembers(projectId, RoleType.SITEMANAGER.id).size,
            createdTitle = helper.dateString(project.createdDate), createdText = helper.agoOrDateString(project.createdDate),
            lastPushedTitle = project.lastPushedDate?.let { helper.dateString(it) }, lastPushedText = project.lastPushedDate?.let { helper.agoOrDateString(it) },
            showWatchButton = viewer?.loginId != project.owner, watching = view.watching, watchingCount = view.watchingCount,
            canLeave = pageUser.loginId == viewer?.loginId && !project.owner.equals(pageUser.loginId, ignoreCase = true) && permissions.registeredInProject(pageUser.id, projectId),
            personal = project.owner.equals(pageUser.loginId, ignoreCase = true)
        )
    }

    companion object {
        /** 활동 탭에 담는 이슈와 풀 리퀘스트의 최대 개수이다. 각각 센다. */
        const val MAX_ITEMS = 200

        /** 프로필 큰 사진의 크기이다 (v1.6 `user.avatarUrl(256)`). */
        private const val AVATAR_SIZE = 256

        /** 한 질의에 넣는 번호의 최대 개수이다(A-704). */
        private const val IN_LIMIT = 1000

        /** 마지막 푸시가 최근인 프로젝트가 앞이고, 푸시 기록이 없는 것은 뒤이다. 같으면 이름 순이다 (v1.6 `sortByLastPushedDateAndName`). */
        private val PROJECT_ORDER = Comparator<Project> { a, b ->
            val left = a.lastPushedDate
            val right = b.lastPushedDate
            when {
                left == null && right == null -> a.name.orEmpty().compareTo(b.name.orEmpty())
                left == null -> 1
                right == null -> -1
                else -> right.compareTo(left).let { if (it == 0) a.name.orEmpty().compareTo(b.name.orEmpty()) else it }
            }
        }
    }
}
