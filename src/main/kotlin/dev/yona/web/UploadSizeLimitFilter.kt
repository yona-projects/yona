package dev.yona.web

import dev.yona.config.YonaProperties
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/**
 * 파일 올리기(멀티파트)의 크기 상한을 파일을 받기 전에 지킨다(보안 점검 M-16, 명세는 `web/attachments.md`).
 *
 * 컨트롤러가 `application.maxFileSize`를 검사하는 때에는 요청 전체가 이미 임시 파일로 저장되어 있다. 이 필터는 `Content-Length`가 `maxFileSize`에 폼 여유
 * ([MultipartUploads.OVERHEAD])를 더한 값을 넘으면 본문을 읽지 않고 `413`으로 거절한다. 길이를 알리지 않은 요청(`chunked`)은 여기서 알 수 없으므로 컨테이너의 상한([MultipartLimitConfig])이
 * 막고, 로그인하지 않은 요청과 사이트 데이터 올리기([MultipartUploads.UNLIMITED_PATHS])의 권한은 사용자를 확인한 뒤 [MultipartBodyFilter]가 본다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 11)
class UploadSizeLimitFilter(private val properties: YonaProperties) : OncePerRequestFilter() {

    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        val method = request.method
        if (method != HttpMethod.POST.name() && method != HttpMethod.PUT.name() && method != HttpMethod.PATCH.name()) return true
        return !MultipartUploads.isMultipart(request) || MultipartUploads.isUnlimited(request)
    }

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        if (request.contentLengthLong > MultipartUploads.limit(properties)) return MultipartUploads.reject(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, MultipartUploads.TOO_LARGE)
        chain.doFilter(request, response)
    }
}
