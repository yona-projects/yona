package dev.yona.web.user

import dev.yona.security.LoginCompletion
import dev.yona.security.LoginDeniedException
import dev.yona.security.LoginResult
import dev.yona.security.LoginSessionService
import dev.yona.security.PasswordLoginDetails
import dev.yona.security.TwoFactorLogin
import dev.yona.web.RedirectSupport
import dev.yona.util.UrlPaths
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.core.Authentication
import org.springframework.security.core.AuthenticationException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.authentication.AuthenticationFailureHandler
import org.springframework.security.web.authentication.AuthenticationSuccessHandler
import org.springframework.stereotype.Component

/** 두 처리기가 함께 쓰는 응답 도구이다. 필터는 디스패처 서블릿 앞에서 돌아 `ResponseEntity`와 `RedirectSupport.see`를 쓸 수 없어 응답을 직접 쓴다. */
internal object PasswordLoginResponses {

    /** 로그인 유지를 골랐는지이다. Play 폼 바인딩(Spring DataBinder)은 체크박스가 보내는 on을 참으로 읽는다: true, on, yes, 1 */
    fun wantsRememberMe(request: HttpServletRequest): Boolean = request.getParameter("rememberMe")?.lowercase() in setOf("true", "on", "yes", "1")

    /** 303으로 [location]에 보낸다. [flash]는 다음 요청에서 한 번만 보인다. */
    fun redirect(request: HttpServletRequest, response: HttpServletResponse, location: String, flash: Map<String, Any> = emptyMap()) {
        if (flash.isNotEmpty()) RedirectSupport.saveFlashBeforeDispatch(request, response, flash)
        response.status = HttpStatus.SEE_OTHER.value()
        response.setHeader(HttpHeaders.LOCATION, UrlPaths.encodeLocation(location))
    }

    fun json(response: HttpServletResponse, status: HttpStatus, body: String) {
        response.status = status.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.writer.write(body)
    }

    /** 메시지 키 하나를 담은 JSON이다. 키는 상수라 따옴표나 역슬래시가 없다. */
    fun message(response: HttpServletResponse, status: HttpStatus, key: String) = json(response, status, "{\"message\":\"$key\"}")

    /** 로그인 폼 주소이다. 원래 가려던 `redirectUrl`을 질의 값으로 인코딩해 이어 붙인다 (v1.6 `getLoginFormURLWithRedirectURL`). */
    fun loginFormUrl(request: HttpServletRequest): String = "/users/loginform?redirectUrl=" + UrlPaths.queryValue(request.getParameter("redirectUrl") ?: "")

    /**
     * 로그인 뒤 이동할 주소([RedirectSupport.localTarget]이 확인한 값)를 `Location`에 쓸 수 있게 만든다. 질의 문자열과 이미 인코딩한 `%XX`는 그대로 두고 ASCII 밖의 글자와 공백만 인코딩한다.
     * 경로 끝의 `/`는 v1.6 `encodedPath`(Java `split`)처럼 버린다. v1.6은 값을 통째로 인코딩해 질의 문자열과 한글 주소가 깨졌다.
     */
    fun targetLocation(target: String): String {
        val end = target.indexOfFirst { it == '?' || it == '#' }.let { if (it < 0) target.length else it }
        val path = target.substring(0, end).trimEnd('/').ifEmpty { "/" }
        return UrlPaths.encodeLocation(path + target.substring(end))
    }
}

