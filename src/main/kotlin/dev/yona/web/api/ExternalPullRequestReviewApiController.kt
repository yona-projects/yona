package dev.yona.web.api

import dev.yona.access.AccessControl
import dev.yona.access.ProjectResource
import dev.yona.access.asResource
import dev.yona.domain.comment.CodeRange
import dev.yona.domain.comment.CommentThreadRepository
import dev.yona.domain.comment.PendingReviewReader
import dev.yona.domain.comment.PendingReviewService
import dev.yona.domain.comment.ReviewCommentRepository
import dev.yona.domain.comment.ReviewCommentService
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.ReviewVerdict
import dev.yona.domain.enumeration.Side
import dev.yona.domain.enumeration.ThreadState
import dev.yona.domain.pullrequest.DismissResult
import dev.yona.domain.pullrequest.PullRequestReviewRepository
import dev.yona.domain.pullrequest.PullRequestReviewService
import dev.yona.domain.pullrequest.ReviewResult
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.error.ApiBadRequestException
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.ResponseBody
import tools.jackson.databind.JsonNode
import dev.yona.web.api.docs.*
import io.swagger.v3.oas.annotations.Operation as ApiOperation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.parameters.RequestBody as BodyDoc

/**
 * 외부용 풀 리퀘스트 REST API의 리뷰이다(로드맵 X-15, `decisions.md` D-39). 리뷰 제출과 해제, 줄 댓글(임시 저장 포함) 달기와 고치기와 지우기, 임시 리뷰 버리기,
 * 스레드 열기와 닫기를 화면과 같은 서비스와 권한으로 노출한다. 임시 댓글은 호출한 사용자 본인에게만 보이고 리뷰를 제출하면 한꺼번에 공개된다(`decisions.md` D-38).
 */
