package dev.yona.sso

import dev.yona.oauth2server.OAuthLoginEntryPoint
import jakarta.servlet.http.Cookie
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.saml2.provider.service.authentication.AbstractSaml2AuthenticationRequest
import org.springframework.security.saml2.provider.service.web.Saml2AuthenticationRequestRepository
import org.springframework.stereotype.Component
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * 보낸 SAML 2 로그인 요청을 응답이 올 때까지 이 서버의 메모리에 둔다. IdP는 다른 사이트에서 POST로 응답을 보내므로 `SameSite=Lax`인 세션 쿠키가 실리지 않아, 스프링 기본값처럼 세션에 두면
 * 요청을 찾지 못한다. 대신 이 용도로만 쓰는 짧은 쿠키([COOKIE])에 무작위 값을 담아 요청을 시작한 브라우저에 묶는다. HTTPS에서는 `SameSite=None; Secure`이고, HTTP에서는 브라우저가
 * `None`을 받지 않으므로 `Lax`이다(같은 사이트의 IdP만 된다).
 *
 * 세션이 이어지지 않으므로 로그인 뒤 돌아갈 곳과 하던 OAuth 승인 요청도 함께 두었다가 돌려준다. 요청은 한 번만 쓰고 [LIFETIME]이 지나면 버린다. 서버가 여럿이면 응답도 요청을 보낸
 * 서버로 가야 한다.
 */
@Component
class SsoSaml2RequestRepository : Saml2AuthenticationRequestRepository<AbstractSaml2AuthenticationRequest> {

    private class Entry(val request: AbstractSaml2AuthenticationRequest, val returnTo: String?, val initiated: Boolean, val savedRequest: String?, val expires: Instant)

    private val entries = ConcurrentHashMap<String, Entry>()
    private val random = SecureRandom()

    override fun loadAuthenticationRequest(request: HttpServletRequest): AbstractSaml2AuthenticationRequest? = token(request)?.let { entries[it] }?.takeIf { it.expires > Instant.now() }?.request

    override fun saveAuthenticationRequest(saml: AbstractSaml2AuthenticationRequest, request: HttpServletRequest, response: HttpServletResponse) {
        val now = Instant.now()
        entries.values.removeIf { it.expires <= now }
        // 로그인하지 않은 사람도 요청을 만들 수 있으므로 수를 제한한다. 넘치면 먼저 끝나는 것부터 버린다
        while (entries.size >= LIMIT) entries.entries.minByOrNull { it.value.expires }?.let { entries.remove(it.key) } ?: break
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        val session = request.getSession(false)
        entries[token] = Entry(
            saml, session?.getAttribute(SsoReturn.RETURN_TO) as? String, session?.getAttribute(SsoReturn.INITIATED) == true,
            session?.getAttribute(OAuthLoginEntryPoint.SAVED_REQUEST) as? String, now + LIFETIME
        )
        response.addCookie(cookie(request, token, LIFETIME.seconds.toInt()))
    }

    override fun removeAuthenticationRequest(request: HttpServletRequest, response: HttpServletResponse): AbstractSaml2AuthenticationRequest? {
        val token = token(request) ?: return null
        response.addCookie(cookie(request, "", 0))
        val entry = entries.remove(token)?.takeIf { it.expires > Instant.now() } ?: return null
        entry.returnTo?.let { request.setAttribute(SsoReturn.RETURN_TO, it) }
        if (entry.initiated) request.setAttribute(SsoReturn.INITIATED, true)
        // 로그인하기 전에 하던 OAuth 앱의 승인 요청은 로그인 뒤 `/oauth2/resume`이 세션에서 읽으므로 새 세션에 옮겨 둔다
        entry.savedRequest?.let { request.getSession(true).setAttribute(OAuthLoginEntryPoint.SAVED_REQUEST, it) }
        return entry.request
    }

    private fun token(request: HttpServletRequest): String? = request.cookies?.firstOrNull { it.name == COOKIE }?.value?.takeIf { it.isNotEmpty() }

    private fun cookie(request: HttpServletRequest, value: String, age: Int) = Cookie(COOKIE, value).apply {
        path = request.contextPath.orEmpty() + "/sso"
        maxAge = age
        isHttpOnly = true
        secure = request.isSecure
        setAttribute("SameSite", if (request.isSecure) "None" else "Lax")
    }

    private companion object {
        const val COOKIE = "YONA_SAML_REQUEST"
        val LIFETIME: Duration = Duration.ofMinutes(10)
        const val LIMIT = 10_000
    }
}
