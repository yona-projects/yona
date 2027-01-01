package dev.yona.web.api

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostForm
import dev.yona.domain.board.PostingCommentRepository
import dev.yona.domain.board.PostingCommentService
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.board.PostingSearchCondition
import dev.yona.domain.board.PostingSearchService
import dev.yona.domain.board.PostingService
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.issue.IssueLabelService
import dev.yona.domain.issue.IssueService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.web.access.AnonymousCheck
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseBody
import dev.yona.web.api.docs.*
import io.swagger.v3.oas.annotations.Operation as ApiOperation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.parameters.RequestBody as BodyDoc

/**
 * 게시판의 조회, 수정, 삭제, 댓글, 라벨 REST이다(로드맵 X-29b, `decisions.md` D-47). 경로는 v1.6의 `/-_-api/v1/owners/{owner}/projects/{projectName}` 접두사에
 * GitHub의 자원 경로를 얹은 것이고 토큰 전용이다(X-5). 게시글 만들기와 댓글 달기, 구독자 조회는 v1.6에서 옮긴 [ExternalBoardApiController]가 맡는다.
 *
 * 토큰이 할 수 있는 일은 범위와 사용자의 실제 권한의 교집합이다(D-36 4번). 읽기는 `READ`, 수정과 라벨은 `UPDATE`, 삭제는 `DELETE`이다.
 * 권한 모델은 GitHub 방식이다(D-48): 구성원은 남의 글과 댓글도 고치지만 지우는 것은 작성자와 관리자만 한다.
 */
