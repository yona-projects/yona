package dev.yona.web.issue

import dev.yona.access.AccessControl
import dev.yona.access.assigneeAsResource
import dev.yona.access.asResource
import dev.yona.access.milestoneAsResource
import dev.yona.access.stateAsResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.State
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueEdit
import dev.yona.domain.issue.IssueListService
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.IssueService
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectService
import dev.yona.domain.user.User
import dev.yona.security.CurrentUserProvider
import dev.yona.web.PostAttachments
import dev.yona.web.RedirectSupport
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.NullProjectCheck
import dev.yona.web.error.ErrorViews
import dev.yona.web.layout.FlashMessageTranslator
import dev.yona.web.project.ProjectViewFactory
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.servlet.ModelAndView
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Date

/**
 * 이슈 수정 폼과 수정이다. v1.6 `IssueApp.editIssueForm`, `editIssue`(`app/controllers/IssueApp.java:662-680, 735-850`)와
 * `AbstractPostingApp.editPosting`에 해당한다.
 *
 * 폼은 이슈를 읽을 수 있으면 열리고(수정 권한이 없으면 저장 단추가 없다), 수정은 이슈 수정 권한이 필요하다. 수정 폼은 멀티파트이다.
 * 폼의 값을 모두 반영하므로, 보내지 않은 마일스톤은 마일스톤 없음이다(마일스톤 메뉴를 끈 프로젝트에서도 마찬가지이다).
 */
