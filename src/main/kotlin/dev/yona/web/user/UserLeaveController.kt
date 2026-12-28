package dev.yona.web.user

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.project.ProjectMemberService
import dev.yona.domain.project.ProjectService
import dev.yona.security.CurrentUserProvider
import dev.yona.web.RedirectSupport
import dev.yona.web.error.ErrorViews
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PathVariable

/**
 * 사용자 페이지의 프로젝트 목록에서 누르는 프로젝트 탈퇴이다(POST). v1.6 `UserApp.leave`(`app/controllers/UserApp.java:992-996`)에 해당한다.
 *
 * v1.6은 `ProjectApp.deleteMember`를 불러 현재 사용자를 구성원에서 빼고, 그 결과(소유자라서 거부됨 등)는 보지 않은 채
 * 항상 내 사용자 페이지의 프로젝트 탭(`/<로그인 ID>?daysAgo=14&selected=projects`)으로 보낸다. 여기서는 탈퇴한 경우에만 그 탭으로 보내고,
 * 탈퇴할 수 없는 사용자(소유자, 구성원이 아닌 사용자)에게는 403을 돌려준다(C016).
 */
@Controller
class UserLeaveController(
    private val projectService: ProjectService,
    private val memberService: ProjectMemberService,
    private val currentUserProvider: CurrentUserProvider,
    private val accessControl: AccessControl
) {

    // v1.6은 GET이라 링크나 이미지 태그만으로 로그인한 사용자를 프로젝트에서 탈퇴시킬 수 있었다. POST로 받는다(R-48-2)
    @PostMapping("/info/leave/{user}/{project}")
    @Transactional
    fun leave(
        @PathVariable("user") ownerId: String,
        @PathVariable("project") projectName: String,
        request: HttpServletRequest,
        response: HttpServletResponse
    ): Any {
        val project = projectService.findByOwnerAndProjectName(ownerId, projectName) ?: return ErrorViews.notFound("error.notfound")
        val me = currentUserProvider.get().user
        // v1.6은 `deleteMember`의 403을 버리고 소유자나 비구성원도 조용히 프로필로 보냈다. `LEAVE` 권한이 없으면 403을 돌려준다(C016)
        if (me?.id == null || !accessControl.isAllowed(me, project.asResource(), Operation.LEAVE)) return ErrorViews.forbidden()
        memberService.removeMember(project, me.id!!)
        return RedirectSupport.see(request, response, "/${me.loginId}?daysAgo=14&selected=projects")
    }
}
