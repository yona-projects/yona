package dev.yona.web.user

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.SignupForm
import dev.yona.domain.user.SignupService
import dev.yona.domain.user.UserRepository
import dev.yona.security.CurrentUserProvider
import dev.yona.security.LoginSessionService
import dev.yona.web.RedirectSupport
import dev.yona.web.layout.FlashMessageTranslator
import dev.yona.web.error.ErrorViews
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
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
 * 가입 화면, 가입, 이메일 인증, 사용 여부 확인이다. v1.6 `UserApp.signupForm`, `newUser`, `verifyUser`, `isUsed`,
 * `isEmailExist`(`app/controllers/UserApp.java:369-405, 478-495, 1008-1024`)에 해당한다.
 */
@Controller
class SignupController(
    private val signupService: SignupService,
    private val users: UserRepository,
    private val currentUserProvider: CurrentUserProvider,
    private val loginSession: LoginSessionService,
    private val flashTranslator: FlashMessageTranslator,
    private val siteSettings: dev.yona.domain.site.SiteSettingService
) {

    @GetMapping("/users/signupform")
    fun form(request: HttpServletRequest, response: HttpServletResponse): Any {
        if (!currentUserProvider.get().isAnonymous) return RedirectSupport.see(request, response, "/")
        if (!siteSettings.signupOpen()) return ErrorViews.forbidden("user.signup.closed")
        return signupView()
    }

    @PostMapping("/users/signup")
    @Transactional
    fun signup(request: HttpServletRequest, response: HttpServletResponse): Any {
        // 단추를 숨기는 것만으로는 직접 보낸 요청을 막지 못하므로 서버가 거절한다(D-157).
        if (!siteSettings.signupOpen()) return ErrorViews.forbidden("user.signup.closed")
        val form = SignupForm(
            loginId = request.getParameter("loginId"), name = request.getParameter("name"),
            email = request.getParameter("email"), password = request.getParameter("password")
        )
        if (signupService.hasErrors(form)) return signupView().also { it.status = HttpStatus.BAD_REQUEST }
        // usersec-F2: v1.6은 비밀번호 확인을 화면 스크립트로만 검사해 서로 다른 두 값으로도 가입되었다. 서버도 검사한다.
        if (PasswordConfirmation.mismatched(request)) {
            return signupView().also { dev.yona.web.RedirectSupport.flashNow(mapOf(RedirectSupport.WARNING to PasswordConfirmation.MISMATCH_KEY)) }
                .also { it.status = HttpStatus.BAD_REQUEST }
        }

        // welcome-F3: 길이와 흔한 비밀번호, 아이디와 이메일과 같은 값을 거절한다(NIST SP 800-63B, A-465)
        dev.yona.domain.user.PasswordPolicy.check(form.password, form.loginId, form.email)?.let { violation ->
            return signupView().also { dev.yona.web.RedirectSupport.flashNow(mapOf(RedirectSupport.WARNING to violation.messageKey)) }
                .also { it.status = HttpStatus.BAD_REQUEST }
        }

        if (!signupService.isAllowedEmailDomain(form.email)) {
            return signupView().also { dev.yona.web.RedirectSupport.flashNow(mapOf(RedirectSupport.INFO to "user.unacceptable.email.domain")) }
                .also { it.status = HttpStatus.BAD_REQUEST }
        }

        val user = signupService.create(form)
        val flash = linkedMapOf<String, Any>()
        if (signupService.usesEmailVerification()) flash[RedirectSupport.INFO] = "user.verification.mail.sent"
        if (user.state == UserState.LOCKED && signupService.requiresAdminConfirm()) {
            flash[RedirectSupport.INFO] = "user.signup.requested"
        } else {
            loginSession.start(request, response, user)
        }
        return RedirectSupport.see(request, response, "/", flash)
    }

    @GetMapping("/verify/{loginId}/{verificationCode}")
    @Transactional
    fun verify(
        @PathVariable loginId: String,
        @PathVariable verificationCode: String,
        request: HttpServletRequest,
        response: HttpServletResponse
    ): Any {
        if (!currentUserProvider.get().isAnonymous) return RedirectSupport.see(request, response, "/")
        val verified = signupService.verify(loginId, verificationCode)
            ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType("text", "plain", Charsets.UTF_8)).body("Invalid verification")
        return ModelAndView("user/verified").addObject("title", "").addObject("loginId", verified)
    }

    @GetMapping("/user/isUsed")
    fun isUsed(@RequestParam name: String): ResponseEntity<Map<String, Boolean>> =
        json(mapOf("isExist" to signupService.isLoginIdUsed(name), "isReserved" to dev.yona.domain.user.LoginIdRules.isReserved(name)))

    /**
     * 이메일이 쓰이는지 알린다. v1.6은 이 액션에 `@BodyParser.Of(BodyParser.Json.class)`가 있어서 내용 형식이 `application/json`이나
     * `text/json`이면 본문이 JSON이어야 했고 비어 있거나 JSON이 아니면 400 화면이었다. 가입 화면은 내용 형식과 본문 없이 호출하므로
     * 이 검사는 정상 사용에서 걸리지 않았고, 내용 형식과 본문을 보지 않도록 고쳤다([refactoring-backlog.md] R-110, A-354).
     */
    @GetMapping("/user/isEmailExist")
    fun isEmailExist(@RequestParam email: String): Any = json(mapOf("isExist" to signupService.isEmailExist(email)))

    private fun signupView(): ModelAndView {
        val admin = users.findByLoginId("admin")
        return ModelAndView("user/signup")
            .addObject("title", "title.signup")
            .addObject("requiresConfirm", signupService.requiresAdminConfirm())
            .addObject("adminEmailReversed", admin?.email?.reversed())
    }

    private fun json(body: Map<String, Boolean>): ResponseEntity<Map<String, Boolean>> =
        ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body)
}