/**
 * 비밀번호 로그인에 성공한 뒤의 처리이다(로드맵 X-43 3단계, `decisions.md` D-129). 인증 객체의 `details`([PasswordLoginDetails])에서 사용자와 LDAP이 남긴 안내를 꺼내
 * v1.6 `UserApp.loginByFormRequest`, `loginByAjaxRequest`의 성공 처리를 그대로 한다.
 *
 * - **2단계 인증을 켠 사용자는 비밀번호만으로 로그인되지 않는다**(X-2, D-69). 2단계 화면으로 보내고 로그인은 코드를 확인한 뒤에 끝난다. 이때 스프링이 보안 컨텍스트에
 *   둔 인증은 지운다. 로그인 성공 감사도 2단계를 마친 뒤에 남는다.
 * - 켜지 않은 사용자는 [LoginCompletion]이 세션 시작(세션 식별자 회전), 로그인 유지 쿠키, 언어 갱신을 하고 `password` 방법의 로그인 성공을 감사에 남긴다.
 * - 폼은 `redirectUrl`(이 사이트 안의 경로만, 아니면 첫 화면)로 303 이동하며 안내를 남기고, AJAX는 `text/plain`의 `{}`(v1.6 `ok("{}")`)이다.
 */
@Component
class PasswordLoginSuccessHandler(
    private val completion: LoginCompletion,
    private val twoFactorLogin: TwoFactorLogin,
    private val webAuthn: dev.yona.domain.twofactor.WebAuthnService,
    private val audit: dev.yona.domain.audit.AuditBoundary,
    private val users: dev.yona.domain.user.UserRepository
) : AuthenticationSuccessHandler {

    override fun onAuthenticationSuccess(request: HttpServletRequest, response: HttpServletResponse, authentication: Authentication) {
        val details = authentication.details as PasswordLoginDetails
        // 판정한 트랜잭션은 이미 끝났으므로 다시 읽는다. 판정에서 읽은 객체를 그대로 저장하면 그 사이 다른 요청이 바꾼 값(잠금 등)을 되돌린다
        val user = details.user.id?.let { users.findById(it).orElse(null) } ?: details.user
        val twoFactor = twoFactorLogin.required(user, request)
        val rememberMe = PasswordLoginResponses.wantsRememberMe(request)
        if (PasswordLoginFilter.wantsJson(request)) {
            if (twoFactor) {
                // 팝업이 코드 입력 단계로 바뀌도록 알린다(X-2, D-69). 로그인은 코드를 확인한 뒤에 끝난다
                twoFactorLogin.begin(request, user, "password", rememberMe, null)
                SecurityContextHolder.clearContext()
                PasswordLoginResponses.json(response, HttpStatus.OK, "{\"twoFactor\":true,\"securityKey\":${webAuthn.hasSecurityKey(user)}}")
                return
            }
            finish(request, response, user, rememberMe)
            // v1.6의 `ok("{}")`는 문자열이라 Content-Type이 text/plain이다.
            response.status = HttpStatus.OK.value()
            response.contentType = "text/plain;charset=UTF-8"
            response.writer.write("{}")
            return
        }
        // 이 사이트 안의 경로가 아니면 첫 화면으로 보낸다. v1.6은 `//example.com`으로도 이동했다(R-06)
        val target = RedirectSupport.localTarget(request.getParameter("redirectUrl"), request)?.let { PasswordLoginResponses.targetLocation(it) } ?: "/"
        if (twoFactor) {
            // 2단계 인증을 켠 사용자는 비밀번호만으로 로그인되지 않는다(X-2, D-69). 2단계 화면에서 코드를 확인한 뒤에 로그인을 끝낸다
            twoFactorLogin.begin(request, user, "password", rememberMe, target, details.flash.mapValues { it.value.toString() })
            SecurityContextHolder.clearContext()
            PasswordLoginResponses.redirect(request, response, TwoFactorLogin.CHALLENGE_PATH)
        } else {
            finish(request, response, user, rememberMe)
            PasswordLoginResponses.redirect(request, response, target, details.flash)
        }
    }

    /**
     * 2단계 인증을 켜지 않은 사용자의 로그인을 끝내고 성공을 남긴다. 켠 사용자의 성공은 2단계를 마친 뒤에 남긴다(X-2, D-69).
     * 비밀번호를 판정한 뒤에 계정이 잠기거나 지워졌으면 [LoginDeniedException]을 던져 [PasswordLoginFailureHandler]가 거절하게 한다(로그인 필터가 받아 넘긴다).
     */
    private fun finish(request: HttpServletRequest, response: HttpServletResponse, user: dev.yona.domain.user.User, rememberMe: Boolean) {
        if (!completion.complete(request, response, user, rememberMe, twoFactorVerified = false)) {
            val gone = users.currentState(requireNotNull(user.id)).let { it == null || it.state == dev.yona.domain.enumeration.UserState.DELETED }
            throw LoginDeniedException(if (gone) LoginResult.Deleted else LoginResult.LockedAfterAuthentication)
        }
        audit.loginSuccess(user, "password")
    }
}

