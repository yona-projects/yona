package dev.yona.web.code

import dev.yona.repository.hg.HgTopics
import dev.yona.web.AjaxRequests
import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.repository.BranchInfo
import dev.yona.repository.BranchService
import dev.yona.repository.DefaultBranchDeletionException
import dev.yona.repository.RepositoryService
import dev.yona.security.CurrentUserProvider
import dev.yona.util.SiteUrls
import dev.yona.util.UrlPaths
import dev.yona.web.TemplateHelper
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.CodeAccessCheck
import dev.yona.web.access.IsAllowed
import dev.yona.domain.vcs.VcsCapability
import dev.yona.web.access.RequiresVcs
import dev.yona.web.error.ErrorViews
import dev.yona.web.project.ProjectViewFactory
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView

/** 브랜치 목록 한 줄의 화면 값이다. */
data class BranchRow(
    val name: String, val shortName: String, val head: Boolean, val codeUrl: String, val historyUrl: String, val commitId: String, val commitShortId: String,
    val date: String, val dateTitle: String, val pullRequestUrl: String?, val pullRequestLabel: String?, val pullRequestState: String?,
    val setDefaultUrl: String?, val deleteUrl: String?
)

/**
 * 브랜치 목록, 기본 브랜치 지정, 브랜치 삭제이다. v1.6 `BranchApp`(`app/controllers/BranchApp.java`)에 해당한다. Git 프로젝트에서만 동작한다.
 *
 * 목록은 기본 브랜치를 맨 위에 두고 나머지는 머리 커밋이 최근인 순서이다. 기본 브랜치 지정은 수정 권한, 삭제는 삭제 권한이 필요하다.
 * 브랜치 이름은 주소에서 두 번 디코딩한다([UrlPaths.decodeSegmentOrSelf]).
 */
