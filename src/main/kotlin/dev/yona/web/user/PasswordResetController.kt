package dev.yona.web.user

import dev.yona.security.SessionPermissions
import dev.yona.domain.notification.PasswordResetRequestedEvent
import dev.yona.domain.user.UserRepository
import dev.yona.security.CurrentUserProvider
import dev.yona.security.PasswordResetTokens
import dev.yona.web.RedirectSupport
import dev.yona.web.error.ErrorViews
import jakarta.servlet.http.HttpServletRequest
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.ModelAndView

/**
 * 비밀번호 재설정이다. v1.6 `PasswordResetApp`과 `UserApp.resetUserPasswordBySiteManager`에 해당한다.
 *
 * 흐름: 아이디와 이메일을 입력해 요청하면 일회용 재설정 주소를 만들어 메일로 보내고(메일은 이벤트로 알린다, A-25),
 * 그 주소에서 새 비밀번호를 입력하면 바뀐다. 사이트 관리자는 사용자의 비밀번호를 임시 값으로 바꿀 수 있다.
 *
 * SSO(OIDC, SAML2)로 연결된 사용자는 어느 길로도 비밀번호를 만들 수 없다(`decisions.md` D-128). IdP가 신원의 기준이기 때문이다. SSO 전용 모드의
 * 비상 로그인에 쓰는 사이트 관리자는 예외이다.
 *
 * 재설정 메일은 계정마다 연달아 [dev.yona.security.TwoFactorAttempts.LIMIT]번까지 보내고 그 뒤 15분 동안은 429이다. 아이디와 이메일을 아는 사람이 되풀이하면 피해자에게 메일이 계속 가고,
 * 앞서 받은 주소가 열기 전에 무효가 되기 때문이다. 비밀번호를 재설정하면 횟수를 지운다.
 */
