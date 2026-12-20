package dev.yona.web

import dev.yona.config.YonaProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.multipart.MaxUploadSizeExceededException
import kotlin.test.Test

/**
 * 파일을 받기 전에 크기 상한을 지키는지 확인한다(보안 점검 M-16). 한도는 `maxFileSize`에 폼 오버헤드 1MiB를 더한 값이다.
 */
class UploadSizeLimitFilterTest {

    private val limit = 1000L
    private val overhead = 1024L * 1024L
    private val filter = UploadSizeLimitFilter(YonaProperties(maxFileSize = limit))

    private fun request(path: String, method: String = "POST", contentType: String? = "multipart/form-data; boundary=x", length: Int? = null) =
        MockHttpServletRequest(method, path).also { r ->
            contentType?.let { r.contentType = it }
            length?.let { r.setContent(ByteArray(it)) }
        }

    private fun run(request: MockHttpServletRequest): Pair<MockHttpServletResponse, MockFilterChain> {
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()
        filter.doFilter(request, response, chain)
        return response to chain
    }

    @Test
    fun `한도를 넘는 multipart는 본문을 읽기 전에 413으로 거절한다`() {
        val (response, chain) = run(request("/files", length = (limit + overhead + 1).toInt()))
        assertEquals(413, response.status)
        assertEquals("The file is too large.", response.contentAsString)
        assertTrue(chain.request == null, "컨트롤러까지 가지 않는다")
    }

    @Test
    fun `한도 이하의 multipart는 그대로 처리한다`() {
        val (response, chain) = run(request("/files", length = (limit + overhead).toInt()))
        assertEquals(200, response.status)
        assertTrue(chain.request != null)
    }

    @Test
    fun `사이트 데이터 올리기는 한도를 적용하지 않는다`() {
        for (path in listOf("/sites/import", "/-_-api/v1/admin/import")) {
            val (response, chain) = run(request(path, length = (limit + overhead + 10).toInt()))
            assertEquals(200, response.status, path)
            assertTrue(chain.request != null, path)
        }
    }

    @Test
    fun `multipart가 아니거나 읽기 요청이면 적용하지 않는다`() {
        val size = (limit + overhead + 10).toInt()
        assertTrue(run(request("/files", contentType = "application/json", length = size)).second.request != null)
        assertTrue(run(request("/files", method = "GET", length = size)).second.request != null)
        assertTrue(run(request("/files", contentType = null, length = size)).second.request != null)
    }

    @Test
    fun `Content-Length가 없으면 읽은 양이 한도를 넘는 순간 중단한다`() {
        val chunked = MockHttpServletRequest("POST", "/files").also {
            it.contentType = "multipart/form-data; boundary=x"
            it.setContent(ByteArray((limit + overhead + 5).toInt()))
            it.removeHeader("Content-Length")
        }
        // 길이를 모르는 요청으로 만든다(MockHttpServletRequest는 본문이 있으면 길이를 알려 주므로 길이만 -1로 돌려주는 감싸개를 쓴다)
        val unknown = object : jakarta.servlet.http.HttpServletRequestWrapper(chunked) {
            override fun getContentLengthLong(): Long = -1
            override fun getContentLength(): Int = -1
        }
        val response = MockHttpServletResponse()
        val chain = object : jakarta.servlet.FilterChain {
            override fun doFilter(req: jakarta.servlet.ServletRequest, res: jakarta.servlet.ServletResponse) {
                req.inputStream.readAllBytes()
            }
        }
        assertThrows(MaxUploadSizeExceededException::class.java) { filter.doFilter(unknown, response, chain) }
    }
}