@Controller
@AnonymousCheck
@ResponseBody
class ExternalBoardWriteApiController(
    private val readmePosts: dev.yona.domain.board.ReadmePosts,
    private val apiProjects: ApiProjects,
    private val postings: PostingRepository,
    private val postingComments: PostingCommentRepository,
    private val postingService: PostingService,
    private val commentService: PostingCommentService,
    private val search: PostingSearchService,
    private val labelService: IssueLabelService,
    private val issueService: IssueService,
    private val users: UserRepository,
    private val issueJson: IssueJson,
    private val projectJson: ProjectJson,
    private val requests: ApiRequests,
    private val accessControl: AccessControl
) {

    // --- 조회 ---

    /**
     * 게시글 목록이다. 공지도 함께 나온다. 쿼리: `q`(제목이나 본문), `labelIds`(쉼표로 구분, 하나라도 붙은 글), `sort`(`createdDate` 기본, `updatedDate`, `number`, `title`,
     * `numOfComments`), `order`(`desc` 기본, `asc`), `page`(1부터), `pageSize`(1~100, 기본 15). 응답은 `{"items": [...], "page", "pageSize", "totalPages", "totalCount"}`이다.
     * 프로젝트를 읽을 수 있어야 한다.
     */
    @ApiOperation(operationId = "listPosts", tags = [ApiTags.BOARD], summary = "게시글 목록", description = "게시글을 쪽으로 나누어 돌려준다. 공지도 함께 나오며 `notice`로 가린다. 본문과 댓글은 `GET posts/{number}`로 읽는다. 프로젝트를 읽을 수 있어야 한다.")
    @io.swagger.v3.oas.annotations.Parameter(name = "q", description = "제목이나 본문에서 찾을 검색어", `in` = io.swagger.v3.oas.annotations.enums.ParameterIn.QUERY)
    @io.swagger.v3.oas.annotations.Parameter(name = "labelIds", description = "라벨 번호(쉼표로 구분하거나 반복). 하나라도 붙은 글을 찾는다", `in` = io.swagger.v3.oas.annotations.enums.ParameterIn.QUERY)
    @io.swagger.v3.oas.annotations.Parameter(name = "sort", description = "정렬 기준", `in` = io.swagger.v3.oas.annotations.enums.ParameterIn.QUERY, example = "createdDate", schema = Schema(allowableValues = ["createdDate", "updatedDate", "number", "title", "numOfComments"]))
    @io.swagger.v3.oas.annotations.Parameter(name = "order", description = "정렬 방향", `in` = io.swagger.v3.oas.annotations.enums.ParameterIn.QUERY, example = "desc", schema = Schema(allowableValues = ["asc", "desc"]))
    @io.swagger.v3.oas.annotations.Parameter(name = "page", description = "쪽 번호(1부터)", `in` = io.swagger.v3.oas.annotations.enums.ParameterIn.QUERY, example = "1")
    @io.swagger.v3.oas.annotations.Parameter(name = "pageSize", description = "한 쪽의 개수(1에서 100)", `in` = io.swagger.v3.oas.annotations.enums.ParameterIn.QUERY, example = "15")
    @ApiResponse(responseCode = "200", description = "글 목록", content = [Content(schema = Schema(implementation = PostListResponse::class))])
    @ApiResponse(responseCode = "400", description = "`sort`, `order`, `labelIds`가 틀렸다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "403", description = "프로젝트가 없거나 읽을 수 없거나 권한이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @GetMapping("$PROJECT/posts")
    @Transactional(readOnly = true)
    fun list(
        @PathVariable owner: String, @PathVariable projectName: String, @RequestParam(required = false) q: String?, @RequestParam(defaultValue = "createdDate") sort: String,
        @RequestParam(defaultValue = "desc") order: String, @RequestParam(defaultValue = "1") page: Int, @RequestParam(required = false) pageSize: Int?, request: HttpServletRequest
    ): Any {
        val user = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val project = apiProjects.readable(owner, projectName, user)
        if (sort !in PostingSearchService.ORDERABLE) return requests.message(HttpStatus.BAD_REQUEST, "sort must be one of ${PostingSearchService.ORDERABLE.joinToString(", ")}")
        if (order != "asc" && order != "desc") return requests.message(HttpStatus.BAD_REQUEST, "order must be asc or desc")
        val labelIds = requests.ids(request, "labelIds")
        val size = (pageSize ?: DEFAULT_PAGE_SIZE).coerceIn(1, MAX_PAGE_SIZE)
        val current = page.coerceAtLeast(1)
        val result = search.search(project, PostingSearchCondition(orderBy = sort, orderDir = order, filter = q.orEmpty(), pageNum = current - 1, labelIds = labelIds), size, withNotices = true)
        val items = result.items.map { projectJson.postingSummary(it, it.authorId?.let { id -> users.findById(id).orElse(null) }) }
        return ok(linkedMapOf("items" to items, "page" to current, "pageSize" to size, "totalPages" to result.totalPageCount, "totalCount" to result.totalRows))
    }

    /** 게시글 한 건이다. 본문, 라벨, 첨부, 댓글을 담는다. 읽을 수 있어야 한다. 결과: `{"result": {...}}`. */
    @ApiOperation(operationId = "getPost", tags = [ApiTags.BOARD], summary = "게시글 한 건 조회", description = "게시글의 본문, 라벨, 공지 여부, 첨부, 댓글(한 줄 댓글 포함)을 돌려준다. 읽을 수 있어야 한다.")
    @ApiResponse(responseCode = "200", description = "게시글", content = [Content(schema = Schema(implementation = PostResult::class))])
    @ApiResponse(responseCode = "404", description = "글이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @GetMapping("$PROJECT/posts/{number:[0-9]+}")
    @Transactional(readOnly = true)
    fun get(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, request: HttpServletRequest): Any {
        val user = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val posting = find(owner, projectName, number, user) ?: return requests.notFound()
        if (!accessControl.isAllowed(user, posting.asResource(), Operation.READ)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        return ok(linkedMapOf("result" to issueJson.postingDetail(posting)))
    }

    // --- 수정과 삭제 ---

    /**
     * 게시글을 부분 수정한다. 본문의 `title`, `body` 중 보낸 항목만 바꾼다. 공지와 README 표시는 그대로 둔다. 제목이 비면 400이다. 저장소의 README를 보이는 글의 `body`도 400이다. 그 본문은 저장소의 파일이라 커밋해야 바뀐다(I-712). 본문이 바뀌면 변경 이력이 쌓인다.
     * 자기 글을 고치면 새로 멘션된 사용자에게만 알린다(D-174). 남의 글을 고치면 화면에서와 같이 작성자와 구독자에게도 알린다.
     * 게시글을 고칠 수 있어야 한다(구성원은 남의 글도 고친다, D-48). 결과: `{"result": {...}}`.
     */
    @ApiOperation(operationId = "patchPost", tags = [ApiTags.BOARD], summary = "게시글 부분 수정", description = "`title`, `body` 중 보낸 항목만 바꾼다. 공지와 README 표시는 그대로 두고 본문이 바뀌면 변경 이력이 쌓인다. 제목이 비거나 저장소의 README를 보이는 글의 `body`를 보내면 400이다. 구성원은 남의 글도 고친다.")
    @BodyDoc(description = "바꿀 항목", required = true, content = [Content(schema = Schema(implementation = PostPatchRequest::class))])
    @ApiResponse(responseCode = "200", description = "고친 게시글", content = [Content(schema = Schema(implementation = PostResult::class))])
    @ApiResponse(responseCode = "400", description = "보낸 항목이 없거나, 제목이 비었거나 255자를 넘거나, 값의 형식이 틀렸거나, 저장소의 README를 보이는 글의 `body`를 보냈다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "404", description = "글이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PatchMapping("$PROJECT/posts/{number:[0-9]+}")
    @Transactional
    fun patch(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, request: HttpServletRequest): Any {
        val user = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val json = requests.json(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")
        val posting = find(owner, projectName, number, user) ?: return requests.notFound()
        if (!accessControl.isAllowed(user, posting.asResource(), Operation.UPDATE)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        if (!json.has("title") && !json.has("body")) return requests.message(HttpStatus.BAD_REQUEST, "no updatable field: title, body")
        if (json.has("body") && readmePosts.showsRepositoryFile(posting)) return requests.message(HttpStatus.BAD_REQUEST, dev.yona.domain.board.ReadmePosts.BODY_IS_FILE)
        val title = if (json.has("title")) ApiTitles.of(json.get("title")) else posting.title.orEmpty()
        val body = if (json.has("body")) json.get("body").text("body").orEmpty() else posting.body.orEmpty()
        postingService.update(posting, user, PostForm(title, body, posting.notice == true, posting.readme == true), notifyMail = false, notifyMentioned = true)
        return ok(linkedMapOf("result" to issueJson.postingDetail(posting)))
    }

    /** 게시글을 지운다. 작성자와 프로젝트 관리자만 지운다(D-48). 댓글과 첨부도 함께 지워진다. 성공하면 204이다. */
    @ApiOperation(operationId = "deletePost", tags = [ApiTags.BOARD], summary = "게시글 삭제", description = "게시글을 지운다. 댓글과 첨부도 함께 지운다. 작성자와 프로젝트 관리자만 지운다.")
    @ApiResponse(responseCode = "204", description = "지웠다.")
    @ApiResponse(responseCode = "404", description = "글이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @DeleteMapping("$PROJECT/posts/{number:[0-9]+}")
    @Transactional
    fun delete(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, request: HttpServletRequest): Any {
        val user = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val posting = find(owner, projectName, number, user) ?: return requests.notFound()
        if (!accessControl.isAllowed(user, posting.asResource(), Operation.DELETE)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        postingService.delete(posting, user)
        return ResponseEntity.noContent().build<Void>()
    }

    // --- 댓글 ---

    /** 게시글의 댓글 목록이다. 오래된 순서이고 한 줄 댓글은 `childComments`로 묶인다. 읽을 수 있어야 한다. 결과: `{"result": [...]}`. */
    @ApiOperation(operationId = "listPostComments", tags = [ApiTags.BOARD_COMMENT], summary = "게시글 댓글 목록", description = "게시글의 댓글을 오래된 순서로 돌려준다. 한 줄 댓글은 `childComments`로 묶인다. 읽을 수 있어야 한다.")
    @ApiResponse(responseCode = "200", description = "댓글 목록", content = [Content(schema = Schema(implementation = CommentListResult::class))])
    @ApiResponse(responseCode = "404", description = "글이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @GetMapping("$PROJECT/posts/{number:[0-9]+}/comments")
    @Transactional(readOnly = true)
    fun listComments(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, request: HttpServletRequest): Any {
        val user = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val posting = find(owner, projectName, number, user) ?: return requests.notFound()
        if (!accessControl.isAllowed(user, posting.asResource(), Operation.READ)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        return ok(linkedMapOf("result" to issueJson.commentsOf(posting)))
    }

    /** 댓글을 고친다. 본문 `{"body": 내용}`이다. 구성원은 남의 댓글도 고치고(D-48) 내용이 비면 400이다. 결과: `{"result": {"id", "body", ...}}`. */
    @ApiOperation(operationId = "editPostComment", tags = [ApiTags.BOARD_COMMENT], summary = "게시글 댓글 고치기", description = "댓글 내용을 바꾼다. 구성원은 남의 댓글도 고친다. 내용이 비면 400이다.")
    @BodyDoc(description = "새 내용", required = true, content = [Content(schema = Schema(implementation = CommentBodyRequest::class))])
    @ApiResponse(responseCode = "200", description = "고친 댓글", content = [Content(schema = Schema(implementation = CommentEditedResult::class))])
    @ApiResponse(responseCode = "400", description = "내용이 비었다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "404", description = "글, 댓글이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PatchMapping("$PROJECT/posts/{number:[0-9]+}/comments/{commentId}")
    @Transactional
    fun editComment(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, @PathVariable commentId: Long, request: HttpServletRequest): Any {
        val user = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val json = requests.json(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")
        val comment = findComment(owner, projectName, number, commentId, user) ?: return requests.notFound()
        if (!accessControl.isAllowed(user, comment.asResource(), Operation.UPDATE)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        val text = json.get("body").text("body")?.takeIf { it.isNotBlank() } ?: return requests.message(HttpStatus.BAD_REQUEST, "body is required")
        commentService.update(comment, user, text, false, notifyMentioned = true)
        val node = linkedMapOf<String, Any?>(
            "id" to comment.id, "body" to comment.contents, "createdAt" to issueJson.iso(comment.createdDate),
            "author" to linkedMapOf("loginId" to comment.authorLoginId, "name" to comment.authorName)
        )
        return ok(linkedMapOf("result" to node))
    }

    /** 댓글을 지운다. 작성자와 프로젝트 관리자만 지우고(D-48) 글의 댓글 수가 줄어든다. 성공하면 204이다. */
    @ApiOperation(operationId = "deletePostComment", tags = [ApiTags.BOARD_COMMENT], summary = "게시글 댓글 삭제", description = "댓글을 지운다. 글의 댓글 수가 줄어든다. 작성자와 프로젝트 관리자만 지운다.")
    @ApiResponse(responseCode = "204", description = "지웠다.")
    @ApiResponse(responseCode = "404", description = "글, 댓글이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @DeleteMapping("$PROJECT/posts/{number:[0-9]+}/comments/{commentId}")
    @Transactional
    fun deleteComment(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, @PathVariable commentId: Long, request: HttpServletRequest): Any {
        val user = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val comment = findComment(owner, projectName, number, commentId, user) ?: return requests.notFound()
        if (!accessControl.isAllowed(user, comment.asResource(), Operation.DELETE)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        commentService.delete(comment)
        return ResponseEntity.noContent().build<Void>()
    }

    // --- 라벨 ---

    /**
     * 게시글에 라벨을 더한다. 본문 `{"labels": [라벨 번호]}`이다. 이미 붙은 라벨은 그대로 두고, 이 프로젝트의 것이 아니거나 더한 라벨 때문에 하나만 고르는 분류의 라벨이 둘 이상이 되면 400이다.
     * 게시글을 고칠 수 있어야 한다. 결과: `{"result": {...}}`.
     */
    @ApiOperation(operationId = "addPostLabels", tags = [ApiTags.BOARD], summary = "게시글에 라벨 더하기", description = "본문의 라벨 번호를 이미 붙은 라벨에 더한다. 이 프로젝트의 라벨이 아니거나 더한 라벨 때문에 하나만 고르는 분류의 라벨이 둘 이상이 되면 400이다. 글을 고칠 수 있어야 한다.")
    @BodyDoc(description = "더할 라벨 번호", required = true, content = [Content(schema = Schema(implementation = LabelIdsRequest::class))])
    @ApiResponse(responseCode = "200", description = "라벨이 붙은 글", content = [Content(schema = Schema(implementation = PostResult::class))])
    @ApiResponse(responseCode = "400", description = "라벨 번호가 틀렸다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "404", description = "글이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PostMapping("$PROJECT/posts/{number:[0-9]+}/labels")
    @Transactional
    fun addLabels(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, request: HttpServletRequest): Any {
        val user = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val json = requests.json(request) ?: return requests.message(HttpStatus.BAD_REQUEST, "Expecting Json data")
        val posting = find(owner, projectName, number, user) ?: return requests.notFound()
        if (!accessControl.isAllowed(user, posting.asResource(), Operation.UPDATE)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        val added = json.get("labels").integers()?.takeIf { it.isNotEmpty() } ?: return requests.message(HttpStatus.BAD_REQUEST, "labels must be a non-empty list of label numbers")
        val project = requireNotNull(posting.project)
        val found = labelService.findByIds(project, added)
        if (found.size != added.size) return requests.message(HttpStatus.BAD_REQUEST, "no label by request")
        val union = posting.labels.mapNotNull { it.id }.toSet() + added
        if (issueService.violatesExclusiveCategory(project, union, posting.labels)) return requests.message(HttpStatus.BAD_REQUEST, "labels of an exclusive category cannot be combined")
        postingService.setLabels(posting, posting.labels.toSet() + found)
        return ok(linkedMapOf("result" to issueJson.postingDetail(posting)))
    }

    /** 게시글에서 라벨 하나를 뗀다. 붙어 있지 않아도 그대로 성공한다. 게시글을 고칠 수 있어야 한다. 결과: `{"result": {...}}`. */
    @ApiOperation(operationId = "removePostLabel", tags = [ApiTags.BOARD], summary = "게시글에서 라벨 떼기", description = "라벨 하나를 뗀다. 붙어 있지 않아도 성공한다. 글을 고칠 수 있어야 한다.")
    @ApiResponse(responseCode = "200", description = "라벨을 뗀 글", content = [Content(schema = Schema(implementation = PostResult::class))])
    @ApiResponse(responseCode = "404", description = "글이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @DeleteMapping("$PROJECT/posts/{number:[0-9]+}/labels/{labelId}")
    @Transactional
    fun removeLabel(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, @PathVariable labelId: Long, request: HttpServletRequest): Any {
        val user = requests.tokenUser(request) ?: return requests.message(HttpStatus.UNAUTHORIZED, "unauthorized request")
        val posting = find(owner, projectName, number, user) ?: return requests.notFound()
        if (!accessControl.isAllowed(user, posting.asResource(), Operation.UPDATE)) return requests.message(HttpStatus.FORBIDDEN, "Forbidden request")
        postingService.setLabels(posting, posting.labels.filter { it.id != labelId }.toSet())
        return ok(linkedMapOf("result" to issueJson.postingDetail(posting)))
    }

    /** 읽을 수 있는 프로젝트의 글이다. 없으면 `null`이고, 프로젝트와 글을 모두 읽을 수 없으면 없는 프로젝트와 같은 403으로 끝낸다([ApiProjects.find]). */
    private fun find(owner: String, projectName: String, number: Long, user: User): Posting? =
        apiProjects.find(owner, projectName, user, { it.asResource() }) { postings.findByProjectIdAndNumber(requireNotNull(it.id), number) }

    /** 글에 달린 댓글이다. [find]와 같은 규칙으로 찾는다. */
    private fun findComment(owner: String, projectName: String, number: Long, commentId: Long, user: User): dev.yona.domain.board.PostingComment? =
        apiProjects.find(owner, projectName, user, { it.asResource() }) { project ->
            postings.findByProjectIdAndNumber(requireNotNull(project.id), number)?.let { posting -> postingComments.findById(commentId).orElse(null)?.takeIf { it.posting?.id == posting.id } }
        }

    private fun ok(body: Map<String, Any?>): ResponseEntity<Map<String, Any?>> = ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body)

    private companion object {
        const val PROJECT = "/-_-api/v1/owners/{owner}/projects/{projectName}"
        const val DEFAULT_PAGE_SIZE = 15
        const val MAX_PAGE_SIZE = 100
    }
}
