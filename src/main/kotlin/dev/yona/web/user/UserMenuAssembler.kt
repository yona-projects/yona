package dev.yona.web.user

import dev.yona.security.SessionPermissions
import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.misc.AttachmentRepository
import dev.yona.domain.misc.RecentIssue
import dev.yona.domain.project.Organization
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserMenuService
import org.springframework.stereotype.Component
import java.net.URLDecoder

/**
 * 사용자 메뉴의 목록을 화면에 맞게 모은다. 저장된 기록에서 꺼낸 프로젝트, 이슈, 글은 모두 **지금** 읽을 수 있는 것만 보여 준다(A-672, A-673).
 *
 * v1.6 `index/myOrganizationList*`, `myProjectList*`, `myRecentIssueList*`, `allProjectList_partial`이 계산하던 값이다.
 */
@Component
class UserMenuAssembler(
    private val menu: UserMenuService,
    private val projects: ProjectRepository,
    private val attachments: AttachmentRepository,
    private val postings: PostingRepository,
    private val permissions: SessionPermissions,
    private val accessControl: AccessControl
) {

    /** [viewer]의 사용자 메뉴이다. 로그인하지 않았으면 모든 목록이 비어 있다. */
    fun assemble(viewer: User?): UserMenuModel {
        if (viewer == null) return UserMenuModel(null, emptyList(), emptyList(), true, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        val login = viewer.loginId.orEmpty()
        val lists = ProjectLists(viewer)
        val favoriteProjects = menu.favoriteProjects(viewer)
        val favoredIds = favoriteProjects.mapNotNull { it.id }.toSet()
        val favored = menu.favoriteOrganizations(viewer)
        val others = menu.organizationsOfFavoriteProjects(viewer)
        val ownProjects = menu.ownProjects(viewer)
        val groups = favored.mapIndexed { index, org -> organization(viewer, org, true, index == favored.lastIndex, favoredIds, lists) } +
            others.filter { org -> favored.none { it.id == org.id } }.map { organization(viewer, it, false, false, favoredIds, lists) }
        // 소속 조직이 없고 소유자가 내가 아닌 즐겨찾기 프로젝트이다 (v1.6 `!project.hasGroup && !owner.equals(currentUser.loginId)`).
        // v1.6은 읽기 권한을 보지 않아 권한을 잃은 프로젝트의 이름과 설명이 계속 보였다(A-672)
        val etcFavorites = lists.of(favoriteProjects.filter { it.organization == null && it.owner != login }) { true }
        return UserMenuModel(
            loginId = login,
            ownProjects = lists.of(ownProjects) { it.id in favoredIds },
            organizations = groups,
            // v1.6은 이 즐겨찾기를 보지 않아 내 프로젝트와 조직이 없으면 즐겨찾기가 있어도 탭 전체가 "결과 없음"이었다(R-31)
            noOrganizations = groups.isEmpty() && favored.isEmpty() && ownProjects.isEmpty() && etcFavorites.isEmpty(),
            etcFavorites = etcFavorites,
            recentlyVisited = lists.of(menu.visitedProjects(viewer)) { false },
            watching = lists.of(menu.watchingProjects(viewer)) { false },
            createdByMe = lists.of(menu.createdByMe(viewer)) { false },
            joinMember = lists.of(menu.justMember(viewer)) { false },
            recentIssues = readableRecents(viewer, menu.recentIssues(viewer)).map { recent ->
                val url = recent.url.orEmpty()
                val paths = url.split("/")
                // v1.6 `RecentIssue.getNumber`: 주소의 프로젝트 이름과 번호를 `프로젝트 #번호`로 줄인다. 짧은 주소는 그대로이다.
                // v1.6은 주소를 앞에서부터 위치로 잘라 컨텍스트 경로가 붙으면 이름표가 어긋났다(R-104). 끝에서부터 `프로젝트/종류/번호`를 읽는다
                val label = if (paths.size < 5) url else "${paths[paths.size - 3]} #${paths[paths.size - 1]}"
                MenuRecentIssue(recent.title, url, URLDecoder.decode(label, Charsets.UTF_8))
            }
        )
    }

    private fun organization(viewer: User, org: Organization, favored: Boolean, last: Boolean, favoredIds: Set<Long>, lists: ProjectLists): MenuOrganization {
        val orgProjects = projects.findByOrganizationId(requireNotNull(org.id)).sortedBy { it.name.orEmpty().lowercase() }
        val showCount = accessControl.isSiteManager(viewer) || permissions.organizationRole(viewer.id, org.id, RoleType.ORG_ADMIN)
        return MenuOrganization(
            org.id!!, org.name.orEmpty(), if (showCount) orgProjects.size else null, favored, last,
            lists.of(orgProjects) { it.id in favoredIds }
        )
    }

    /** 최근 본 이슈와 글 가운데 지금 읽을 수 있는 것이다. 대상이 지워져 권한을 확인할 수 없는 기록도 뺀다. */
    private fun readableRecents(viewer: User, recents: List<RecentIssue>): List<RecentIssue> {
        val posts = postings.findAllById(recents.mapNotNull { it.postingId }).associateBy { it.id }
        return recents.filter { recent ->
            val resource = recent.issue?.asResource() ?: posts[recent.postingId]?.asResource()
            resource != null && accessControl.isAllowed(viewer, resource, Operation.READ)
        }
    }

    /**
     * [viewer]가 읽을 수 있는 프로젝트의 줄을 만든다. 같은 프로젝트가 소유, 조직, 방문, 구독, 참여 목록에 되풀이해 나오므로 읽기 권한과 로고를 메뉴 하나를 만드는 동안 기억하고,
     * 로고는 목록마다 한 번에 읽는다.
     */
    private inner class ProjectLists(private val viewer: User) {

        private val readable = HashMap<Long, Boolean>()
        private val logos = HashMap<Long, String?>()

        fun of(projects: List<Project>, favored: (Project) -> Boolean): List<MenuProject> {
            val shown = projects.filter { project -> readable.getOrPut(requireNotNull(project.id)) { accessControl.isAllowed(viewer, project.asResource(), Operation.READ) } }
            val unknown = shown.mapNotNull { it.id }.filter { it !in logos }.distinct()
            unknown.associateWithTo(logos) { null }
            for (ids in unknown.chunked(IN_LIMIT)) {
                // 로고는 가장 먼저 올린 첨부이다. 번호 순으로 오므로 처음 것만 남긴다
                attachments.findByContainerTypeAndContainerIdInOrderById(ResourceType.PROJECT, ids).asReversed().forEach { logos[requireNotNull(it.containerId)] = "/files/${it.id}" }
            }
            return shown.map { MenuProject(it.id!!, it.owner.orEmpty(), it.name.orEmpty(), it.overview, it.isPrivate(), logos[it.id!!], favored(it)) }
        }
    }

    private companion object {
        /** 한 질의에 넣는 번호의 최대 개수이다(A-704). */
        const val IN_LIMIT = 1000
    }
}
