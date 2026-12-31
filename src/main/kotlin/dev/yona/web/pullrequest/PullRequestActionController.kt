package dev.yona.web.pullrequest

import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.domain.pullrequest.AcceptResult
import dev.yona.domain.pullrequest.MergeMethod
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestForm
import dev.yona.domain.pullrequest.PullRequestService
import dev.yona.domain.pullrequest.PullRequestWorkflow
import dev.yona.domain.pullrequest.merged
import dev.yona.domain.pullrequest.open
import dev.yona.repository.BranchService
import dev.yona.security.CurrentUserProvider
import dev.yona.util.SiteUrls
import dev.yona.web.PostAttachments
import dev.yona.web.RedirectSupport
import dev.yona.web.access.CodeAccessCheck
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.IsAllowed
import dev.yona.domain.vcs.VcsCapability
import dev.yona.web.access.RequiresVcs
import dev.yona.web.error.ErrorViews
import dev.yona.web.project.ProjectViewFactory
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.servlet.ModelAndView

/**
 * 풀 리퀘스트의 받아들이기, 닫기, 다시 열기, 수정, 보내는 브랜치 삭제와 복원이다. v1.6 `PullRequestApp.accept`, `close`, `open`, `editPullRequestForm`,
 * `editPullRequest`, `deleteFromBranch`, `restoreFromBranch`(`app/controllers/PullRequestApp.java:384-560`)에 해당한다. 모두 로그인해야 하고, 코드를 볼 수 있어야 하며(풀 리퀘스트 화면과 같다), 풀 리퀘스트에 대한
 * 권한(받아들이기 `ACCEPT`, 닫기 `CLOSE`, 다시 열기 `REOPEN`, 수정 `UPDATE`)이 필요하다. 보내는 브랜치의 삭제와 복원은 읽을 수 있고 보내는 프로젝트의 브랜치를 관리할 수 있어야 한다. 끝나면 풀 리퀘스트 화면으로 303 이동한다.
 *
 * 로그인 검사(`@AnonymousCheck(requiresLogin = true)`)는 v1.6처럼 메서드마다 `@IsAllowed` 앞에 둔다. 클래스에만 달면 접근 검사가 안쪽에서
 * 실행되어 로그인하지 않은 요청이 로그인 폼(303) 대신 권한 검사의 403을 먼저 받는다([AccessChainInterceptor]의 실행 순서). 클래스의
 * `@AnonymousCheck`는 v1.6 `PullRequestApp`과 같은 기본값이다.
 */
