package dev.yona.web

import dev.yona.config.YonaProperties
import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.multipart.MaxUploadSizeExceededException

/**
 * 파일 올리기(`multipart/form-data`)의 크기 상한을 파일을 받기 전에 지킨다(보안 점검 M-16, 명세는 `web/attachments.md`).
 *
 * Spring의 `multipart` 크기는 사이트 데이터 올리기가 DB 전체 파일이라 무제한(`-1`)이다. 그래서 컨트롤러가 `application.maxFileSize`를 검사하기 전에
 * 요청 전체가 임시 파일로 저장되어, 로그인한 사용자가 큰 파일을 보내면 디스크가 찼다. 이 필터는 `Content-Length`가 `maxFileSize`에 폼 오버헤드([OVERHEAD])를
 * 더한 값을 넘으면 본문을 읽지 않고 `413`으로 거절한다. `Content-Length`가 없으면(`chunked`) 읽은 양이 한도를 넘는 순간 [MaxUploadSizeExceededException]으로 중단한다.
 * 사이트 데이터 올리기([UNLIMITED_PATHS])에는 적용하지 않는다(v1.6도 제한하지 않는다).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 11)
class UploadSizeLimitFilter(private val properties: YonaProperties) : OncePerRequestFilter() {

    private val limit: Long get() = properties.maxFileSize + OVERHEAD

    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        val method = request.method
        if (method != HttpMethod.POST.name() && method != HttpMethod.PUT.name() && method != HttpMethod.PATCH.name()) return true
        val contentType = request.contentType?.let { runCatching { MediaType.parseMediaType(it) }.getOrNull() } ?: return true
        if (!contentType.isCompatibleWith(MediaType.MULTIPART_FORM_DATA)) return true
        val path = request.requestURI.removePrefix(request.contextPath.orEmpty())
        return path in UNLIMITED_PATHS
    }

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val length = request.contentLengthLong
        if (length > limit) {
            response.status = HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE
            response.contentType = MediaType.TEXT_PLAIN_VALUE
            response.writer.write("The file is too large.")
            return
        }
        chain.doFilter(if (length < 0) CountingRequest(request, limit) else request, response)
    }

    /** 읽은 양을 세다가 [limit]을 넘으면 중단하는 요청이다. 길이를 모르는 요청에만 쓴다. */
    private class CountingRequest(request: HttpServletRequest, private val limit: Long) : HttpServletRequestWrapper(request) {
        override fun getInputStream(): ServletInputStream {
            val delegate = super.getInputStream()
            var total = 0L
            return object : ServletInputStream() {
                private fun count(read: Int): Int {
                    if (read > 0) { total += read; if (total > limit) throw MaxUploadSizeExceededException(limit) }
                    return read
                }
                override fun read(): Int = delegate.read().also { if (it >= 0) count(1) }
                override fun read(b: ByteArray, off: Int, len: Int): Int = count(delegate.read(b, off, len))
                override fun isFinished(): Boolean = delegate.isFinished
                override fun isReady(): Boolean = delegate.isReady
                override fun setReadListener(listener: ReadListener?) = delegate.setReadListener(listener)
            }
        }
    }

    private companion object {
        /** 멀티파트 경계와 다른 폼 항목이 차지하는 여유이다(1MiB). */
        const val OVERHEAD = 1024L * 1024L

        /** 크기를 제한하지 않는 주소이다. 사이트 데이터 올리기이고 DB 전체 파일을 받는다. */
        val UNLIMITED_PATHS = setOf("/sites/import", "/-_-api/v1/admin/import")
    }
}
