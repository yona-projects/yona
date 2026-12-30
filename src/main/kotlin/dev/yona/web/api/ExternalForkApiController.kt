package dev.yona.web.api

import dev.yona.access.AccessControl
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.project.ProjectNameRules
import dev.yona.domain.pullrequest.ForkService
import dev.yona.web.access.AnonymousCheck
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.ResponseBody
import dev.yona.web.api.docs.*
import io.swagger.v3.oas.annotations.Operation as ApiOperation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.parameters.RequestBody as BodyDoc

/**
 * 프로젝트를 포크하는 REST이다(로드맵 X-30d, `decisions.md` D-49). 경로는 GitHub처럼 `POST .../projects/{projectName}/forks`이고 토큰 전용이다(X-5).
 * 웹의 포크([dev.yona.web.pullrequest.ForkController])와 같은 서비스([ForkService])와 규칙을 쓴다: Git과 Mercurial 프로젝트만 포크하고, 같은 소유자에게 같은 이름(대소문자 무시)의
 * 프로젝트가 있으면 거절하며, 조직에는 그 조직의 관리자만 만들 수 있고 "그룹 내 공개"(`PROTECTED`)는 조직에서만 쓴다.
 *
 * 범위는 `repo`이거나 공개 프로젝트의 `public_repo`이다(표는 `ApiScopeRules`). 포크는 저장소를 복제하며 실패하면 프로젝트를 남기지 않아야 하므로,
 * 이 처리기는 [ForkService.fork]가 트랜잭션을 맡도록 자체 트랜잭션을 두지 않는다(웹의 `ForkController.doClone`과 같다).
 */