/**
 * 로그인 실패 횟수를 세는 키를 정한다(usersec-F11, F17). 입력한 아이디나 이메일이 어느 계정을 가리키면 그 계정 번호(`login:u<번호>`)로 센다. 그래야 같은 계정을
 * 아이디와 이메일로 번갈아 시도해도 한도가 나뉘지 않는다. 계정이 없으면 입력 글자(소문자)로 센다(없는 계정에 대한 시도도 같은 방식으로 막는다).
 */
@Component
class LoginAttemptKey(private val users: dev.yona.domain.user.UserRepository) {
    private companion object { const val MAX_KEY_INPUT = 200 }

    fun of(request: HttpServletRequest): String {
        val input = request.getParameter("loginIdOrEmail").orEmpty().trim()
        val user = if (input.isEmpty()) null else users.findByLoginKey(input)
        // 없는 계정의 입력이 끝없이 길면 기본 키 길이(255)를 넘어 오류가 나므로 앞부분만 쓴다
        return user?.id?.let { "login:u$it" } ?: ("login:" + input.lowercase().take(MAX_KEY_INPUT))
    }
}

/**
 * 비밀번호 로그인이 거절된 뒤의 처리이다(로드맵 X-43 3단계, `decisions.md` D-129). [LoginDeniedException]의 [LoginResult]에 따라 v1.6의 안내와 응답을 그대로 만들고
 * 실패를 감사에 남긴다. 이유는 `invalid_credentials`(없는 사용자와 틀린 비밀번호를 같게 둔다), `locked`, `deleted`, `locked_after_authentication`, `sso_only`,
 * `too_many_attempts`이다.
 * 비밀번호는 어디에도 남기지 않는다(X-9, D-62).
 *
 * | 결과 | 폼 | AJAX |
 * |---|---|---|
 * | SSO 전용 | 로그인 폼, `sso.error.ssoOnly` | 403 |
 * | 승인 대기 잠금 | 로그인 폼, `user.locked` | 403 `user.locked` |
 * | 삭제 | 잘못된 자격과 같다(계정의 존재를 알리지 않는다, usersec-F11) | 403 `user.login.invalid` |
 * | 잠김(5번 틀림) | 로그인 폼, `user.login.tooMany` | 429 `user.login.tooMany` |
 * | 맞은 뒤 잠김 | 로그아웃하고 Referer로(없으면 `null` 문자열, R-03), `user.locked`와 로그아웃 안내 | 403 `user.locked` |
 * | 잘못된 자격 | 로그인 폼, `user.login.invalid`(LDAP 안내가 있으면 함께) | 403 `user.login.invalid` |
 */
