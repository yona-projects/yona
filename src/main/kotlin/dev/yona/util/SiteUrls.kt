package dev.yona.util

import dev.yona.config.YonaProperties
import org.springframework.stereotype.Component
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import java.net.InetAddress

/**
 * 요청 밖(스케줄러가 만드는 메일 등)에서 사이트의 절대 주소를 만든다. v1.6 `utils.Url.create(String)`과
 * `utils.Config.getScheme()`, `getHostport()`에 해당한다.
 *
 * 스킴은 설정 `yona.scheme`, 없으면 요청 안팎 모두 `http`이다(v1.6 `Config.getScheme`은 요청의 https 여부나 `X-Forwarded-Proto`를 보지 않는다). 호스트는 설정 `yona.hostname`(`yona.port`가
 * 80이 아니면 `:포트`를 붙인다), 없으면 요청의 `Host` 헤더, 그것도 없으면 서버의 주소이며 알 수 없으면 `localhost`이다. 서버를 하위 경로에 둔 경우 그 경로를 [path]가 붙여 준다.
 */
@Component
class SiteUrls(private val properties: YonaProperties) {

    /** 서버를 하위 경로에 둘 때의 경로 접두어이다(`/경로`). 없으면 빈 문자열이다. */
    val contextPath: String get() = properties.applicationContext.trim('/').let { if (it.isEmpty()) "" else "/$it" }

    /** 애플리케이션 경로에 컨텍스트 경로를 붙인다. 예: `/a/b/issue/1` -> `/yona/a/b/issue/1`. */
    fun path(applicationPath: String): String = contextPath + applicationPath

    private val originOverride = ThreadLocal<String?>()

    /**
     * 요청이 끝난 뒤 다른 스레드에서 주소를 만들 때 쓴다. 요청 스레드에서 구한 [origin]을 이 스레드의 `origin()`으로 쓰며,
     * 요청 정보가 없어도 요청의 호스트와 스킴으로 주소를 만든다.
     */
    fun <T> withOrigin(origin: String, block: () -> T): T {
        originOverride.set(origin)
        try { return block() } finally { originOverride.remove() }
    }

    /** 주소의 스킴이다. 설정 `yona.scheme`이 있으면 그 값, 없으면 `http`이다 (v1.6 `Config.getScheme`). */
    fun scheme(): String = properties.scheme.ifEmpty { "http" }

    /** `스킴://호스트[:포트]` 부분이다. */
    fun origin(): String = originOverride.get() ?: "${scheme()}://${hostport()}"

    /**
     * 가입 인증 메일과 비밀번호 재설정 메일의 사이트 주소이다(재설정 메일은 보안 점검 H-8로 같은 방식을 쓴다). v1.6 `UserApp.getServeIndexPageUrl`은 이 메일에서만 설정이 아니라 **요청이 https인지**(`request().secure()`)로
     * 스킴을 고르고, 호스트는 설정 호스트 이름(없으면 `localhost:9000`)이다. Host 헤더를 쓰지 않는다.
     */
    fun signupMailOrigin(): String {
        val scheme = if (currentRequest()?.isSecure == true) "https" else "http"
        val host = if (properties.hostname.isNotEmpty()) {
            properties.hostname + (properties.port?.takeIf { it != 80 }?.let { ":$it" } ?: "")
        } else "localhost:9000"
        return "$scheme://$host"
    }

    /**
     * 비밀 값이 든 링크를 담는 메일(보조 이메일 확인, 프로젝트 이전 수락)의 사이트 주소이다. 요청의 `Host` 헤더를 쓰지 않는다. 헤더를 쓰면 공격자가 자기 서버를 가리키는 링크를
     * 사이트가 보낸 메일에 넣어 링크의 비밀 값을 받을 수 있다. 설정 호스트(`yona.hostname`)와 설정 스킴으로 만들고, 설정 호스트가 없으면 [signupMailOrigin]과 같다.
     */
    fun mailOrigin(): String = if (properties.hostname.isNotEmpty()) "${scheme()}://${hostport()}" else signupMailOrigin()

    /** 컨텍스트 경로가 이미 붙은 [path]로 절대 주소를 만든다. */
    fun absolute(path: String): String = origin() + path

    private fun currentRequest(): HttpServletRequest? = (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request

    private fun hostport(): String {
        if (properties.hostname.isNotEmpty()) {
            val port = properties.port
            return if (port != null && port != 80) "${properties.hostname}:$port" else properties.hostname
        }
        currentRequest()?.let { request -> request.getHeader("Host")?.let { return it } }
        return try {
            ServerAddress.default().hostAddress
        } catch (e: Exception) {
            "localhost"
        }
    }

    /**
     * 두 주소가 같은 자원을 가리키는지 본다 (v1.6 `TemplateHelper.resourceEquals`): 호스트, 포트, 경로가 모두 같아야 한다.
     * 스킴이나 호스트가 없는 상대 주소는 설정한 사이트 주소로 채워 비교하고, 주소 형식이 틀리면 같지 않은 것으로 본다.
     */
    fun sameResource(a: String, b: String): Boolean = try {
        val origin = java.net.URI(origin())
        fun full(text: String): java.net.URI = java.net.URI(text).let { java.net.URI(it.scheme ?: origin.scheme, it.authority ?: origin.authority, it.path, it.query, it.fragment) }.normalize()
        fun port(uri: java.net.URI) = if (uri.port != -1) uri.port else if (uri.scheme == "https") 443 else 80
        val x = full(a); val y = full(b)
        x.host == y.host && port(x) == port(y) && x.path == y.path
    } catch (e: java.net.URISyntaxException) { false }

    /** 목록으로 돌아가는 주소이다. [referer]가 [default]와 같은 자원이면 [referer]를, 아니면 [default]를 돌려준다 (v1.6 `TemplateHelper.urlToList`). */
    fun urlToList(referer: String, default: String): String = if (sameResource(referer, default)) referer else default
}
