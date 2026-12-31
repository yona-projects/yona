package dev.yona.web.api

import dev.yona.domain.audit.AuditBoundary
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.project.Project
import dev.yona.security.ApiRequirement
import dev.yona.security.ApiScopeRules
import dev.yona.security.OAuthOrgPolicyGuard
import dev.yona.security.YonaAuthentication
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component

/**
 * 토큰의 범위가 주소가 아닌 곳에서 가리킨 프로젝트에도 닿는지 판정한다. [dev.yona.security.ApiScopeInterceptor]는 주소의 프로젝트만 보므로, 본문으로 다른 프로젝트를
 * 가리키거나 다른 프로젝트의 저장소를 바꾸는 API는 그 프로젝트를 찾은 뒤 [deny]를 불러야 한다. 부르지 않으면 `public_repo`만 가진 토큰이 비공개 프로젝트에 닿는다.
 */
@Component
class ApiScopeGuard(private val audit: AuditBoundary, private val orgPolicy: OAuthOrgPolicyGuard, private val requests: ApiRequests) {

    /** 이 요청의 토큰 범위가 [project]에 대한 [requirement]를 채우면 `true`이다. 토큰 인증이 아니면 `false`이다. */
    fun allows(project: Project, requirement: ApiRequirement = ApiRequirement.Repo): Boolean {
        val authentication = (SecurityContextHolder.getContext().authentication as? YonaAuthentication)?.takeIf { it.scopes != null } ?: return false
        return ApiScopeRules.allowsAuthorities(requirement, authentication.authorities.mapNotNull { it.authority }.toSet(), project.projectScope == ProjectScope.PUBLIC)
    }

    /**
     * [project]에 닿을 범위(공개가 아니면 `repo`)가 없으면 403 응답을 돌려주고 감사 기록을 남긴다. 있으면 `null`이다. 사용자의 권한은 보지 않으므로 부르는 쪽이 먼저 확인한다.
     *
     * @param modifies 그 프로젝트를 바꾸는 요청이면 `true`이다. 조직의 OAuth 앱 정책이 막는 앱은 공개 프로젝트도 바꾸지 못한다(D-78)
     */
    fun deny(project: Project, request: HttpServletRequest, modifies: Boolean = false): ResponseEntity<*>? {
        if (!allows(project)) return denied(request)
        val organizationId = if (modifies) orgPolicy.blockingOrganizationId(project, request.method) else null
        if (organizationId != null) {
            audit.orgPolicyDenied(organizationId, orgPolicy.clientIdOrNull(), request.method, pathOf(request))
            request.setAttribute(AuditBoundary.RECORDED_ATTRIBUTE, true)
            return requests.message(HttpStatus.FORBIDDEN, OAuthOrgPolicyGuard.MESSAGE)
        }
        return null
    }

    /** 비공개 프로젝트에 닿을 범위(`repo`)가 없으면 403 응답을 돌려주고 감사 기록을 남긴다. 있으면 `null`이다. 조직의 모든 프로젝트를 여는 것처럼 프로젝트 하나를 가리키지 않는 변경에 쓴다. */
    fun denyPrivate(request: HttpServletRequest): ResponseEntity<*>? {
        val authorities = (SecurityContextHolder.getContext().authentication as? YonaAuthentication)?.takeIf { it.scopes != null }?.authorities.orEmpty().mapNotNull { it.authority }.toSet()
        return if (ApiScopeRules.allowsAuthorities(ApiRequirement.RepoOnly, authorities, null)) null else denied(request)
    }

    private fun denied(request: HttpServletRequest): ResponseEntity<*> {
        audit.apiScopeDenied(request.method, pathOf(request), MESSAGE)
        request.setAttribute(AuditBoundary.RECORDED_ATTRIBUTE, true)
        return requests.message(HttpStatus.FORBIDDEN, MESSAGE)
    }

    private fun pathOf(request: HttpServletRequest): String = request.requestURI.removePrefix(request.contextPath.orEmpty())

    private companion object {
        /** 범위 검사가 거절할 때의 문장이다. 주소의 프로젝트를 검사하는 필터와 같다. */
        const val MESSAGE = "the token scope does not allow this request"
    }
}
