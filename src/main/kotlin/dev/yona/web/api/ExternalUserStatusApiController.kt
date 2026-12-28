package dev.yona.web.api

import dev.yona.access.AccessControl
import dev.yona.access.ReadConditions
import dev.yona.access.ResourceLookup
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.State
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueSearchService
import dev.yona.domain.notification.NotificationEvent
import dev.yona.domain.notification.NotificationEventRepository
import dev.yona.domain.notification.NotificationMessages
import dev.yona.domain.project.ProjectService
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.OAuthOrgPolicyGuard
import dev.yona.web.access.AnonymousCheck
import jakarta.persistence.EntityManager
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ResponseBody
import dev.yona.web.api.docs.*
import io.swagger.v3.oas.annotations.Operation as ApiOperation
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.parameters.RequestBody as BodyDoc

/**
 * 사용자 현황 REST이다(로드맵 X-37e, `decisions.md` D-52). `gh status`처럼 토큰 주인에게 걸린 일을 한 번에 준다: 담당 이슈, 담당 풀 리퀘스트, 리뷰 요청, 멘션된 이슈, 최근 알림.
 * 각 구역은 열림과 닫힘 수(`openCount`, `closedCount`)와 최근 수정 순서의 항목(`items`, `limit`개까지)이며, 토큰 주인이 읽을 수 없는 프로젝트의 것은 세지도 보이지도 않는다
 * (D-36 4번). 항목의 모양은 이슈 목록(`IssueSummary`)과 풀 리퀘스트(`PullRequestDetail`)와 같다. 개인의 비공개 프로젝트까지 걸리므로 범위는 `repo`이다.
 */
