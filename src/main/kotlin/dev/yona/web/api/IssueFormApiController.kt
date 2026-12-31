package dev.yona.web.api

import dev.yona.access.AccessControl
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.issue.IssueLabelService
import dev.yona.domain.issue.IssueListService
import dev.yona.domain.issue.TitleHeadService
import dev.yona.domain.project.ProjectService
import dev.yona.security.CurrentUserProvider
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.IsAllowed
import dev.yona.web.error.ErrorViews
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam

/**
 * 이슈 폼의 자동 완성 API이다. v1.6 `ProjectApi.titleHeads`와 `IssueApi.findAssignableUsersOfProject`
 * (`app/controllers/api/ProjectApi.java:527-582`, `app/controllers/api/IssueApi.java:738-800`)에 해당한다.
 *
 * 프로젝트를 읽을 수 있어야 하고 JSON을 받는 요청에만 답한다(아니면 `406`).
 */
@Controller
@AnonymousCheck
class IssueFormApiController(
    private val pullRequestAssignees: dev.yona.domain.pullrequest.PullRequestAssigneeService,
    private val projectService: ProjectService,
    private val titleHeadService: TitleHeadService,
    private val labelService: IssueLabelService,
    private val listService: IssueListService,
    private val accessControl: AccessControl,
    private val nodesOf: ApiUserNodes,
    private val currentUserProvider: CurrentUserProvider
) {

    /** 제목 머리말 자동 완성 후보이다. 검색어가 들어 있는 머리말 키워드와 프로젝트의 모든 라벨을 `{"result": [...]}`로 돌려준다. */
    @GetMapping("/{owner}/{projectName}/titleHeads")
    @IsAllowed(Operation.READ)
    @Transactional(readOnly = true)
    fun titleHeads(
        @PathVariable owner: String, @PathVariable projectName: String,
        @RequestParam(name = "query", defaultValue = "") query: String, request: HttpServletRequest
    ): Any {
        if (!nodesOf.acceptsJson(request)) return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build<Void>()
        val project = projectService.findByOwnerAndProjectName(owner, projectName) ?: return ErrorViews.notFound()
        val nodes = mutableListOf<Map<String, Any?>>()
        titleHeadService.search(project, query).forEach {
            nodes += linkedMapOf("name" to it.headKeyword, "frequency" to it.frequency, "category" to "", "searchText" to it.headKeyword)
        }
        labelService.labelsById(project).forEach { label ->
            nodes += linkedMapOf(
                "name" to label.name, "frequency" to 0, "category" to label.category?.name, "categoryId" to label.category?.id, "id" to label.id,
                "labelColor" to label.color, "isExclusive" to (label.category?.isExclusive == true), "searchText" to "${label.name}/${label.category?.name}"
            )
        }
        return nodesOf.json(mapOf("result" to nodes))
    }

    /**
     * 프로젝트의 담당자 후보이다. 검색어가 없으면 "나에게 할당"과 담당할 수 있는 사용자, 있으면 활성 사용자 검색 결과(최대 10명)이다.
     * 비공개 프로젝트의 검색 결과는 프로젝트를 열 수 있는 사람(구성원, 팀의 사람, 조직 관리자)으로 좁힌다(I-536). [target]이 `pullRequest`이면 풀 리퀘스트의 담당자로 정할 수 있는 사람만 나온다(I-444).
     */
    @GetMapping("/{owner}/{projectName}/assignableUsers")
    @IsAllowed(Operation.READ)
    @Transactional(readOnly = true)
    fun assignableUsers(
        @PathVariable owner: String, @PathVariable projectName: String,
        @RequestParam(name = "query", defaultValue = "") query: String,
        @RequestParam(name = "type", required = false) type: String?, request: HttpServletRequest,
        @RequestParam(name = "target", required = false) target: String? = null
    ): Any {
        if (!nodesOf.acceptsJson(request)) return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build<Void>()
        val project = projectService.findByOwnerAndProjectName(owner, projectName) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user
        // 풀 리퀘스트를 볼 수 없는 사람에게는 누가 볼 수 있는지도 알리지 않는다(I-619)
        if (target == "pullRequest" && accessControl.isCodeHidden(viewer, project)) return ErrorViews.forbidden()
        val nodes = mutableListOf<Map<String, Any?>>()
        val possible = if (target == "pullRequest") pullRequestAssignees.candidates(project, viewer) else null
        if (possible != null && query.isNotEmpty()) {
            // 이슈의 검색([ApiUserNodes.search])과 같이, `type`을 주면 그 항목이 똑같은 사람만이고 모르는 `type`이면 없다. 열 명을 넘으면 전체 수를 알린다
            val matching = possible.filter { who ->
                when (type.orEmpty().trim()) {
                    "" -> listOf(who.loginId, who.name, who.englishName).any { it?.contains(query, ignoreCase = true) == true }
                    "loginId" -> who.loginId == query; "name" -> who.name == query; "email" -> who.email == query; "englishName" -> who.englishName == query
                    else -> false
                }
            }
            matching.take(ApiUserNodes.MAX_FETCH_USERS).forEach { nodesOf.userNode(it, viewer, nodes) }
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).also { if (matching.size > ApiUserNodes.MAX_FETCH_USERS) it.header(HttpHeaders.CONTENT_RANGE, "items ${ApiUserNodes.MAX_FETCH_USERS}/${matching.size}") }.body(nodes)
        }

        if (query.isEmpty()) {
            viewer?.takeIf { me -> possible == null || possible.any { it.id == me.id } }?.let { nodesOf.customNode(it.loginId, nodesOf.message("issue.assignToMe"), nodes) }
            (possible ?: listService.assignableUsers(project, viewer, accessControl.isSiteManager(viewer))).forEach { nodesOf.userNode(it, viewer, nodes) }
            return nodesOf.json(nodes)
        }

        val found = nodesOf.searchCandidates(project, query, type, viewer?.takeIf(accessControl::isSiteManager))
        nodesOf.exactFirst(found.items, { listService.assignees(project, null) }, query, type).forEach { nodesOf.userNode(it, viewer, nodes) }
        val builder = ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
        if (found.total > ApiUserNodes.MAX_FETCH_USERS) builder.header(HttpHeaders.CONTENT_RANGE, "items ${ApiUserNodes.MAX_FETCH_USERS}/${found.total}")
        return builder.body(nodes)
    }

}