@Controller
@AnonymousCheck
@ResponseBody
class ExternalPullRequestReviewApiController(
    private val support: PullRequestApiSupport,
    private val reviewService: PullRequestReviewService,
    private val reviewRepository: PullRequestReviewRepository,
    private val comments: ReviewCommentService,
    private val commentRepository: ReviewCommentRepository,
    private val threads: CommentThreadRepository,
    private val pendingReader: PendingReviewReader,
    private val pendingReview: PendingReviewService,
    private val accessControl: AccessControl,
    private val requests: ApiRequests,
    private val json: PullRequestJson,
    private val attachments: dev.yona.web.PostAttachments,
    private val commits: dev.yona.domain.pullrequest.PullRequestCommitRepository
) {

    private companion object {
        const val BASE = "/-_-api/v1/owners/{owner}/projects/{projectName}/pullrequests/{number}"
    }

    /**
     * 리뷰를 제출한다. 본문 `{"verdict": "APPROVED|CHANGES_REQUESTED|COMMENTED", "body": 요약, "checkedCommitId": 본 커밋}`이고 응답은 201 `{"review": {...}, "publishedComments": 개수}`이다.
     * 내 임시 줄 댓글이 있으면 함께 공개되며(그러면 `body`는 생략할 수 있다) 알림은 리뷰 하나로 나간다. 모르는 판정, 빠진 본문, 닫힌 요청의 승인과 변경 요청은 400,
     * 승인과 변경 요청에 받아들일 권한이 없거나 작성자이면 403이다. 보지 않았을 수 있는 새 커밋이 있으면 승인을 저장하지 않고, 보낸 `checkedCommitId`가 지금 검사한 커밋과 다르면 승인과 변경 요청을 저장하지 않고 409이다(A-714).
     */
    @ApiOperation(operationId = "submitPullRequestReview", tags = [ApiTags.PULL_REQUEST_REVIEW], summary = "리뷰 제출", description = "판정(`APPROVED`, `CHANGES_REQUESTED`, `COMMENTED`)과 요약을 제출한다. 내 임시 줄 댓글이 있으면 함께 공개되며(그러면 `body`는 생략할 수 있다) 알림은 리뷰 하나로 나간다. 모르는 판정, 빠진 본문, 닫힌 요청의 승인과 변경 요청은 400이고 승인과 변경 요청에 받아들일 권한이 없거나 작성자이면 403이다. 새 커밋이 오면 승인을 해제하는 프로젝트에서 아직 검사하지 않은 커밋이 있으면 승인은 409이다. 풀 리퀘스트 조회의 `checkedCommitId`를 함께 보내면 그 값이 지금과 다를 때 승인과 변경 요청이 409이다.")
    @BodyDoc(description = "판정과 요약", required = true, content = [Content(schema = Schema(implementation = ReviewSubmitRequest::class))])
    @ApiResponse(responseCode = "201", description = "제출한 리뷰", content = [Content(schema = Schema(implementation = ReviewSubmitResponse::class))])
    @ApiResponse(responseCode = "400", description = "판정이 틀렸거나 본문이 없거나 열려 있지 않다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "404", description = "풀 리퀘스트가 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "409", description = "보내는 브랜치에 새 커밋이 있거나 `checkedCommitId`가 지금 검사한 커밋과 달라 판정을 저장하지 않았다. 변경을 다시 확인하고 제출한다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PostMapping("$BASE/reviews")
    @Transactional
    fun submit(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, request: HttpServletRequest): Any {
        val target = support.target(owner, projectName, number, request)
        target.error?.let { return it }
        val body = requests.json(request) ?: return support.badRequest("Expecting Json data")
        val verdict = body.get("verdict").text("verdict")?.let { raw -> ReviewVerdict.entries.firstOrNull { it.name == raw } } ?: return support.badRequest("verdict must be APPROVED, CHANGES_REQUESTED or COMMENTED")
        val pullRequest = requireNotNull(target.pullRequest)
        val viewer = requireNotNull(target.user)
        val resource = ProjectResource(requireNotNull(pullRequest.id).toString(), ResourceType.PULL_REQUEST, requireNotNull(target.project), authorId = pullRequest.contributor?.id)
        if (verdict != ReviewVerdict.COMMENTED && !accessControl.isAllowed(viewer, resource, Operation.ACCEPT)) return requests.message(HttpStatus.FORBIDDEN, "forbidden")
        val pendingCount = pendingReader.count(pullRequest, viewer)
        return when (reviewService.submit(pullRequest, viewer, verdict, body.get("body").text("body"), body.get("checkedCommitId").text("checkedCommitId"))) {
            ReviewResult.SUBMITTED -> {
                val review = pullRequest.reviewHistory.filter { it.authorId == viewer.id }.maxWithOrNull(compareBy({ it.createdDate }, { it.id }))
                ResponseEntity.status(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(linkedMapOf("review" to review?.let { json.review(it) }, "publishedComments" to pendingCount))
            }
            ReviewResult.AUTHOR_NOT_ALLOWED -> requests.message(HttpStatus.FORBIDDEN, "the author cannot approve or request changes on their own pull request")
            ReviewResult.NOT_OPEN -> support.badRequest("pull request is not open")
            ReviewResult.SOURCE_CHANGED -> support.conflict("the source branch has new commits; review the changes and submit again")
            ReviewResult.BODY_REQUIRED -> support.badRequest("body is required")
        }
    }

    /** 리뷰를 해제한다. 본문 `{"message": 사유}`(필수)이고 받아들일 권한이 필요하다. 없는 리뷰는 404, 사유가 없거나 이미 해제했으면 400이다. 응답은 `{"review": {...}}`이다. */
    @ApiOperation(operationId = "dismissPullRequestReview", tags = [ApiTags.PULL_REQUEST_REVIEW], summary = "리뷰 해제", description = "리뷰를 해제한다. 사유(`message`)가 필수이고 받아들일 권한이 필요하다. 없는 리뷰는 404, 사유가 없거나 이미 해제했으면 400이다.")
    @BodyDoc(description = "해제 사유", required = true, content = [Content(schema = Schema(implementation = DismissRequest::class))])
    @ApiResponse(responseCode = "200", description = "해제한 리뷰", content = [Content(schema = Schema(implementation = ReviewResponse::class))])
    @ApiResponse(responseCode = "400", description = "사유가 없거나 이미 해제했다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "404", description = "풀 리퀘스트나 리뷰가 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PostMapping("$BASE/reviews/{reviewId}/dismissals")
    @Transactional
    fun dismiss(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, @PathVariable reviewId: Long, request: HttpServletRequest): Any {
        val target = support.target(owner, projectName, number, request, Operation.ACCEPT)
        target.error?.let { return it }
        val pullRequest = requireNotNull(target.pullRequest)
        val review = reviewRepository.findById(reviewId).orElse(null) ?: return requests.message(HttpStatus.NOT_FOUND, "no review by request")
        return when (reviewService.dismiss(pullRequest, review, requireNotNull(target.user), requests.json(request)?.get("message").text("message"))) {
            DismissResult.DISMISSED -> support.ok(linkedMapOf("review" to json.review(review)))
            DismissResult.NOT_FOUND -> requests.message(HttpStatus.NOT_FOUND, "no review by request")
            DismissResult.ALREADY_DISMISSED -> support.badRequest("review is already dismissed")
            DismissResult.MESSAGE_REQUIRED -> support.badRequest("message is required")
        }
    }

    /**
     * 줄 댓글을 단다. 본문 `{"body", "path", "startSide", "startLine", "startColumn", "endSide", "endLine", "endColumn", "commitId", "threadId", "pending", "temporaryUploadFiles"}`이다(첨부는 `/-_-api/v1/files`로 먼저 올린 번호).
     * `threadId`가 있으면 그 스레드에 이어 달고, 없으면 새 스레드를 만든다(줄 범위를 모두 주면 줄 스레드, 아니면 변경 전체 스레드). `pending: true`는 "리뷰 시작/리뷰에 추가"이며
     * 내 임시 스레드의 답글은 항상 임시이다. 응답은 201 `{"comment": {...}, "threadId": 번호}`이다.
     */
    @ApiOperation(operationId = "createPullRequestComment", tags = [ApiTags.PULL_REQUEST_REVIEW], summary = "코드 리뷰 줄 댓글 달기", description = "`threadId`가 있으면 그 스레드에 이어 달고, 없으면 새 스레드를 만든다(줄 범위를 모두 주면 줄 스레드, 아니면 변경 전체 스레드). `pending: true`는 \"리뷰 시작이나 리뷰에 추가\"이며 내 임시 스레드의 답글은 항상 임시이다. 첨부는 `POST /-_-api/v1/files`로 먼저 올린 번호를 `temporaryUploadFiles`에 담는다.")
    @BodyDoc(description = "댓글", required = true, content = [Content(schema = Schema(implementation = ReviewCommentCreateRequest::class))])
    @ApiResponse(responseCode = "201", description = "만든 댓글과 스레드 번호", content = [Content(schema = Schema(implementation = ReviewCommentCreated::class))])
    @ApiResponse(responseCode = "400", description = "내용이 비었거나 `commitId`가 이 풀 리퀘스트의 커밋이 아니거나 값의 형식이 틀렸다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "404", description = "풀 리퀘스트나 스레드가 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "409", description = "병합 검사가 끝나지 않았거나 충돌해 기준 커밋이 없다. `commitId`를 주면 달 수 있다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PostMapping("$BASE/comments")
    @Transactional
    fun comment(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, request: HttpServletRequest): Any {
        val target = support.target(owner, projectName, number, request)
        target.error?.let { return it }
        val project = requireNotNull(target.project)
        val viewer = requireNotNull(target.user)
        if (!accessControl.isProjectResourceCreatable(viewer, project, ResourceType.REVIEW_COMMENT)) return requests.message(HttpStatus.FORBIDDEN, "forbidden")
        val body = requests.json(request) ?: return support.badRequest("Expecting Json data")
        val text = body.get("body").text("body")?.takeIf { it.isNotBlank() } ?: return support.badRequest("body is required")
        val pullRequest = requireNotNull(target.pullRequest)
        val threadId = body.get("threadId")?.takeUnless { it.isNull }?.let { it.integer() ?: return support.badRequest("threadId must be a number") }?.takeIf { it > 0 }
        if (threadId != null && threads.findById(threadId).orElse(null)?.pullRequest?.id != pullRequest.id && pendingReader.thread(threadId, pullRequest, viewer) == null) {
            return requests.message(HttpStatus.NOT_FOUND, "no thread by request")
        }
        val commitId = body.get("commitId").text("commitId")?.takeIf { it.isNotEmpty() }
        // 다른 커밋에 건 스레드는 어느 변경 화면에도 나오지 않는다
        if (commitId != null && commitId != pullRequest.mergedCommitIdTo && commitId != pullRequest.mergedCommitIdFrom && commits.findByPullRequestId(requireNotNull(pullRequest.id)).none { it.commitId == commitId }) {
            return support.badRequest("commitId must be a commit of this pull request")
        }
        // 새 스레드는 커밋에 걸리는데 병합 검사가 끝나지 않았거나 처음부터 충돌한 요청에는 기준 커밋이 없다
        if (threadId == null && commitId == null && pullRequest.mergedCommitIdTo == null) return support.conflict("the pull request has no merge result yet, commitId is required")
        val comment = try {
            comments.commentOnPullRequest(project, pullRequest, commitId, viewer, text, threadId, range(body), pending = body.get("pending")?.asBoolean(false) == true)
        } catch (e: dev.yona.domain.comment.ReviewCommentRefusedException) {
            // 위에서 확인한 뒤에 마지막 공개 댓글이 지워져 남의 임시 스레드만 남았다. 보이지 않는 스레드이므로 없는 것과 같게 답한다
            return requests.message(HttpStatus.NOT_FOUND, "no thread by request")
        }
        attachments.attachIds(viewer, body.get("temporaryUploadFiles")?.takeIf { it.isArray }?.toList().orEmpty().mapNotNull { it.text("temporaryUploadFiles") }.filter { it.isNotBlank() }, ResourceType.REVIEW_COMMENT, requireNotNull(comment.id))
        return ResponseEntity.status(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(linkedMapOf("comment" to json.comment(comment), "threadId" to comment.thread?.id))
    }

    /** 댓글을 고친다. 본문 `{"body"}`이다. 공개 댓글은 프로젝트 구성원이면 남의 것도 고치고(GitHub 방식, 지우기만 작성자와 관리자이다. `decisions.md` D-48), 임시 댓글은 작성자만 고친다(남에게는 404). 응답은 `{"comment": {...}}`이다. */
    @ApiOperation(operationId = "editPullRequestComment", tags = [ApiTags.PULL_REQUEST_REVIEW], summary = "코드 리뷰 댓글 고치기", description = "댓글 내용을 바꾼다. 공개 댓글은 구성원이면 남의 것도 고치고(지우기만 작성자와 관리자), 임시 댓글은 작성자만 고친다(남에게는 404).")
    @BodyDoc(description = "새 내용", required = true, content = [Content(schema = Schema(implementation = CommentBodyRequest::class))])
    @ApiResponse(responseCode = "200", description = "고친 댓글", content = [Content(schema = Schema(implementation = ReviewCommentEdited::class))])
    @ApiResponse(responseCode = "400", description = "내용이 비었다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @ApiResponse(responseCode = "404", description = "풀 리퀘스트나 댓글이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PatchMapping("$BASE/comments/{commentId}")
    @Transactional
    fun editComment(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, @PathVariable commentId: Long, request: HttpServletRequest): Any {
        val target = support.target(owner, projectName, number, request)
        target.error?.let { return it }
        val viewer = requireNotNull(target.user)
        val pullRequest = requireNotNull(target.pullRequest)
        val comment = findComment(commentId, pullRequest.id, viewer) ?: return requests.message(HttpStatus.NOT_FOUND, "no comment by request")
        if (!comment.isPending && !accessControl.isAllowed(viewer, comment.asResource(), Operation.UPDATE)) return requests.message(HttpStatus.FORBIDDEN, "forbidden")
        val text = requests.json(request)?.get("body").text("body")?.takeIf { it.isNotBlank() } ?: return support.badRequest("body is required")
        return support.ok(linkedMapOf("comment" to json.comment(comments.edit(comment, text))))
    }

    /** 댓글을 지운다. 공개 댓글은 작성자와 지울 권한이 있는 사람이, 임시 댓글은 작성자만 지운다(남에게는 404). 스레드의 마지막 댓글이면 스레드도 지운다. */
    @ApiOperation(operationId = "deletePullRequestComment", tags = [ApiTags.PULL_REQUEST_REVIEW], summary = "코드 리뷰 댓글 지우기", description = "댓글을 지운다. 공개 댓글은 작성자와 지울 권한이 있는 사람이, 임시 댓글은 작성자만 지운다(남에게는 404). 스레드의 마지막 댓글이면 스레드도 지운다.")
    @ApiResponse(responseCode = "200", description = "지웠다.", content = [Content(schema = Schema(implementation = ReviewCommentDeleted::class))])
    @ApiResponse(responseCode = "404", description = "풀 리퀘스트나 댓글이 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @DeleteMapping("$BASE/comments/{commentId}")
    @Transactional
    fun deleteComment(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, @PathVariable commentId: Long, request: HttpServletRequest): Any {
        val target = support.target(owner, projectName, number, request)
        target.error?.let { return it }
        val viewer = requireNotNull(target.user)
        val pullRequest = requireNotNull(target.pullRequest)
        val comment = findComment(commentId, pullRequest.id, viewer) ?: return requests.message(HttpStatus.NOT_FOUND, "no comment by request")
        if (comment.isPending) {
            pendingReview.deleteComment(pullRequest, viewer, commentId)
        } else {
            if (!accessControl.isAllowed(viewer, comment.asResource(), Operation.DELETE)) return requests.message(HttpStatus.FORBIDDEN, "forbidden")
            comments.delete(comment)
        }
        return support.ok(linkedMapOf("deleted" to true))
    }

    /** 내 임시 리뷰(임시 댓글과 임시 스레드 전체)를 버린다. 응답은 `{"discarded": 지운 댓글 수}`이다. */
    @ApiOperation(operationId = "discardPendingReview", tags = [ApiTags.PULL_REQUEST_REVIEW], summary = "임시 리뷰 버리기", description = "내 임시 리뷰(임시 댓글과 임시 스레드 전체)를 버린다.")
    @ApiResponse(responseCode = "200", description = "지운 댓글 수", content = [Content(schema = Schema(implementation = PendingReviewDiscarded::class))])
    @ApiResponse(responseCode = "404", description = "풀 리퀘스트가 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @DeleteMapping("$BASE/pendingreview")
    @Transactional
    fun discard(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, request: HttpServletRequest): Any {
        val target = support.target(owner, projectName, number, request)
        target.error?.let { return it }
        return support.ok(linkedMapOf("discarded" to pendingReview.discard(requireNotNull(target.pullRequest), requireNotNull(target.user))))
    }

    /** 스레드를 닫는다(`close`). 닫을 권한은 화면과 같다. 이 풀 리퀘스트의 스레드가 아니면 404이다. 응답은 `{"thread": {...}}`이다. */
    @ApiOperation(operationId = "closePullRequestThread", tags = [ApiTags.PULL_REQUEST_REVIEW], summary = "스레드 닫기", description = "코드 리뷰 스레드를 닫는다. 닫을 권한은 웹 화면과 같다. 이 풀 리퀘스트의 스레드가 아니면 404이다.")
    @ApiResponse(responseCode = "200", description = "닫은 스레드", content = [Content(schema = Schema(implementation = ThreadResponse::class))])
    @ApiResponse(responseCode = "404", description = "풀 리퀘스트나 스레드가 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PostMapping("$BASE/threads/{threadId}/close")
    @Transactional
    fun closeThread(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, @PathVariable threadId: Long, request: HttpServletRequest): Any =
        changeThread(owner, projectName, number, threadId, ThreadState.CLOSED, request)

    /** 닫힌 스레드를 다시 연다. */
    @ApiOperation(operationId = "reopenPullRequestThread", tags = [ApiTags.PULL_REQUEST_REVIEW], summary = "스레드 다시 열기", description = "닫힌 코드 리뷰 스레드를 다시 연다.")
    @ApiResponse(responseCode = "200", description = "다시 연 스레드", content = [Content(schema = Schema(implementation = ThreadResponse::class))])
    @ApiResponse(responseCode = "404", description = "풀 리퀘스트나 스레드가 없다.", content = [Content(schema = Schema(ref = "#/components/schemas/ErrorResponse"))])
    @PostMapping("$BASE/threads/{threadId}/open")
    @Transactional
    fun openThread(@PathVariable owner: String, @PathVariable projectName: String, @PathVariable number: Long, @PathVariable threadId: Long, request: HttpServletRequest): Any =
        changeThread(owner, projectName, number, threadId, ThreadState.OPEN, request)

    private fun changeThread(owner: String, projectName: String, number: Long, threadId: Long, state: ThreadState, request: HttpServletRequest): Any {
        val target = support.target(owner, projectName, number, request)
        target.error?.let { return it }
        val pullRequest = requireNotNull(target.pullRequest)
        val thread = threads.findById(threadId).orElse(null)?.takeIf { it.pullRequest?.id == pullRequest.id } ?: return requests.message(HttpStatus.NOT_FOUND, "no thread by request")
        val operation = if (state == ThreadState.OPEN) Operation.REOPEN else Operation.CLOSE
        if (!accessControl.isAllowed(requireNotNull(target.user), thread.asResource(), operation)) return requests.message(HttpStatus.FORBIDDEN, "forbidden")
        comments.updateState(thread, state, requireNotNull(target.user))
        return support.ok(linkedMapOf("thread" to json.thread(thread, thread.reviewComments)))
    }

    /** 이 풀 리퀘스트의 댓글이다. 공개 댓글이거나 내 임시 댓글이고, 다른 풀 리퀘스트의 댓글이거나 남의 임시 댓글이면 `null`이다. */
    private fun findComment(id: Long, pullRequestId: Long?, viewer: dev.yona.domain.user.User): dev.yona.domain.comment.ReviewComment? {
        commentRepository.findById(id).orElse(null)?.let { return it.takeIf { c -> c.thread?.pullRequest?.id == pullRequestId } }
        return pendingReader.comment(id, viewer)?.takeIf { it.thread?.pullRequest?.id == pullRequestId }
    }

    /** 줄 범위이다. 시작과 끝의 줄과 열이 모두 숫자로 있어야 범위이고 아니면 `null`(변경 전체)이다. */
    private fun range(body: JsonNode): CodeRange? {
        fun number(key: String) = body.get(key)?.takeIf { it.isNumber }?.let { it.integer()?.takeIf { n -> n in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt() ?: throw ApiBadRequestException("$key must be an integer") }
        fun side(key: String) = body.get(key).text(key)?.let { value -> Side.entries.firstOrNull { it.name == value } }
        return CodeRange(body.get("path").text("path"), side("startSide"), number("startLine") ?: return null, number("startColumn") ?: return null, side("endSide"), number("endLine") ?: return null, number("endColumn") ?: return null)
    }
}