@Controller
class PasswordResetController(
    private val users: UserRepository,
    private val tokens: PasswordResetTokens,
    private val currentUserProvider: CurrentUserProvider,
    private val permissions: SessionPermissions,
    private val attempts: dev.yona.security.TwoFactorAttempts,
    private val events: ApplicationEventPublisher,
    private val audit: dev.yona.domain.audit.AuditRecorder,
    private val linkedAccounts: dev.yona.domain.sso.LinkedAccountService,
    private val passwords: dev.yona.security.UserPasswordService,
    private val transactions: org.springframework.transaction.support.TransactionTemplate
) {

    @GetMapping("/lostPassword")
    fun lostPassword(): ModelAndView = lostPasswordView(sent = false, errorKey = null)

    /** 시도 횟수를 별도 트랜잭션으로 쓰고 메일도 보내므로 요청 전체를 트랜잭션으로 묶지 않는다. 묶으면 요청 하나가 DB 연결을 두 개 쥔다(A-756). */
    @PostMapping("/lostPassword")
    fun requestReset(request: HttpServletRequest): ModelAndView {
        val loginId = request.getParameter("loginId")
        val email = request.getParameter("emailAddress")
        val target = loginId?.let { users.findByLoginId(it) }
        // 이메일은 대소문자까지 같아야 한다 (v1.6 `targetUser.email.equals`).
        if (target == null || target.email != email) {
            // 틀린 조합도 남긴다(존재 여부를 드러내지 않으려고 이유는 하나뿐이다). 시도한 로그인 ID만 남기고 이메일은 남기지 않는다
            audit.record(
                dev.yona.domain.audit.AuditEvent(
                    "account.password_reset_requested", dev.yona.domain.audit.AuditOutcome.FAILURE, targetType = "user", targetLabel = loginId?.take(255), details = mapOf("reason" to "invalid_request")
                )
            )
            return lostPasswordView(sent = false, errorKey = "site.resetPasswordEmail.invalidRequest")
        }

        if (ssoBlocked(target)) {
            audit.record(dev.yona.domain.audit.auditUser("account.password_reset_requested", target, mapOf("reason" to "sso_user")))
            return lostPasswordView(sent = false, errorKey = "site.resetPasswordEmail.ssoUser")
        }
        if (!attempts.reserve(attemptKey(target))) {
            audit.record(dev.yona.domain.audit.auditUser("account.password_reset_requested", target, mapOf("reason" to "too_many_requests")))
            return lostPasswordView(sent = false, errorKey = "site.resetPasswordEmail.tooMany").also { it.status = HttpStatus.TOO_MANY_REQUESTS }
        }
        val token = tokens.issue(requireNotNull(target.loginId))
        val event = PasswordResetRequestedEvent(target, token)
        events.publishEvent(event)
        audit.record(dev.yona.domain.audit.auditUser("account.password_reset_requested", target))
        // v1.6는 메일을 보내지 못하면 isSent=false이고 오류 문구는 없이 폼을 다시 보여 준다.
        return lostPasswordView(sent = event.sent, errorKey = null)
    }

    @GetMapping("/resetPassword")
    fun resetForm(@RequestParam("s") hashString: String): ModelAndView {
        // usersec-F7: v1.6은 없거나 만료된 주소에도 폼을 보여 주어 새 비밀번호를 입력하고서야 400이 났다. 폼을 열 때 확인한다.
        if (!tokens.isValid(hashString)) return ErrorViews.badRequest("site.resetPasswordEmail.wrongUrl")
        return ModelAndView("user/reset-password").addObject("title", "title.resetPassword").addObject("hashString", hashString)
    }

    @PostMapping("/resetPassword")
    fun reset(request: HttpServletRequest): Any {
        var changed: dev.yona.domain.user.User? = null
        val view = transactions.execute { change(request) { changed = it } }!!
        // 횟수는 별도 트랜잭션으로 지우므로 비밀번호를 바꾼 트랜잭션이 연결을 돌려준 뒤에 부른다(A-756)
        changed?.let { attempts.clear(attemptKey(it)) }
        return view
    }

    /** 새 비밀번호를 확인하고 바꾼다. 바꿨으면 [onChanged]에 그 사용자를 넘긴다. */
    private fun change(request: HttpServletRequest, onChanged: (dev.yona.domain.user.User) -> Unit): Any {
        val hashString = request.getParameter("hashString")
        val newPassword = request.getParameter("password")
        if (!tokens.isValid(hashString)) return ErrorViews.badRequest("site.resetPasswordEmail.wrongUrl")
        // usersec-F2: v1.6은 확인 입력을 서버에서 보지 않았다. 서로 다르면 토큰은 그대로 두고 폼을 다시 보인다.
        if (PasswordConfirmation.mismatched(request)) {
            return resetForm(hashString).also { it.status = HttpStatus.BAD_REQUEST }
                .also { dev.yona.web.RedirectSupport.flashNow(mapOf(RedirectSupport.WARNING to PasswordConfirmation.MISMATCH_KEY)) }
        }

        val loginId = requireNotNull(tokens.loginIdOf(hashString))
        val user = requireNotNull(users.findByLoginId(loginId))
        // 주소를 받은 뒤에 SSO로 연결되었을 수도 있으므로 쓰는 때에도 막는다
        if (ssoBlocked(user)) {
            tokens.remove(hashString)
            return ErrorViews.badRequest("site.resetPasswordEmail.ssoUser")
        }
        // welcome-F3: 정책(NIST SP 800-63B, A-465)을 어기면 토큰은 그대로 두고 폼을 다시 보인다
        dev.yona.domain.user.PasswordPolicy.check(newPassword, user.loginId, user.email)?.let { violation ->
            return resetForm(hashString).also { it.status = HttpStatus.BAD_REQUEST }
                .also { dev.yona.web.RedirectSupport.flashNow(mapOf(RedirectSupport.WARNING to violation.messageKey)) }
        }
        passwords.set(user, requireNotNull(newPassword))
        users.save(user)
        audit.record(dev.yona.domain.audit.auditUser("account.password_changed", user, mapOf("via" to "reset_token")))
        tokens.remove(hashString)
        onChanged(user)

        // v1.6는 안내를 남기고 같은 응답으로 로그인 화면을 보여 준다.
        return LoginFormController.loginPage(null)
            .also { dev.yona.web.RedirectSupport.flashNow(mapOf(RedirectSupport.WARNING to "user.loginWithNewPassword")) }
    }

    /** 사이트 관리자가 [loginId]의 비밀번호를 여섯 글자 임시 값으로 바꾸고 그 값을 알려 준다. */
    @PostMapping("/{user}")
    @Transactional
    fun resetBySiteManager(@PathVariable("user") loginId: String, request: HttpServletRequest): ResponseEntity<Map<String, Any>> {
        if (request.getParameter("action") != "resetPassword") return json(HttpStatus.BAD_REQUEST, mapOf("isSuccess" to false, "reason" to "BAD_REQUEST"))

        val actor = currentUserProvider.get().user
        val target = users.findByLoginId(loginId)
        val isSiteManager = permissions.siteManager(actor?.id)
        if (target == null || !isSiteManager) return json(HttpStatus.FORBIDDEN, mapOf("isSuccess" to false, "reason" to "FORBIDDEN"))
        if (ssoBlocked(target)) return json(HttpStatus.FORBIDDEN, mapOf("isSuccess" to false, "reason" to "SSO_USER"))

        val newPassword = tokens.generate(loginId).substring(0, TEMPORARY_PASSWORD_LENGTH)
        passwords.set(target, newPassword)
        users.save(target)
        audit.record(dev.yona.domain.audit.auditUser("account.password_changed", target, mapOf("via" to "admin_reset")))
        return json(HttpStatus.OK, mapOf("loginId" to loginId, "name" to target.name.orEmpty(), "newPassword" to newPassword, "isSuccess" to true))
    }

    /** 재설정 메일을 요청한 횟수를 세는 계정별 키이다. */
    private fun attemptKey(user: dev.yona.domain.user.User) = "password-reset:u${user.id}"

    /** SSO로 연결된 사용자이면 `true`이다. 사이트 관리자는 SSO 전용 모드의 비상 로그인을 위해 막지 않는다. */
    private fun ssoBlocked(user: dev.yona.domain.user.User): Boolean = linkedAccounts.hasSso(user) && !permissions.siteManager(user.id)

    private fun lostPasswordView(sent: Boolean, errorKey: String?): ModelAndView =
        ModelAndView("site/lost-password")
            .addObject("title", "site.resetPasswordEmail.title")
            .addObject("isSent", sent)
            .addObject("errorKey", errorKey)

    private fun json(status: HttpStatus, body: Map<String, Any>): ResponseEntity<Map<String, Any>> =
        ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body)

    private companion object {
        const val TEMPORARY_PASSWORD_LENGTH = 6
    }
}
