package dev.yona.web.issue

import dev.yona.access.asResource
import dev.yona.domain.comment.IssueCommentRepository
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.issue.IssueCommentService
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.project.ProjectService
import dev.yona.security.CurrentUserProvider
import dev.yona.web.RedirectSupport
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.NullProjectCheck
import dev.yona.web.error.ErrorViews
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping

/**
 * 이슈와 댓글의 추천이다. v1.6 `VoteApp`(`app/controllers/VoteApp.java`)에 해당한다. 로그인해야 하고 이슈를 읽을 수 있어야 한다. 비공개 프로젝트의 구성원이 아니어도
 * 이슈를 공유받았거나 담당하면 읽을 수 있으므로 프로젝트가 아니라 이슈의 권한을 본다.
 */
@Controller
@AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
class IssueVoteController(
    private val projectService: ProjectService,
    private val issues: IssueRepository,
    private val comments: IssueCommentRepository,
    private val commentService: IssueCommentService,
    private val currentUserProvider: CurrentUserProvider,
    private val accessControl: dev.yona.access.AccessControl,
    private val views: dev.yona.web.project.ProjectViewFactory
) {

    @PostMapping("/{user}/{project}/issue/{number:[0-9]+}/vote")
    @NullProjectCheck
    @Transactional
    fun vote(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable("number") number: Long, request: HttpServletRequest, response: HttpServletResponse): Any =
        voteIssue(owner, name, number, request, response, true)

    @PostMapping("/{user}/{project}/issue/{number:[0-9]+}/unvote")
    @NullProjectCheck
    @Transactional
    fun unvote(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable("number") number: Long, request: HttpServletRequest, response: HttpServletResponse): Any =
        voteIssue(owner, name, number, request, response, false)

    @PostMapping("/{user}/{project}/issue/{number:[0-9]+}/comment/{commentId}/vote")
    @NullProjectCheck
    @Transactional
    fun voteComment(
        @PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable("number") number: Long, @PathVariable("commentId") commentId: Long,
        request: HttpServletRequest, response: HttpServletResponse
    ): Any {
        val comment = comments.findById(commentId).orElse(null)?.takeIf { belongs(it, owner, name, number) } ?: return plain("issue.comment.error.vote")
        commentService.voteComment(comment, requireNotNull(currentUserProvider.get().user))
        return RedirectSupport.see(request, response, commentUrl(comment.issue?.project?.owner, comment.issue?.project?.name, comment.issue?.number, commentId))
    }

    @PostMapping("/{user}/{project}/issue/{number:[0-9]+}/comment/{commentId}/unvote")
    @NullProjectCheck
    @Transactional
    fun unvoteComment(
        @PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable("number") number: Long, @PathVariable("commentId") commentId: Long,
        request: HttpServletRequest, response: HttpServletResponse
    ): Any {
        val comment = comments.findById(commentId).orElse(null)?.takeIf { belongs(it, owner, name, number) } ?: return plain("issue.comment.error.unvote")
        val viewer = requireNotNull(currentUserProvider.get().user)
        if (comment.voters.none { it.id == viewer.id }) return plain("issue.comment.error.have.not.voted")
        commentService.unvoteComment(comment, viewer)
        return RedirectSupport.see(request, response, commentUrl(comment.issue?.project?.owner, comment.issue?.project?.name, comment.issue?.number, commentId))
    }

    /**
     * 댓글이 경로의 프로젝트와 이슈에 속하고 그 이슈를 읽을 수 있는지 본다. v1.6은 번호로만 찾아 읽을 수 있는 다른 프로젝트 경로로 비공개 댓글에 추천할 수 있었다(보안 보강, A-459).
     */
    private fun belongs(comment: dev.yona.domain.comment.IssueComment, owner: String, name: String, number: Long): Boolean {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return false
        val issue = comment.issue ?: return false
        val viewer = currentUserProvider.get().user
        return issue.number == number && issue.project?.id == project.id && !comment.asResource().isHiddenDraftFrom(viewer) && accessControl.isAllowed(viewer, issue.asResource(), Operation.READ)
    }

    private fun voteIssue(owner: String, name: String, number: Long, request: HttpServletRequest, response: HttpServletResponse, vote: Boolean): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val issue = issues.findByProjectIdAndNumber(requireNotNull(project.id), number) ?: return ErrorViews.notFound()
        val viewer = requireNotNull(currentUserProvider.get().user)
        if (issue.asResource().isHiddenDraftFrom(viewer)) return ErrorViews.notFound() // 남의 초안은 없는 이슈와 같게 본다(A-711)
        if (!accessControl.isAllowed(viewer, issue.asResource(), Operation.READ)) return ErrorViews.forbidden("error.forbidden", views.of(project))
        if (vote) commentService.vote(issue, viewer) else commentService.unvote(issue, viewer)
        return RedirectSupport.see(request, response, "${dev.yona.util.UrlPaths.projectPath(project.owner, project.name)}/issue/$number")
    }

    private fun commentUrl(owner: String?, name: String?, number: Long?, commentId: Long) = "${dev.yona.util.UrlPaths.projectPath(owner, name)}/issue/$number#comment-$commentId"

    private fun plain(text: String): ResponseEntity<String> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType("text", "plain", Charsets.UTF_8)).body(text)
}