@Controller
@AnonymousCheck
@ResponseBody
class ExternalUserStatusApiController(
    private val entityManager: EntityManager,
    private val issueSearch: IssueSearchService,
    private val users: UserRepository,
    private val notificationEvents: NotificationEventRepository,
    private val notificationMessages: NotificationMessages,
    private val projectJson: ProjectJson,
    private val pullRequestJson: PullRequestJson,
    private val requests: ApiRequests,
    private val accessControl: AccessControl,
    private val readConditions: ReadConditions,
    private val resources: ResourceLookup,
    private val projectService: ProjectService,
    private val orgPolicy: OAuthOrgPolicyGuard
) {

    /**
     * 토큰 주인이 누구인지 알려 준다(GitHub의 `GET /user`, 로드맵 X-37i, `decisions.md` D-52, A-282). 범위가 필요 없고 유효한 토큰만 있으면 된다. CLI가 로그인 직후 로그인 ID를 알아
     * Git 자격 증명(사용자 이름은 토큰 주인의 로그인 ID와 같아야 한다)에 쓴다. 결과: `{"loginId", "name", "email", "siteAdmin", "scopes": [토큰의 범위]}`.
     */
    @ApiOperation(operationId = "getCurrentUser", tags = [ApiTags.USER], summary = "토큰 주인 조회", description = "토큰 주인의 로그인 ID, 이름, 이메일, 사이트 관리자 여부와 토큰이 가진 범위를 돌려준다(GitHub의 `GET /user`). 범위는 필요 없고 유효한 토큰만 있으면 된다. CLI가 로그인 직후 Git 자격 증명에 쓸 로그인 ID를 알아내는 데 쓴다.")
    @ApiResponse(responseCode = "200", description = "토큰 주인", content = [Content(schema = Schema(implementation = CurrentUserResponse::class))])
    @ApiResponse(responseCode = "401", description = "토큰이 없거나 올바르지 않다.")
    @GetMapping("/-_-api/v1/user")
    @Transactional(readOnly = true)
    fun currentUser(request: HttpServletRequest): Any {
        val user = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val scopes = (org.springframework.security.core.context.SecurityContextHolder.getContext().authentication as? dev.yona.security.YonaAuthentication)?.scopes.orEmpty()
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(
            linkedMapOf("loginId" to user.loginId, "name" to user.name, "email" to user.email, "siteAdmin" to accessControl.isSiteManager(user), "scopes" to scopes.toList())
        )
    }

    /**
     * 토큰 주인의 현황이다. 쿼리 `limit`(1에서 100, 기본 10)은 구역마다 보여 줄 항목 수이다. 틀리면 400이다.
     * 결과: `{"assignedIssues", "assignedPullRequests", "reviewRequests", "mentionedIssues": {"openCount", "closedCount", "items"}, "notifications": [...]}`.
     */
    @ApiOperation(operationId = "getMyStatus", tags = [ApiTags.USER], summary = "내 현황", description = "토큰 주인에게 걸린 일을 한 번에 돌려준다: 담당 이슈, 담당 풀 리퀘스트, 리뷰 요청, 멘션된 이슈(구역마다 열림과 닫힘 수와 열린 항목), 최근 알림 10건. 토큰 주인이 읽을 수 없는 프로젝트의 풀 리퀘스트와 알림은 세지도 보이지도 않는다(담당자로 지정된 이슈는 v1.6처럼 읽을 수 있다). 비공개 프로젝트까지 걸리므로 `repo` 범위가 필요하다.")
    @io.swagger.v3.oas.annotations.Parameter(name = "limit", description = "구역마다 보여 줄 항목 수(1에서 100)", `in` = io.swagger.v3.oas.annotations.enums.ParameterIn.QUERY, example = "10")
    @ApiResponse(responseCode = "200", description = "현황", content = [Content(schema = Schema(implementation = UserStatusResponse::class))])
    @ApiResponse(responseCode = "400", description = "`limit`이 틀렸다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @GetMapping("/-_-api/v1/user/status")
    @Transactional(readOnly = true)
    fun status(request: HttpServletRequest): Any {
        val user = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val limit = request.getParameter("limit")?.let { it.toIntOrNull()?.takeIf { n -> n in 1..MAX_LIMIT } ?: return requests.message(HttpStatus.BAD_REQUEST, "limit must be 1 to $MAX_LIMIT") } ?: DEFAULT_LIMIT
        val me = requireNotNull(user.id)

        val assigned = issueSection(user, listOf(null), limit) { "i.assignee.id in (select a.id from Assignee a where a.user.id = :me)" to mapOf("me" to me) }
        // 멘션 기록은 대상의 번호를 문자열로 담아 질의로 이을 수 없으므로 번호를 나누어 묻는다
        val mentioned = issueSection(user, issueSearch.mentioningIssueIds(me).chunked(ID_CHUNK), limit) { ids -> "i.id in :ids" to mapOf("ids" to ids) }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(
            linkedMapOf(
                "assignedIssues" to assigned, "assignedPullRequests" to pullSection(user, "pr.assignees", limit),
                "reviewRequests" to pullSection(user, "pr.reviewRequests", limit), "mentionedIssues" to mentioned,
                "notifications" to recentNotifications(user).map { event ->
                    val sender = event.senderId?.let { users.findById(it).orElse(null) }
                    linkedMapOf(
                        "id" to event.id, "type" to event.eventType?.name, "title" to event.title, "url" to notificationMessages.urlToView(event),
                        "createdAt" to pullRequestJson.iso(event.created), "sender" to pullRequestJson.user(sender)
                    )
                }
            )
        )
    }

    /**
     * 읽을 수 있는 이슈의 열림과 닫힘 수와, 열린 것 가운데 최근에 고친 [limit]개이다. 초안은 뺀다. 개수와 읽기 권한은 질의가 구하므로 이슈가 많아도 질의 수가 늘지 않는다.
     * [condition]은 [groups]의 값마다 이슈를 고르는 조건과 매개변수를 만든다. 나누어 물은 결과는 합친다.
     */
    private fun <G> issueSection(user: User, groups: List<G>, limit: Int, condition: (G) -> Pair<String, Map<String, Any>>): Map<String, Any?> {
        val readable = readConditions.issue(user, "i")
        val counts = HashMap<State?, Long>()
        val open = groups.flatMap { group ->
            val (clause, parameters) = condition(group)
            val where = "where $clause and (i.isDraft is null or i.isDraft = false) and ${readable.clause}"
            fun <T> query(jpql: String, type: Class<T>) = entityManager.createQuery(jpql, type).also { q -> parameters.forEach { (name, value) -> q.setParameter(name, value) }; readable.bind(q) }
            query("select i.state, count(i) from Issue i $where group by i.state", Array<Any?>::class.java).resultList.forEach { (state, count) -> counts.merge(state as State?, count as Long) { a, b -> a + b } }
            query("select i from Issue i $where and i.state = :open order by i.updatedDate desc, i.id desc", Issue::class.java).setParameter("open", State.OPEN).setMaxResults(limit).resultList
        }
        val items = if (groups.size > 1) open.sortedWith(compareByDescending<Issue> { it.updatedDate }.thenByDescending { it.id }).take(limit) else open
        return linkedMapOf(
            "openCount" to (counts[State.OPEN] ?: 0L), "closedCount" to (counts[State.CLOSED] ?: 0L),
            "items" to items.map { projectJson.issueSummary(it, it.authorId?.let { id -> users.findById(id).orElse(null) }) }
        )
    }

    /** [people](`pr.assignees`, `pr.reviewRequests`)에 [user]가 있는 풀 리퀘스트의 열림과 닫힘(병합 포함) 수와, 열린 것 가운데 최근에 고친 [limit]개이다. */
    private fun pullSection(user: User, people: String, limit: Int): Map<String, Any?> {
        val readable = readConditions.pullRequestProject(user, "pr.toProject")
        val from = "from PullRequest pr join $people person where person.id = :me and ${readable.clause}"
        fun <T> query(jpql: String, type: Class<T>) = entityManager.createQuery(jpql, type).setParameter("me", requireNotNull(user.id)).also { readable.bind(it) }
        val counts = query("select pr.state, count(pr) $from group by pr.state", Array<Any?>::class.java).resultList.associate { (state, count) -> state as State? to count as Long }
        val open = query("select pr $from and pr.state = :open order by pr.updated desc, pr.id desc", PullRequest::class.java).setParameter("open", State.OPEN).setMaxResults(limit).resultList
        return linkedMapOf("openCount" to (counts[State.OPEN] ?: 0L), "closedCount" to counts.filterKeys { it != State.OPEN }.values.sum(), "items" to pullRequestJson.summaries(open))
    }

    /**
     * [user]가 받은 최근 알림 가운데 지금 읽을 수 있는 것 [NOTIFICATIONS]건이다. 알림을 받은 뒤에 권한을 잃었거나 조직의 OAuth 앱 정책(D-78)이 이 앱을 막으면 제목과 주소가 새므로
     * 대상을 찾아 확인한다. 모자라면 더 읽되 [NOTIFICATION_SCAN]건까지만 본다.
     */
    private fun recentNotifications(user: User): List<NotificationEvent> {
        val found = ArrayList<NotificationEvent>()
        var from = 0
        while (from < NOTIFICATION_SCAN) {
            val events = notificationEvents.findByReceiver(user, from, NOTIFICATION_PAGE)
            for (event in events) if (isReadable(user, event)) { found += event; if (found.size == NOTIFICATIONS) return found }
            if (events.size < NOTIFICATION_PAGE) break
            from += NOTIFICATION_PAGE
        }
        return found
    }

    /** 알림의 대상을 읽을 수 있으면 `true`이다. 대상이 없어졌으면 권한을 확인할 수 없으므로 `false`이다. */
    private fun isReadable(user: User, event: NotificationEvent): Boolean {
        val resource = try { resources.get(event.resourceType ?: return false, event.resourceId ?: return false) } catch (e: RuntimeException) { return false }
        // 조직은 누구나 읽는 자원이라 접근 판정이 막지 않는다. 막힌 앱은 조직의 정보도 볼 수 없다
        if (resource.type == ResourceType.ORGANIZATION && orgPolicy.masks(resource)) return false
        // 프로젝트에 속하지 않는 자원은 `project`를 읽을 수 없으므로 코드에 딸린 자원인지부터 본다
        if (resource.type in CODE_RESOURCES && resource.project?.let { it.isCodeAccessibleMemberOnly == true && !projectService.hasMember(it, user) } == true) return false
        return accessControl.isAllowed(user, resource, Operation.READ)
    }

    private companion object {
        const val DEFAULT_LIMIT = 10
        const val MAX_LIMIT = 100
        const val NOTIFICATIONS = 10

        /** 알림을 한 번에 읽는 수와, 읽을 수 없는 알림이 많을 때 살펴보는 상한이다. */
        const val NOTIFICATION_PAGE = 50
        const val NOTIFICATION_SCAN = 500

        /** 한 질의에 넣는 번호의 수이다. 데이터베이스가 받는 매개변수의 수에 상한이 있다. */
        const val ID_CHUNK = 1000

        /** 코드 접근을 구성원으로 제한한 프로젝트에서 구성원만 보는 대상이다. */
        val CODE_RESOURCES = setOf(ResourceType.PULL_REQUEST, ResourceType.REVIEW_COMMENT, ResourceType.COMMENT_THREAD, ResourceType.COMMIT, ResourceType.COMMIT_COMMENT)
    }
}
