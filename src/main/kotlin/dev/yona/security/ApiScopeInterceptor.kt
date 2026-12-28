package dev.yona.security

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.project.ProjectService
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.HandlerMapping

/**
 * 외부 API(`/-_-api` 아래)의 범위를 검사한다(추가 개발 항목 X-5, `decisions.md` D-36). 스프링이 고른 경로 패턴으로 [ApiScopeRules] 대응표를 찾는다.
 * `HEAD`는 스프링이 같은 주소의 `GET`으로 처리하므로 `GET`의 범위로 판정한다. 대응표에 없는 경로는 403(기본 거부), 범위가 필요한데 토큰 인증이 아니면 401, 범위가 모자라면 403이다. `public_repo`는 요청이 가리키는 프로젝트
 * (`{owner}`와 `{projectName}`)가 공개(`PUBLIC`)일 때만 채운다. 접근 검사 어노테이션보다 먼저 실행해 토큰 범위로 먼저 거른다.
 */
@Component
class ApiScopeInterceptor(
    private val projects: ProjectService,
    private val audit: dev.yona.domain.audit.AuditBoundary,
    private val orgPolicy: OAuthOrgPolicyGuard,
    private val providers: List<ApiScopeRuleProvider> = emptyList()
) : HandlerInterceptor {

    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        val pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) as? String ?: return true
        if (!pattern.startsWith("/-_-api")) return true
        val method = request.method.uppercase().let { if (it == "HEAD") "GET" else it }
        val requirement = ApiScopeRules.requirement(method, pattern)
            ?: providers.firstNotNullOfOrNull { it.rules()[method to pattern] }
            ?: return deny(response, 403, "no scope is defined for this API path", request)
        if (requirement == ApiRequirement.None) return true
        // 범위 제한이 없는 인증(세션 등)은 scopes가 null이라 401이고, 토큰이면 스프링 인증의 SCOPE_ 권한으로 판정한다(X-49)
        val authentication = (SecurityContextHolder.getContext().authentication as? YonaAuthentication)?.takeIf { it.scopes != null }
            ?: return deny(response, 401, "unauthorized request")
        val authorities = authentication.authorities.mapNotNull { it.authority }.toSet()
        @Suppress("UNCHECKED_CAST")
        val variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) as? Map<String, String>
        val owner = variables?.get("owner")
        val name = variables?.get("projectName")
        val project = if (owner != null && name != null) projects.findByOwnerAndProjectName(owner, name) else null
        val projectPublic = if (owner != null && name != null) project?.projectScope == ProjectScope.PUBLIC else null
        if (!ApiScopeRules.allowsAuthorities(requirement, authorities, projectPublic)) return deny(response, 403, "the token scope does not allow this request", request)
        return checkOrgPolicy(request, response, project, owner, name, variables?.get("org"))
    }

    /**
     * 조직의 OAuth 앱 정책을 확인한다(X-39, D-78). 제한한 조직이 승인하지 않은 앱의 요청이면 403과 이유를 돌려주고 조직에 속한 감사 기록을 남긴다.
     * 프로젝트가 가리켜지면 그 프로젝트의 조직을(없는 프로젝트이면 소유자가 그런 조직인지를), `{org}`가 있으면 그 조직을, 프로젝트 없이 소유자만 있으면 소유자가 그런 조직인 쓰기 요청을 막는다.
     */
    private fun checkOrgPolicy(request: HttpServletRequest, response: HttpServletResponse, project: dev.yona.domain.project.Project?, owner: String?, projectName: String?, organizationName: String?): Boolean {
        if (orgPolicy.clientRowId() == null) return true
        val blocked = when {
            project != null -> orgPolicy.blockingOrganizationId(project, request.method)
            organizationName != null -> orgPolicy.blockingOrganizationIdNamed(organizationName)
            // 없는 프로젝트를 그 조직의 비공개 프로젝트와 다르게 답하면 이름을 추측해 존재를 알아낼 수 있다
            owner != null && projectName != null -> orgPolicy.blockingOrganizationIdNamed(owner)
            else -> orgPolicy.blockingOrganizationIdForOwnerWrite(owner, request.method)
        } ?: return true
        audit.orgPolicyDenied(blocked, orgPolicy.clientIdOrNull(), request.method, request.requestURI.removePrefix(request.contextPath.orEmpty()))
        request.setAttribute(dev.yona.domain.audit.AuditBoundary.RECORDED_ATTRIBUTE, true)
        response.status = 403
        response.contentType = "application/json;charset=UTF-8"
        response.writer.write("{\"message\":\"${OAuthOrgPolicyGuard.MESSAGE}\"}")
        return false
    }

    private fun deny(response: HttpServletResponse, status: Int, message: String, request: HttpServletRequest? = null): Boolean {
        // 범위 거부(403)는 구체적인 감사 이벤트로 남기고, 같은 요청을 접근 거부 필터가 또 남기지 않게 표시한다(X-9)
        if (status == 403 && request != null) {
            audit.apiScopeDenied(request.method, request.requestURI.removePrefix(request.contextPath.orEmpty()), message)
            request.setAttribute(dev.yona.domain.audit.AuditBoundary.RECORDED_ATTRIBUTE, true)
        }
        response.status = status
        response.contentType = "application/json;charset=UTF-8"
        response.writer.write("{\"message\":\"$message\"}")
        return false
    }
}
