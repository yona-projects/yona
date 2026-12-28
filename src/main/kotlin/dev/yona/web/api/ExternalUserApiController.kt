package dev.yona.web.api

import dev.yona.access.AccessControl
import dev.yona.config.YonaProperties
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.CurrentUserProvider
import dev.yona.web.access.AnonymousCheck
import jakarta.persistence.EntityManager
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseBody
import dev.yona.web.api.docs.*
import io.swagger.v3.oas.annotations.Operation as ApiOperation
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.parameters.RequestBody as BodyDoc

/**
 * 외부용 사용자 API이다. v1.6 `UserApi`(`app/controllers/api/UserApi.java`)의 사용자 만들기, 토큰 받기, 내 이슈, 통계, 관리자용 목록과 상태 바꾸기에 해당한다.
 * 토큰 인증은 `Authorization: token <값>` 헤더이다.
 */
@Controller
@ResponseBody
class ExternalUserApiController(
    private val requests: ApiRequests,
    private val users: UserRepository,
    private val apiUsers: ApiUsers,
    private val accessControl: AccessControl,
    private val currentUserProvider: CurrentUserProvider,
    private val issueJson: IssueJson,
    private val properties: YonaProperties,
    private val entityManager: EntityManager,
    private val issueSearch: dev.yona.domain.issue.IssueSearchService,
    private val readConditions: dev.yona.access.ReadConditions,
    private val siteUsers: dev.yona.domain.site.SiteUserService
) {

    // --- 사용자 만들기 ---

    /**
     * 사용자 여러 명을 만든다(사이트 관리자만). 본문 `{"users": [{"loginId", "name", "email"}]}`. 응답은 사용자마다 `{status, reason, user}`이고
     * 허용하지 않는 메일 도메인은 `403`, 이미 있는 이메일(이나 아이디)은 `409`, 없거나 형식이 틀린 항목은 `400`으로 알린다. 비밀번호는 무작위이다.
     */
    @ApiOperation(operationId = "createUsers", tags = [ApiTags.USER], summary = "사용자 여러 명 만들기(사이트 관리자)", description = "사용자를 한 번에 여러 명 만든다. 비밀번호는 무작위이다. 항목마다 결과를 모아 `201`로 답한다: 허용하지 않는 메일 도메인은 `status` 403, 이미 있는 이메일이나 아이디는 409, 아이디나 이름이나 이메일이 없거나 형식이 틀리면 400이다.")
    @BodyDoc(description = "만들 사용자", required = true, content = [Content(schema = Schema(implementation = UsersCreateRequest::class))])
    @ApiResponse(responseCode = "201", description = "항목마다 결과", content = [Content(array = ArraySchema(schema = Schema(implementation = UserCreatedItem::class)))])
    @ApiResponse(responseCode = "400", description = "사이트 관리자가 아니거나 `users`가 배열이 아니다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PostMapping("/-_-api/v1/users")
    @Transactional
    fun newUser(request: HttpServletRequest): Any {
        val json = requests.json(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")
        if (!accessControl.isSiteManager(currentUserProvider.get().user)) return requests.message(HttpStatus.BAD_REQUEST, "User creation with api is allowed by Site admin only.")
        val list = json.findValue("users")
        if (list == null || !list.isArray) return requests.message(HttpStatus.BAD_REQUEST, "No users key exists or value must be array!")
        val created: List<Map<String, Any?>> = list.toList().map { node ->
            apiUsers.create(node.findValue("loginId")?.asString("").orEmpty(), node.findValue("name")?.asString("").orEmpty(), node.findValue("email")?.asString("").orEmpty())
        }
        return ResponseEntity.status(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(created)
    }


    // --- 내 이슈 ---

    /**
     * 토큰 사용자의 이슈를 필터(`assigned`, `created`, `mentioned`, `favorite`, `commented`, `shared`, `all`)별로 최근 수정 순서로 돌려준다.
     * `page`는 1부터, `pageNum`은 한 쪽의 개수(기본 10)이다. 모르는 필터는 `400`이다.
     */
    @ApiOperation(operationId = "listMyIssues", tags = [ApiTags.USER], summary = "내 이슈", description = "토큰 주인의 이슈를 필터별로 최근 수정 순서로 돌려준다.")
    @io.swagger.v3.oas.annotations.Parameter(name = "filter", description = "어떤 이슈를 볼지. `commented`는 내가 댓글을 단 이슈, `shared`는 나에게 공유된 이슈, `all`은 담당, 작성, 멘션, 즐겨찾기를 합친 것이다", `in` = io.swagger.v3.oas.annotations.enums.ParameterIn.QUERY, example = "assigned", schema = Schema(allowableValues = ["assigned", "created", "mentioned", "favorite", "commented", "shared", "all"]))
    @io.swagger.v3.oas.annotations.Parameter(name = "page", description = "쪽 번호(1부터)", `in` = io.swagger.v3.oas.annotations.enums.ParameterIn.QUERY, example = "1")
    @io.swagger.v3.oas.annotations.Parameter(name = "pageNum", description = "한 쪽의 개수(기본 10)", `in` = io.swagger.v3.oas.annotations.enums.ParameterIn.QUERY, example = "10")
    @ApiResponse(responseCode = "200", description = "이슈 목록", content = [Content(schema = Schema(implementation = MyIssueList::class))])
    @ApiResponse(responseCode = "400", description = "모르는 필터이다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @GetMapping("/-_-api/v1/user/issues")
    @Transactional(readOnly = true)
    fun issuesByUser(
        request: HttpServletRequest, @RequestParam(defaultValue = "assigned") filter: String,
        @RequestParam(defaultValue = "1") page: Int, @RequestParam(defaultValue = "10") pageNum: Int
    ): Any {
        val user = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val userId = requireNotNull(user.id)
        // v1.6 Mention.getMentioningIssueIds: 본문에서 멘션된 이슈와 멘션된 댓글이 달린 이슈를 모두 모은다
        val mentioned = { issueSearch.mentioningIssueIds(userId).toList().ifEmpty { listOf(-1L) } }
        val favorite = "select f.issue.id from FavoriteIssue f where f.user.id = :user"
        val (where, params) = when (filter) {
            "assigned" -> "a.user.id = :user" to mapOf<String, Any>("user" to userId)
            "created" -> "i.authorId = :user" to mapOf("user" to userId)
            "mentioned" -> "i.id in :mentioned" to mapOf("mentioned" to mentioned())
            "favorite" -> "i.id in ($favorite)" to mapOf("user" to userId)
            // 댓글을 단 이슈와 공유받은 이슈이다(X-37e, D-52). `all`의 범위는 v1.6 그대로 둔다
            "commented" -> "i.id in (select c.issue.id from IssueComment c where c.authorId = :user)" to mapOf("user" to userId)
            "shared" -> "i.id in (select s.issue.id from IssueSharer s where s.user.id = :user)" to mapOf("user" to userId)
            "all" -> "(i.authorId = :user or a.user.id = :user or i.id in :mentioned or i.id in ($favorite))" to mapOf("user" to userId, "mentioned" to mentioned())
            else -> return requests.message(HttpStatus.BAD_REQUEST, "unknown filter")
        }
        // 읽을 수 있는 이슈만, 초안은 빼고 보여 준다. 웹 목록은 C135로 고쳤고 v1.6은 따지지 않아 프로젝트에서 빠진 뒤에도 제목이 계속 나왔다(보안 점검 M-14)
        val readable = readConditions.issue(user, "i")
        val query = entityManager.createQuery("select i from Issue i left join i.assignee a where $where and i.isDraft = false and ${readable.clause} order by i.updatedDate desc, i.id desc", Issue::class.java)
        params.forEach { (k, v) -> query.setParameter(k, v) }
        readable.bind(query)
        // 한 쪽의 개수에 상한을 둔다. 값이 크면 한 번에 모든 이슈를 읽어 서버가 느려진다(보안 점검 M-14)
        val size = pageNum.coerceIn(1, MAX_PAGE_SIZE)
        val items = query.setFirstResult(dev.yona.util.PageOffsets.of(maxOf(page, 1) - 1, size)).setMaxResults(size).resultList
        val base = properties.hostname.ifEmpty { "http://localhost" }
        val result = items.map { issue ->
            val project = requireNotNull(issue.project)
            linkedMapOf<String, Any?>(
                "id" to issue.id, "number" to issue.number, "state" to issue.state?.name, "title" to issue.title,
                "createdDate" to issueJson.iso(issue.createdDate), "updatedDate" to issueJson.iso(issue.updatedDate),
                "author" to linkedMapOf("id" to issue.authorId, "loginId" to issue.authorLoginId, "name" to issue.authorName),
                "assignee" to (issue.assignee?.let { linkedMapOf("id" to it.id, "loginId" to it.user?.loginId, "name" to it.user?.name) } ?: linkedMapOf<String, Any?>()),
                "project" to linkedMapOf("id" to project.id, "name" to project.name), "owner" to project.owner,
                "refUrl" to "$base${dev.yona.util.UrlPaths.projectPath(project.owner, project.name)}/issue/${issue.number}"
            )
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(mapOf("result" to result))
    }

    // --- 프로필 ---

    /**
     * 사용자의 공개 프로필(로그인 ID와 이름)이다. 로그인 ID는 대소문자를 가리지 않고 찾는다. 없는 계정, 잠긴 계정, 삭제된 계정은 모두 404이다(구분해 알려 주지 않는다).
     * 추가 개발 항목 X-23: Magpie `contract:people`의 `get_profile`이 구성원이 아닌 기여자의 존재와 이름을 확인하는 데 쓴다.
     */
    @ApiOperation(operationId = "getUserProfile", tags = [ApiTags.USER], summary = "사용자 프로필", description = "사용자의 로그인 ID와 이름이다. 이메일과 상태는 돌려주지 않는다. 없는 계정, 잠긴 계정, 삭제된 계정은 모두 404이다.")
    @ApiResponse(responseCode = "200", description = "프로필", content = [Content(schema = Schema(implementation = UserProfile::class))])
    @ApiResponse(responseCode = "404", description = "사용할 수 있는 계정이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @GetMapping("/-_-api/v1/users/{user}")
    @AnonymousCheck(requiresLogin = true)
    @Transactional(readOnly = true)
    fun profile(@PathVariable("user") loginId: String): Any {
        val target = users.findByLoginIdIgnoreCase(loginId)?.takeIf { it.state != UserState.LOCKED && it.state != UserState.DELETED }
            ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON).body(mapOf("message" to "not found"))
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(linkedMapOf("loginId" to target.loginId, "name" to target.name))
    }

    // --- 통계 ---

    /** 사용자의 글, 댓글, 담당, 추천 개수이다. 없는 사용자는 모두 0이다. 로그인해야 한다. */
    @ApiOperation(operationId = "getUserStatistics", tags = [ApiTags.USER], summary = "사용자 활동 통계", description = "사용자가 쓴 이슈, 글, 댓글, 담당 이슈, 추천 개수이다. 없는 사용자는 모두 0이다.")
    @ApiResponse(responseCode = "200", description = "활동 개수", content = [Content(schema = Schema(implementation = UserStatistics::class))])
    @GetMapping("/-_-api/v1/users/{user}/statistics")
    @AnonymousCheck(requiresLogin = true)
    @Transactional(readOnly = true)
    fun statistics(@PathVariable("user") loginId: String): Any {
        val target = users.findByLoginIdIgnoreCase(loginId)
        val count = { jpql: String -> target?.id?.let { entityManager.createQuery(jpql, java.lang.Long::class.java).setParameter("id", it).singleResult.toLong() } ?: 0L }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(
            linkedMapOf(
                "issue" to count("select count(i) from Issue i where i.authorId = :id"), "posting" to count("select count(p) from Posting p where p.authorId = :id"),
                "assignedIssue" to count("select count(i) from Issue i where i.assignee.user.id = :id"),
                "issueComment" to count("select count(c) from IssueComment c where c.authorId = :id"), "postingComment" to count("select count(c) from PostingComment c where c.authorId = :id"),
                "issueVoter" to count("select count(i) from Issue i join i.voters v where v.id = :id"), "issueCommentVoter" to count("select count(c) from IssueComment c join c.voters v where v.id = :id")
            )
        )
    }

    // --- 관리자 ---

    /** 활성 사용자 목록이다(사이트 관리자만). */
    @ApiOperation(operationId = "listActiveUsers", tags = [ApiTags.USER], summary = "활성 사용자 목록(사이트 관리자)", description = "활성 상태인 모든 사용자를 번호 순서로 돌려준다.")
    @ApiResponse(responseCode = "200", description = "사용자 목록", content = [Content(array = ArraySchema(schema = Schema(implementation = AdminUser::class)))])
    @GetMapping("/-_-api/v1/admin/users")
    @dev.yona.web.access.SiteManagerOnly
    @Transactional(readOnly = true)
    fun adminUsers(): Any {
        val list = entityManager.createQuery("select u from User u where u.state = :state order by u.id", User::class.java).setParameter("state", UserState.ACTIVE).resultList
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(
            list.map { linkedMapOf("id" to it.id, "login_id" to it.loginId, "name" to it.name, "email" to it.email, "state" to it.state?.name, "is_guest" to it.isGuest) }
        )
    }

    /**
     * 사용자의 상태를 바꾼다(사이트 관리자만). 본문 `{"state": "locked"}`이고 `active`, `locked`, `deleted`를 받는다. 웹의 사용자 관리와 같은 서비스를 쓴다: 감사 기록이 남고,
     * `deleted`는 개인정보와 구성원, 담당 이슈를 정리한다. 자기 자신과 기본 관리자는 잠그거나 삭제할 수 없고 `SITE_ADMIN`으로는 바꿀 수 없다(`403`). 삭제된 사용자를 되살리거나
     * 프로젝트나 조직의 유일한 관리자를 삭제하려 하면 `409`이다.
     */
    @ApiOperation(operationId = "updateUserState", tags = [ApiTags.USER], summary = "사용자 상태 바꾸기(사이트 관리자)", description = "사용자의 상태를 `active`, `locked`, `deleted`로 바꾼다. `deleted`는 웹의 사용자 삭제처럼 개인정보와 구성원, 담당 이슈를 정리하며 되돌릴 수 없다. 자기 자신과 기본 관리자는 잠그거나 삭제할 수 없고 `SITE_ADMIN`으로는 바꿀 수 없다(403). 없는 사용자는 401이다(v1.6 호환).")
    @BodyDoc(description = "새 상태", required = true, content = [Content(schema = Schema(implementation = UserStateRequest::class))])
    @ApiResponse(responseCode = "200", description = "바뀐 사용자", content = [Content(schema = Schema(implementation = UserStateChanged::class))])
    @ApiResponse(responseCode = "400", description = "본문이 JSON이 아니면 평문 `Empty json body`이고 상태를 읽을 수 없으면 본문이 없다(v1.6 호환). `guest`이면 `ErrorResponse`이다.")
    @ApiResponse(responseCode = "401", description = "없는 사용자이다. 본문이 없다(v1.6 호환).")
    @ApiResponse(responseCode = "403", description = "자기 자신이나 기본 관리자를 잠그거나 삭제하려 했거나 `SITE_ADMIN`으로 바꾸려 했다(이때는 v1.6처럼 본문이 없다).", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "409", description = "삭제된 사용자를 되살리려 했거나 프로젝트나 조직의 유일한 관리자를 삭제하려 했다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PatchMapping("/-_-api/v1/admin/users/{user}")
    @dev.yona.web.access.SiteManagerOnly
    @Transactional
    fun updateUserState(@PathVariable("user") loginId: String, request: HttpServletRequest): Any {
        val target = users.findByLoginIdIgnoreCase(loginId) ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build<Void>()
        val json = requests.json(request) ?: return ResponseEntity.badRequest().contentType(MediaType("text", "plain", Charsets.UTF_8)).body("Empty json body")
        val state = UserState.entries.firstOrNull { it.name.equals(json.findValue("state")?.asString("").orEmpty(), ignoreCase = true) } ?: return ResponseEntity.badRequest().build<Void>()
        if (state == UserState.SITE_ADMIN) return ResponseEntity.status(HttpStatus.FORBIDDEN).build<Void>()
        // 게스트는 상태가 아니라 따로 있는 표시(`isGuest`)이다. 상태로 저장하면 활성도 잠김도 아닌 계정이 된다
        if (state == UserState.GUEST) return requests.message(HttpStatus.BAD_REQUEST, "guest is not a state")
        if (state != UserState.ACTIVE && siteUsers.isProtectedFromLoss(currentUserProvider.get().user, target.id)) return requests.message(HttpStatus.FORBIDDEN, "you cannot lock or delete yourself or the default administrator")
        if (target.state == UserState.DELETED && state != UserState.DELETED) return requests.message(HttpStatus.CONFLICT, "a deleted user cannot be restored")
        when {
            state != UserState.DELETED -> siteUsers.changeState(target, state)
            target.state == UserState.DELETED -> Unit
            siteUsers.isOnlyManager(requireNotNull(target.id)) -> return requests.message(HttpStatus.CONFLICT, "the user is the only manager of a project")
            siteUsers.isOnlyOrganizationAdmin(requireNotNull(target.id)) -> return requests.message(HttpStatus.CONFLICT, "the user is the only administrator of an organization")
            else -> siteUsers.deleteUser(target)
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(linkedMapOf("id" to target.id, "login_id" to target.loginId, "state" to target.state?.name))
    }

    private companion object {
        /** 내 이슈 목록이 한 쪽에 돌려주는 개수의 상한이다. */
        const val MAX_PAGE_SIZE = 100
    }
}