@Component
class PasswordLoginFailureHandler(
    private val loginSession: LoginSessionService,
    private val audit: dev.yona.domain.audit.AuditBoundary,
    private val attempts: dev.yona.security.TwoFactorAttempts,
    private val attemptKey: LoginAttemptKey
) : AuthenticationFailureHandler {

    /** 이 요청의 시도를 비밀번호를 확인하기 전에 예약한다. 연달아 많이 시도해 잠겨 있으면 `false`이다(보안 점검 M-4). */
    fun reserve(request: HttpServletRequest): Boolean = attempts.reserve(attemptKey.of(request))

    /** 비밀번호가 맞았으므로 센 시도를 지운다. */
    fun clearAttempts(request: HttpServletRequest) = attempts.clear(attemptKey.of(request))

    override fun onAuthenticationFailure(request: HttpServletRequest, response: HttpServletResponse, exception: AuthenticationException) {
        val loginKey = request.getParameter("loginIdOrEmail")
        val result = (exception as? LoginDeniedException)?.result ?: LoginResult.InvalidCredentials
        when (result) {
            LoginResult.SsoOnly -> audit.loginFailure(loginKey, "sso_only", denied = true)
            LoginResult.Locked -> audit.loginFailure(loginKey, "locked", denied = true)
            LoginResult.Deleted -> audit.loginFailure(loginKey, "deleted", denied = true)
            LoginResult.TooManyAttempts -> audit.loginFailure(loginKey, "too_many_attempts", denied = true)
            LoginResult.LockedAfterAuthentication -> audit.loginFailure(loginKey, "locked_after_authentication", denied = true)
            LoginResult.InvalidCredentials, is LoginResult.InvalidWithNotice -> audit.loginFailure(loginKey, "invalid_credentials", denied = false)
            is LoginResult.Success -> Unit
        }
        // 시도는 확인하기 전에 이미 센다(예약). 성공하면 로그인 필터가 지운다
        if (PasswordLoginFilter.wantsJson(request)) {
            when (result) {
                LoginResult.TooManyAttempts -> PasswordLoginResponses.message(response, HttpStatus.TOO_MANY_REQUESTS, "user.login.tooMany")
                LoginResult.SsoOnly -> PasswordLoginResponses.message(response, HttpStatus.FORBIDDEN, "sso.error.ssoOnly")
                LoginResult.Locked, LoginResult.LockedAfterAuthentication -> PasswordLoginResponses.message(response, HttpStatus.FORBIDDEN, "user.locked")
                else -> PasswordLoginResponses.message(response, HttpStatus.FORBIDDEN, "user.login.invalid")
            }
            return
        }
        val formUrl = PasswordLoginResponses.loginFormUrl(request)
        when (result) {
            LoginResult.SsoOnly -> PasswordLoginResponses.redirect(request, response, formUrl, mapOf(RedirectSupport.WARNING to "sso.error.ssoOnly"))
            LoginResult.Locked -> PasswordLoginResponses.redirect(request, response, formUrl, mapOf(RedirectSupport.WARNING to "user.locked"))
            LoginResult.TooManyAttempts -> PasswordLoginResponses.redirect(request, response, formUrl, mapOf(RedirectSupport.WARNING to "user.login.tooMany"))
            LoginResult.LockedAfterAuthentication -> {
                // v1.6: 안내 문구를 남기고 logout()을 호출한다. logout()이 성공 문구를 덧붙이고 Referer로 돌려보낸다.
                loginSession.end(request, response)
                // logout()은 `redirect(Referer 머리글)`이라 v1.6은 Referer가 없으면 `Location: null`이었다(R-03, usersec-F13). 고쳤다: 홈으로 보낸다.
                val referer = request.getHeader(HttpHeaders.REFERER)?.takeIf { it.isNotEmpty() } ?: "/"
                PasswordLoginResponses.redirect(request, response, referer, mapOf(RedirectSupport.WARNING to "user.locked", RedirectSupport.SUCCESS to "user.logout.success"))
            }
            // LDAP이 남긴 안내(가입 승인 대기 등)에 인증 실패 안내가 더해진다.
            is LoginResult.InvalidWithNotice ->
                PasswordLoginResponses.redirect(request, response, formUrl, result.flash + (RedirectSupport.WARNING to "user.login.invalid"))
            else -> PasswordLoginResponses.redirect(request, response, formUrl, mapOf(RedirectSupport.WARNING to "user.login.invalid"))
        }
    }
}
