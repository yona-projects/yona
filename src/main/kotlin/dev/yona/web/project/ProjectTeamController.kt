package dev.yona.web.project

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.domain.team.TeamDirectory
import dev.yona.domain.team.TeamError
import dev.yona.domain.team.TeamPermission
import dev.yona.domain.team.TeamService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserDisplay
import dev.yona.security.AvatarService
import dev.yona.security.CurrentUserProvider
import dev.yona.util.UrlPaths
import dev.yona.web.RedirectSupport
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.IsAllowed
import dev.yona.web.error.ErrorViews
import dev.yona.web.organization.TeamPermissionForm
import dev.yona.web.organization.TeamPerson
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.servlet.ModelAndView

/**
 * 프로젝트 설정의 팀 화면이다(추가 개발 항목 X-44, `architecture/team-stage-4.md` 3절). 이 프로젝트에 들어온 팀과 권한의 출처를 보이고, 직접 추가한 팀의 권한을 바꾼다.
 *
 * 프로젝트를 고칠 수 있는 사람만 쓰고 조직의 프로젝트에만 있다. 등록된 구성원의 화면([ProjectMemberController])과는 따로이다.
 */
@Controller
@AnonymousCheck
class ProjectTeamController(
    private val projectService: ProjectService,
    private val directory: TeamDirectory,
    private val service: TeamService,
    private val views: ProjectViewFactory,
    private val accessControl: AccessControl,
    private val currentUserProvider: CurrentUserProvider,
    private val avatars: AvatarService
) {

    /** 팀 한 줄이다. [direct]와 [allProjects]는 권한의 출처이고 없으면 `null`이다. [permission]은 실제로 쓰는 단계이다. */
    data class Row(val id: Long, val name: String, val description: String?, val direct: String?, val allProjects: String?, val permission: String, val members: List<TeamPerson>)

    /** 고르기 상자의 팀이다. */
    data class TeamOption(val id: Long, val name: String)

    @GetMapping("/{user}/{project}/setting/teams")
    @IsAllowed(Operation.UPDATE)
    @Transactional(readOnly = true)
    fun teams(@PathVariable("user") owner: String, @PathVariable("project") name: String): Any {
        val project = organizationProject(owner, name) ?: return ErrorViews.notFound("error.notfound")
        val viewer = currentUserProvider.get().user; val teams = directory.teamsOf(project)
        val images = avatars.avatarUrls(teams.flatMap { it.members })
        fun person(user: User) = TeamPerson(requireNotNull(user.id), user.loginId.orEmpty(), UserDisplay.of(user, viewer?.lang), images.getValue(requireNotNull(user.id)))
        return ModelAndView("project/teams").addObject("title", "team.teams").addObject("projectView", views.of(project))
            .addObject("rows", teams.map { Row(requireNotNull(it.team.id), it.team.name.orEmpty(), it.team.description, it.direct?.name, it.allProjects?.name, it.permission.name, it.members.map(::person)) })
            .addObject("addable", directory.addableTeams(project).map { TeamOption(requireNotNull(it.id), it.name.orEmpty()) }).addObject("permissions", TeamPermission.entries.map { it.name })
    }

    /** 팀이 이 프로젝트에 가질 권한을 정한다. 빈 값이면 거둔다. */
    @PostMapping("/{user}/{project}/setting/teams")
    @IsAllowed(Operation.UPDATE)
    @Transactional
    fun save(@PathVariable("user") owner: String, @PathVariable("project") name: String, request: HttpServletRequest, response: HttpServletResponse): Any {
        val project = organizationProject(owner, name) ?: return ErrorViews.notFound("error.notfound")
        val viewer = currentUserProvider.get().user; val form = TeamPermissionForm.read(request)
        val team = request.getParameter("teamId")?.toLongOrNull()?.let { directory.find(it) }
        if (!form.valid || team == null) return ErrorViews.badRequest()
        return when (service.setProjectPermission(team, project, form.permission, viewer)) {
            null -> RedirectSupport.see(request, response, next(project, viewer))
            TeamError.FORBIDDEN -> ErrorViews.forbidden("error.forbidden", views.of(project))
            TeamError.UNKNOWN_TEAM -> ErrorViews.notFound("team.error.unknown")
            TeamError.UNKNOWN_PROJECT -> ErrorViews.notFound("error.notfound.project")
            else -> ErrorViews.badRequest("team.error.otherOrganization")
        }
    }

    /** 고친 뒤에 갈 주소이다. 자신을 관리자로 만들던 팀을 빼면 이 화면을 더는 볼 수 없으므로 볼 수 있는 곳으로 보낸다. */
    private fun next(project: Project, viewer: User?): String {
        val base = UrlPaths.projectPath(project.owner, project.name)
        fun allowed(operation: Operation) = accessControl.isAllowed(viewer, project.asResource(), operation)
        return if (allowed(Operation.UPDATE)) "$base/setting/teams" else if (allowed(Operation.READ)) base else "/"
    }

    private fun organizationProject(owner: String, name: String): Project? = projectService.findByOwnerAndProjectName(owner, name)?.takeIf { it.organization != null }
}