@Controller
@AnonymousCheck
class PullRequestActionController(
    private val pullRequestBranches: dev.yona.domain.pullrequest.PullRequestBranchService,
    private val projectService: ProjectService,
    private val pullRequestService: PullRequestService,
    private val workflow: PullRequestWorkflow,
    private val branches: BranchService,
    private val postAttachments: PostAttachments,
    private val currentUserProvider: CurrentUserProvider,
    private val accessControl: dev.yona.access.AccessControl,
    private val views: ProjectViewFactory,
    private val siteUrls: SiteUrls
) {

    @PostMapping("/{user}/{project}/pullRequest/{id}/accept")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @CodeAccessCheck
    @IsAllowed(Operation.ACCEPT, resourceType = ResourceType.PULL_REQUEST)
    // 트랜잭션을 걸지 않는다. 병합하는 동안 다른 요청이 병합 중 표시를 볼 수 있어야 하고 데이터베이스 연결을 오래 쥐지 않아야 한다([PullRequestWorkflow.accept])
    @RequiresVcs(VcsCapability.PULL_REQUESTS)
    fun accept(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable id: Long, request: HttpServletRequest, response: HttpServletResponse): Any {
        val (project, pullRequest) = find(owner, name, id) ?: return ErrorViews.notFound()
        // v1.6은 이미 병합되었거나 닫힌 요청에도 받아들이기를 303으로 받아 다시 병합하려 했다(pullrequest-F6). 열려 있는 요청만 받아들인다.
        if (!pullRequest.open) return ErrorViews.badRequest()
        val accepter = requireNotNull(currentUserProvider.get().user)
        // 추가 항목(X-28, D-41): 병합 방식과 선택 입력(커밋 제목, 본문). 방식을 보내지 않으면 프로젝트의 기본 방식이다
        val methodName = request.getParameter("method")?.takeIf { it.isNotBlank() }
        val method = MergeMethod.of(methodName)
        if (methodName != null && method == null) return ErrorViews.badRequest()
        // 추가 항목(X-12, D-46): 프로젝트 관리자와 사이트 관리자는 막고 있는 규칙 묶음이 모두 우회를 허용할 때만 리뷰 조건을 건너뛴다
        val bypass: (List<dev.yona.domain.project.Ruleset>) -> Boolean = { blocking -> accessControl.canBypass(accepter, project, blocking) }
        val result = workflow.accept(pullRequest, accepter, bypass, method, request.getParameter("commitTitle"), request.getParameter("commitMessage"))
        if (result == AcceptResult.NOT_REVIEWED) return ErrorViews.badRequest("pullRequest.not.enough.review.point")
        if (result == AcceptResult.UPDATES_RESTRICTED) return ErrorViews.badRequest("pullRequest.not.acceptable.because.updates.restricted")
        if (result == AcceptResult.METHOD_NOT_ALLOWED) return ErrorViews.badRequest()
        // 다른 병합이나 병합 검사가 돌고 있으면 병합하지 않았으므로 이유를 알린다(A-717)
        if (result == AcceptResult.IN_PROGRESS || result == AcceptResult.BUSY) return redirect(request, response, project, pullRequest, mapOf(RedirectSupport.WARNING to "pullRequest.merge.busy"))
        if (result == AcceptResult.SOURCE_MISSING) return redirect(request, response, project, pullRequest, mapOf(RedirectSupport.WARNING to "pullRequest.source.missing"))
        // 그사이 병합되었으면(NOT_OPEN) 요청 화면에서 결과를 보게 한다
        return redirect(request, response, project, pullRequest)
    }

    @PostMapping("/{user}/{project}/pullRequest/{id}/close")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @CodeAccessCheck
    @IsAllowed(Operation.CLOSE, resourceType = ResourceType.PULL_REQUEST)
    @Transactional
    @RequiresVcs(VcsCapability.PULL_REQUESTS)
    fun close(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable id: Long, request: HttpServletRequest, response: HttpServletResponse): Any {
        val (project, pullRequest) = find(owner, name, id) ?: return ErrorViews.notFound()
        // v1.6은 병합된 요청도 닫아 상태가 `닫힘`으로 바뀌고 "닫았습니다" 기록이 남았다(pullrequest-F6). 열려 있는 요청만 닫는다(다시 열기와 같다).
        if (!pullRequest.open) return ErrorViews.badRequest()
        val closed = workflow.close(pullRequest, requireNotNull(currentUserProvider.get().user))
        // 확인한 뒤에 다른 사람이 병합했거나 닫았으면 알린다
        return redirect(request, response, project, pullRequest, if (closed) emptyMap() else mapOf(RedirectSupport.WARNING to "pullRequest.close.not.open"))
    }

    @PostMapping("/{user}/{project}/pullRequest/{id}/open")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @CodeAccessCheck
    @IsAllowed(Operation.REOPEN, resourceType = ResourceType.PULL_REQUEST)
    @Transactional
    @RequiresVcs(VcsCapability.PULL_REQUESTS)
    fun open(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable id: Long, request: HttpServletRequest, response: HttpServletResponse): Any {
        val (project, pullRequest) = find(owner, name, id) ?: return ErrorViews.notFound()
        if (!workflow.reopen(pullRequest, requireNotNull(currentUserProvider.get().user))) return ErrorViews.badRequest()
        return redirect(request, response, project, pullRequest)
    }

    @GetMapping("/{user}/{project}/pullRequest/{id}/editform")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @CodeAccessCheck
    @IsAllowed(Operation.UPDATE, resourceType = ResourceType.PULL_REQUEST)
    @Transactional(readOnly = true)
    @RequiresVcs(VcsCapability.PULL_REQUESTS)
    fun editForm(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable id: Long): Any {
        val (toProject, pullRequest) = find(owner, name, id) ?: return ErrorViews.notFound()
        val from = requireNotNull(pullRequest.fromProject)
        // 보내는 프로젝트의 코드를 볼 수 없는 사람에게는 이 요청의 브랜치 말고는 이름도 알리지 않는다(A-459)
        val fromBranches = if (canReadCode(from)) branches.branches(from).map { it.name } else listOfNotNull(pullRequest.fromBranch)
        // 병합 결과, 멘션, 마크다운 미리보기는 요청이 속한 받는 프로젝트 기준이다. v1.6은 보내는 프로젝트(포크) 기준으로 만들었다(R-43-4)
        val toBase = siteUrls.path(dev.yona.util.UrlPaths.projectPath(toProject.owner, toProject.name))
        return ModelAndView("pullrequest/edit")
            .addObject("title", "title.editPullRequest")
            .addObject("projectView", views.of(toProject))
            .addObject("markdownProject", views.of(toProject))
            .addObject("action", "${base(pullRequest)}/edit")
            .addObject("pullRequestId", pullRequest.id)
            .addObject("fromLabel", "${from.owner} / ${from.name}").addObject("fromProjectId", from.id).addObject("fromBranch", pullRequest.fromBranch)
            .addObject("toLabel", "${toProject.owner} / ${toProject.name}").addObject("toProjectId", toProject.id).addObject("toBranch", pullRequest.toBranch)
            .addObject("fromBranches", fromBranches.map { BranchChoice(it, it == pullRequest.fromBranch) })
            .addObject("toBranches", branches.branches(toProject).map { BranchChoice(it.name, it.name == pullRequest.toBranch) })
            .addObject("state", (pullRequest.state ?: dev.yona.domain.enumeration.State.OPEN).name)
            .addObject("open", pullRequest.open)
            .addObject("prTitle", pullRequest.title.orEmpty())
            .addObject("body", pullRequest.body.orEmpty())
            .addObject("mergeResultUrl", "$toBase/newPullRequest/mergeResult")
            .addObject("mentionUrl", "$toBase/mentionList")
    }

    @PostMapping("/{user}/{project}/pullRequest/{id}/edit")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @CodeAccessCheck
    @IsAllowed(Operation.UPDATE, resourceType = ResourceType.PULL_REQUEST)
    @Transactional
    @RequiresVcs(VcsCapability.PULL_REQUESTS)
    fun edit(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable id: Long, request: HttpServletRequest, response: HttpServletResponse): Any {
        val (project, pullRequest) = find(owner, name, id) ?: return ErrorViews.notFound()
        val title = request.getParameter("title")
        val sentFrom = request.getParameter("fromBranch")
        val sentTo = request.getParameter("toBranch")
        if (title.isNullOrEmpty() || sentFrom.isNullOrEmpty() || sentTo.isNullOrEmpty() || title.length > MAX_TITLE) {
            return ErrorViews.badRequest("error.validation", views.of(project), "PULL_REQUEST")
        }
        val body = request.getParameter("body") ?: return ErrorViews.requestTextEntityTooLarge()
        val from = requireNotNull(pullRequest.fromProject)

        // 다른 브랜치를 고르면 그 코드가 받는 저장소로 들어와 보이므로 보내는 프로젝트의 코드를 볼 수 있어야 한다. 제목과 본문은 그대로 고칠 수 있다(A-459)
        if (sentFrom != pullRequest.fromBranch && !canReadCode(from)) return ErrorViews.forbidden("error.forbidden", views.of(project))
        // 이미 지운 브랜치의 요청도 제목은 고칠 수 있어야 하므로 바꾼 브랜치만 확인한다
        val fromBranch = if (sentFrom == pullRequest.fromBranch) sentFrom else pullRequestBranches.canonical(from, sentFrom) ?: return ErrorViews.badRequest("error.validation", views.of(project), "PULL_REQUEST")
        val toBranch = if (sentTo == pullRequest.toBranch) sentTo else pullRequestBranches.canonical(project, sentTo) ?: return ErrorViews.badRequest("error.validation", views.of(project), "PULL_REQUEST")
        if (fromBranch != pullRequest.fromBranch || toBranch != pullRequest.toBranch) {
            val duplicate = pullRequestService.findDuplicate(PullRequestForm(title, body, from, project, fromBranch, toBranch))
            if (duplicate != null) {
                // v1.6는 수정 화면 주소를 받는 프로젝트(원본)가 아니라 보내는 프로젝트(포크)로 만들어, 포크의 같은 번호 요청으로 보냈다(R-43-2)
                return RedirectSupport.see(
                    request, response, siteUrls.path("${dev.yona.util.UrlPaths.projectPath(project.owner, project.name)}/pullRequest/${pullRequest.number}/editform"), mapOf(RedirectSupport.WARNING to "pullRequest.duplicated")
                )
            }
        }

        val user = requireNotNull(currentUserProvider.get().user)
        // 화면에서 바꾸지 않은 브랜치는 보내지 않은 것으로 본다
        if (!workflow.update(pullRequest, title, body, fromBranch.takeIf { it != pullRequest.fromBranch }, toBranch.takeIf { it != pullRequest.toBranch }, user)) {
            return redirect(request, response, project, pullRequest, mapOf(RedirectSupport.WARNING to "pullRequest.merged.branches.fixed"))
        }
        val flash = postAttachments.attach(request, user, ResourceType.PULL_REQUEST, requireNotNull(pullRequest.id))
        return RedirectSupport.see(request, response, base(pullRequest), flash)
    }

    @DeleteMapping("/{user}/{project}/pullRequest/{id}/deletefrombranch")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @CodeAccessCheck
    @IsAllowed(Operation.READ, resourceType = ResourceType.PULL_REQUEST)
    @Transactional
    @RequiresVcs(VcsCapability.PULL_REQUESTS)
    fun deleteFromBranch(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable id: Long, request: HttpServletRequest, response: HttpServletResponse): Any {
        val (project, pullRequest) = find(owner, name, id) ?: return ErrorViews.notFound()
        if (!mayManageFromBranch(pullRequest)) return ErrorViews.forbidden("error.forbidden", views.of(project))
        // 확인한 뒤 다른 푸시로 브랜치가 움직이는 등 지우지 못했으면 아무 일도 없는 화면만 보이지 않게 이유를 알린다
        if (!workflow.deleteFromBranch(pullRequest)) return redirect(request, response, project, pullRequest, mapOf(RedirectSupport.WARNING to "pullRequest.fromBranch.notDeleted"))
        return redirect(request, response, project, pullRequest)
    }

    @PostMapping("/{user}/{project}/pullRequest/{id}/restorefrombranch")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @CodeAccessCheck
    @IsAllowed(Operation.READ, resourceType = ResourceType.PULL_REQUEST)
    @Transactional
    @RequiresVcs(VcsCapability.PULL_REQUESTS)
    fun restoreFromBranch(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable id: Long, request: HttpServletRequest, response: HttpServletResponse): Any {
        val (project, pullRequest) = find(owner, name, id) ?: return ErrorViews.notFound()
        if (!mayManageFromBranch(pullRequest)) return ErrorViews.forbidden("error.forbidden", views.of(project))
        if (!workflow.restoreFromBranch(pullRequest)) return redirect(request, response, project, pullRequest, mapOf(RedirectSupport.WARNING to "pullRequest.fromBranch.notRestored"))
        return redirect(request, response, project, pullRequest)
    }

    /**
     * 보내는 브랜치를 지우거나 되살릴 수 있는지 판단한다. 받는 프로젝트에서 요청을 고칠 수 있는 사람이거나, 요청을 보낸 사람이 자기 포크(보내는 프로젝트)의 구성원이고 그 코드를 볼 수 있는 경우이다.
     * v1.6은 앞쪽만 허용해, 받는 프로젝트의 구성원이 아닌 보낸 사람에게는 단추가 보이는데도 눌러 보면 403이었다(pullrequest-F5). 권한이 넓어지는 범위는 자기 포크의 브랜치로 한정된다.
     */
    private fun mayManageFromBranch(pullRequest: PullRequest): Boolean {
        val user = currentUserProvider.get().user ?: return false
        val to = requireNotNull(pullRequest.toProject)
        val resource = dev.yona.access.ProjectResource(requireNotNull(pullRequest.id).toString(), ResourceType.PULL_REQUEST, to, authorId = pullRequest.contributor?.id)
        if (accessControl.isAllowed(user, resource, Operation.UPDATE)) return true
        val from = pullRequest.fromProject ?: return false
        return user.id == pullRequest.contributor?.id && projectService.hasMember(from, user) && !accessControl.isCodeHidden(user, from)
    }

    /** 지금 사용자가 [project]의 코드를 볼 수 있으면 `true`이다. 풀 리퀘스트를 만들 때와 같은 기준이다: 프로젝트를 읽을 수 있고, 코드를 구성원에게만 연 프로젝트이면 구성원이어야 한다. */
    private fun canReadCode(project: Project): Boolean {
        val viewer = currentUserProvider.get().user
        return accessControl.isAllowed(viewer, project.asResource(), Operation.READ) && !accessControl.isCodeHidden(viewer, project)
    }

    private fun find(owner: String, name: String, id: Long): Pair<Project, PullRequest>? {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return null
        val pullRequest = pullRequestService.findOne(project, id) ?: return null
        return project to pullRequest
    }

    private fun base(pullRequest: PullRequest): String {
        val project = requireNotNull(pullRequest.toProject)
        return siteUrls.path("${dev.yona.util.UrlPaths.projectPath(project.owner, project.name)}/pullRequest/${pullRequest.number}")
    }

    private fun redirect(request: HttpServletRequest, response: HttpServletResponse, project: Project, pullRequest: PullRequest, flash: Map<String, Any> = emptyMap()) =
        RedirectSupport.see(request, response, siteUrls.path("${dev.yona.util.UrlPaths.projectPath(project.owner, project.name)}/pullRequest/${pullRequest.number}"), flash)

    private companion object {
        const val MAX_TITLE = 255
    }
}
