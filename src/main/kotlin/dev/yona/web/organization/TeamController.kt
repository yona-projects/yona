package dev.yona.web.organization

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationService
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.team.Team
import dev.yona.domain.team.TeamDirectory
import dev.yona.domain.team.TeamError
import dev.yona.domain.team.TeamPermission
import dev.yona.domain.team.TeamRole
import dev.yona.domain.team.TeamService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserDisplay
import dev.yona.domain.user.UserRepository
import dev.yona.security.AvatarService
import dev.yona.security.CurrentUserProvider
import dev.yona.util.UrlPaths
import dev.yona.web.RedirectSupport
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.error.ErrorViews
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.servlet.ModelAndView

/** 화면에 그리는 사람 한 명이다. */
data class TeamPerson(val id: Long, val loginId: String, val displayName: String, val avatarUrl: String)

/** 팀의 권한을 보내는 폼의 값을 읽는다. */
object TeamPermissionForm {
    /** 읽은 값이다. [valid]가 거짓이면 목록에 없는 값이고, [permission]이 `null`이면 권한을 거둔다. */
    data class Value(val valid: Boolean, val permission: TeamPermission?)

    fun read(request: HttpServletRequest): Value {
        val text = request.getParameter("permission") ?: return Value(false, null)
        val permission = TeamPermission.entries.firstOrNull { it.name == text }
        return Value(text.isEmpty() || permission != null, permission)
    }
}

/**
 * 조직의 팀 화면이다(추가 개발 항목 X-44, `decisions.md` D-84, `architecture/team-stage-4.md` 2절). 팀은 조직에 속한 사람과 사이트 관리자만 본다. 다른 사람에게는 팀이 있는지와 상관없이 403이다.
 *
 * 누가 무엇을 할 수 있는지는 [TeamService]가 정한다. 여기서는 거절한 까닭을 화면으로 바꾼다: 할 수 없는 사람이면 403, 목록에 없는 값이면 400, 그 밖은 앞 화면으로 돌아가 알림으로 보인다.
 */
