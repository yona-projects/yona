package dev.yona.web.api

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationService
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.domain.team.Team
import dev.yona.domain.team.TeamDirectory
import dev.yona.domain.team.TeamError
import dev.yona.domain.team.TeamPermission
import dev.yona.domain.team.TeamRole
import dev.yona.domain.team.TeamService
import dev.yona.domain.team.TeamUser
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.ApiRequirement
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.api.docs.ApiTags
import dev.yona.web.api.docs.ProjectTeamListResult
import dev.yona.web.api.docs.TeamCreateRequest
import dev.yona.web.api.docs.TeamListResult
import dev.yona.web.api.docs.TeamMemberListResult
import dev.yona.web.api.docs.TeamMemberRequest
import dev.yona.web.api.docs.TeamMemberResult
import dev.yona.web.api.docs.TeamPatchRequest
import dev.yona.web.api.docs.TeamProjectListResult
import dev.yona.web.api.docs.TeamProjectRequest
import dev.yona.web.api.docs.TeamProjectResult
import dev.yona.web.api.docs.TeamResult
import dev.yona.web.error.ApiBadRequestException
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.interceptor.TransactionAspectSupport
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.ResponseBody
import tools.jackson.databind.JsonNode
import io.swagger.v3.oas.annotations.Operation as ApiOperation
import io.swagger.v3.oas.annotations.parameters.RequestBody as BodyDoc

/**
 * 조직의 팀을 다루는 외부 REST이다(추가 개발 항목 X-44, `architecture/team-stage-7.md` 1절). 누가 무엇을 하는지는 화면([dev.yona.web.organization.TeamController])과 같이 [TeamService]와 [TeamDirectory]가 정한다.
 *
 * 범위는 읽기 `read:org`, 바꾸기 `write:org`이고 프로젝트에 들어온 팀의 조회만 `read:repo`이다. 팀의 프로젝트는 그 프로젝트에 닿는 범위도 있어야 보이고 바뀐다([ApiScopeGuard]). 팀을 볼 수 없는 사람에게는 팀이 있는지와 상관없이 403이다. 다만 조직의 프로젝트를 관리하는 사람은 조직에 속하지 않아도 그 프로젝트의 권한을 주고 거둔다(I-671). 권한과 역할은 소문자(`read`, `maintainer` 등)로 쓴다.
 */
