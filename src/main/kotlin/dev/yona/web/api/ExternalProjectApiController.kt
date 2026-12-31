package dev.yona.web.api

import dev.yona.security.SessionPermissions
import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.issue.AssigneeRepository
import dev.yona.domain.issue.IssueLabelRepository
import dev.yona.domain.issue.IssueLabelService
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.MilestoneRepository
import dev.yona.domain.issue.MilestoneService
import dev.yona.domain.notification.NotificationReceivers
import dev.yona.domain.project.DescriptionRules
import dev.yona.domain.project.ExternalProject
import dev.yona.domain.project.ExternalProjectService
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMemberService
import dev.yona.domain.project.ProjectNameTakenException
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.CurrentUserProvider
import dev.yona.util.SiteUrls
import dev.yona.web.access.IsAllowed
import dev.yona.web.access.IsCreatable
import dev.yona.web.error.ApiBadRequestException
import jakarta.persistence.EntityManager
import jakarta.servlet.http.HttpServletRequest
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseBody
import tools.jackson.core.StreamWriteFeature
import tools.jackson.databind.JsonNode
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import dev.yona.web.api.docs.*
import io.swagger.v3.oas.annotations.Operation as ApiOperation
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.parameters.RequestBody as BodyDoc

/**
 * 외부 도구가 쓰는 프로젝트 REST API이다. v1.6 `ProjectApi`의 `newProject`, `newLabel`, `exports`, `MilestoneApi.newMilestone`, `WatcherApi.getWatchers`,
 * `GlobalApi.hello`(`app/controllers/api/`)에 해당한다.
 */
