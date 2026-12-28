package dev.yona.web

import dev.yona.config.YonaProperties
import jakarta.servlet.MultipartConfigElement
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.servlet.autoconfigure.MultipartProperties
import org.springframework.boot.web.servlet.ServletRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.MediaType
import org.springframework.util.unit.DataSize
import org.springframework.web.servlet.DispatcherServlet

/**
 * 멀티파트 요청의 크기 규칙이다(보안 점검 M-16, 명세는 `web/attachments.md`). [UploadSizeLimitFilter]와 [MultipartBodyFilter]가 함께 쓴다.
 */
object MultipartUploads {

    /** 멀티파트 경계와 다른 폼 항목이 차지하는 여유이다(1MiB). 로그인하지 않은 요청은 파일을 올릴 일이 없으므로 이만큼의 폼만 받는다. */
    const val OVERHEAD = 1024L * 1024L

    /** 크기를 제한하지 않는 주소이다. 사이트 데이터 올리기이고 DB 전체 파일을 받는다. 사이트 관리자의 본문만 읽는다. */
    val UNLIMITED_PATHS = setOf("/sites/import", "/-_-api/v1/admin/import")

    /** 멀티파트 요청 하나의 최대 크기이다. 첨부의 최대 크기에 폼 여유를 더한다. */
    fun limit(properties: YonaProperties): Long = if (properties.maxFileSize > Long.MAX_VALUE - OVERHEAD) Long.MAX_VALUE else properties.maxFileSize + OVERHEAD

    /** 컨테이너가 멀티파트로 읽는 요청인지이다. Tomcat은 `multipart/`로 시작하기만 하면 읽으므로 종류를 해석하지 않고 같은 기준으로 본다. */
    fun isMultipart(request: HttpServletRequest): Boolean = request.contentType?.trimStart()?.startsWith("multipart/", ignoreCase = true) == true

    /** 크기를 제한하지 않는 주소인지이다. 서블릿이 고르는 주소와 어긋나지 않도록, 인코딩과 `;` 뒤의 매개변수를 컨테이너가 이미 푼 경로로 비교한다. */
    fun isUnlimited(request: HttpServletRequest): Boolean = request.servletPath.orEmpty() + request.pathInfo.orEmpty() in UNLIMITED_PATHS

    /** 본문을 읽지 않고 [status]로 거절한다. */
    fun reject(response: HttpServletResponse, status: Int, message: String) {
        response.status = status
        response.contentType = MediaType.TEXT_PLAIN_VALUE
        response.writer.write(message)
    }

    const val TOO_LARGE = "The file is too large."
    const val LENGTH_REQUIRED = "Content-Length is required."
}

/**
 * 멀티파트의 크기 상한을 서블릿 컨테이너에 알린다. 컨테이너가 본문을 읽으며 직접 세므로 길이를 알리지 않은(`chunked`) 요청도 한도에서 끊긴다.
 *
 * 상한은 서블릿마다 하나이다. 사이트 데이터 올리기는 제한이 없어야 하므로 그 주소만 따로 등록한 서블릿([UnlimitedUploadServlet])이 받아 같은 [DispatcherServlet]에 넘긴다.
 */
@Configuration(proxyBeanMethods = false)
class MultipartLimitConfig {

    /** 일반 요청의 상한이다. 임시 폴더와 메모리 기준은 `spring.servlet.multipart` 설정을 따른다. */
    @Bean
    fun multipartConfigElement(multipart: MultipartProperties, properties: YonaProperties): MultipartConfigElement {
        val base = multipart.createMultipartConfig()
        return MultipartConfigElement(base.location, -1, MultipartUploads.limit(properties), base.fileSizeThreshold)
    }

    @Bean
    fun unlimitedUploadServlet(dispatcher: DispatcherServlet, multipart: MultipartProperties): ServletRegistrationBean<UnlimitedUploadServlet> {
        val base = multipart.createMultipartConfig()
        return ServletRegistrationBean(UnlimitedUploadServlet(dispatcher), *MultipartUploads.UNLIMITED_PATHS.toTypedArray()).apply {
            setName("unlimitedUpload")
            multipartConfig = MultipartConfigElement(base.location, -1, -1, base.fileSizeThreshold)
        }
    }
}

/** 받은 요청을 [dispatcher]에 그대로 넘기는 서블릿이다. 멀티파트 상한만 다르게 두려고 쓴다. [dispatcher]는 서버를 시작할 때 초기화되어 있어야 한다(`spring.mvc.servlet.load-on-startup`). */
class UnlimitedUploadServlet(private val dispatcher: DispatcherServlet) : HttpServlet() {

    override fun service(request: HttpServletRequest, response: HttpServletResponse) = dispatcher.service(request, response)
}
