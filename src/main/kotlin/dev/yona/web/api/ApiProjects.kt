package dev.yona.web.api

import dev.yona.access.AccessControl
import dev.yona.access.Resource
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.domain.user.User
import dev.yona.web.error.ApiHiddenProjectException
import org.springframework.stereotype.Component

/**
 * 외부 REST(`/-_-api/v1`)가 주소나 본문이 가리킨 프로젝트를 찾는 한곳이다. 없는 프로젝트와 읽을 수 없는 프로젝트를 같은 응답(403 `forbidden or not found`)으로 끝내 비공개
 * 프로젝트의 존재를 알리지 않는다(`decisions.md` A-276). 컨트롤러는 프로젝트를 직접 찾지 말고 이 클래스로 찾는다.
 *
 * 이슈 옮기기의 대상 프로젝트만 예외로 없는 프로젝트(404)와 권한이 없는 프로젝트(403)를 구분한다(A-277).
 */
@Component
class ApiProjects(private val projectService: ProjectService, private val accessControl: AccessControl) {

    /**
     * [user]가 읽을 수 있는 프로젝트이다.
     *
     * @throws ApiHiddenProjectException 프로젝트가 없거나 읽을 수 없다
     */
    fun readable(owner: String, projectName: String, user: User?): Project =
        projectService.findByOwnerAndProjectName(owner, projectName)?.takeIf { accessControl.isAllowed(user, it.asResource(), Operation.READ) } ?: throw ApiHiddenProjectException()

    /**
     * 프로젝트 안의 자원을 [locate]로 찾는다. 프로젝트를 읽을 수 있으면 찾은 것을 그대로 돌려주고, 없으면 `null`이라 부르는 쪽이 없는 자원으로 답한다.
     * 자원의 권한([resource])은 읽을 수 있는 프로젝트에서는 보지 않으므로 부르는 쪽이 확인한다.
     *
     * 프로젝트를 읽을 수 없어도 자원 자체를 읽을 수 있으면 돌려준다. 비공개 프로젝트의 이슈를 공유받은 사용자가 여기에 해당한다.
     *
     * @throws ApiHiddenProjectException 프로젝트가 없거나, 프로젝트와 자원을 모두 읽을 수 없다. 자원이 없는 것과 읽을 수 없는 것도 구분하지 않는다
     */
    fun <T : Any> find(owner: String, projectName: String, user: User?, resource: (T) -> Resource, locate: (Project) -> T?): T? {
        val project = projectService.findByOwnerAndProjectName(owner, projectName) ?: throw ApiHiddenProjectException()
        val found = locate(project)
        if (accessControl.isAllowed(user, project.asResource(), Operation.READ)) return found
        return found?.takeIf { accessControl.isAllowed(user, resource(it), Operation.READ) } ?: throw ApiHiddenProjectException()
    }
}
