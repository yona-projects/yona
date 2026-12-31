package dev.yona.web.shell

import dev.yona.config.YonaProperties
import dev.yona.domain.site.SiteSettingService
import dev.yona.security.CurrentUserProvider
import dev.yona.web.project.ProjectViewContext
import org.springframework.stereotype.Component

/**
 * 템플릿이 사이드바 항목을 받아 가는 창구이다. `${@shellNavs.siteAdmin(...)}`처럼 부른다.
 *
 * 항목의 판정은 [ShellNav]가 맡고, 이 빈은 템플릿에서 접근할 수 있게 감싸 줄 뿐이다. 맥락마다 필요한 값
 * (프로젝트 화면 문맥, 조직 관리 권한 등)은 맥락을 옮길 때 이 빈에 더한다.
 */
@Component("shellNavs")
class ShellNavs(
    private val siteSettings: SiteSettingService,
    private val currentUserProvider: CurrentUserProvider,
    private val properties: YonaProperties
) {

    /** 사이트 관리 사이드바이다. [updateAvailable]이 `true`이면 업데이트 항목에 배지 1이 붙는다. */
    fun siteAdmin(updateAvailable: Boolean): NavMenu = ShellNav.siteAdmin(updateAvailable)

    /** 내 설정 사이드바이다. OAuth 앱 항목은 사용자 앱 사용 설정이 켜졌을 때만 보인다. */
    fun userSettings(): NavMenu = ShellNav.userSettings(siteSettings.oauthUserAppsEnabled())

    /** 조직 메인 사이드바이다. 팀 항목은 조직에 속한 사람과 사이트 관리자([canSeeTeams])에게만, 설정 항목은 조직 관리자([canManage])에게만 보인다. */
    fun organization(name: String, canManage: Boolean, canSeeTeams: Boolean): NavMenu = ShellNav.organization(name, canManage, canSeeTeams)

    /** 조직 설정 사이드바이다. 맨 위에 조직으로 돌아가는 단추가 붙는다. */
    fun organizationSettings(name: String): NavMenu = ShellNav.organizationSettings(name)

    /** 화면 문맥에서 프로젝트 사이드바의 입력을 만든다. [counts]는 그 사이드바가 배지로 보이는 것만 담는다. 읽는 것마다 질의가 하나씩 나간다. */
    private fun input(view: ProjectViewContext, counts: ProjectNavCounts): ProjectNavInput {
        val menu = view.menuSetting
        return ProjectNavInput(
            owner = view.project.owner.orEmpty(), name = view.project.name.orEmpty(),
            menu = ProjectMenuFlags(
                code = menu.code == true, issue = menu.issue == true, pullRequest = menu.pullRequest == true, review = menu.review == true,
                milestone = menu.milestone == true, board = menu.board == true, wiki = menu.wiki == true
            ),
            codeAccessible = view.codeAccessible, canUpdate = view.canUpdate, settingShortcut = view.settingShortcutEnabled,
            vcs = view.vcs, pullRequestPath = view.pullRequestPath,
            counts = counts, inOrganization = view.project.organization != null
        )
    }

    private fun enrolledUsers(view: ProjectViewContext): Long = if (view.canUpdate) view.enrolledUserCount else 0

    /** 프로젝트 메인 사이드바이다. */
    fun project(view: ProjectViewContext): NavMenu {
        val menu = view.menuSetting
        return ShellNav.project(input(view, ProjectNavCounts(
            openIssues = if (menu.issue == true) view.openIssueCount else 0,
            openPullRequests = if (menu.pullRequest == true && view.codeAccessible) view.openPullRequestCount else 0,
            openReviews = if (menu.review == true && view.codeAccessible) view.openReviewCount else 0,
            postings = if (menu.board == true) view.postingCount else 0,
            enrolledUsers = enrolledUsers(view)
        )))
    }

    /** 프로젝트 설정 사이드바이다. */
    fun projectSettings(view: ProjectViewContext): NavMenu = ShellNav.projectSettings(input(view, ProjectNavCounts(enrolledUsers = enrolledUsers(view))))

    /** 프로젝트 화면의 메뉴 종류를 사이드바 항목 이름으로 바꾼다. */
    fun projectActiveKey(menuType: String?): String? = ShellNav.projectActiveKey(menuType)

    /**
     * 프로젝트 밖(홈과 탐색) 사이드바이다. 목록 숨김 설정(`hideProjectListing`)을 켜면 `/projects`와 `/orgs`가 모두에게 403이므로 두 항목을 누구에게도 보이지 않는다.
     */
    fun home(): NavMenu {
        return ShellNav.home(loggedIn = currentUserProvider.get().user != null, hideProjectListing = properties.hideProjectListing)
    }
}