@Controller
@AnonymousCheck
class IssueEditController(
    private val projectService: ProjectService,
    private val projects: ProjectRepository,
    private val issues: IssueRepository,
    private val issueService: IssueService,
    private val listService: IssueListService,
    private val formSupport: IssueFormSupport,
    private val accessControl: AccessControl,
    private val currentUserProvider: CurrentUserProvider,
    private val postAttachments: PostAttachments,
    private val views: ProjectViewFactory,
    private val flashTranslator: FlashMessageTranslator
) {

    @GetMapping("/{user}/{project}/issue/{number:[0-9]+}/editform")
    @NullProjectCheck
    @Transactional(readOnly = true)
    fun editIssueForm(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable("number") number: Long): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user
        // v1.6는 `notFound(ErrorViews.Forbidden.render("error.notfound", project))`라 403 화면 모양에 404 상태이다
        val issue = issues.findByProjectIdAndNumber(requireNotNull(project.id), number)
            ?: return ErrorViews.forbidden("error.notfound", views.of(project)).also { it.status = HttpStatus.NOT_FOUND }
        // 초안은 작성자만 연다. 열람 화면과 같은 규칙이다(보안 점검 M-15)
        if (issue.isDraft == true && issue.authorLoginId != viewer?.loginId) return ErrorViews.notFound("error.notfound").also { it.status = HttpStatus.FORBIDDEN }
        if (!accessControl.isAllowed(viewer, issue.asResource(), Operation.READ)) return ErrorViews.forbidden("error.forbidden", views.of(project))
        return editView(project, issue, viewer, "title.editIssue", emptyMap(), null, issue.parent?.id, null)
    }

    @PostMapping("/{user}/{project}/issue/{number:[0-9]+}/edit")
    @NullProjectCheck
    @Transactional
    fun editIssue(
        @PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable("number") number: Long,
        request: HttpServletRequest, response: HttpServletResponse
    ): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user
        val issue = issues.findByProjectIdAndNumber(requireNotNull(project.id), number)
            ?: return ErrorViews.notFound("error.notfound", views.of(project), ResourceType.ISSUE_POST.resource)

        // 입력 오류 화면에 저장된 제목과 본문이 실리므로 검증보다 먼저 읽기 권한을 본다. v1.6은 권한 검사 없이 수정 화면을 그렸다(보안 점검 H-4)
        if (!accessControl.isAllowed(viewer, issue.asResource(), Operation.READ)) return ErrorViews.forbidden("error.forbidden", views.of(project))

        val errors = linkedMapOf<String, MutableList<String>>()
        val title = request.getParameter("title")
        if (title.isNullOrEmpty()) errors.getOrPut("title") { mutableListOf() } += "error.required"
        else if (title.length > MAX_TITLE) errors.getOrPut("title") { mutableListOf() } += "error.maxLength"
        var dueDate: Date? = null
        request.getParameter("dueDate")?.takeIf { it.isNotEmpty() }?.let {
            try { dueDate = SimpleDateFormat("yyyy-MM-dd").apply { isLenient = false }.parse(it) } catch (e: ParseException) { errors.getOrPut("dueDate") { mutableListOf() } += "error.invalid.java.util.Date" }
        }
        if (errors.isNotEmpty()) {
            return refill(request, project, issue, viewer, errors, null).also { it.status = HttpStatus.BAD_REQUEST }
        }
        if (viewer == null || !accessControl.isAllowed(viewer, issue.asResource(), Operation.UPDATE)) return ErrorViews.forbidden("error.forbidden", views.of(project))

        var target: Project? = null
        val targetId = request.getParameter("targetProjectId")
        if (!targetId.isNullOrEmpty()) {
            target = targetId.toLongOrNull()?.let { projects.findById(it).orElse(null)}
            if (target == null) {
                return refill(request, project, issue, viewer, emptyMap(), "error.notfound.project").also { it.status = HttpStatus.BAD_REQUEST }
            }
            if (!accessControl.isProjectResourceCreatable(viewer, target, ResourceType.ISSUE_POST)) return ErrorViews.forbidden("error.forbidden", formSupport.refusedView(target, project, viewer))
            // 이슈 메뉴를 끈 프로젝트로 옮기면 이슈를 볼 수 없게 된다
            if (target.id != project.id && !formSupport.usesIssues(target)) return ErrorViews.notFound("error.notfound", formSupport.refusedView(target, project, viewer), null)
        }
        val body = request.getParameter("body") ?: return ErrorViews.requestTextEntityTooLarge()

        val labelIds = request.getParameterValues("labelIds").orEmpty().filter { it.isNotEmpty() }.mapNotNull { it.toLongOrNull() }.toSet()
        // 정할 수 없는 라벨은 없는 번호와 같으므로 겹치는지도 알리지 않는다
        if (issueService.violatesExclusiveCategory(project, issueService.choosableLabels(issue, viewer, labelIds).mapNotNull { it.id }.toSet(), issue.labels)) {
            return refill(request, project, issue, viewer, emptyMap(), "issue.massUpdate.exclusiveLabels").also { it.status = HttpStatus.BAD_REQUEST }
        }

        // 초안으로 되돌리는 것은 작성자만 한다. 초안은 작성자에게만 보이므로 남이 바꾸면 모두에게서 사라진다(A-711)
        val edit = IssueEdit(
            title = requireNotNull(title), body = body, dueDate = dueDate, state = request.getParameter("state")?.let { v -> listOf(State.OPEN, State.CLOSED).firstOrNull { it.name == v } },
            draft = request.getParameter("isDraft").yes() && issue.asResource().isAuthoredBy(viewer), publish = request.getParameter("isPublish").yes() && issue.isDraft == true, notifyMail = request.getParameter("notificationMail") == "yes",
            parentIssueId = request.getParameter("parentIssueId")?.toLongOrNull(), changeParent = !targetId.isNullOrEmpty(),
            assigneeLoginId = request.getParameter("assigneeLoginId"), milestoneId = request.getParameter("milestoneId")?.toLongOrNull(), labelIds = labelIds
        )
        val updated = issueService.update(issue, viewer, edit, target)
        val flash = postAttachments.attach(request, viewer, ResourceType.ISSUE_POST, requireNotNull(updated.id))
        val place = requireNotNull(updated.project)
        return RedirectSupport.see(request, response, "${dev.yona.util.UrlPaths.projectPath(place.owner, place.name)}/issue/${updated.number}", flash)
    }

    /** 입력이 틀려 수정 폼을 다시 그릴 때 저장된 값 대신 사용자가 고친 값을 채운다. */
    private fun refill(request: HttpServletRequest, project: Project, issue: Issue, viewer: User?, errors: Map<String, List<String>>, flashKey: String?): ModelAndView {
        // 부모는 그대로 있을 프로젝트를 고르고 보냈을 때만 고른 값이다. 선택을 접었거나 옮길 프로젝트를 골라 부모 선택이 꺼져 있었으면 저장된 부모를 고른 채로 둔다
        val targetId = request.getParameter("targetProjectId")?.toLongOrNull()
        val parentId = if (targetId == project.id) request.getParameter("parentIssueId")?.toLongOrNull() else issue.parent?.id
        val view = editView(project, issue, viewer, "error.validation", errors, flashKey, parentId, targetId)
        request.getParameter("title")?.takeIf { it.isNotEmpty() }?.let { view.addObject("titleValue", it) }
        request.getParameter("body")?.let { view.addObject("bodyValue", it) }
        request.getParameter("dueDate")?.let { view.addObject("dueDateValue", it) }
        request.getParameter("assigneeLoginId")?.let { view.addObject("assigneeLoginId", it) }
        request.getParameter("milestoneId")?.let { view.addObject("milestoneId", it.toLongOrNull()) }
        request.getParameter("state")?.takeIf { value -> value == State.OPEN.name || value == State.CLOSED.name }?.let { view.addObject("stateName", it) }
        // 선택란은 끄면 값을 보내지 않는다
        view.addObject("notifiesByMail", request.getParameter("notificationMail") == "yes")
        // 다중 선택 상자는 모두 해제하면 값을 보내지 않는다. 값이 없으면 저장된 라벨이 아니라 모두 지운 것이다
        return view.addObject("selectedLabelIds", LinkedHashSet(request.getParameterValues("labelIds").orEmpty().mapNotNull { it.toLongOrNull() }))
    }

    private fun editView(project: Project, issue: Issue, viewer: User?, title: String, errors: Map<String, List<String>>, flashKey: String?, parentId: Long?, targetId: Long?): ModelAndView {
        val resource = issue.asResource()
        val mav = ModelAndView("issue/edit")
            .addObject("title", title)
            .addObject("errors", errors)
            .addObject("issueNumber", issue.number)
            .addObject("issueId", issue.id)
            .addObject("draft", issue.isDraft == true)
            .addObject("titleValue", issue.title)
            .addObject("bodyValue", issue.body)
            .addObject("authorId", issue.authorId)
            .addObject("dueDateValue", issue.dueDate?.let { SimpleDateFormat("yyyy-MM-dd").format(it) })
            .addObject("stateName", issue.state?.name)
            .addObject("assigneeLoginId", issue.assignee?.user?.loginId)
            .addObject("milestoneId", issue.milestone?.id)
            .addObject("hasChild", listService.parentsWithChildren(listOf(requireNotNull(issue.id))).isNotEmpty())
            .addObject("canUpdate", accessControl.isAllowed(viewer, resource, Operation.UPDATE))
            .addObject("canUpdateState", accessControl.isAllowed(viewer, issue.stateAsResource(), Operation.UPDATE))
            .addObject("canUpdateAssignee", accessControl.isAllowed(viewer, issue.assigneeAsResource(), Operation.UPDATE))
            .addObject("canUpdateMilestone", accessControl.isAllowed(viewer, issue.milestoneAsResource(), Operation.UPDATE))
            .addObject("authoredByViewer", viewer != null && issue.authorLoginId == viewer.loginId)
            .addObject("allMilestones", true)
            .addObject("notifiesByMail", true)
            .addObject("hiddenParent", issue.parent?.let { formSupport.isHiddenParent(it, viewer) } == true)
        if (flashKey != null) mav.also { dev.yona.web.RedirectSupport.flashNow(mapOf(RedirectSupport.WARNING to flashKey)) }
        val filled = formSupport.fill(mav, project, viewer, issue, parentId, issue.labels.mapNotNull { it.id }.toSet(), targetId)
        return filled
    }

    private fun String?.yes(): Boolean = this?.lowercase() in setOf("true", "on", "yes", "1")

    private companion object {
        const val MAX_TITLE = 255
    }
}