@Controller
@AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
class TeamController(
    private val organizationService: OrganizationService,
    private val projects: ProjectRepository,
    private val users: UserRepository,
    private val directory: TeamDirectory,
    private val service: TeamService,
    private val orgViews: OrganizationViewFactory,
    private val accessControl: AccessControl,
    private val currentUserProvider: CurrentUserProvider,
    private val avatars: AvatarService
) {

    /** 팀 구성원 한 줄이다. */
    data class MemberRow(val person: TeamPerson, val maintainer: Boolean, val self: Boolean)

    /** 팀이 권한을 가진 프로젝트 한 줄이다. [manageable]이면 보는 사람이 단계를 바꿀 수 있다. */
    data class ProjectRow(val id: Long, val owner: String, val name: String, val private: Boolean, val permission: String, val manageable: Boolean)

    /** 고르기 상자의 프로젝트이다. */
    data class ProjectOption(val id: Long, val name: String)

    /** 팀 목록이다. */
    @GetMapping("/organizations/{organizationName}/teams")
    @Transactional(readOnly = true)
    fun list(@PathVariable organizationName: String): Any = inOrganization(organizationName) { organization, viewer ->
        view("organization/teams", organization).addObject("teams", directory.list(organization, viewer)).addObject("canCreate", service.canCreate(organization, viewer))
    }

    /** 새 팀 화면이다. */
    @GetMapping("/organizations/{organizationName}/teamform")
    @Transactional(readOnly = true)
    fun form(@PathVariable organizationName: String): Any = inOrganization(organizationName) { organization, viewer ->
        if (service.canCreate(organization, viewer)) view("organization/team-form", organization) else forbidden(organization)
    }

    /** 팀을 만든다. 만들지 못하면 넣은 값과 까닭을 함께 다시 보인다. */
    @PostMapping("/organizations/{organizationName}/teams")
    @Transactional
    fun create(@PathVariable organizationName: String, request: HttpServletRequest, response: HttpServletResponse): Any = inOrganization(organizationName) { organization, viewer ->
        val name = request.getParameter("name").orEmpty(); val description = request.getParameter("description")
        val (team, error) = service.create(organization, name, description, viewer)
        when {
            team != null -> RedirectSupport.see(request, response, url(team))
            error == TeamError.FORBIDDEN -> forbidden(organization)
            error == TeamError.UNKNOWN_TEAM -> ErrorViews.notFound("organization.member.unknownOrganization")
            else -> rejected(view("organization/team-form", organization), requireNotNull(error), name, description)
        }
    }

    /** 팀의 구성원이다. */
    @GetMapping("/organizations/{organizationName}/teams/{teamName}")
    @Transactional(readOnly = true)
    fun members(@PathVariable organizationName: String, @PathVariable teamName: String): Any = inTeam(organizationName, teamName) { team, viewer ->
        val rows = directory.members(team); val candidates = if (service.canManage(team, viewer)) directory.candidates(team) else emptyList()
        val images = avatars.avatarUrls(rows.mapNotNull { it.user } + candidates)
        fun person(user: User) = TeamPerson(requireNotNull(user.id), user.loginId.orEmpty(), UserDisplay.of(user, viewer.lang), images.getValue(requireNotNull(user.id)))
        teamView("organization/team-members", "members", team, viewer)
            .addObject("rows", rows.map { MemberRow(person(requireNotNull(it.user)), it.role == TeamRole.MAINTAINER, it.user?.id == viewer.id) }).addObject("candidates", candidates.map { person(it) })
    }

    /** 조직 구성원을 팀에 넣는다. */
    @PostMapping("/organizations/{organizationName}/teams/{teamName}/members")
    @Transactional
    fun addMember(@PathVariable organizationName: String, @PathVariable teamName: String, request: HttpServletRequest, response: HttpServletResponse): Any = inTeam(organizationName, teamName) { team, viewer ->
        answer(service.addMember(team, request.getParameter("loginId"), viewer), team, url(team), request, response)
    }

    /** 팀 안의 역할을 바꾼다. */
    @PostMapping("/organizations/{organizationName}/teams/{teamName}/members/{userId}/role")
    @Transactional
    fun changeRole(@PathVariable organizationName: String, @PathVariable teamName: String, @PathVariable userId: Long, request: HttpServletRequest, response: HttpServletResponse): Any =
        inTeam(organizationName, teamName) { team, viewer ->
            val role = TeamRole.entries.firstOrNull { it.name == request.getParameter("role") }
            if (role == null) ErrorViews.badRequest() else answer(service.changeRole(team, userId, role, viewer), team, url(team), request, response)
        }

    /** 팀에서 빼거나 스스로 나간다. */
    @PostMapping("/organizations/{organizationName}/teams/{teamName}/members/{userId}/remove")
    @Transactional
    fun removeMember(@PathVariable organizationName: String, @PathVariable teamName: String, @PathVariable userId: Long, request: HttpServletRequest, response: HttpServletResponse): Any =
        inTeam(organizationName, teamName) { team, viewer -> answer(service.removeMember(team, userId, viewer), team, url(team), request, response) }

    /** 팀이 권한을 가진 프로젝트이다. */
    @GetMapping("/organizations/{organizationName}/teams/{teamName}/projects")
    @Transactional(readOnly = true)
    fun projects(@PathVariable organizationName: String, @PathVariable teamName: String): Any = inTeam(organizationName, teamName) { team, viewer ->
        val rows = directory.projects(team, viewer).map { grant ->
            val project = requireNotNull(grant.project)
            ProjectRow(requireNotNull(project.id), project.owner.orEmpty(), project.name.orEmpty(), project.isPrivate(), grant.permission?.name.orEmpty(), directory.manages(viewer, project))
        }
        teamView("organization/team-projects", "projects", team, viewer).addObject("rows", rows)
            .addObject("grantable", directory.grantableProjects(team, viewer).map { ProjectOption(requireNotNull(it.id), it.name.orEmpty()) })
    }

    /** 팀이 프로젝트 하나에 가질 권한을 정한다. 빈 값이면 거둔다. */
    @PostMapping("/organizations/{organizationName}/teams/{teamName}/projects")
    @Transactional
    fun setProject(@PathVariable organizationName: String, @PathVariable teamName: String, request: HttpServletRequest, response: HttpServletResponse): Any = inTeam(organizationName, teamName) { team, viewer ->
        val form = TeamPermissionForm.read(request); val projectId = request.getParameter("projectId")?.toLongOrNull()
        if (!form.valid || projectId == null) return@inTeam ErrorViews.badRequest()
        // 읽을 수 없는 프로젝트는 없는 것과 같이 답한다. 다르게 답하면 번호로 있는지 안다(I-368, REST와 같다)
        val project = projects.findById(projectId).orElse(null)?.takeIf { accessControl.isAllowed(viewer, it.asResource(), Operation.READ) } ?: return@inTeam ErrorViews.notFound()
        answer(service.setProjectPermission(team, project, form.permission, viewer), team, "${url(team)}/projects", request, response)
    }

    /** 팀이 조직의 모든 프로젝트에 가질 권한을 정한다. 빈 값이면 거둔다. */
    @PostMapping("/organizations/{organizationName}/teams/{teamName}/all-projects")
    @Transactional
    fun setAllProjects(@PathVariable organizationName: String, @PathVariable teamName: String, request: HttpServletRequest, response: HttpServletResponse): Any = inTeam(organizationName, teamName) { team, viewer ->
        val form = TeamPermissionForm.read(request)
        if (!form.valid) ErrorViews.badRequest() else answer(service.setAllProjectsPermission(team, form.permission, viewer), team, "${url(team)}/projects", request, response)
    }

    /** 팀 설정이다. */
    @GetMapping("/organizations/{organizationName}/teams/{teamName}/settings")
    @Transactional(readOnly = true)
    fun settings(@PathVariable organizationName: String, @PathVariable teamName: String): Any = inTeam(organizationName, teamName) { team, viewer ->
        if (service.canManage(team, viewer)) settingsView(team, viewer) else forbidden(requireNotNull(team.organization))
    }

    /** 이름, 설명, 멘션 알림을 저장한다. 이름이 바뀌면 새 주소로 간다. */
    @PostMapping("/organizations/{organizationName}/teams/{teamName}/settings")
    @Transactional
    fun saveSettings(@PathVariable organizationName: String, @PathVariable teamName: String, request: HttpServletRequest, response: HttpServletResponse): Any = inTeam(organizationName, teamName) { team, viewer ->
        val name = request.getParameter("name").orEmpty(); val description = request.getParameter("description")
        when (val error = service.update(team, name, description, request.getParameter("notificationsEnabled") == "true", viewer)) {
            null -> RedirectSupport.see(request, response, "${url(team)}/settings", mapOf(RedirectSupport.SUCCESS to "team.saved"))
            TeamError.FORBIDDEN -> forbidden(requireNotNull(team.organization))
            TeamError.UNKNOWN_TEAM -> ErrorViews.notFound(error.messageKey)
            else -> rejected(settingsView(team, viewer), error, name, description).addObject("notificationsEnabled", request.getParameter("notificationsEnabled") == "true")
        }
    }

    /** 팀을 지운다. */
    @PostMapping("/organizations/{organizationName}/teams/{teamName}/delete")
    @Transactional
    fun delete(@PathVariable organizationName: String, @PathVariable teamName: String, request: HttpServletRequest, response: HttpServletResponse): Any = inTeam(organizationName, teamName) { team, viewer ->
        val organization = requireNotNull(team.organization)
        answer(service.delete(team, viewer), team, "${UrlPaths.organizationPath(organization.name)}/teams", request, response)
    }

    /** 조직의 일반 구성원이 팀을 만들 수 있는지를 정한다. */
    @PostMapping("/organizations/{organizationName}/team-policy")
    @Transactional
    fun savePolicy(@PathVariable organizationName: String, request: HttpServletRequest, response: HttpServletResponse): Any = inOrganization(organizationName) { organization, viewer ->
        val allowed = request.getParameter("membersCanCreate")?.toBooleanStrictOrNull() ?: return@inOrganization ErrorViews.badRequest()
        if (service.setMembersCanCreate(organization, allowed, viewer) != null) forbidden(organization)
        else RedirectSupport.see(request, response, "${UrlPaths.organizationPath(organization.name)}/settingform", mapOf(RedirectSupport.SUCCESS to "organization.setting.saved"))
    }

    // --- 도우미 ---

    /** 조직을 찾아 팀을 볼 수 있는 사람이면 [act]를 한다. */
    private inline fun inOrganization(name: String, act: (Organization, User) -> Any): Any {
        val organization = organizationService.findByName(name) ?: return ErrorViews.notFound("organization.member.unknownOrganization")
        val viewer = currentUserProvider.get().user?.id?.let { users.findById(it).orElse(null) }
        return if (viewer == null || !directory.visibleTo(organization, viewer)) forbidden(organization) else act(organization, viewer)
    }

    /** [inOrganization]에 더해 팀을 찾는다. 팀을 볼 수 없는 사람에게는 없는 팀인지 알리지 않는다. */
    private inline fun inTeam(organizationName: String, teamName: String, act: (Team, User) -> Any): Any = inOrganization(organizationName) { organization, viewer ->
        directory.find(organization, teamName)?.let { act(it, viewer) } ?: ErrorViews.notFound("team.error.unknown")
    }

    private fun answer(error: TeamError?, team: Team, location: String, request: HttpServletRequest, response: HttpServletResponse): Any = when (error) {
        null -> RedirectSupport.see(request, response, location)
        TeamError.FORBIDDEN -> forbidden(requireNotNull(team.organization))
        TeamError.UNKNOWN_TEAM, TeamError.UNKNOWN_PROJECT -> ErrorViews.notFound(error.messageKey)
        TeamError.OTHER_ORGANIZATION -> ErrorViews.badRequest(error.messageKey)
        else -> RedirectSupport.see(request, response, location, mapOf(RedirectSupport.WARNING to error.messageKey))
    }

    private fun rejected(view: ModelAndView, error: TeamError, name: String, description: String?): ModelAndView =
        view.addObject("errorKey", error.messageKey).addObject("name", name).addObject("description", description).also { it.status = HttpStatus.BAD_REQUEST }

    private fun settingsView(team: Team, viewer: User): ModelAndView =
        teamView("organization/team-settings", "settings", team, viewer).addObject("name", team.name).addObject("description", team.description).addObject("notificationsEnabled", team.notificationsEnabled != false)

    private fun teamView(name: String, tab: String, team: Team, viewer: User): ModelAndView {
        val organization = requireNotNull(team.organization)
        return view(name, organization).addObject("team", team).addObject("tab", tab).addObject("canManage", service.canManage(team, viewer))
            .addObject("canManageOrganization", accessControl.isAllowed(viewer, organization.asResource(), Operation.UPDATE)).addObject("permissions", TeamPermission.entries.map { it.name })
    }

    private fun view(name: String, organization: Organization): ModelAndView = ModelAndView(name).addObject("title", organization.name).addObject("orgView", orgViews.of(organization))

    private fun forbidden(organization: Organization): ModelAndView = ErrorViews.forbidden("error.forbidden", orgViews.of(organization))

    private fun url(team: Team): String = UrlPaths.teamPath(team.organization?.name, team.name)
}
