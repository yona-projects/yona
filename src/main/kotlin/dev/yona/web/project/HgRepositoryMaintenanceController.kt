package dev.yona.web.project

import dev.yona.domain.audit.AuditRecorder
import dev.yona.domain.audit.auditProject
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.domain.vcs.VcsType
import dev.yona.repository.hg.HgMaintenance
import dev.yona.util.UrlPaths
import dev.yona.web.RedirectSupport
import dev.yona.web.access.IsAllowed
import dev.yona.web.error.ErrorViews
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam

/** 위험 구역의 Mercurial 저장소 복구와 다시 만들기 요청이다(D-147). v1.6에는 없는 기능이며 Mercurial 프로젝트의 관리자만 쓴다. */
@Controller
class HgRepositoryMaintenanceController(
    private val projectService: ProjectService,
    private val maintenance: HgMaintenance,
    private val audit: AuditRecorder,
    private val postingService: dev.yona.domain.board.PostingService
) {

    /** 끝나지 않은 쓰기를 되돌린다. */
    @PostMapping("/{user}/{project}/setting/repository/recover")
    @IsAllowed(Operation.UPDATE)
    @Transactional
    fun recover(@PathVariable("user") owner: String, @PathVariable("project") name: String, request: HttpServletRequest, response: HttpServletResponse): Any? {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound("error.notfound")
        if (!isMercurial(project)) return ErrorViews.badRequest()
        val recovered = maintenance.recover(project.owner!!, project.name!!)
        audit.record(auditProject("project.repository.recovered", project, mapOf("recovered" to recovered)))
        return back(project, if (recovered) "recovered" else "notrecovered", request, response)
    }

    /** 저장소를 지우고 빈 저장소를 만든다. [confirmName]이 `소유자/이름`과 같지 않으면 아무것도 하지 않고 400이다. */
    @PostMapping("/{user}/{project}/setting/repository/recreate")
    @IsAllowed(Operation.UPDATE)
    @Transactional
    fun recreate(
        @PathVariable("user") owner: String,
        @PathVariable("project") name: String,
        @RequestParam("confirmName", required = false) confirmName: String?,
        request: HttpServletRequest,
        response: HttpServletResponse
    ): Any? {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound("error.notfound")
        if (!isMercurial(project) || confirmName != "${project.owner}/${project.name}") return ErrorViews.badRequest()
        postingService.unmarkReadmeOf(project)
        maintenance.recreate(project.owner!!, project.name!!)
        audit.record(auditProject("project.repository.recreated", project, emptyMap()))
        return back(project, "recreated", request, response)
    }

    private fun isMercurial(project: Project) = VcsType.of(project.vcs) == VcsType.MERCURIAL

    private fun back(project: Project, outcome: String, request: HttpServletRequest, response: HttpServletResponse) =
        RedirectSupport.see(request, response, "${UrlPaths.projectPath(project.owner, project.name)}/setting/danger?repository=$outcome")
}
