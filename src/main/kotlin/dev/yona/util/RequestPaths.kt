package dev.yona.util

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.server.PathContainer
import org.springframework.web.util.ServletRequestPathUtils

/** 요청이 어느 기능의 주소인지 가리는 필터가 쓰는 경로이다. */
object RequestPaths {

    /**
     * 컨텍스트 경로를 뗀 요청 경로를 스프링이 처리기를 고를 때와 같게 풀어 돌려준다. 조각마다 경로 매개변수(`;` 뒤)를 떼고 퍼센트 인코딩을 푼다.
     * `requestURI`의 글자를 그대로 비교하면 `/mcp;x`나 `/%6dcp`처럼 같은 처리기로 가는 다른 표기가 검사를 지나친다.
     */
    fun withinApplication(request: HttpServletRequest): String = try {
        ServletRequestPathUtils.parse(request).pathWithinApplication().elements().joinToString("") { if (it is PathContainer.PathSegment) it.valueToMatch() else it.value() }
    } catch (e: IllegalArgumentException) {
        request.requestURI.removePrefix(request.contextPath.orEmpty())
    }
}
