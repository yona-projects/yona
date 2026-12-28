package dev.yona.web.project

import dev.yona.domain.enumeration.Operation
import dev.yona.domain.project.ProjectService
import dev.yona.domain.project.ProjectChangedException
import dev.yona.domain.project.ProjectVcsService
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.IsAllowed
import dev.yona.web.error.ErrorViews
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam

/**
 * 저장소 종류 변경 화면과 변경이다. v1.6 `ProjectApp.changeVCSForm`, `changeVCS`
 * (`app/controllers/ProjectApp.java:714-740`)에 해당한다. 프로젝트를 고칠 수 있는 사용자(관리자)만 쓸 수 있다.
 */
@Controller
@AnonymousCheck
class ProjectVcsController(
    private val projectService: ProjectService,
    private val vcsService: ProjectVcsService
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @PostMapping("/{user}/{project}/changeVCS")
    @IsAllowed(Operation.UPDATE)
    fun change(
        @PathVariable("user") ownerId: String, @PathVariable("project") projectName: String,
        @RequestParam(required = false) targetVcs: String?
    ): Any {
        val project = projectService.findByOwnerAndProjectName(ownerId, projectName) ?: return ErrorViews.notFound("error.notfound")
        // 대상을 주지 않으면 v1.6처럼 번갈아 바꾼다. 지금 종류이거나 바꿀 수 없는 종류를 주면 아무것도 바꾸지 않고 400이다
        if (targetVcs != null && targetVcs !in vcsService.targets(project)) return ResponseEntity.status(HttpStatus.BAD_REQUEST).build<Void>()
        return try {
            vcsService.change(project, targetVcs)
            ResponseEntity.status(HttpStatus.NO_CONTENT).header(HttpHeaders.LOCATION, "/$ownerId/$projectName").build<Void>()
        } catch (e: ProjectChangedException) {
            // 두 번 눌렀거나, 다른 관리자가 먼저 바꿨거나, 다른 작업이 끝나지 않아 시작하지 못했다. 이미 그 종류인 프로젝트에 요청한 것과 같게 답한다
            ResponseEntity.status(HttpStatus.BAD_REQUEST).build<Void>()
        } catch (e: Exception) {
            // v1.6은 오류를 기록하고 본문 없는 500을 돌려준다.
            log.error(e.message, e)
            ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build<Void>()
        }
    }
}