@Controller
@ResponseBody
class ExternalProjectApiController(
    private val projectService: ProjectService,
    private val apiProjects: ApiProjects,
    private val projects: ProjectRepository,
    private val externalProjects: ExternalProjectService,
    private val organizations: OrganizationRepository,
    private val permissions: SessionPermissions,
    private val labelService: IssueLabelService,
    private val labels: IssueLabelRepository,
    private val milestoneService: MilestoneService,
    private val milestones: MilestoneRepository,
    private val issues: IssueRepository,
    private val postings: PostingRepository,
    private val assignees: AssigneeRepository,
    private val memberService: ProjectMemberService,
    private val userLookup: dev.yona.domain.user.UserLookup,
    private val receivers: NotificationReceivers,
    private val issueJson: IssueJson,
    private val users: UserRepository,
    private val requests: ApiRequests,
    private val accessControl: AccessControl,
    private val currentUserProvider: CurrentUserProvider,
    private val siteUrls: SiteUrls,
    private val messages: MessageSource,
    private val entityManager: EntityManager,
    private val mapper: tools.jackson.databind.json.JsonMapper,
    transactionManager: org.springframework.transaction.PlatformTransactionManager
) {

    private val readOnly = org.springframework.transaction.support.TransactionTemplate(transactionManager).apply { isReadOnly = true }

    private fun created(body: Any) = ResponseEntity.status(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(body)

    private fun ok(body: Any) = ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body)

    /** 서버가 살아 있는지 확인한다. */
    @ApiOperation(operationId = "hello", tags = [ApiTags.SYSTEM], summary = "서버 상태 확인", description = "서버가 살아 있으면 `{\"message\": \"I'm alive!\", \"ok\": true}`를 돌려준다. 토큰이 필요 없다.")
    @ApiResponse(responseCode = "200", description = "서버가 살아 있다.", content = [Content(schema = Schema(implementation = HelloResponse::class))])
    @GetMapping("/-_-api/v1/hello")
    fun hello(): Any = ok(linkedMapOf("message" to "I'm alive!", "ok" to true))

    // --- 프로젝트 만들기 ---

    /**
     * 프로젝트를 만든다. 사이트 관리자만 쓸 수 있다. 본문: `{"projectName", "projectDescription", "projectVcs", "projectScope", "members": [{"email", "role"}]}`.
     * 같은 이름의 프로젝트나 조직의 팀이 있으면 `400`과 `{"status": 409}`, 소유자가 조직이면 조직 관리자여야 한다. 이름 규칙([dev.yona.domain.project.ProjectNameRules])을 어기거나, 소유자가
     * 있는 사용자나 조직이 아니거나, 모르는 저장소 종류이면 `400`이다.
     */
    @ApiOperation(operationId = "createProject", tags = [ApiTags.PROJECT], summary = "프로젝트 만들기(사이트 관리자)", description = "프로젝트를 만든다. 사이트 관리자만 쓸 수 있다. 소유자가 조직이면 조직 관리자여야 한다. 소유자는 이미 있는 사용자나 조직이어야 하고 이름은 프로젝트 이름 규칙을 지켜야 한다. 같은 이름이 있으면 400과 `{\"status\": 409}`를 돌려준다. `members`에는 이메일로 구성원을 넣는다.")
    @BodyDoc(description = "만들 프로젝트", required = true, content = [Content(schema = Schema(implementation = ProjectCreateRequest::class))])
    @ApiResponse(responseCode = "201", description = "만든 프로젝트", content = [Content(schema = Schema(implementation = ProjectCreated::class))])
    @ApiResponse(responseCode = "400", description = "필수 항목이 빠졌거나 이름, 소유자, 저장소 종류가 틀렸거나 사이트 관리자가 아니거나 같은 이름이 있다(그때는 `status` 409와 이미 있는 프로젝트. 조직의 팀이 쓰는 이름이면 프로젝트 대신 `message`).", content = [Content(schema = Schema(implementation = ProjectCreateError::class))])
    @ApiResponse(responseCode = "409", description = "그 사이 다른 요청이 소유자인 조직의 이름을 바꿨다. 다른 작업이 끝나지 않아 15초 안에 시작하지 못한 때도 같다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PostMapping("/-_-api/v1/owners/{owner}/projects")
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED) // 이름을 잠근 뒤 먼저 끝난 요청이 보여야 한다([ProjectNameLocks])
    fun newProject(@PathVariable owner: String, request: HttpServletRequest): Any {
        val json = requests.json(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")
        val viewer = currentUserProvider.get().user
        if (viewer == null || !accessControl.isSiteManager(viewer)) return requests.message(HttpStatus.BAD_REQUEST, "User creation with api is allowed by Site admin only.")
        val name = json.findValue("projectName").text("projectName") ?: return requests.message(HttpStatus.BAD_REQUEST, "projectName is required")
        projectService.findByOwnerAndProjectName(owner, name)?.let { return conflict(it) }
        val organization = organizations.findByNameIgnoreCase(owner)
        if (organization != null && !permissions.organizationRole(viewer.id, organization.id, RoleType.ORG_ADMIN)) {
            return requests.message(HttpStatus.FORBIDDEN, "'${viewer.name}' has no permission")
        }
        // 저장소를 만들 때 같은 위치의 디렉터리를 먼저 지우므로, 다른 저장소를 가리킬 수 있는 이름은 여기서 거절한다
        if (dev.yona.domain.project.ProjectNameRules.violations(name).isNotEmpty()) return requests.message(HttpStatus.BAD_REQUEST, "invalid project name")
        // 주소에 적힌 표기가 아니라 등록된 이름으로 저장한다. 대소문자가 다르면 같은 사용자의 프로젝트가 두 소유자로 갈린다
        val registeredOwner = organization?.name ?: users.findByLoginIdIgnoreCase(owner)?.loginId ?: return requests.message(HttpStatus.BAD_REQUEST, "no owner by request")
        val vcs = json.findValue("projectVcs").text("projectVcs") ?: dev.yona.domain.vcs.VcsType.GIT.columnValue
        if (dev.yona.domain.vcs.VcsType.of(vcs) == null) return requests.message(HttpStatus.BAD_REQUEST, "projectVcs must be GIT, Subversion or Mercurial")
        val members = json.findValue("members")?.takeIf { it.isArray }?.toList().orEmpty().mapNotNull { node ->
            val user = node.findValue("email").text("email")?.let { userLookup.findByEmail(it) } ?: return@mapNotNull null
            user to node.findValue("role").text("role").orEmpty()
        }
        val overview = json.findValue("projectDescription").text("projectDescription").orEmpty()
        if (DescriptionRules.isTooLong(overview)) return requests.message(HttpStatus.BAD_REQUEST, "projectDescription must be at most ${DescriptionRules.MAX_LENGTH} characters")
        val project = try {
            externalProjects.create(ExternalProject(registeredOwner, name, overview, vcs, scope(json), members, createdDate(json)), viewer)
        } catch (e: ProjectNameTakenException) {
            // 위에서 확인한 뒤에 다른 요청이 먼저 만들었거나 조직의 팀이 쓰는 이름이다
            return projectService.findByOwnerAndProjectName(e.owner, e.name)?.let { conflict(it) }
                ?: ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body(linkedMapOf("status" to 409, "reason" to "Conflict", "message" to e.holder.apiMessage))
        }
        return created(projectNode(project))
    }

    /** 같은 이름의 프로젝트가 이미 있다는 400 응답이다(v1.6의 모양). */
    private fun conflict(existing: Project) =
        ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body(linkedMapOf("status" to 409, "reason" to "Conflict", "project" to projectNode(existing)))

    /** 요청의 `projectCreatedDate`이다. 이슈 가져오기와 같은 형식([ApiInstants.parseImported])을 받고, 없거나 형식이 틀리면 `null`이라 지금 시각을 쓴다. */
    private fun createdDate(json: JsonNode): java.util.Date? = ApiInstants.parseImported(json.findValue("projectCreatedDate").text("projectCreatedDate"))

    private fun scope(json: JsonNode): ProjectScope = when (json.findValue("projectScope").text("projectScope")) {
        "PUBLIC" -> ProjectScope.PUBLIC
        "PROTECTED" -> ProjectScope.PROTECTED
        else -> ProjectScope.PRIVATE
    }

    private fun projectNode(project: Project) = linkedMapOf("id" to project.id, "owner" to project.owner, "name" to project.name, "overview" to project.overview, "vcs" to project.vcs)

    // --- 라벨 만들기 ---

    /**
     * 라벨 여러 개를 만든다. 본문: `{"labels": [{"labelName", "labelColor", "category", "isExclusive"}]}`. 분류가 없으면 만들고, 새 분류의 단일 선택 여부는 `isExclusive`(없으면 `false`)를 따른다. 이미 있는 분류는 바꾸지 않는다.
     * 항목마다 `{"status": 201, ...}`, 이미 있으면 `{"status": 409, ...}`를 모아 `201`로 답한다.
     */
    @ApiOperation(operationId = "createLabels", tags = [ApiTags.LABEL], summary = "라벨 여러 개 만들기", description = "라벨을 한 번에 여러 개 만든다. 분류가 없으면 `isExclusive`(없으면 `false`)를 단일 선택 여부로 하여 만든다. 이미 있는 분류는 바꾸지 않는다. 항목마다 만들었으면 `status` 201, 이미 있으면 409를 모아 `201`로 답한다. 라벨을 만들 수 있어야 한다.")
    @BodyDoc(description = "만들 라벨", required = true, content = [Content(schema = Schema(implementation = LabelsCreateRequest::class))])
    @ApiResponse(responseCode = "201", description = "항목마다 결과", content = [Content(array = ArraySchema(schema = Schema(implementation = LabelCreatedItem::class)))])
    @ApiResponse(responseCode = "400", description = "`labels`가 배열이 아니거나 항목의 필수 값이 없거나 비었거나 255자를 넘거나 `labelColor`가 색이 아니다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "403", description = "프로젝트가 없거나 읽을 수 없거나 권한이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PostMapping("/-_-api/v1/owners/{owner}/projects/{projectName}/labels")
    @IsCreatable(ResourceType.ISSUE_LABEL)
    @Transactional
    fun newLabel(@PathVariable owner: String, @PathVariable projectName: String, request: HttpServletRequest): Any {
        val json = requests.json(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")
        val labelsNode = json.findValue("labels")
        if (labelsNode == null || !labelsNode.isArray) return requests.message(HttpStatus.BAD_REQUEST, "No issues key exists or value wasn't array!")
        val project = apiProjects.readable(owner, projectName, currentUserProvider.get().user)
        // 하나라도 틀리면 아무것도 만들지 않도록 먼저 모두 읽는다(이슈의 일괄 등록과 같다, A-700)
        val checked = labelsNode.toList().map { node ->
            val (name, color, categoryName) = listOf("labelName", "labelColor", "category").map { required(node, it) }
            if (!dev.yona.domain.issue.IssueLabelStyles.isColor(color)) return requests.message(HttpStatus.BAD_REQUEST, "labelColor must be a HEX, RGB or named color")
            NewLabel(node, name, color, categoryName)
        }
        val result = checked.map { (node, name, color, categoryName) ->
            val label = labelService.createLabel(project, name, color, categoryName, node.findValue("isExclusive")?.asBoolean(false) ?: false)
            if (label == null) {
                linkedMapOf("status" to 409, "reason" to "Conflict", "message" to messages.getMessage("label.error.duplicated", null, LocaleContextHolder.getLocale()), "user" to node)
            } else {
                linkedMapOf("status" to 201, "label" to label.name, "category" to label.category?.name, "labelColor" to label.color, "isExclusive" to label.category?.isExclusive)
            }
        }
        return created(result)
    }

    /** 등록할 라벨 한 개이다. [node]는 응답에 되돌려 줄 입력이다. */
    private data class NewLabel(val node: JsonNode, val name: String, val color: String, val category: String)

    /** 비어 있지 않고 열의 길이를 넘지 않는 [key] 항목의 글이다. 아니면 400이다. */
    private fun required(node: JsonNode, key: String): String {
        val value = node.findValue(key).text(key)
        if (value.isNullOrBlank()) throw ApiBadRequestException("$key is required")
        if (value.length > MAX_LENGTH) throw ApiBadRequestException("$key must be at most $MAX_LENGTH characters")
        return value
    }

    // --- 마일스톤 만들기 ---

    /**
     * 마일스톤 여러 개를 만든다. 본문: `{"milestones": [{"title", "description", "due_on", "state"}]}`. 같은 제목이 있으면 만들지 않고
     * `{"milestone": 입력, "message": 안내}`를 넣는다. `due_on`은 그날의 마지막 초로 맞춘다. 모두 `201`로 답한다.
     */
    @ApiOperation(operationId = "createMilestones", tags = [ApiTags.MILESTONE], summary = "마일스톤 여러 개 만들기", description = "마일스톤을 한 번에 여러 개 만든다. 같은 제목이 있으면 만들지 않고 안내를 담는다. `due_on`은 그날의 마지막 초로 맞춘다. 모두 `201`로 답한다.")
    @BodyDoc(description = "만들 마일스톤", required = true, content = [Content(schema = Schema(implementation = MilestonesCreateRequest::class))])
    @ApiResponse(responseCode = "201", description = "항목마다 만든 마일스톤이나 안내", content = [Content(array = ArraySchema(schema = Schema(implementation = MilestoneCreatedItem::class)))])
    @ApiResponse(responseCode = "400", description = "`milestones`가 배열이 아니거나 `title`이 비었거나 255자를 넘거나 값의 형식이 틀렸다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "403", description = "프로젝트가 없거나 읽을 수 없거나 권한이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PostMapping("/-_-api/v1/owners/{owner}/projects/{projectName}/milestones")
    @IsCreatable(ResourceType.MILESTONE)
    @Transactional
    fun newMilestone(@PathVariable owner: String, @PathVariable projectName: String, request: HttpServletRequest): Any {
        val json = requests.json(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")
        val milestonesNode = json.findValue("milestones")
        if (milestonesNode == null || !milestonesNode.isArray) return requests.message(HttpStatus.BAD_REQUEST, "No milestones key exists or value wasn't array!")
        val project = apiProjects.readable(owner, projectName, currentUserProvider.get().user)
        // 하나라도 틀리면 아무것도 만들지 않도록 제목을 먼저 모두 읽는다. 제목 항목이 없으면 v1.6처럼 `No title`이다
        val checked = milestonesNode.toList().map { node -> node to (if (node.findValue("title") == null) "No title" else required(node, "title")) }
        val result = checked.map { (node, title) ->
            if (milestones.existsByProjectIdAndTitle(requireNotNull(project.id), title)) {
                linkedMapOf("milestone" to node, "message" to messages.getMessage("milestone.title.duplicated", null, LocaleContextHolder.getLocale()))
            } else {
                val state = if (node.findValue("state").text("state").equals("closed", ignoreCase = true)) State.CLOSED else State.OPEN
                val milestone = milestoneService.create(project, title, node.findValue("description").text("description").orEmpty(), state, node.findValue("due_on").text("due_on")?.let { ApiDueDates.parse(it) })
                milestoneNode(milestone)
            }
        }
        return created(result)
    }

    private fun milestoneNode(m: dev.yona.domain.issue.Milestone): Map<String, Any?> {
        val node = linkedMapOf<String, Any?>("id" to m.id, "title" to m.title, "state" to m.state?.state, "description" to m.contents)
        m.dueDate?.let { node["due_on"] = LocalDateTime.ofInstant(it.toInstant(), ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")) }
        return node
    }

    // --- 내보내기 ---

    /**
     * 프로젝트의 구성원, 라벨, 이슈, 글, 마일스톤을 모두 내보낸다. 프로젝트를 지울 수 있는 사용자만 쓸 수 있다. 이슈와 글은 [EXPORT_CHUNK]건씩 읽어 바로 응답에 쓰므로
     * 큰 프로젝트도 전체를 메모리에 올리지 않는다. 묶음마다 짧은 트랜잭션에서 JSON 노드로 바꾸고 트랜잭션 밖에서 쓰므로 받는 쪽이 느려도 데이터베이스 연결을 쥐지 않는다. 남의 초안은 프로젝트 관리자에게도 보이지 않으므로 담지 않는다(D-163).
     *
     * 응답을 보내기 시작하기 전에 실패하면 500이고, 보내는 도중에 실패하면 응답을 끝맺지 않고 연결이 끊긴다. 받는 쪽은 연결이 정상으로 끝난 응답만 온전한 자료로 보아야 한다.
     */
    @ApiOperation(operationId = "exportProject", tags = [ApiTags.PROJECT], summary = "프로젝트 내보내기", description = "프로젝트의 구성원, 라벨, 이슈(본문과 댓글 포함), 글, 마일스톤을 모두 내보낸다. 초안은 내보내는 사람이 쓴 것만 담고 다른 사람의 초안은 뺀다. 이슈 이전 도구가 쓴다. 프로젝트를 지울 수 있는 사용자만 쓸 수 있다. 보내는 도중에 서버에서 실패하면 응답을 끝맺지 않고 연결을 끊는다.")
    @ApiResponse(responseCode = "200", description = "프로젝트 전체", content = [Content(schema = Schema(implementation = ProjectExport::class))])
    @ApiResponse(responseCode = "403", description = "프로젝트가 없거나 읽을 수 없거나 권한이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @GetMapping("/-_-api/v1/owners/{owner}/projects/{projectName}/exports")
    @IsAllowed(Operation.DELETE)
    fun exports(@PathVariable owner: String, @PathVariable projectName: String, request: HttpServletRequest, response: jakarta.servlet.http.HttpServletResponse): Any? {
        val viewerId = requireNotNull(currentUserProvider.get().user?.id)
        val head = requireNotNull(readOnly.execute { exportHead(apiProjects.readable(owner, projectName, currentUserProvider.get().user), viewerId) })
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        // 예외가 나면 생성기를 닫을 때 열린 배열과 객체를 닫거나 스트림을 끝맺거나 비우지 않게 한다. 그러지 않으면 일부만 담긴 자료가 올바른 JSON과 200으로 끝난다
        val writer = mapper.writer().without(StreamWriteFeature.AUTO_CLOSE_CONTENT).without(StreamWriteFeature.AUTO_CLOSE_TARGET).without(StreamWriteFeature.FLUSH_PASSED_TO_STREAM)
        writer.createGenerator(response.outputStream).use { json ->
            json.writeStartObject()
            head.node.forEach { (name, value) -> json.writePOJOProperty(name, value) }
            json.writeArrayPropertyStart("issues")
            inChunks("Issue", dev.yona.domain.issue.Issue::class.java, head.projectId, viewerId, { it.id }, { issueJson.of(it, request) }, json::writePOJO)
            json.writeEndArray()
            json.writeArrayPropertyStart("posts")
            inChunks("Posting", dev.yona.domain.board.Posting::class.java, head.projectId, viewerId, { it.id }, { issueJson.ofPostings(it) }, json::writePOJO)
            json.writeEndArray()
            json.writePOJOProperty("milestones", head.milestones)
            json.writeEndObject()
        }
        return null
    }

    /** 내보내기에서 이슈와 글을 뺀 나머지이다. 트랜잭션 밖에서 쓰므로 엔티티를 담지 않는다. */
    private class ExportHead(val projectId: Long, val node: Map<String, Any?>, val milestones: List<Map<String, Any?>>)

    private fun exportHead(project: Project, viewerId: Long): ExportHead {
        val projectId = requireNotNull(project.id)
        val members = memberService.members(project)
        val allMilestones = milestones.findByProjectId(projectId, org.springframework.data.domain.Sort.by("id"))
        val node = linkedMapOf<String, Any?>(
            "owner" to project.owner, "projectName" to project.name, "projectDescription" to project.overview, "projectCreatedDate" to issueJson.longDate(project.createdDate),
            "projectVcs" to project.vcs, "projectScope" to project.projectScope?.name,
            "assignees" to assignees.findByProjectIdOrderByIdAsc(projectId).mapNotNull { it.user }.map { person(it) },
            "authors" to authors(projectId, viewerId).map { person(it) },
            "memberCount" to members.size,
            "members" to members.mapNotNull { pu -> pu.user?.let { linkedMapOf("loginId" to it.loginId, "name" to it.name, "role" to pu.role?.name, "email" to it.email) } },
            "issueCount" to count("Issue", projectId, viewerId), "postCount" to count("Posting", projectId, viewerId), "milestoneCount" to allMilestones.size,
            "labels" to labels.findByProjectIdOrderByCategoryNameAscNameAsc(projectId).sortedBy { it.id }.map {
                linkedMapOf("labelName" to it.name, "labelColor" to it.color, "category" to it.category?.name, "isExclusive" to it.category?.isExclusive)
            }
        )
        val milestoneNodes = allMilestones.map { m ->
            linkedMapOf<String, Any?>("id" to m.id, "title" to m.title, "state" to m.state?.state, "description" to m.contents).also { n -> m.dueDate?.let { n["dueDate"] = issueJson.longDate(it) } }
        }
        return ExportHead(projectId, node, milestoneNodes)
    }

    /** 내보낼 [entity]의 조건이다. 남의 초안은 프로젝트 관리자에게도 보이지 않으므로 뺀다(D-163). */
    private fun exported(entity: String): String = "e.project.id = :id" + if (entity == "Issue") " and (e.isDraft is null or e.isDraft = false or e.authorId = :viewer)" else ""

    private fun <T : Any> exportQuery(jpql: String, type: Class<T>, projectId: Long, viewerId: Long) =
        entityManager.createQuery(jpql, type).setParameter("id", projectId).also { if (":viewer" in jpql) it.setParameter("viewer", viewerId) }

    private fun count(entity: String, projectId: Long, viewerId: Long): Long =
        exportQuery("select count(e) from $entity e where ${exported(entity)}", java.lang.Long::class.java, projectId, viewerId).singleResult.toLong()

    /** 프로젝트의 [entity]를 번호 순서로 [EXPORT_CHUNK]건씩 읽어 [write]에 하나씩 넘긴다. 읽고 [nodes]로 바꾸는 일은 묶음마다 읽기 전용 트랜잭션에서 하고, [write]는 트랜잭션 밖에서 부른다. */
    private fun <T : Any> inChunks(entity: String, type: Class<T>, projectId: Long, viewerId: Long, id: (T) -> Long?, nodes: (List<T>) -> List<Map<String, Any?>>, write: (Any) -> Unit) {
        var last = 0L
        do {
            val chunk = readOnly.execute {
                val found = exportQuery("select e from $entity e where ${exported(entity)} and e.id > :last order by e.id", type, projectId, viewerId).setParameter("last", last).setMaxResults(EXPORT_CHUNK).resultList
                if (found.isNotEmpty()) last = requireNotNull(id(found.last()))
                // 부르는 쪽의 트랜잭션에 합류했으면 읽은 것이 쌓이지 않게 비운다
                (if (found.isEmpty()) emptyList() else nodes(found)).also { entityManager.clear() }
            }.orEmpty()
            chunk.forEach(write)
        } while (chunk.size == EXPORT_CHUNK)
    }

    private fun person(user: User) = linkedMapOf("loginId" to user.loginId, "name" to user.name, "email" to user.email)

    /** 이슈나 글을 쓴 사용자와 이 프로젝트로 풀 리퀘스트를 보낸 사용자이다 (v1.6 `Project.findAuthors`). 남의 초안만 쓴 사용자는 뺀다. */
    private fun authors(projectId: Long, viewerId: Long): List<User> {
        val ids = LinkedHashSet<Long>()
        exportQuery("select distinct e.authorId from Issue e where ${exported("Issue")} and e.authorId is not null order by e.authorId", java.lang.Long::class.java, projectId, viewerId).resultList.forEach { ids.add(it.toLong()) }
        entityManager.createQuery("select distinct p.authorId from Posting p where p.project.id = :id and p.authorId is not null order by p.authorId", java.lang.Long::class.java).setParameter("id", projectId).resultList.forEach { ids.add(it.toLong()) }
        entityManager.createQuery("select distinct pr.contributor.id from PullRequest pr where pr.toProject.id = :id and pr.contributor is not null order by pr.contributor.id", java.lang.Long::class.java).setParameter("id", projectId).resultList.forEach { ids.add(it.toLong()) }
        val found = ids.chunked(IN_LIMIT).flatMap { users.findAllById(it) }.associateBy { it.id }
        return ids.mapNotNull { found[it] }
    }

    // --- 구독자 목록 ---

    /**
     * 이슈나 글의 구독자를 보여 준다(`type=issues` 또는 `posts`). 최대 100명까지 `{"name", "url"}`로 담고 전체 수를 함께 준다.
     * `type`이 없거나 다르면 빈 `200`이다.
     */
    @ApiOperation(operationId = "listWatchers", tags = [ApiTags.BOARD], summary = "구독자 목록", description = "이슈나 글을 지켜보는 사람을 최대 100명까지 돌려준다. `type`이 `issues`나 `posts`가 아니면 본문 없는 빈 `200`이다. 경로의 `number`는 `type`에 따라 이슈 번호나 글 번호이다.")
    @io.swagger.v3.oas.annotations.Parameter(name = "type", description = "구독자를 볼 대상", `in` = io.swagger.v3.oas.annotations.enums.ParameterIn.QUERY, example = "posts", schema = Schema(allowableValues = ["issues", "posts"]))
    @ApiResponse(responseCode = "200", description = "구독자 목록", content = [Content(schema = Schema(implementation = WatchersResponse::class))])
    @ApiResponse(responseCode = "404", description = "이슈나 글이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @GetMapping("/-_-api/v1/owners/{owner}/projects/{projectName}/posts/{number:[0-9]+}/watchers")
    @IsAllowed(Operation.READ)
    @Transactional(readOnly = true)
    fun getWatchers(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, @RequestParam(required = false) type: String?): Any {
        if (type != "issues" && type != "posts") return ResponseEntity.ok().build<Void>()
        val project = apiProjects.readable(owner, projectName, currentUserProvider.get().user)
        val watchers = if (type == "issues") {
            // 남의 초안은 없는 이슈와 같게 본다(A-711)
            val issue = issues.findByProjectIdAndNumber(requireNotNull(project.id), number)?.takeUnless { it.asResource().isHiddenDraftFrom(currentUserProvider.get().user) }
            receivers.issueWatchers(issue ?: return requests.notFound())
        } else {
            val posting = postings.findByProjectIdAndNumber(requireNotNull(project.id), number) ?: return requests.notFound()
            receivers.actualWatchers(ResourceType.BOARD_POST, requireNotNull(posting.id).toString(), listOfNotNull(posting.authorLoginId?.let { users.findByLoginIdIgnoreCase(it) }))
        }
        val listed = watchers.take(LIMIT).map { linkedMapOf("name" to it.name, "url" to siteUrls.path("/${it.loginId}")) }
        return ok(linkedMapOf("totalWatchers" to watchers.size, "watchersInList" to listed.size, "watchers" to listed))
    }

    private companion object {
        const val LIMIT = 100

        /** 내보내기가 한 번에 읽는 이슈나 글의 수이다. */
        const val EXPORT_CHUNK = 200

        /** 한 질의의 `in`에 넣는 번호의 최대 개수이다(SQL Server는 한 질의의 매개변수가 2,100개까지이다). */
        const val IN_LIMIT = 1000

        /** 이름, 색, 분류, 제목, 설명 열의 길이이다. */
        const val MAX_LENGTH = 255
    }
}
