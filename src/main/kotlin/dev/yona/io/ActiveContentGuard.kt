package dev.yona.io

import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.ResponseEntity

/**
 * 사용자가 올리거나 저장소에 푸시한 파일을 같은 출처에서 내려 줄 때 스크립트가 실행되지 않도록 응답 머리글을 붙인다.
 *
 * 파일을 이름과 내용으로 감지한 종류(`text/html`, `image/svg+xml` 등) 그대로 화면에 열면 그 안의 스크립트가 사이트와 같은 출처에서 실행되어
 * 보는 사람의 세션으로 요청을 보낼 수 있다(저장형 XSS). v1.6은 이를 막지 않았다(보안 점검 H-1).
 * 형식과 `inline` 동작은 v1.6 그대로 두고 아래 두 머리글만 더한다.
 *
 * - `Content-Security-Policy: sandbox`: 문서를 고유 출처로 취급하고 스크립트, 양식 제출, 최상위 이동을 막는다. 정적 HTML과 이미지는 그대로 보인다.
 * - `X-Content-Type-Options: nosniff`: 브라우저가 종류를 다시 추측하지 못하게 한다.
 *
 * PDF는 브라우저 내장 뷰어가 `sandbox`에서 열리지 않으므로 `sandbox`를 붙이지 않는다. PDF 뷰어는 사이트 출처와 분리되어 실행된다.
 */
object ActiveContentGuard {
    /** 문서를 고유 출처로 격리하는 정책 값이다. */
    const val SANDBOX = "sandbox"

    /** [contentType]이 `sandbox`를 붙이면 안 되는 종류이면 `true`이다. */
    private fun exempt(contentType: String?): Boolean = contentType?.substringBefore(';')?.trim().equals("application/pdf", ignoreCase = true)

    /** 서블릿 응답에 머리글을 붙인다. */
    fun apply(response: HttpServletResponse, contentType: String?) {
        response.setHeader("X-Content-Type-Options", "nosniff")
        if (!exempt(contentType)) response.setHeader("Content-Security-Policy", SANDBOX)
    }

    /** `ResponseEntity` 빌더에 머리글을 붙인다. */
    fun apply(builder: ResponseEntity.BodyBuilder, contentType: String?): ResponseEntity.BodyBuilder {
        builder.header("X-Content-Type-Options", "nosniff")
        if (!exempt(contentType)) builder.header("Content-Security-Policy", SANDBOX)
        return builder
    }
}