@Controller
// v1.6 BranchApp: `@IsOnlyGitAvailable`(지금은 `@RequiresVcs`)이 @AnonymousCheck보다 먼저 선언되어 프로젝트 검사(Git 여부)가 익명 검사보다 바깥이다
@RequiresVcs(VcsCapability.BRANCHES)
@AnonymousCheck
class BranchController(
    private val readmePosts: dev.yona.domain.board.ReadmePosts,
    private val projectService: ProjectService,
    private val branchService: BranchService,
    private val repositories: RepositoryService,
    private val views: ProjectViewFactory,
    private val accessControl: AccessControl,
    private val currentUserProvider: CurrentUserProvider,
    private val helper: TemplateHelper,
    private val siteUrls: SiteUrls,
    private val originals: dev.yona.access.OriginalProjects
) {

    @GetMapping("/{user}/{project}/branches")
    @CodeAccessCheck
    @Transactional(readOnly = true)
    fun branches(@PathVariable("user") owner: String, @PathVariable("project") name: String): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user
        // 원본으로 보낸 풀 리퀘스트는 원본의 풀 리퀘스트를 볼 수 있는 사람에게만 보인다. 제목과 주소에 비공개 원본의 내용과 이름이 드러난다
        val original = originals.visible(project, viewer)?.takeIf { !accessControl.isCodeHidden(viewer, it) }
        val head = branchService.headBranch(project, original) ?: return ErrorViews.notFound("error.notfound", views.of(project), "code")
        val others = branchService.branches(project, original).filter { it.name != head.name }
        // v1.6 branches.scala.html은 project.asResource()(전역 리소스)로 판정한다. 요청 처리(@IsAllowed)와 같은 기준이다.
        val canUpdate = accessControl.canManageRefs(viewer, project, Operation.UPDATE)
        val canDelete = accessControl.canManageRefs(viewer, project, Operation.DELETE)
        val defaultSegment = UrlPaths.routeSegment(head.name.removePrefix("refs/heads/"))
        val base = siteUrls.path(UrlPaths.projectPath(owner, name))
        return ModelAndView("code/branches")
            .addObject("title", "title.branches")
            .addObject("projectView", views.of(project))
            .addObject("filesTabUrl", "$base/code/$defaultSegment")
            .addObject("showActions", canDelete || canUpdate)
            .addObject("rows", (listOf(head to true) + others.map { it to false }).map { (b, isHead) -> row(project, b, isHead, head.name, canUpdate, canDelete) })
    }

    private fun row(project: Project, b: BranchInfo, isHead: Boolean, defaultName: String, canUpdate: Boolean, canDelete: Boolean): BranchRow {
        val base = siteUrls.path(UrlPaths.projectPath(project.owner, project.name))
        val segment = UrlPaths.routeSegment(b.name)
        val pr = b.pullRequest
        return BranchRow(
            name = b.name, shortName = b.shortName, head = isHead, codeUrl = "$base/code/$segment", historyUrl = "$base/commits/$segment/", commitId = b.headCommitId,
            commitShortId = b.headCommitShortId, date = helper.agoOrDateString(b.committerDate), dateTitle = helper.dateString(b.committerDate),
            pullRequestUrl = pr?.let { siteUrls.path("${UrlPaths.projectPath(it.toProject?.owner, it.toProject?.name)}/pullRequest/${it.number}") },
            pullRequestLabel = pr?.let { it.title.orEmpty().ifBlank { "#${it.number}" } }, pullRequestState = pr?.state?.name?.lowercase(),
            setDefaultUrl = if (canUpdate && b.name != defaultName && dev.yona.domain.vcs.VcsCapabilities.supports(project.vcs, dev.yona.domain.vcs.VcsCapability.DEFAULT_BRANCH)) "$base/code/$segment/setAsDefault" else null,
            deleteUrl = if (canDelete && !isHead && deletable(project, b.name)) "$base/code/$segment/" else null
        )
    }

    /**
     * 현재 사용자가 [branch]를 지울 수 있으면 `true`이다. 삭제를 막는 규칙 묶음(`decisions.md` D-46)이 있으면, 막는 규칙 묶음이 모두 바이패스를 허용하고 사용자가
     * 프로젝트 관리자나 사이트 관리자일 때만 지운다. 규칙 묶음이 없는 브랜치는 제한이 없다.
     */
    private fun deletable(project: Project, branch: String): Boolean {
        // Mercurial topic은 지울 수 있는 ref가 아니다(D-148)
        if (HgTopics.isTopicBranch(project.vcs, branch)) return false
        val user = currentUserProvider.get().user
        return project.rulesetsFor(branch).filter { it.pushViolation(dev.yona.domain.vcs.RefUpdateType.DELETE) != null }
            .all { accessControl.canBypass(user, project, listOf(it)) }
    }

    /** 브랜치를 지우고 목록으로 돌아간다. 보호 규칙이 삭제를 막으면 403이고, 기본 브랜치이면 400이다. */
    @DeleteMapping("/{user}/{project}/code/{branch}/")
    @IsAllowed(Operation.DELETE)
    @CodeAccessCheck
    @Transactional
    fun deleteBranch(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable branch: String): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        if (!accessControl.canManageRefs(currentUserProvider.get().user, project, Operation.DELETE)) return ErrorViews.forbidden()
        val branchName = UrlPaths.decodeSegmentOrSelf(branch)
        // 목록에 있는 이름 그대로여야 한다. `heads/main`처럼 다르게 적으면 삭제를 막는 규칙에 걸리지 않는다(A-709)
        if (!branchService.exists(project, branchName)) return ErrorViews.notFound()
        if (!deletable(project, branchName)) return ErrorViews.forbidden()
        try {
            branchService.delete(project, branchName)
        } catch (e: DefaultBranchDeletionException) {
            return ErrorViews.badRequest()
        }
        return RedirectView(siteUrls.path("${UrlPaths.projectPath(owner, name)}/branches"), false, true, false).also { it.setStatusCode(org.springframework.http.HttpStatus.SEE_OTHER) }
    }

    /** 기본 브랜치를 바꾼다. 비동기 요청이면 `200`, 아니면 브랜치 목록으로 돌아간다. */
    @PostMapping("/{user}/{project}/code/{branch}/setAsDefault")
    @IsAllowed(Operation.UPDATE)
    @CodeAccessCheck
    @Transactional
    fun setAsDefault(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable branch: String, request: HttpServletRequest): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        if (!accessControl.canManageRefs(currentUserProvider.get().user, project, Operation.UPDATE)) return ErrorViews.forbidden()
        // 기본 브랜치를 정할 수 없는 종류이거나 없는 브랜치이면 500이 아니라 400이다(Mercurial은 `default`로 고정이다, D-147)
        if (!dev.yona.domain.vcs.VcsCapabilities.supports(project.vcs, dev.yona.domain.vcs.VcsCapability.DEFAULT_BRANCH)) return ErrorViews.badRequest()
        try {
            repositories.setDefaultBranch(project, UrlPaths.decodeSegmentOrSelf(branch))
            readmePosts.refresh(requireNotNull(project.id))
        } catch (e: IllegalArgumentException) {
            return ErrorViews.badRequest()
        }
        if (AjaxRequests.isXhr(request)) return ResponseEntity.ok().build<Void>()
        return RedirectView(siteUrls.path("${UrlPaths.projectPath(owner, name)}/branches"), false, true, false).also { it.setStatusCode(org.springframework.http.HttpStatus.SEE_OTHER) }
    }
}