@Controller
@AnonymousCheck
@ResponseBody
class ExternalTeamApiController(
    private val organizationService: OrganizationService,
    private val projectService: ProjectService,
    private val users: UserRepository,
    private val directory: TeamDirectory,
    private val service: TeamService,
    private val accessControl: AccessControl,
    private val requests: ApiRequests,
    private val support: PullRequestApiSupport,
    private val scopeGuard: ApiScopeGuard,
    private val pullRequestJson: PullRequestJson
) {

    // --- 팀 ---

    /** 조직의 팀을 이름 순서로 돌려준다. */
    @ApiOperation(operationId = "listOrganizationTeams", tags = [ApiTags.ORGANIZATION], summary = "조직의 팀 목록", description = "조직의 팀을 이름 순서로 돌려준다. 조직에 속한 사람과 사이트 관리자만 본다.")
    @ApiResponse(responseCode = "200", description = "팀 목록", content = [Content(schema = Schema(implementation = TeamListResult::class))])
    @ApiResponse(responseCode = "404", description = "조직이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @GetMapping(TEAMS)
    @Transactional(readOnly = true)
    fun list(@PathVariable org: String, request: HttpServletRequest): Any = inOrganization(org, request) { organization, viewer ->
        ok(directory.list(organization, viewer) { reaches(it) }.map { node(it.team, viewer, it.memberCount, it.projectCount) })
    }

    /** 팀을 만들고 만든 사람을 담당자로 둔다. */
    @ApiOperation(operationId = "createTeam", tags = [ApiTags.ORGANIZATION], summary = "팀 만들기", description = "팀을 만들고 만든 사람을 담당자로 둔다. 조직 구성원이 만들 수 있고 조직 설정에서 조직 관리자로 제한할 수 있다. 만든 것만으로는 프로젝트 권한이 생기지 않는다.")
    @BodyDoc(description = "만들 팀", required = true, content = [Content(schema = Schema(implementation = TeamCreateRequest::class))])
    @ApiResponse(responseCode = "201", description = "만든 팀", content = [Content(schema = Schema(implementation = TeamResult::class))])
    @ApiResponse(responseCode = "400", description = "이름이나 설명이 규칙에 맞지 않는다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "404", description = "조직이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "409", description = "같은 조직의 팀이나 프로젝트가 쓰는 이름이다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PostMapping(TEAMS)
    @Transactional
    fun create(@PathVariable org: String, request: HttpServletRequest): Any = inOrganization(org, request) { organization, viewer ->
        val json = requests.json(request) ?: return@inOrganization expectingJson()
        val (team, error) = service.create(organization, json.get("name").text("name"), json.get("description").text("description"), viewer, json.flag("notificationsEnabled") ?: true)
        if (team == null) denial(requireNotNull(error)) else ResponseEntity.status(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(linkedMapOf("result" to node(team, viewer)))
    }

    /** 팀 하나이다. */
    @ApiOperation(operationId = "getTeam", tags = [ApiTags.ORGANIZATION], summary = "팀 한 건 조회", description = "팀 하나를 돌려준다. 조직에 속한 사람과 사이트 관리자만 본다.")
    @ApiResponse(responseCode = "200", description = "팀", content = [Content(schema = Schema(implementation = TeamResult::class))])
    @ApiResponse(responseCode = "404", description = "조직이나 팀이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @GetMapping(TEAM)
    @Transactional(readOnly = true)
    fun get(@PathVariable org: String, @PathVariable team: String, request: HttpServletRequest): Any = inTeam(org, team, request) { found, viewer -> ok(node(found, viewer)) }

    /** 보낸 항목만 바꾼다. 하나라도 할 수 없거나 틀리면 아무것도 바꾸지 않는다. */
    @ApiOperation(operationId = "updateTeam", tags = [ApiTags.ORGANIZATION], summary = "팀 설정 바꾸기", description = "보낸 항목만 바꾼다. 팀 담당자와 조직 관리자가 하고, `allProjectsPermission`은 비공개 프로젝트까지 열리므로 조직 관리자만 하고 토큰에 `repo` 범위도 있어야 한다. 하나라도 할 수 없으면 아무것도 바꾸지 않는다.")
    @BodyDoc(description = "바꿀 항목", required = true, content = [Content(schema = Schema(implementation = TeamPatchRequest::class))])
    @ApiResponse(responseCode = "200", description = "바뀐 팀", content = [Content(schema = Schema(implementation = TeamResult::class))])
    @ApiResponse(responseCode = "400", description = "보낸 항목이 없거나 값이 틀렸다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "404", description = "조직이나 팀이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "409", description = "같은 조직의 팀이나 프로젝트가 쓰는 이름이다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PatchMapping(TEAM)
    @Transactional
    fun update(@PathVariable org: String, @PathVariable team: String, request: HttpServletRequest): Any = inTeam(org, team, request) { found, viewer ->
        val json = requests.json(request) ?: return@inTeam expectingJson()
        val settings = listOf("name", "description", "notificationsEnabled").any { json.has(it) }; val everywhere = json.has("allProjectsPermission")
        if (!settings && !everywhere) return@inTeam requests.message(HttpStatus.BAD_REQUEST, "no updatable field: name, description, notificationsEnabled, allProjectsPermission")
        // 값과 권한을 모두 확인한 뒤에 바꾼다. 앞의 것만 바뀐 채 거절하지 않게 한다
        val permission = if (everywhere && !json.get("allProjectsPermission").isNull) permission(json.get("allProjectsPermission")) else null
        if (everywhere && !accessControl.isAllowed(viewer, requireNotNull(found.organization).asResource(), Operation.UPDATE)) return@inTeam denial(TeamError.FORBIDDEN)
        if (everywhere) scopeGuard.denyPrivate(request)?.let { return@inTeam it }
        if (settings) {
            // 보내지 않은 항목은 `null`로 넘겨 그대로 둔다. 읽어 둔 값을 넘기면 그 사이 바뀐 것을 되돌린다
            fun sent(name: String) = if (json.has(name)) json.get(name).text(name).orEmpty() else null
            service.update(found, sent("name"), sent("description"), json.flag("notificationsEnabled"), viewer)?.let { return@inTeam denial(it) }
        }
        if (everywhere) service.setAllProjectsPermission(found, permission, viewer)?.let {
            // 확인한 뒤에 조직 관리자에서 내려온 경우이다. 앞에서 저장한 설정도 되돌린다
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()
            return@inTeam denial(it)
        }
        ok(node(found, viewer))
    }

    /** 팀을 지운다. */
    @ApiOperation(operationId = "deleteTeam", tags = [ApiTags.ORGANIZATION], summary = "팀 지우기", description = "팀을 지운다. 구성원이 이 팀으로 얻은 프로젝트 권한이 없어진다. 조직 관리자만 한다.")
    @ApiResponse(responseCode = "204", description = "지웠다.")
    @ApiResponse(responseCode = "404", description = "조직이나 팀이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @DeleteMapping(TEAM)
    @Transactional
    fun delete(@PathVariable org: String, @PathVariable team: String, request: HttpServletRequest): Any = inTeam(org, team, request) { found, viewer -> service.delete(found, viewer)?.let { denial(it) } ?: noContent() }

    // --- 구성원 ---

    /** 팀의 구성원이다. */
    @ApiOperation(operationId = "listTeamMembers", tags = [ApiTags.ORGANIZATION], summary = "팀 구성원 목록", description = "구성원과 팀 안의 역할이다. 담당자가 먼저이다.")
    @ApiResponse(responseCode = "200", description = "구성원 목록", content = [Content(schema = Schema(implementation = TeamMemberListResult::class))])
    @ApiResponse(responseCode = "404", description = "조직이나 팀이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @GetMapping("$TEAM/members")
    @Transactional(readOnly = true)
    fun members(@PathVariable org: String, @PathVariable team: String, request: HttpServletRequest): Any = inTeam(org, team, request) { found, _ -> ok(directory.members(found).map { memberNode(it) }) }

    /** 조직 구성원을 팀에 넣거나 팀 안의 역할을 바꾼다. */
    @ApiOperation(operationId = "setTeamMember", tags = [ApiTags.ORGANIZATION], summary = "팀 구성원 넣기와 역할 바꾸기", description = "조직 구성원을 팀에 넣거나 역할을 바꾼다. 팀 담당자와 조직 관리자가 한다. 이미 있는 사람을 역할 없이 보내면 그대로 성공이다. 조직 구성원이 아닌 사람은 409이며 먼저 조직에 넣어야 한다.")
    @BodyDoc(description = "역할", required = false, content = [Content(schema = Schema(implementation = TeamMemberRequest::class))])
    @ApiResponse(responseCode = "200", description = "구성원", content = [Content(schema = Schema(implementation = TeamMemberResult::class))])
    @ApiResponse(responseCode = "400", description = "역할이 틀렸다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "404", description = "조직이나 팀이나 사용자가 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "409", description = "조직 구성원이 아니거나 활성 계정이 아니다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PutMapping("$TEAM/members/{loginId}")
    @Transactional
    fun setMember(@PathVariable org: String, @PathVariable team: String, @PathVariable loginId: String, request: HttpServletRequest): Any = inTeam(org, team, request) { found, viewer ->
        val json = requests.optionalJson(request) ?: return@inTeam expectingJson()
        val role = if (json.has("role")) TeamRole.entries.firstOrNull { it.name.lowercase() == json.get("role").text("role") } ?: throw ApiBadRequestException("role must be member or maintainer") else null
        if (!service.canManage(found, viewer)) return@inTeam denial(TeamError.FORBIDDEN)
        val target = users.findByLoginIdIgnoreCase(loginId) ?: return@inTeam requests.message(HttpStatus.NOT_FOUND, "no user by request")
        service.addMember(found, target.loginId, viewer)?.takeIf { it != TeamError.ALREADY_MEMBER }?.let { return@inTeam denial(it) }
        if (role != null) service.changeRole(found, requireNotNull(target.id), role, viewer)?.let { return@inTeam denial(it) }
        ok(memberNode(directory.members(found).first { it.user?.id == target.id }))
    }

    /** 팀에서 뺀다. 본인이면 스스로 나가는 것이다. */
    @ApiOperation(operationId = "removeTeamMember", tags = [ApiTags.ORGANIZATION], summary = "팀 구성원 빼기", description = "팀에서 뺀다. 본인이면 스스로 나가는 것이다. 팀 담당자, 조직 관리자, 본인이 한다. 조직에는 그대로 남는다.")
    @ApiResponse(responseCode = "204", description = "뺐다.")
    @ApiResponse(responseCode = "404", description = "조직이나 팀이나 사용자가 없거나 팀에 없는 사람이다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @DeleteMapping("$TEAM/members/{loginId}")
    @Transactional
    fun removeMember(@PathVariable org: String, @PathVariable team: String, @PathVariable loginId: String, request: HttpServletRequest): Any = inTeam(org, team, request) { found, viewer ->
        val target = users.findByLoginIdIgnoreCase(loginId) ?: return@inTeam requests.message(HttpStatus.NOT_FOUND, "no user by request")
        service.removeMember(found, requireNotNull(target.id), viewer)?.let { denial(it) } ?: noContent()
    }

    // --- 프로젝트 권한 ---

    /** 팀을 직접 추가한 프로젝트 가운데 토큰 주인이 읽을 수 있는 것이다. */
    @ApiOperation(operationId = "listTeamProjects", tags = [ApiTags.ORGANIZATION], summary = "팀의 프로젝트 목록", description = "팀을 직접 추가한 프로젝트와 권한이다. 토큰 주인이 읽을 수 있고 토큰의 범위(`read:repo`, 공개 프로젝트는 `public_repo`)가 닿는 것만 나온다. 조직의 모든 프로젝트에 가진 권한은 팀의 `allProjectsPermission`이다.")
    @ApiResponse(responseCode = "200", description = "프로젝트 목록", content = [Content(schema = Schema(implementation = TeamProjectListResult::class))])
    @ApiResponse(responseCode = "404", description = "조직이나 팀이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @GetMapping("$TEAM/projects")
    @Transactional(readOnly = true)
    fun projects(@PathVariable org: String, @PathVariable team: String, request: HttpServletRequest): Any = inTeam(org, team, request) { found, viewer ->
        ok(directory.projects(found, viewer).filter { reaches(requireNotNull(it.project)) }.map { projectNode(requireNotNull(it.project), requireNotNull(it.permission)) })
    }

    /** 팀이 프로젝트에 가질 권한을 정한다. */
    @ApiOperation(operationId = "setTeamProject", tags = [ApiTags.ORGANIZATION], summary = "팀에 프로젝트 권한 주기", description = "팀이 그 조직의 프로젝트에 가질 권한을 정한다. 그 프로젝트의 관리자와 조직 관리자가 한다. 프로젝트에 닿는 토큰 범위(`repo`, 공개 프로젝트는 `public_repo`)도 있어야 한다.")
    @BodyDoc(description = "권한", required = true, content = [Content(schema = Schema(implementation = TeamProjectRequest::class))])
    @ApiResponse(responseCode = "200", description = "정한 권한", content = [Content(schema = Schema(implementation = TeamProjectResult::class))])
    @ApiResponse(responseCode = "400", description = "권한이 틀렸다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "404", description = "조직이나 팀이 없거나, 프로젝트가 없거나 읽을 수 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PutMapping("$TEAM/projects/{projectName}")
    @Transactional
    fun setProject(@PathVariable org: String, @PathVariable team: String, @PathVariable projectName: String, request: HttpServletRequest): Any = inTeam(org, team, request, projectName) { found, viewer ->
        val project = readable(found, projectName, viewer) ?: return@inTeam scopeGuard.denyPrivate(request) ?: requests.notFound() // 범위가 모자라면 있는지도 알리지 않는다
        scopeGuard.deny(project, request, modifies = true)?.let { return@inTeam it }
        val json = requests.json(request) ?: return@inTeam expectingJson()
        val permission = permission(json.get("permission"))
        service.setProjectPermission(found, project, permission, viewer)?.let { denial(it) } ?: ok(projectNode(project, permission))
    }

    /** 팀이 프로젝트에 직접 가진 권한을 거둔다. */
    @ApiOperation(operationId = "removeTeamProject", tags = [ApiTags.ORGANIZATION], summary = "팀의 프로젝트 권한 거두기", description = "팀에 직접 준 권한을 거둔다. 조직의 모든 프로젝트에 가진 권한은 남는다. 그 프로젝트의 관리자와 조직 관리자가 한다. 프로젝트에 닿는 토큰 범위(`repo`, 공개 프로젝트는 `public_repo`)도 있어야 한다.")
    @ApiResponse(responseCode = "204", description = "거뒀다.")
    @ApiResponse(responseCode = "404", description = "조직이나 팀이나 프로젝트가 없거나 직접 준 권한이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @DeleteMapping("$TEAM/projects/{projectName}")
    @Transactional
    fun removeProject(@PathVariable org: String, @PathVariable team: String, @PathVariable projectName: String, request: HttpServletRequest): Any = inTeam(org, team, request, projectName) { found, viewer ->
        val project = readable(found, projectName, viewer) ?: return@inTeam scopeGuard.denyPrivate(request) ?: requests.notFound() // 범위가 모자라면 있는지도 알리지 않는다
        scopeGuard.deny(project, request, modifies = true)?.let { return@inTeam it }
        if (!directory.manages(viewer, project)) return@inTeam denial(TeamError.FORBIDDEN)
        if (directory.projects(found, viewer).none { it.project?.id == project.id }) return@inTeam requests.notFound()
        service.setProjectPermission(found, project, null, viewer)?.let { denial(it) } ?: noContent()
    }

    /** 프로젝트에 들어온 팀과 권한의 출처이다. */
    @ApiOperation(operationId = "listProjectTeams", tags = [ApiTags.PROJECT], summary = "프로젝트에 들어온 팀", description = "프로젝트에 들어온 팀과 권한의 출처이다. 그 프로젝트의 관리자와 조직 관리자가 본다. 팀으로 들어온 사람은 프로젝트 구성원 목록에 나오지 않는다. 조직의 프로젝트가 아니면 비어 있다.")
    @ApiResponse(responseCode = "200", description = "팀 목록", content = [Content(schema = Schema(implementation = ProjectTeamListResult::class))])
    @GetMapping("/-_-api/v1/owners/{owner}/projects/{projectName}/teams")
    @Transactional(readOnly = true)
    fun ofProject(@PathVariable owner: String, @PathVariable projectName: String, request: HttpServletRequest): Any {
        val target = support.target(owner, projectName, null, request, requireCodeAccess = false)
        target.error?.let { return it }
        val project = requireNotNull(target.project)
        if (!directory.manages(requireNotNull(target.user), project)) return denial(TeamError.FORBIDDEN)
        return ok(directory.teamsOf(project).map {
            linkedMapOf(
                "name" to it.team.name, "path" to it.team.path, "description" to it.team.description, "memberCount" to it.members.size,
                "permission" to it.permission.label, "direct" to it.direct?.label, "allProjects" to it.allProjects?.label
            )
        })
    }

    // --- 도우미 ---

    /** [managed]를 주면 조직에 속하지 않아도 그 프로젝트의 관리자이면 된다. 옛 주소로 찾은, 지금은 조직에 없는 프로젝트는 아니다(I-679). 프로젝트 설정의 팀 화면에서 하는 일과 같다(I-671). */
    private inline fun inOrganization(name: String, request: HttpServletRequest, managed: String? = null, act: (Organization, User) -> Any): Any {
        val viewer = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val organization = organizationService.findByName(name) ?: return requests.notFound()
        return if (directory.visibleTo(organization, viewer) || (managed != null && projectService.findByOwnerAndProjectName(organization.name.orEmpty(), managed)?.let { it.organization?.id == organization.id && directory.manages(viewer, it) } == true)) act(organization, viewer) else denial(TeamError.FORBIDDEN)
    }

    private inline fun inTeam(organizationName: String, teamName: String, request: HttpServletRequest, managed: String? = null, act: (Team, User) -> Any): Any =
        inOrganization(organizationName, request, managed) { organization, viewer -> directory.find(organization, teamName)?.let { act(it, viewer) } ?: requests.notFound() }

    /** 팀의 조직에 있고 [viewer]가 읽을 수 있는 프로젝트이다. 없는 것과 읽을 수 없는 것을 구분하지 않는다. */
    private fun readable(team: Team, name: String, viewer: User): Project? = projectService.findByOwnerAndProjectName(team.organization?.name.orEmpty(), name)?.takeIf { accessControl.isAllowed(viewer, it.asResource(), Operation.READ) }

    /** 거절한 까닭을 HTTP 응답으로 바꾼다. */
    private fun denial(error: TeamError): ResponseEntity<Map<String, String>> = when (error) {
        TeamError.FORBIDDEN -> requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        TeamError.INVALID_NAME -> requests.message(HttpStatus.BAD_REQUEST, "invalid team name")
        TeamError.NAME_TAKEN -> requests.message(HttpStatus.CONFLICT, "the name is already used by a team or project of the organization")
        TeamError.DESCRIPTION_TOO_LONG -> requests.message(HttpStatus.BAD_REQUEST, "description is too long")
        TeamError.NOT_ORGANIZATION_MEMBER -> requests.message(HttpStatus.CONFLICT, "not a member of the organization")
        TeamError.INACTIVE_USER -> requests.message(HttpStatus.CONFLICT, "the account is not active")
        TeamError.ALREADY_MEMBER -> requests.message(HttpStatus.CONFLICT, "already a member")
        TeamError.NOT_MEMBER, TeamError.UNKNOWN_TEAM -> requests.notFound()
        TeamError.OTHER_ORGANIZATION -> requests.message(HttpStatus.BAD_REQUEST, "the project belongs to another organization")
    }

    private fun permission(node: JsonNode?): TeamPermission = node.text("permission").let { text -> TeamPermission.entries.firstOrNull { it.label == text } } ?: throw ApiBadRequestException("permission must be read, write or admin")

    /** [name] 항목의 불리언이다. 없으면 `null`이고 불리언이 아니면 400이다. */
    private fun JsonNode.flag(name: String): Boolean? = get(name)?.let { if (it.isBoolean) it.booleanValue() else throw ApiBadRequestException("$name must be a boolean") }

    private val Enum<*>.label: String get() = name.lowercase()

    /** 토큰의 범위로 [project]의 정보를 읽을 수 있는지이다. 프로젝트의 수도 목록과 같이 센다(I-276). */
    private fun reaches(project: Project): Boolean = scopeGuard.allows(project, ApiRequirement.RepoRead)

    private fun node(team: Team, viewer: User, memberCount: Int = directory.members(team).size, projectCount: Int = directory.projects(team, viewer).count { reaches(requireNotNull(it.project)) }): Map<String, Any?> {
        val node = linkedMapOf<String, Any?>(
            "name" to team.name, "path" to team.path, "description" to team.description, "organization" to team.organization?.name, "memberCount" to memberCount, "projectCount" to projectCount,
            "allProjectsPermission" to team.allProjectsPermission?.label, "notificationsEnabled" to (team.notificationsEnabled != false), "createdAt" to pullRequestJson.iso(team.createdDate)
        )
        directory.roleOf(team, viewer)?.let { node["role"] = it.label }
        return node
    }

    private fun memberNode(row: TeamUser): Map<String, Any?> = linkedMapOf("loginId" to row.user?.loginId, "name" to row.user?.name, "role" to (row.role ?: TeamRole.MEMBER).label)

    private fun projectNode(project: Project, permission: TeamPermission): Map<String, Any?> = linkedMapOf("owner" to project.owner, "name" to project.name, "permission" to permission.label)

    private fun ok(result: Any): ResponseEntity<Any> = support.ok(linkedMapOf("result" to result))

    private fun noContent(): ResponseEntity<Void> = ResponseEntity.noContent().build()

    private fun expectingJson() = requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")

    private companion object {
        const val TEAMS = "/-_-api/v1/orgs/{org}/teams"
        const val TEAM = "$TEAMS/{team}"
    }
}
