package dev.yona.web.project

import dev.yona.security.SessionPermissions
import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.config.YonaProperties
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.project.MyProjects
import dev.yona.domain.project.ProjectListItem
import dev.yona.domain.project.ProjectListService
import dev.yona.domain.project.ProjectListTab
import dev.yona.security.AvatarService
import dev.yona.security.CurrentUserProvider
import dev.yona.web.HttpPreference
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.GuestProhibit
import dev.yona.web.error.ErrorViews
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.ModelAndView

/**
 * 프로젝트 목록이다. v1.6 `ProjectApp.projects`(`app/controllers/ProjectApp.java:1052-1136`)에 해당한다.
 *
 * - 게스트는 홈으로 보낸다(`@GuestProhibit`). 사이트가 목록을 숨기면(`hide-project-listing`) 403이다. 사이트 관리자의 JSON 요청만 되는데, 전체 메일의 받는 프로젝트를 찾을 때 쓴다.
 * - `Accept`로 응답 형식을 고른다. JSON이면 `소유자/이름` 목록, 아니면 HTML 쪽이다. 어느 쪽도 원하지 않으면 HTML이다.
 *   (v1.6에도 406 분기가 있지만 선택 함수가 항상 HTML로 대체해서 실행되지 않았다.)
 * - 응답에는 항상 `Vary: Accept`를 붙인다.
 * - 로그인한 사용자는 HTML 쪽에서 `tab`으로 내 프로젝트를 고른다: `personal`(개인), `joined`(참여 중), `favorites`(즐겨찾기). `mine`은 개인 프로젝트를 열되
 *   개인 프로젝트가 없고 참여 중인 것이 있으면 참여 중을 연다. `tab`이 없거나 모르는 값이면 v1.6과 같은 전체 목록이다(A-685).
 */
@Controller
@AnonymousCheck
class ProjectListController(
    private val currentUserProvider: CurrentUserProvider,
    private val listService: ProjectListService,
    private val projectViews: ProjectViewFactory,
    private val accessControl: AccessControl,
    private val avatars: AvatarService,
    private val permissions: SessionPermissions,
    private val properties: YonaProperties
) {

    @GetMapping("/projects")
    @GuestProhibit
    fun projects(
        request: HttpServletRequest,
        response: HttpServletResponse,
        @RequestParam(name = "filter", defaultValue = "") query: String,
        @RequestParam(name = "pageNum", defaultValue = "1") pageNum: Int,
        @RequestParam(name = "labelIds", required = false) labelIds: List<String>?,
        @RequestParam(name = "tab", required = false) tab: String?
    ): Any {
        val canSeeAll = permissions.siteManager(currentUserProvider.get().user?.id)
        val namesOnly = HttpPreference.isJsonPreferred(request.getHeader(HttpHeaders.ACCEPT))
        // 목록을 숨겨도 사이트 관리자는 전체 메일의 받는 프로젝트를 이름으로 찾는다
        if (properties.hideProjectListing && !(namesOnly && canSeeAll)) return ErrorViews.forbidden("error.auth.unauthorized.waringMessage")

        response.setHeader(HttpHeaders.VARY, "Accept")
        return if (namesOnly) {
            namesAsJson(query, canSeeAll)
        } else {
            pagedList(query, pageNum, parseLabelIds(labelIds), canSeeAll, tab)
        }
    }

    private fun namesAsJson(query: String, canSeeAll: Boolean): ResponseEntity<List<String>> {
        val (names, total) = listService.names(query, canSeeAll)
        val builder = ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
        if (total > ProjectListService.MAX_FETCH_PROJECTS) {
            builder.header(HttpHeaders.CONTENT_RANGE, "items ${ProjectListService.MAX_FETCH_PROJECTS}/$total")
        }
        return builder.body(names)
    }

    private fun pagedList(query: String, pageNum: Int, labelIds: Set<Long>, canSeeAll: Boolean, tab: String?): ModelAndView {
        if (pageNum < 1) return ErrorViews.notFound("error.notfound")
        val viewer = currentUserProvider.get().user
        val counts = viewer?.let { user -> ProjectListTab.entries.associateWith { listService.count(MyProjects(user, it)) } }.orEmpty()
        val selected = if (viewer == null) null else selectedTab(tab, counts)
        val page = listService.page(query, labelIds, pageNum, canSeeAll, selected?.let { MyProjects(requireNotNull(viewer), it) })
        val rows = page.content.map { item ->
            val view = projectViews.of(item.project)
            ProjectListRow(
                item = item,
                view = view,
                readable = (selected == null && properties.displayPrivateRepositories) ||
                    accessControl.isAllowed(viewer, item.project.asResource(), Operation.READ),
                members = item.members.map { MemberView(it.loginId.orEmpty(), it.name.orEmpty(), avatars.avatarUrl(it, AvatarService.DEFAULT_SIZE)) },
                showsOwner = selected != null && !item.project.owner.equals(viewer?.loginId, ignoreCase = true)
            )
        }
        return ModelAndView("project/list")
            .addObject("title", "title.projectList")
            .addObject("rows", rows)
            .addObject("totalElements", page.totalElements)
            .addObject("totalPages", page.totalPages)
            .addObject("filter", query)
            .addObject("tab", selected?.param)
            .addObject("tabs", if (viewer == null) emptyList() else TAB_LABELS.map { (kind, label) -> TabView(kind.param, label, counts.getValue(kind)) })
            .addObject("listsEverything", canSeeAll || properties.displayPrivateRepositories)
    }

    private fun selectedTab(tab: String?, counts: Map<ProjectListTab, Long>): ProjectListTab? =
        if (tab == MINE) {
            if (counts.getValue(ProjectListTab.PERSONAL) == 0L && counts.getValue(ProjectListTab.JOINED) > 0) ProjectListTab.JOINED else ProjectListTab.PERSONAL
        } else ProjectListTab.entries.firstOrNull { it.param == tab }

    /** `labelIds` 쿼리 값에서 숫자만 모은다 (v1.6 `LabelApp.getLabelIds`). v1.6은 숫자가 아닌 값이 있으면 500이었다. */
    private fun parseLabelIds(values: List<String>?): Set<Long> =
        values.orEmpty().flatMap { it.split(',') }.mapNotNull { it.toLongOrNull() }.toSet()

    /** 목록의 한 행이다. [readable]이 거짓이면 내용 대신 권한 없음 안내를 보여 준다. [showsOwner]이면 이름 앞에 소유자를 보인다. */
    data class ProjectListRow(val item: ProjectListItem, val view: ProjectViewContext, val readable: Boolean, val members: List<MemberView>, val showsOwner: Boolean)

    /** 내 프로젝트 탭 하나이다. [label]은 메시지 키이다. */
    data class TabView(val key: String, val label: String, val count: Long)

    private companion object {
        /** 개인과 참여 중 가운데 볼 것이 있는 탭을 여는 `tab` 값이다. 사이드바가 쓴다. */
        const val MINE = "mine"

        val TAB_LABELS = listOf(ProjectListTab.PERSONAL to "title.createdByMe", ProjectListTab.JOINED to "title.joinmember", ProjectListTab.FAVORITES to "title.favorite")
    }

    /** 구성원 아바타 한 칸이다. */
    data class MemberView(val loginId: String, val name: String, val avatarUrl: String)
}
