package dev.yona.web

import dev.yona.domain.user.SiteAdminRepository
import dev.yona.security.YonaAuthentication
import jakarta.servlet.DispatcherType
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.Part
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.multipart.MultipartRequest
import org.springframework.web.util.WebUtils

/**
 * 멀티파트 본문을 읽어도 되는 요청인지 확인한 뒤에 읽는다(보안 점검 M-16). 멀티파트는 읽는 순간 본문 전체가 임시 파일로 저장되므로, 누가 보냈는지 알기 전에 읽으면 로그인하지 않은 요청도 디스크를 채운다.
 *
 * 보안 필터 체인에서 사용자를 확인한 바로 뒤, 폼 값(`_csrf`)을 처음 읽는 요청 위조 검사보다 앞에 둔다.
 *
 * | 요청 | 처리 |
 * |---|---|
 * | 사이트 데이터 올리기([MultipartUploads.UNLIMITED_PATHS])를 사이트 관리자가 보냄 | 크기 제한 없이 읽는다 |
 * | 같은 주소를 다른 사람이 보냄 | 읽지 않는다. 값이 없는 요청으로 넘겨 컨트롤러의 권한 검사가 403으로 답한다 |
 * | 로그인하지 않음 | 길이가 [MultipartUploads.OVERHEAD] 이하인 폼만 읽는다. 넘으면 `413`, 길이를 알리지 않으면 `411`이다 |
 * | 로그인함 | 컨테이너의 상한([MultipartLimitConfig])까지 읽고, 넘으면 `413`이다 |
 *
 * 경계가 없거나 잘려 읽을 수 없는 본문은 값이 없는 요청으로 넘긴다. v1.6(Play)은 이런 본문을 값이 없는 요청으로 보고 각 액션의 검증이 400 화면을 냈고, 스프링은 멀티파트 해석 예외로 500을 낸다.
 *
 * @param siteAdmins 사이트 관리자인지 확인할 저장소이다. `null`이면 로그인 여부를 보지 않고 모두 로그인하지 않은 요청으로 다룬다(파일을 받지 않는 인증 전용 체인)
 */
class MultipartBodyFilter(private val siteAdmins: SiteAdminRepository?) : OncePerRequestFilter() {

    /** 읽지 않은 본문을 오류 화면이 다시 읽지 않도록 오류 전달에서도 거른다. */
    override fun shouldNotFilterErrorDispatch(): Boolean = false

    override fun shouldNotFilter(request: HttpServletRequest): Boolean = !MultipartUploads.isMultipart(request) || request.getAttribute(READ) == true

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        // 앞에서 이미 해석한 요청은 디스크에 새로 쓸 것이 없다
        if (WebUtils.getNativeRequest(request, MultipartRequest::class.java) != null) return chain.doFilter(request, response)
        if (request.dispatcherType == DispatcherType.ERROR) return chain.doFilter(ValuelessRequest(request), response)

        val userId = if (siteAdmins == null) null else (SecurityContextHolder.getContext().authentication as? YonaAuthentication)?.principal?.userId
        if (MultipartUploads.isUnlimited(request)) {
            if (userId == null || siteAdmins?.existsByAdminId(userId) != true) return chain.doFilter(ValuelessRequest(request), response)
        } else if (userId == null) {
            val length = request.contentLengthLong
            if (length < 0) return MultipartUploads.reject(response, HttpServletResponse.SC_LENGTH_REQUIRED, MultipartUploads.LENGTH_REQUIRED)
            if (length > MultipartUploads.OVERHEAD) return MultipartUploads.reject(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, MultipartUploads.TOO_LARGE)
        }

        val target = try {
            request.parts
            request.setAttribute(READ, true)
            request
        } catch (e: IllegalStateException) {
            // 서블릿 명세에서 크기 한도를 넘었다는 뜻이다
            logger.debug("멀티파트 본문이 한도를 넘었다: ${e.message}")
            return MultipartUploads.reject(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, MultipartUploads.TOO_LARGE)
        } catch (e: Exception) {
            logger.debug("읽을 수 없는 멀티파트 본문은 값이 없는 요청으로 본다: ${e.message}")
            ValuelessRequest(request)
        }
        chain.doFilter(target, response)
    }

    /** 멀티파트가 아니고 본문 값이 없는 요청이다. 질의 문자열의 값은 읽을 수 있다. 컨테이너의 값 읽기는 본문을 해석하므로 쓰지 않는다. */
    private class ValuelessRequest(request: HttpServletRequest) : HttpServletRequestWrapper(request) {

        private val parameters: Map<String, Array<String>> by lazy { LenientParametersFilter.parseQuery(queryString.orEmpty()) }

        override fun getContentType(): String? = null
        override fun getParts(): Collection<Part> = emptyList()
        override fun getPart(name: String?): Part? = null
        override fun getParameter(name: String?): String? = parameters[name]?.firstOrNull()
        override fun getParameterValues(name: String?): Array<String>? = parameters[name]
        override fun getParameterNames(): java.util.Enumeration<String> = java.util.Collections.enumeration(parameters.keys)
        override fun getParameterMap(): Map<String, Array<String>> = parameters
    }

    private companion object {
        /** 이 필터가 본문을 읽어 컨테이너가 항목을 가지고 있음을 나타내는 요청 속성이다. */
        val READ = MultipartBodyFilter::class.java.name + ".read"
    }
}
