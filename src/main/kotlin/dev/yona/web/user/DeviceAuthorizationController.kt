package dev.yona.web.user

import dev.yona.domain.deviceauth.DeviceAuthorization
import dev.yona.domain.deviceauth.DeviceAuthorizationService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.CurrentUserProvider
import dev.yona.web.access.AnonymousCheck
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.ModelAndView

/**
 * 기기 인증(Device Flow)의 웹 화면이다(로드맵 X-37i, `decisions.md` D-52, A-281). CLI가 보여 준 코드를 로그인한 사용자가 입력하고(GET `/users/device`),
 * 요청한 기기와 받게 될 범위를 확인한 뒤 승인하거나 거절한다(POST `/users/device/approve`, `/users/device/deny`). GitHub의 `/login/device`에 해당한다.
 * 코드 확인은 GET이라 CLI가 출력한 `verification_uri_complete`(`?user_code=`)로 바로 확인 화면에 들어온다.
 */
@Controller
class DeviceAuthorizationController(
    private val service: DeviceAuthorizationService,
    private val users: UserRepository,
    private val currentUserProvider: CurrentUserProvider,
    private val attempts: dev.yona.security.TwoFactorAttempts,
    private val transactions: org.springframework.transaction.support.TransactionTemplate
) {

    /** 확인 화면에 보일 요청이다. [scopes]는 승인하면 받게 될 범위이다. */
    data class DeviceRequestView(val userCode: String, val clientName: String, val scopes: List<String>, val requestIp: String?, val requestedAt: java.util.Date?)

    /** 코드를 입력하는 화면이다. `user_code`가 있으면 그 코드의 확인 화면이고, 없거나 틀린 코드는 입력 화면(틀리면 400과 오류 문구)이다. */
    @GetMapping("/users/device")
    @AnonymousCheck(requiresLogin = true)
    fun device(@RequestParam("user_code", required = false) userCode: String?): ModelAndView {
        if (userCode.isNullOrBlank()) return codeForm(null)
        return withRequest(userCode) { consent(it, currentUser()) } ?: rejected()
    }

    /** 승인한다. 이후 CLI의 토큰 교환이 성공한다. 없거나 이미 처리한 코드는 400이다. */
    @PostMapping("/users/device/approve")
    @AnonymousCheck(requiresLogin = true)
    fun approve(@RequestParam("user_code", required = false) userCode: String?): ModelAndView {
        withRequest(userCode) { service.approve(it, currentUser()) } ?: return rejected()
        return done("deviceAuth.done.approved")
    }

    /** 거절한다. 이후 CLI의 토큰 교환이 `access_denied`를 받는다. */
    @PostMapping("/users/device/deny")
    @AnonymousCheck(requiresLogin = true)
    fun deny(@RequestParam("user_code", required = false) userCode: String?): ModelAndView {
        withRequest(userCode) { service.deny(it) } ?: return rejected()
        return done("deviceAuth.done.denied")
    }

    /**
     * 코드를 찾아 한 트랜잭션에서 [action]을 실행하고 그 결과를 돌려준다. 찾지 못했거나 잠겨 있으면 `null`이다. 코드가 8자라 로그인한 사람이 다른 사람의 코드를 맞힐 수 있으므로 사용자마다 연달아 5번 틀리면 15분 동안 맞는 코드도
     * 받지 않는다(oauth-F5, v1.6에는 기기 인증이 없다). 맞혀도 틀린 횟수는 지우지 않는다. 코드는 누구나 발급받을 수 있어, 자기 코드를 조회해 횟수를 지우면 끝없이 추측할 수 있다.
     *
     * 횟수는 별도 트랜잭션으로 쓰므로 트랜잭션 밖에서 센다. 안에서 세면 요청 하나가 DB 연결을 두 개 쥔다(A-756).
     */
    private fun <T : Any> withRequest(userCode: String?, action: (DeviceAuthorization) -> T): T? {
        val key = limitKey()
        // 찾기 전에 시도를 예약한다(보안 점검 M-4)
        val attempt = attempts.tryReserve(key) ?: return null
        var found = false
        try {
            return transactions.execute { service.findByUserCode(userCode)?.let { found = true; action(it) } }
        } finally {
            if (found) attempts.release(attempt) else attempts.settleFailure(key)
        }
    }

    /** 찾지 못했을 때의 화면이다. 잠겨 있으면 429와 잠금 안내, 아니면 400과 틀린 코드 안내이다. */
    private fun rejected(): ModelAndView =
        if (attempts.isLocked(limitKey())) codeForm("deviceAuth.error.locked").also { it.status = HttpStatus.TOO_MANY_REQUESTS }
        else codeForm("deviceAuth.error.notFound").also { it.status = HttpStatus.BAD_REQUEST }

    private fun limitKey() = "device:" + requireNotNull(currentUserProvider.get().user?.id)

    private fun currentUser(): User = users.findById(requireNotNull(currentUserProvider.get().user?.id)).get()

    private fun codeForm(error: String?): ModelAndView = ModelAndView("user/device").addObject("title", TITLE).addObject("mode", "form").addObject("deviceError", error)

    private fun consent(auth: DeviceAuthorization, user: User): ModelAndView = ModelAndView("user/device").addObject("title", TITLE).addObject("mode", "consent")
        .addObject("request", DeviceRequestView(auth.userCode.orEmpty(), auth.clientName.orEmpty(), service.grantableScopes(auth, user).toList().sortedBy { order(auth, it) }, auth.requestIp, auth.createdDate))
        .addObject("account", user.loginId)

    private fun done(messageKey: String): ModelAndView = ModelAndView("user/device").addObject("title", TITLE).addObject("mode", "done").addObject("doneMessage", messageKey)

    /** 요청한 순서를 지킨다(`repo`, `read:org`처럼 CLI가 준 순서가 화면에도 그대로 보이게 한다). */
    private fun order(auth: DeviceAuthorization, scope: String): Int = auth.scopes.indexOf(scope)

    private companion object {
        const val TITLE = "deviceAuth.title"
    }
}
