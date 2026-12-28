package dev.yona.access

import dev.yona.domain.enumeration.Operation
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.security.ApiRequirement
import dev.yona.security.ApiScopeRules
import dev.yona.security.YonaAuthentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component

/**
 * 포크의 원본을 누구에게 보일지 정하는 한곳이다. 공개한 포크의 원본이 비공개이면 원본을 읽을 수 없는 사람에게 원본의 소유자와 이름, 링크, 받는 프로젝트 선택지를 보이지 않는다.
 * v1.6은 누구에게나 보여 비공개 프로젝트가 있다는 것과 그 이름이 드러났다.
 *
 * 화면과 REST는 원본을 보이거나 원본의 값을 쓸 때 [Project.originalProject]를 바로 읽지 말고 [visible]을 쓴다. 저장소 연결이나 삭제처럼 사용자에게 보이지 않는 처리는 바로 읽는다.
 */
@Component
class OriginalProjects(private val accessControl: AccessControl) {

    /**
     * [project]의 원본 가운데 [viewer]가 읽을 수 있는 것이다. 포크가 아니거나 읽을 수 없으면 `null`이라 부르는 쪽은 둘을 구분하지 못한다.
     *
     * 범위를 정한 토큰의 요청이면 그 범위가 원본에 닿아야 한다. 공개 저장소만 보는 토큰(`public_repo`)에는 토큰 주인이 읽을 수 있는 비공개 원본도 보이지 않는다.
     *
     * @param viewer 보는 사람. 익명이면 `null`
     */
    fun visible(project: Project, viewer: User?): Project? =
        project.originalProject?.takeIf { accessControl.isAllowed(viewer, it.asResource(), Operation.READ) && withinTokenScope(it) }

    private fun withinTokenScope(original: Project): Boolean {
        val authentication = (SecurityContextHolder.getContext().authentication as? YonaAuthentication)?.takeIf { it.scopes != null } ?: return true
        return ApiScopeRules.allowsAuthorities(ApiRequirement.RepoRead, authentication.authorities.mapNotNull { it.authority }.toSet(), original.isPublic())
    }
}
