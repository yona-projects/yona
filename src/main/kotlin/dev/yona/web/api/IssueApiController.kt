package dev.yona.web.api

import dev.yona.access.AccessControl
import dev.yona.access.GlobalResource
import dev.yona.access.asResource
import dev.yona.domain.comment.IssueCommentRepository
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueCommentService
import dev.yona.domain.issue.IssueListService
import dev.yona.domain.issue.IssueMassUpdateService
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.IssueSharerRepository
import dev.yona.domain.issue.IssueSharerService
import dev.yona.domain.issue.IssueService
import dev.yona.domain.issue.MassEdit
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.domain.user.UserDisplay
import dev.yona.domain.user.UserRepository
import dev.yona.security.CurrentUserProvider
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.IsAllowed
import dev.yona.web.access.NullProjectCheck
import dev.yona.web.error.ErrorViews
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseBody
import java.security.MessageDigest

/**
 * 이슈 화면이 쓰는 JSON API이다. v1.6 `IssueApi`(`app/controllers/api/IssueApi.java`)의 담당자, 공유자, 가중치, 변경 감지, 본문과 댓글 갱신에 해당한다.
 *
 * 이슈 메뉴를 끈 프로젝트에서는 화면처럼 모두 404이다(A-464).
 *
 * JSON을 요구하는 요청에 JSON이 아닌 본문이 오면 `400`(`Expecting Json data`)이다. 다른 사람이 먼저 고친 본문을 덮어쓰려 하면 `409`이다.
 */
