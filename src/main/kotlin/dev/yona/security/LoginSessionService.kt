package dev.yona.security

import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.stereotype.Component

/**
 * 사용자를 로그인된 상태로 만든다. v1.6 `UserApp.addUserInfoToSession`에 해당한다.
 *
 * 로그인 전에 쓰던 세션 식별자를 버려 세션 고정 공격을 막고, 인증 정보를 세션에 저장한다.
 * 잠긴 사용자는 로그인시키지 않는다.
 */
@Component
class LoginSessionService(
    private val gate: TwoFactorGate,
    private val attempts: AttemptStore, private val cookies: RememberMeCookies, private val users: UserRepository
) {

    private val securityContextRepository = HttpSessionSecurityContextRepository()

    /**
     * [user]를 현재 요청의 세션에 로그인시킨다. 잠겼거나 지워진 사용자이면 아무것도 하지 않고 거짓을 돌려준다.
     *
     * **2단계 인증을 켠 사용자는 [twoFactorVerified]가 참이어야 한다**(추가 개발 항목 X-2, `decisions.md` D-69). 2단계를 거치지 않은 채 이 메서드를 부르는 로그인 입구는 만들 수 없도록,
     * 거치지 않았으면 [IllegalStateException]을 던진다(프로그래밍 오류이다). 입구는 [TwoFactorLogin]을 거쳐야 한다.
     *
     * [viaSso]는 IdP가 인증한 로그인이라는 뜻이다. 세션에 적어 두고 2단계 인증 강제에서 뺀다([TwoFactorEnforcementInterceptor]).
     */
    fun start(request: HttpServletRequest, response: HttpServletResponse, user: User, twoFactorVerified: Boolean = false, viaSso: Boolean = false): Boolean {
        // 비밀번호나 코드를 확인하는 사이에 잠겼을 수 있으므로 읽어 둔 값이 아니라 지금 상태를 본다
        val current = users.currentState(requireNotNull(user.id)) ?: return false
        if (current.state.isLockedOut()) return false
        check(twoFactorVerified || gate.passes(user, request)) { "2단계 인증을 켠 사용자를 2단계 없이 로그인시킬 수 없다" }
        if (request.getSession(false) != null) request.changeSessionId()
        val context = SecurityContextHolder.createEmptyContext()
        context.authentication = YonaAuthentication.of(user, viaSso = viaSso)
        SecurityContextHolder.setContext(context)
        securityContextRepository.saveContext(context, request, response)
        return true
    }

    /** 세션의 인증 정보와 remember-me 쿠키를 지운다 (v1.6 `UserApp.processLogout`). */
    fun end(request: HttpServletRequest, response: HttpServletResponse) {
        // 쓰던 로그인 유지 쿠키는 서버에서도 폐기한다. 응답으로 지우는 것만으로는 이미 복사된 쿠키를 막지 못한다(보안 점검 M-3).
        // 서명이 맞는 쿠키만 폐기한다. 확인하지 않으면 누구나 지어낸 값으로 기록을 끝없이 쌓을 수 있다. 맞지 않는 쿠키는 어차피 로그인에 쓰이지 않는다
        request.cookies?.firstOrNull { it.name == YonaAuthenticationFilter.REMEMBER_ME_COOKIE }?.let { cookie ->
            val owner = RememberMeCookies.loginIdOf(cookie.value)?.let { users.findByLoginId(it) }
            if (owner != null && cookies.verify(cookie.value, owner)) cookies.expiresOf(cookie.value)?.let { expires -> attempts.revoke(cookies.revocationKey(cookie.value), expires * 1000) }
        }
        SecurityContextHolder.clearContext()
        request.getSession(false)?.removeAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY)
        YonaAuthenticationFilter.discardRememberMeCookie(response)
    }
}