@Controller
@AnonymousCheck
@ResponseBody
class ExternalForkApiController(
    private val apiProjects: ApiProjects,
    private val forks: ForkService,
    private val projectJson: ProjectJson,
    private val requests: ApiRequests,
    private val accessControl: AccessControl
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 포크를 만든다. 본문의 항목은 모두 선택이다. `owner`는 포크가 놓일 소유자로 내 로그인 ID(기본)이거나 내가 관리하는 조직의 이름이다(다른 값은 403).
     * `name`은 프로젝트 이름 규칙을 지켜야 하고(400) 없으면 소유자에게 비어 있는 이름(원본 이름, 있으면 `이름-1`)이며, 같은 이름이 있으면 409이다. `projectScope`는
     * `PUBLIC`, `PROTECTED`(조직만, 아니면 400), `PRIVATE`이며 원본보다 넓으면 400이다(D-169). 없으면 원본을 따르되 `PROTECTED`는 소유자가 조직이 아니면 `PRIVATE`이다. 성공하면 201과 만든 프로젝트이다.
     */
    @ApiOperation(operationId = "createFork", tags = [ApiTags.FORK], summary = "프로젝트 포크하기", description = "프로젝트를 사용자나 조직으로 포크한다. Git과 Mercurial 프로젝트만 되고, 포크할 권한이 있어야 한다. 같은 소유자에게 같은 이름(대소문자 무시)이 있으면 409, 내가 관리하지 않는 곳에 만들려 하면 403, `PROTECTED`를 조직이 아닌 곳에 쓰면 400이다. 원본보다 넓은 공개 범위도 400이고, 코드를 구성원에게만 여는 설정은 포크가 물려받는다. 본문은 모두 선택이다.")
    @BodyDoc(description = "포크 설정", required = false, content = [Content(schema = Schema(implementation = ForkRequest::class))])
    @ApiResponse(responseCode = "201", description = "만든 포크 프로젝트", content = [Content(schema = Schema(implementation = ProjectResult::class))])
    @ApiResponse(responseCode = "400", description = "Git이나 Mercurial 프로젝트가 아니거나 이름, 공개 범위가 틀렸거나 본문이 JSON이 아니다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "403", description = "프로젝트가 없거나 읽을 수 없거나 권한이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "409", description = "그 사이 다른 요청이 받는 조직의 이름을 바꿨거나 같은 이름의 프로젝트가 있다. 다른 작업이 끝나지 않아 15초 안에 시작하지 못한 때도 같다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "500", description = "저장소 복제에 실패했다. 프로젝트는 남지 않는다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PostMapping("/-_-api/v1/owners/{owner}/projects/{projectName}/forks")
    fun fork(@PathVariable owner: String, @PathVariable projectName: String, request: HttpServletRequest): Any {
        val user = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        // 만들기 권한은 게스트를 거르지 않으므로 웹의 `@IsCreatable`처럼 읽기부터 확인한다
        val original = apiProjects.readable(owner, projectName, user)
        if (!accessControl.isProjectResourceCreatable(user, original, ResourceType.FORK)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        // 코드를 구성원에게만 연 프로젝트는 포크로 저장소가 통째로 복제되므로 비구성원은 막는다. v1.6은 이 경로를 검사하지 않았다(보안 점검 H-6)
        if (accessControl.isCodeHidden(user, original)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        if (!dev.yona.domain.vcs.VcsCapabilities.supports(original.vcs, dev.yona.domain.vcs.VcsCapability.FORK)) return requests.message(HttpStatus.BAD_REQUEST, "only Git and Mercurial projects can be forked")
        val json = requests.optionalJson(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")

        val ownerNode = json.get("owner")?.takeIf { !it.isNull }
        if (ownerNode != null && !ownerNode.isString) return requests.message(HttpStatus.BAD_REQUEST, "owner must be a login id or an organization name")
        val wanted = ownerNode?.asString("")
        val destination = when {
            wanted == null || wanted.equals(user.loginId, ignoreCase = true) -> requireNotNull(user.loginId)
            else -> forks.adminOrganizationNames(user).firstOrNull { it.equals(wanted, ignoreCase = true) } ?: return requests.message(HttpStatus.FORBIDDEN, "you cannot fork into $wanted")
        }
        val organization = forks.isOrganization(destination)

        val nameNode = json.get("name")?.takeIf { !it.isNull }
        if (nameNode != null && !nameNode.isString) return requests.message(HttpStatus.BAD_REQUEST, "name must be a string")
        val name = if (nameNode == null) forks.suggestName(original, destination) else nameNode.asString("")
        if (ProjectNameRules.violations(name).isNotEmpty()) return requests.message(HttpStatus.BAD_REQUEST, "invalid project name")
        forks.nameHolder(destination, name)?.let { return requests.message(HttpStatus.CONFLICT, it.apiMessage) }

        val scopeNode = json.get("projectScope")?.takeIf { !it.isNull }
        val scope = if (scopeNode == null) {
            if (original.projectScope == ProjectScope.PROTECTED && !organization) ProjectScope.PRIVATE else original.projectScope ?: ProjectScope.PUBLIC
        } else {
            val requested = ProjectScope.entries.firstOrNull { it.name == scopeNode.asString("") } ?: return requests.message(HttpStatus.BAD_REQUEST, "projectScope must be PUBLIC, PROTECTED or PRIVATE")
            if (requested == ProjectScope.PROTECTED && !organization) return requests.message(HttpStatus.BAD_REQUEST, "PROTECTED is only for organizations")
            // 포크로 비공개 코드가 공개되지 않게 원본보다 넓은 범위는 받지 않는다(D-169)
            val allowed = forks.allowedScopes(original, destination)
            if (requested !in allowed) return requests.message(HttpStatus.BAD_REQUEST, "projectScope must be one of ${allowed.joinToString { it.name }}, because a fork cannot be more visible than the original")
            requested
        }

        return try {
            val fork = forks.fork(original, destination, name, scope, user)
            ResponseEntity.status(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(linkedMapOf("result" to projectJson.project(fork, user)))
        } catch (e: dev.yona.domain.project.ProjectNameTakenException) {
            requests.message(HttpStatus.CONFLICT, e.holder.apiMessage)
        } catch (e: dev.yona.domain.project.ProjectChangedException) {
            throw e // 공통 처리기가 409로 답한다
        } catch (e: Exception) {
            log.error("Failed to fork \"{}/{}\"", original.owner, original.name, e)
            requests.message(HttpStatus.INTERNAL_SERVER_ERROR, "failed to fork the project")
        }
    }
}