@Controller
@AnonymousCheck
@ResponseBody
class IssueApiController(
    private val projectService: ProjectService,
    private val issues: IssueRepository,
    private val comments: IssueCommentRepository,
    private val sharers: IssueSharerRepository,
    private val sharerService: IssueSharerService,
    private val issueService: IssueService,
    private val commentService: IssueCommentService,
    private val massService: IssueMassUpdateService,
    private val listService: IssueListService,
    private val nodesOf: ApiUserNodes,
    private val receivers: dev.yona.domain.notification.NotificationReceivers,
    private val issueJson: IssueJson,
    private val users: UserRepository,
    private val accessControl: AccessControl,
    private val currentUserProvider: CurrentUserProvider,
    private val requests: ApiRequests
) {
    // --- 담당자 ---

    /**
     * 이슈의 담당자 후보이다. 검색어가 없으면 "나에게 할당", 작성자, "담당자 없음", 현재 담당자, 담당할 수 있는 사용자 순이고,
     * 있으면 활성 사용자 검색 결과(최대 10명)이다. 비공개 프로젝트의 검색은 프로젝트를 열 수 있는 사람(구성원, 팀의 사람, 조직 관리자)만 찾는다(I-536).
     */
    @GetMapping("/{owner}/{projectName}/issue/{number}/assignableUsers")
    @IsAllowed(Operation.READ)
    @Transactional(readOnly = true)
    fun assignableUsers(
        @PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long,
        @RequestParam(name = "query", defaultValue = "") query: String, @RequestParam(name = "type", required = false) type: String?, request: HttpServletRequest
    ): Any {
        if (!nodesOf.acceptsJson(request)) return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build<Void>()
        val (project, issue) = find(owner, projectName, number) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user
        val nodes = mutableListOf<Map<String, Any?>>()

        if (query.isEmpty()) {
            val assignable = listService.assignableUsers(project, viewer, accessControl.isSiteManager(viewer))
            // 잠긴 계정이나 프로젝트를 열 수 없게 된 작성자에게는 맡길 수 없다(I-573, I-620)
            val author = issue.authorId?.let { users.findById(it).orElse(null) }?.takeIf { who -> who.state == dev.yona.domain.enumeration.UserState.ACTIVE && (project.isPublic() || assignable.any { it.id == who.id }) }
            val assignee = issue.assignee?.user
            val viewerLogin = viewer?.loginId.orEmpty()
            if (assignee != null) {
                if (viewerLogin != assignee.loginId) nodesOf.customNode(viewerLogin, nodesOf.message("issue.assignToMe"), nodes)
                if (author != null && author.loginId != viewerLogin && author.loginId != assignee.loginId) nodesOf.customNode(author.loginId, nodesOf.message("issue.assignToAuthor"), nodes)
                nodesOf.customNode("", nodesOf.message("issue.noAssignee"), nodes)
                nodesOf.userNode(assignee, viewer, nodes)
            } else {
                nodesOf.customNode(viewerLogin, nodesOf.message("issue.assignToMe"), nodes)
                if (author != null && author.loginId != viewerLogin) nodesOf.customNode(author.loginId, nodesOf.message("issue.assignToAuthor"), nodes)
            }
            (assignable + listOfNotNull(assignee).filter { a -> assignable.none { it.id == a.id } }).forEach { nodesOf.userNode(it, viewer, nodes) }
            return nodesOf.json(nodes)
        }

        val found = nodesOf.searchCandidates(project, query, type, viewer?.takeIf(accessControl::isSiteManager))
        nodesOf.exactFirst(found.items, { listService.assignees(project, null) }, query, type).forEach { nodesOf.userNode(it, viewer, nodes) }
        val builder = ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
        if (found.total > ApiUserNodes.MAX_FETCH_USERS) builder.header(HttpHeaders.CONTENT_RANGE, "items ${ApiUserNodes.MAX_FETCH_USERS}/${found.total}")
        return builder.body(nodes)
    }

    /**
     * 담당자를 바꾼다. 본문은 `{"assignees": ["로그인아이디"]}`이다. 로그인 아이디가 비었거나 없는 사용자이면 담당자를 비운다.
     * 수정 권한이 없으면 403이다(v1.6은 아무것도 바꾸지 않고 이슈 주소만 돌려줬다. 보안 보강, A-459).
     */
    @PostMapping("/{owner}/{projectName}/issue/{number}/assignees")
    @NullProjectCheck
    @Transactional
    fun updateAssignees(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, request: HttpServletRequest): Any {
        val json = requests.json(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")
        val (project, issue) = find(owner, projectName, number) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user
        if (viewer == null || !accessControl.isAllowed(viewer, issue.asResource(), Operation.UPDATE)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden")
        val result = linkedMapOf<String, Any?>()
        val assignees = json.findValue("assignees")
        if (assignees == null || assignees.size() == 0) return requests.message(HttpStatus.BAD_REQUEST, "No assignee")
        for (item in assignees) {
            val target = users.findByLoginIdIgnoreCase(item.asString(""))
            massService.apply(issue, viewer, MassEdit(assigneeId = target?.id ?: MassEdit.NONE))
            result["assignee"] = linkedMapOf("loginId" to target?.loginId.orEmpty(), "name" to (target?.let { UserDisplay.of(it, viewer.lang) } ?: nodesOf.message("common.none")))
        }
        // v1.6 IssueApi.updateAssginees: 요청 경로 변수로 역방향 라우트를 만들어 구간마다 퍼센트 인코딩한다
        result["issue"] = dev.yona.util.UrlPaths.projectPath(owner, projectName) + "/issue/$number"
        return nodesOf.json(result)
    }

    // --- 공유자 ---

    /** 로그인 아이디(쉼표로 구분)로 이슈의 공유자를 찾아 추가한 날짜 순으로 돌려준다. */
    @GetMapping("/{owner}/{projectName}/issue/{number}/findSharer")
    @IsAllowed(Operation.READ)
    @Transactional(readOnly = true)
    fun findSharer(
        @PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long,
        @RequestParam(name = "query", defaultValue = "") query: String, request: HttpServletRequest
    ): Any {
        if (!nodesOf.acceptsJson(request)) return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build<Void>()
        val (_, issue) = find(owner, projectName, number) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user
        val nodes = mutableListOf<Map<String, Any?>>()
        sharers.findByIssueIdAndLoginIdInOrderByCreatedAscIdAsc(requireNotNull(issue.id), query.split(",")).mapNotNull { it.user }.forEach { nodesOf.userNode(it, viewer, nodes) }
        return nodesOf.json(nodes)
    }

    /** 공유할 수 있는 사용자(활성 사용자)와 공개 프로젝트를 이름으로 찾는다. 합쳐서 10개를 넘으면 각각 5개까지만 보이고 `Content-Range`를 붙인다. */
    @GetMapping("/{owner}/{projectName}/issue/{number}/sharableUsers")
    @IsAllowed(Operation.READ)
    @Transactional(readOnly = true)
    fun sharableUsers(
        @PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long,
        @RequestParam(name = "query", defaultValue = "") query: String, @RequestParam(name = "type", required = false) type: String?, request: HttpServletRequest
    ): Any {
        if (!nodesOf.acceptsJson(request)) return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build<Void>()
        val viewer = currentUserProvider.get().user
        val foundUsers = nodesOf.search(query, type)
        val foundProjects = nodesOf.searchPublicProjects(query)
        val total = foundUsers.total + foundProjects.total
        val limit = if (total > ApiUserNodes.MAX_FETCH_USERS) ApiUserNodes.MAX_FETCH_USERS / 2 else Int.MAX_VALUE
        val nodes = mutableListOf<Map<String, Any?>>()
        foundUsers.items.take(limit).forEach { nodesOf.userNode(it, viewer, nodes) }
        foundProjects.items.take(limit).forEach {
            val node = linkedMapOf<String, Any?>("loginId" to it.id, "name" to "${it.owner}/${it.name}", "avatarUrl" to "", "type" to "project")
            if (node !in nodes) nodes += node
        }
        val builder = ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
        if (total > ApiUserNodes.MAX_FETCH_USERS) builder.header(HttpHeaders.CONTENT_RANGE, "items ${ApiUserNodes.MAX_FETCH_USERS}/$total")
        return builder.body(nodes)
    }

    /** 공유자를 추가하거나 삭제한다. 본문은 `{"sharer": {"loginId", "type": "user|project"}, "action": "add|delete"}`이다. */
    @PostMapping("/{owner}/{projectName}/issue/{number}/share")
    @NullProjectCheck
    @Transactional
    fun updateSharer(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, request: HttpServletRequest): Any {
        val json = requests.json(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")
        val (_, issue) = find(owner, projectName, number) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user
        if (viewer == null || !accessControl.isAllowed(viewer, issue.asResource(), Operation.UPDATE)) return requests.message(HttpStatus.FORBIDDEN, "Permission denied")
        val sharer = json.findValue("sharer")
        if (sharer == null || sharer.size() == 0) return requests.message(HttpStatus.BAD_REQUEST, "No sharer")
        val action = json.findValue("action")?.asString("").orEmpty()
        val add = when {
            action.equals("add", ignoreCase = true) -> true
            action.equals("delete", ignoreCase = true) -> false
            else -> return requests.message(HttpStatus.BAD_REQUEST, "Unsupported action: $action")
        }
        val loginId = sharer.findValue("loginId")?.asString("").orEmpty()
        val change = if (sharer.findValue("type")?.asString("") == "project") {
            // 읽을 수 없는 프로젝트는 없는 번호와 같게 거절한다. v1.6은 확인하지 않아 비공개 프로젝트의 이름과 구성원이 드러났다(A-673)
            loginId.toLongOrNull()?.takeIf { accessControl.isAllowed(viewer, GlobalResource(it.toString(), ResourceType.PROJECT), Operation.READ) }
                ?.let { sharerService.changeByProject(issue, viewer, it, add) }
        } else {
            sharerService.changeByUser(issue, viewer, loginId, add, viewer.lang)
        } ?: return requests.message(HttpStatus.BAD_REQUEST, "Wrong sharer: $loginId")
        return nodesOf.json(linkedMapOf("action" to change.action, "sharer" to change.name))
    }

    // --- 가중치 ---

    @PostMapping("/{owner}/{projectName}/issue/{number}/upvoteWeight")
    @NullProjectCheck
    @Transactional
    fun upvoteWeight(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long): Any = weight(owner, projectName, number, 1)

    @PostMapping("/{owner}/{projectName}/issue/{number}/downvoteWeight")
    @NullProjectCheck
    @Transactional
    fun downvoteWeight(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long): Any = weight(owner, projectName, number, -1)

    private fun weight(owner: String, projectName: String, number: Long, delta: Int): Any {
        val (_, issue) = find(owner, projectName, number) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user
        if (viewer == null || !accessControl.isAllowed(viewer, issue.asResource(), Operation.UPDATE)) return requests.message(HttpStatus.FORBIDDEN, "Permission denied")
        return nodesOf.json(linkedMapOf("weight" to issueService.adjustWeight(issue, delta)))
    }

    // --- 변경 감지 ---

    /** 열려 있는 이슈 화면이 주기적으로 부르는 변경 감지이다. 본문 체크섬과 댓글 수를 비교해 결과를 돌려준다. */
    @PostMapping("/{owner}/{projectName}/issue/{number}/detectChange")
    @NullProjectCheck
    @Transactional(readOnly = true)
    fun detectChange(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, request: HttpServletRequest): Any {
        val viewer = currentUserProvider.get().user ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val json = requests.json(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")
        val (_, issue) = find(owner, projectName, number) ?: return ErrorViews.notFound()
        // 이슈 보기와 같은 규칙이다. 이슈만 공유받은 비구성원도 댓글을 쓰므로 프로젝트의 읽기 권한을 요구하지 않는다
        if (!accessControl.isAllowed(viewer, issue.asResource(), Operation.READ)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        val result = linkedMapOf<String, Any?>()
        val received = json.findValue("issueBodyChecksum")?.asString("").orEmpty()
        val receivedCount = json.findValue("numOfComments")?.asInt(0) ?: 0
        // 열어 둔 화면마다 주기적으로 부르므로 댓글은 세기만 하고, 늘었을 때만 마지막 하나를 읽는다
        val count = comments.countByIssueId(requireNotNull(issue.id)).toInt()
        if (receivedCount < count) {
            result["commentAuthorName"] = comments.findFirstByIssueIdOrderByCreatedDateDescIdDesc(requireNotNull(issue.id))?.authorLoginId?.let { users.findByLoginIdIgnoreCase(it) }?.let { UserDisplay.of(it, viewer.lang) }
        }
        val hex = sha1(issue.body.orEmpty())
        result["issueBodyChanged"] = hex != received
        result["numOfComments"] = count
        result["issueBodyChecksum"] = hex
        result["issueUpdateDate"] = issue.updatedDate?.time
        result["result"] = "ok"
        return nodesOf.json(result)
    }

    // --- 댓글 알림 수신자 미리 보기 ---

    /**
     * 댓글을 쓰는 중에 알림을 받을 사용자를 미리 보여 준다. 본문: `{"comment", "parentCommentId"}`(한 줄 댓글이면 부모 댓글 번호).
     * 응답: `{"receivers": [사용자 노드]}`. 이슈를 읽을 수 있어야 한다. v1.6은 권한을 확인하지 않는다. 부른 조직, 팀, 프로젝트의 구성원을 볼 수 없는 사람에게는 그 구성원을 알리지 않는다.
     */
    @PostMapping("/{owner}/{projectName}/issue/{number}/commentNotiReceivers")
    @NullProjectCheck
    @Transactional(readOnly = true)
    fun commentNotiReceivers(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, request: HttpServletRequest): Any {
        val json = requests.json(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")
        val (_, issue) = find(owner, projectName, number) ?: return ErrorViews.notFound()
        // 이슈 보기와 같은 규칙이다. 이슈만 공유받은 비구성원도 댓글을 쓰므로 프로젝트의 읽기 권한을 요구하지 않는다
        val viewer = currentUserProvider.get().user
        if (!accessControl.isAllowed(viewer, issue.asResource(), Operation.READ)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        val parentId = json.findValue("parentCommentId")?.asString("")?.takeIf { it.isNotBlank() }?.toLongOrNull()
        val parent = parentId?.let { comments.findById(it).orElse(null) }?.takeIf { it.issue?.id == issue.id }
        val set = receivers.previewOfIssueComment(issue, json.findValue("comment")?.asString("").orEmpty(), parent, viewer)
        val nodes = mutableListOf<Map<String, Any?>>()
        set.forEach { nodesOf.userNode(it, viewer, nodes) }
        return nodesOf.json(linkedMapOf("receivers" to nodes))
    }

    // --- 본문, 댓글 갱신 ---

    /** 체크리스트 갱신으로 이슈 본문을 바꾼다. 본문: `{"content", "original"}`. `original`이 저장된 본문과 다르면 `409`이다. */
    @PatchMapping("/{owner}/{projectName}/issue/{number}/content")
    @NullProjectCheck
    @Transactional
    fun updateIssueContent(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, request: HttpServletRequest): Any {
        val viewer = currentUserProvider.get().user ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val json = requests.json(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")
        val (_, issue) = find(owner, projectName, number) ?: return ErrorViews.notFound()
        if (!accessControl.isAllowed(viewer, issue.asResource(), Operation.UPDATE)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        if (modifiedByOthers(issue.body.orEmpty(), json.findValue("original")?.asString("").orEmpty())) return conflicted(issue.body.orEmpty())
        issueService.replaceBody(issue, json.findValue("content")?.asString("").orEmpty())
        return nodesOf.json(issueJson.of(issue, request))
    }

    /**
     * 체크리스트 갱신으로 댓글 내용을 바꾼다. 화면은 `PATCH /:user/:project/issue/:number/comments/:id`, 외부 API는 `PUT`을 쓴다.
     * 응답의 `author`는 댓글을 쓴 사람이 아니라 고친 사람이다. v1.6의 계약이라 그대로 둔다. 외부 REST의 `editIssueComment`는 쓴 사람을 돌려준다.
     */
    @PatchMapping("/{owner}/{projectName}/issue/{number:[0-9]+}/comments/{commentId}")
    @NullProjectCheck
    @Transactional
    fun updateIssueComment(
        @PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, @PathVariable commentId: Long, request: HttpServletRequest
    ): Any = replaceComment(owner, projectName, number, commentId, request)

    /** 외부 API용 같은 처리이다. 응답의 `author`도 고친 사람이다. */
    @PutMapping("/{owner}/{projectName}/issue/{number}/comments/{commentId}")
    @NullProjectCheck
    @Transactional
    fun updateIssueCommentByApi(
        @PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, @PathVariable commentId: Long, request: HttpServletRequest
    ): Any = replaceComment(owner, projectName, number, commentId, request)

    private fun replaceComment(
        @PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, @PathVariable commentId: Long, request: HttpServletRequest
    ): Any {
        val viewer = currentUserProvider.get().user ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val json = requests.json(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")
        val (_, issue) = find(owner, projectName, number) ?: return ErrorViews.notFound()
        val comment = comments.findById(commentId).orElse(null)?.takeIf { it.issue?.id == issue.id } ?: return ErrorViews.notFound()
        // 권한 검사를 충돌 검사보다 먼저 한다. v1.6은 순서가 반대라 권한이 없어도 409와 함께 댓글 원문을 돌려주었다(C093, C056)
        if (!accessControl.isAllowed(viewer, comment.asResource(), Operation.UPDATE)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        if (modifiedByOthers(comment.contents.orEmpty(), json.findValue("original")?.asString("").orEmpty())) return conflicted(comment.contents.orEmpty())
        commentService.replaceContents(comment, json.findValue("content")?.asString("").orEmpty())
        val node = linkedMapOf<String, Any?>("id" to comment.id, "contents" to comment.contents, "createdDate" to issueJson.iso(comment.createdDate))
        // v1.6처럼 댓글의 작성자가 아니라 고친 사람이다
        node["author"] = linkedMapOf("id" to viewer.id, "loginId" to viewer.loginId, "name" to viewer.name)
        return nodesOf.json(linkedMapOf("result" to node))
    }

    // --- 도우미 ---

    private fun find(owner: String, projectName: String, number: Long): Pair<Project, Issue>? {
        val project = projectService.findByOwnerAndProjectName(owner, projectName) ?: return null
        val issue = issues.findByProjectIdAndNumber(requireNotNull(project.id), number) ?: return null
        // 남의 초안은 없는 이슈와 같게 본다. 댓글 수나 참여자처럼 본문이 아닌 정보도 알리지 않는다(A-711)
        if (issue.asResource().isHiddenDraftFrom(currentUserProvider.get().user)) return null
        return project to issue
    }

    private fun conflicted(stored: String): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON).body(mapOf("message" to "Already modified by someone.", "storedContent" to stored))

    /** 화면의 텍스트 영역은 줄 끝 `\r`을 지우므로, 두 본문에서 `\r`을 지우고 앞뒤 공백을 뗀 SHA-1을 비교한다 (v1.6 `isModifiedByOthers`). */
    private fun modifiedByOthers(current: String, fromView: String): Boolean =
        sha1(current.replace("\r", "").trim()) != sha1(fromView.replace("\r", "").trim())

    private fun sha1(text: String): String = MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
