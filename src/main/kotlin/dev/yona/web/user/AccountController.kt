package dev.yona.web.user

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.descrKey
import dev.yona.domain.enumeration.notiTypes
import dev.yona.domain.misc.WatchRepository
import dev.yona.domain.notification.ProjectNotificationService
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.AccountService
import dev.yona.domain.user.EmailRepository
import dev.yona.domain.user.SignupService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.AvatarService
import dev.yona.security.CurrentUserProvider
import dev.yona.security.LoginSessionService
import dev.yona.util.HtmlSanitizer
import dev.yona.web.RedirectSupport
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.error.ErrorViews
import dev.yona.web.layout.FlashMessageTranslator
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.servlet.ModelAndView

/**
 * 계정 설정 화면과 저장이다. v1.6 `UserApp.editUserInfoForm`, `editUserInfoByTabForm`, `editUserInfo`, `resetUserPassword`,
 * `resetUserVisitedList`와 이메일 관리(`addEmail`, `deleteEmail`, `setAsMainEmail`, `sendValidationEmail`, `confirmEmail`)에
 * 해당한다(`app/controllers/UserApp.java:582-626, 877-990, 1035-1142`).
 */
@Controller
class AccountController(
    private val account: AccountService,
    private val mail: dev.yona.domain.notification.MailTransport,
    private val users: UserRepository,
    private val emails: EmailRepository,
    private val currentUserProvider: CurrentUserProvider,
    private val accessControl: AccessControl,
    private val avatars: AvatarService,
    private val loginSession: LoginSessionService,
    private val transactions: org.springframework.transaction.support.TransactionTemplate,
    private val audit: dev.yona.domain.audit.AuditBoundary,
    private val twoFactorLogin: dev.yona.security.TwoFactorLogin,
    private val flashTranslator: FlashMessageTranslator,
    private val projectNotifications: ProjectNotificationService,
    private val watches: WatchRepository,
    private val projects: ProjectRepository,
    private val attempts: dev.yona.security.TwoFactorAttempts,
    private val siteSettings: dev.yona.domain.site.SiteSettingService,
    private val apiTokens: dev.yona.domain.apitoken.ApiTokenService,
    private val properties: dev.yona.config.YonaProperties,
    private val helper: dev.yona.web.TemplateHelper
) {

    /** 화면에 보일 계정 정보이다. */
    data class AccountView(val loginId: String, val name: String, val rawName: String, val email: String, val avatarUrl80: String, val avatarUrl256: String)

    /** 토큰 목록의 한 줄이다. 원문은 만들 때 한 번만 보이므로 접두사만 있다. */
    data class TokenRow(
        val id: Long, val name: String, val prefix: String, val scopes: List<String>, val createdText: String, val lastUsedText: String?, val expiresText: String?,
        val expired: Boolean, val legacy: Boolean, val unrestricted: Boolean = false
    )

    /** 알림 설정 탭의 프로젝트 한 칸이다. */
    data class NotificationSettingProject(val id: Long, val owner: String, val name: String, val rows: List<NotificationSettingRow>)

    /** 알림 설정 탭에서 이벤트 종류 하나의 스위치이다. [descrKey]는 종류 설명의 메시지 키이다. */
    data class NotificationSettingRow(val type: String, val descrKey: String, val enabled: Boolean)

    /** 보조 이메일 한 줄이다. */
    data class SubEmail(val id: Long, val email: String, val valid: Boolean, val avatarUrl: String)

    @GetMapping("/user/editform")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    fun editForm(): ModelAndView = profileView(requireNotNull(currentUserProvider.get().user), null)

    /** 토큰 만들기 화면이다. 목록과 따로 둔다(GitHub와 같다). */
    @GetMapping("/user/editform/token/new")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @Transactional
    fun newTokenForm(): ModelAndView = newTokenView(users.findById(requireNotNull(currentUserProvider.get().user?.id)).get(), null)

    /** 토큰 편집 화면이다. 이름과 범위를 바꾸고, 만료는 다시 만들기로 바꾼다. 없거나 남의 토큰은 404이다. */
    @GetMapping("/user/editform/token/{id}")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @Transactional
    fun editTokenForm(@PathVariable id: Long): Any {
        val user = users.findById(requireNotNull(currentUserProvider.get().user?.id)).get()
        val token = apiTokens.find(user, id) ?: return ErrorViews.notFound()
        return editTokenView(user, token, null)
    }

    @RequestMapping("/user/editform/{tabId}", method = [RequestMethod.GET, RequestMethod.POST])
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @Transactional
    fun editFormByTab(@PathVariable tabId: String): ModelAndView {
        val user = users.findById(requireNotNull(currentUserProvider.get().user?.id)).get()
        return when (tabId.lowercase()) {
            "password" -> tabView("user/edit-password", user, "password")
            "emails" -> tabView("user/edit-emails", user, "emails")
                .addObject("subEmails", account.subEmails(user).map { SubEmail(requireNotNull(it.id), it.email.orEmpty(), it.valid == true, avatars.gravatarUrl(it.email, SUB_EMAIL_AVATAR_SIZE)) })
            "token" -> tokenView(user, null)
            "profile" -> profileView(user, null)
            "notifications" -> notificationsView(user)
            else -> ErrorViews.notFound() // v1.6은 예외로 500이었다(R-162)
        }
    }

    @PostMapping("/user/edit")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    fun edit(request: HttpServletRequest, response: HttpServletResponse): Any {
        val userId = requireNotNull(currentUserProvider.get().user?.id)
        fun refused(key: String) = transactions.execute { profileView(users.findById(userId).get(), key) }!!.also { it.status = HttpStatus.BAD_REQUEST }
        // 저장할 때 HTML을 정화하며 길어질 수 있어 저장할 값의 길이로 본다. v1.6은 확인하지 않아 열보다 길면 500이었다
        if (HtmlSanitizer.sanitizeName(request.getParameter("name")).length > SignupService.MAX_LENGTH) return refused("user.name.tooLong")
        val user = users.findById(userId).get()
        val saved = unlessTaken(user, request.getParameter("email"), { AccountService.ProfileUpdate(it) }) { account.updateProfile(user, request.getParameter("name"), request.getParameter("email"), request.getParameter("avatarId")) }
        if (saved.denied != null) return refused(saved.denied)
        val flash = if (saved.confirmationSent) mapOf(RedirectSupport.INFO to "user.email.changeRequested") else emptyMap()
        return RedirectSupport.see(request, response, "/${user.loginId}?daysAgo=14&selected=projects", flash)
    }

    /**
     * [save]를 실행한다. 다른 사용자가 같은 이메일을 거의 동시에 적으면 두 요청 모두 쓰이지 않는 주소로 보고 저장하다 늦은 쪽이 유일 제약에 걸린다. 그때는 [taken]에 중복 안내의 키를 넘긴다.
     * [address]가 실제로 쓰이고 있지 않으면 감사 기록 같은 다른 제약에 걸린 것이므로 예외를 그대로 던진다.
     * 제약에 걸린 트랜잭션은 더 쓸 수 없으므로 부르는 메서드는 바깥 트랜잭션을 열지 않는다.
     */
    private fun <T> unlessTaken(user: User, address: String?, taken: (String) -> T, save: () -> T): T =
        try { save() } catch (e: org.springframework.dao.DataIntegrityViolationException) {
            if (address == null || !account.isTaken(user, address)) throw e
            taken("user.email.duplicate")
        }

    @PostMapping("/user/resetPassword")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    fun resetPassword(request: HttpServletRequest, response: HttpServletResponse): Any {
        val userId = requireNotNull(currentUserProvider.get().user?.id)
        val old = request.getParameter("oldPassword")
        val new = request.getParameter("password")
        if (old == null || new == null) return ErrorViews.badRequest("error.badrequest")
        // 열린 세션을 얻은 사람이 현재 비밀번호를 끝없이 추측하지 못하게 로그인과 같은 한도를 둔다. 확인하기 전에 예약하고 맞으면 지운다(보안 점검 M-4)
        // 횟수는 별도 트랜잭션으로 쓰므로 이 메서드는 필요한 곳에서만 트랜잭션을 연다. 전체를 묶으면 요청 하나가 DB 연결을 두 개 쥔다(A-756)
        val attemptKey = "password-change:u$userId"
        if (!attempts.reserve(attemptKey)) return transactions.execute { profileView(users.findById(userId).get(), "user.wrongPassword.tooMany") }!!.also { it.status = HttpStatus.TOO_MANY_REQUESTS }
        if (!account.isValidPassword(users.findById(userId).get(), old)) {
            attempts.settleFailure(attemptKey)
            return transactions.execute { profileView(users.findById(userId).get(), "user.wrongPassword.alert") }!!.also { it.status = HttpStatus.BAD_REQUEST }
        }
        attempts.clear(attemptKey)
        val refused = transactions.execute {
            val user = users.findById(userId).get()
            // usersec-F2: v1.6은 확인 입력을 서버에서 보지 않아 서로 다른 값으로도 비밀번호가 바뀌었다.
            val problem = if (PasswordConfirmation.mismatched(request)) PasswordConfirmation.MISMATCH_KEY
            // welcome-F3: 새 비밀번호도 정책(NIST SP 800-63B, A-465)을 지켜야 한다
            else dev.yona.domain.user.PasswordPolicy.check(new, user.loginId, user.email)?.messageKey
            if (problem == null) account.resetPassword(user, new)
            problem?.let { key -> profileView(user, key).also { it.status = HttpStatus.BAD_REQUEST } }
        }
        if (refused != null) return refused
        loginSession.end(request, response)
        return RedirectSupport.see(request, response, "/users/loginform", mapOf(RedirectSupport.WARNING to "user.loginWithNewPassword"))
    }

    @PostMapping("/user/resetVisitedList")
    @Transactional
    fun resetVisitedList(request: HttpServletRequest, response: HttpServletResponse): Any {
        currentUserProvider.get().user?.let { account.resetVisitedProjects(it) }
        return RedirectSupport.see(request, response, "/user/editform", mapOf(RedirectSupport.INFO to "userinfo.reset.visited.project.list.done"))
    }

    // --- 보조 이메일 ---

    @PostMapping("/user/email")
    fun addEmail(request: HttpServletRequest, response: HttpServletResponse): Any {
        val address = request.getParameter("email")
        // v1.6는 폼 오류를 먼저 보고(없음, 형식), 그 다음에 로그인 여부와 중복을 본다.
        val formError = when {
            address.isNullOrEmpty() -> "error.required"
            !dev.yona.domain.user.SignupService.isValidEmailFormat(address) -> "error.email"
            else -> null
        }
        if (formError != null) return RedirectSupport.see(request, response, "/user/editform", mapOf(RedirectSupport.WARNING to formError))
        val user = currentUserProvider.get().user ?: return ErrorViews.notFound().also { it.status = HttpStatus.FORBIDDEN }

        val denied = unlessTaken(user, address, { it }) { account.addEmail(users.findById(requireNotNull(user.id)).get(), address) }
        return RedirectSupport.see(
            request, response, "/user/editform",
            if (denied != null) mapOf(RedirectSupport.WARNING to messageText(denied)) else emptyMap()
        )
    }

    @DeleteMapping("/user/email/delete/{emailId}")
    @Transactional
    fun deleteEmail(@PathVariable emailId: Long, request: HttpServletRequest, response: HttpServletResponse): Any {
        val (_, email) = loadOwn(emailId, Operation.DELETE) ?: return forbiddenNotFound()
        account.deleteEmail(email.second)
        return RedirectSupport.see(request, response, "/user/editform")
    }

    @PutMapping("/user/email/setAsMain/{emailId}")
    @Transactional
    fun setAsMain(@PathVariable emailId: Long, request: HttpServletRequest, response: HttpServletResponse): Any {
        val (user, email) = loadOwn(emailId, Operation.UPDATE) ?: return forbiddenNotFound()
        // 인증하지 않은 주소를 대표로 올리면 SSO와 LDAP의 이메일 기준 연결이 남의 주소로 계정을 선점당한다. v1.6 화면은 인증된 이메일에만 버튼을 보였다(보안 점검 M-1)
        if (email.second.valid != true) return forbiddenNotFound()
        // 대표 이메일은 지금 로그인한 사용자의 것을 바꾼다. 권한 검사는 사이트 관리자에게 남의 이메일도 허용하므로, 주인이 아니면 남의 주소를 자기 대표로 가져오게 된다
        if (email.first.id != user.id) return forbiddenNotFound()
        val denied = account.setAsMainEmail(users.findById(requireNotNull(user.id)).get(), email.second)
        if (denied != null) return RedirectSupport.see(request, response, "/user/editform", mapOf(RedirectSupport.WARNING to denied))
        return RedirectSupport.see(request, response, "/user/editform")
    }

    @PostMapping("/user/email/sendValidationEmail/{emailId}")
    @Transactional
    fun sendValidation(@PathVariable emailId: Long, request: HttpServletRequest, response: HttpServletResponse): Any {
        val (_, email) = loadOwn(emailId, Operation.UPDATE) ?: return forbiddenNotFound()
        // 메일을 보낼 수 없는데 보냈다고 안내하지 않는다
        if (!mail.canSend) return RedirectSupport.see(request, response, "/user/editform", mapOf(RedirectSupport.WARNING to "user.email.cannotConfirm"))
        // 그 사이 다른 탭에서 확인했거나 지운 주소이면 보내지 않았으므로 화면만 새로 고친다
        if (!account.requestValidationEmail(email.second)) return RedirectSupport.see(request, response, "/user/editform")
        // user-F3: v1.6은 안내 문구를 한국어로 고정해 두어 다른 언어 설정에서도 한국어로 나왔다. 메시지 키를 넘겨 언어 설정대로 번역한다.
        return RedirectSupport.see(request, response, "/user/editform", mapOf(RedirectSupport.WARNING to "user.email.validationSent"))
    }

    /**
     * 확인 메일의 링크를 열면 무엇을 확인하는지 보이는 화면이다. 여기서는 아무것도 바꾸지 않는다(D-166). 메일을 검사하는 보안 장비가 받는 사람보다 먼저 링크를 여는 회사가 있어, v1.6처럼 여는
     * 것만으로 확인하면 주인이 모르는 사이에 남의 계정에 주소가 등록된다. 쓸 수 없는 링크이면 확인할 때와 같이 403이다.
     */
    @GetMapping("/user/email/confirm/{emailId}/{token}")
    fun confirmEmailForm(@PathVariable emailId: Long, @PathVariable token: String): ModelAndView {
        val pending = transactions.execute { emails.findById(emailId).orElse(null)?.let { account.pendingConfirmation(it, token) } } ?: return forbiddenNotFound()
        return ModelAndView("user/confirm-email").addObject("title", "user.email.confirm.title").addObject("pending", pending).addObject("confirmPath", "/user/email/confirm/$emailId/$token")
    }

    /** 확인 화면의 단추이다. 이메일을 확인하고 그 이메일의 사용자로 로그인시킨다. */
    @PostMapping("/user/email/confirm/{emailId}/{token}")
    @Transactional
    fun confirmEmail(@PathVariable emailId: Long, @PathVariable token: String, request: HttpServletRequest, response: HttpServletResponse): Any {
        val email = emails.findById(emailId).orElse(null) ?: return forbiddenNotFound()
        val user = email.user
        // 프로필에서 바꾼 이메일이면 확인한 뒤 대표 이메일로도 올린다(D-165)
        if (!account.confirmEmail(email, token)) return forbiddenNotFound()
        // 확인한 사람은 그 이메일의 사용자로 로그인된다 (v1.6 `addUserInfoToSession`).
        // 그 사용자가 2단계 인증을 켰을 때만 코드를 확인한 뒤에 로그인된다(X-2, D-69). 켜지 않았으면 v1.6 그대로이다
        // SSO 전용 모드에서 IdP를 거치지 않고 로그인할 수 있는 사람은 비상 로그인을 하는 사이트 관리자뿐이다(D-80 12번). 이메일 확인은 그대로 되고 로그인 화면으로 보낸다
        if (siteSettings.ssoOnly() && !accessControl.isSiteManager(user)) return RedirectSupport.see(request, response, "/users/loginform")
        if (user != null && twoFactorLogin.required(user, request)) {
            twoFactorLogin.begin(request, user, "email_link", false, "/user/editform")
            return RedirectSupport.see(request, response, dev.yona.security.TwoFactorLogin.CHALLENGE_PATH)
        }
        if (user != null && loginSession.start(request, response, user)) audit.loginSuccess(user, "email_link")
        return RedirectSupport.see(request, response, "/user/editform")
    }

    // --- 도우미 ---

    /** 로그인한 사용자와 그가 [operation]할 수 있는 보조 이메일을 찾는다. 로그인하지 않았거나 없으면 `null`이다. 권한이 없으면 오류 화면이다. */
    private fun loadOwn(emailId: Long, operation: Operation): Pair<User, Pair<User, dev.yona.domain.user.Email>>? {
        val current = currentUserProvider.get().user ?: return null
        val email = emails.findById(emailId).orElse(null) ?: return null
        val owner = email.user ?: return null
        if (!accessControl.isAllowed(current, owner.asResource(), operation)) throw dev.yona.web.error.ViewResultException(ErrorViews.forbidden("error.forbidden"))
        return current to (owner to email)
    }

    private fun forbiddenNotFound(): ModelAndView = ErrorViews.notFound().also { it.status = HttpStatus.FORBIDDEN }

    private fun profileView(user: User, warningKey: String?): ModelAndView {
        val view = tabView("user/edit", user, "profile")
        warningKey?.let { dev.yona.web.RedirectSupport.flashNow(mapOf(RedirectSupport.WARNING to it)) }
        return view
    }

    /** 구독한 프로젝트마다 이벤트 종류별 알림 스위치를 보여 주는 탭이다 (v1.6 `edit_notifications`). 읽기 권한을 잃은 프로젝트는 뺀다(A-673). */
    private fun notificationsView(user: User): ModelAndView {
        val settings = projectNotifications.byProject(user)
        val items = watches.findByUserIdAndResourceType(requireNotNull(user.id), ResourceType.PROJECT).mapNotNull { watch ->
            val project = watch.resourceId?.toLongOrNull()?.let { projects.findById(it).orElse(null) } ?: return@mapNotNull null
            if (!accessControl.isAllowed(user, project.asResource(), Operation.READ)) return@mapNotNull null
            val id = requireNotNull(project.id)
            NotificationSettingProject(id, project.owner.orEmpty(), project.name.orEmpty(), notiTypes.map { NotificationSettingRow(it.name, it.descrKey, projectNotifications.isEnabled(settings, id, it)) })
        }
        return tabView("user/edit-notifications", user, "notifications").addObject("notificationProjects", items)
    }

    private fun tabView(template: String, user: User, tabId: String): ModelAndView = ModelAndView(template)
        .addObject("title", user.loginId)
        .addObject("tabId", tabId)
        .addObject("account", AccountView(
            user.loginId.orEmpty(), HtmlSanitizer.sanitizeName(user.name), user.name.orEmpty(), user.email.orEmpty(),
            avatars.avatarUrl(user, 80), avatars.avatarUrl(user, 256)
        ))

    // --- 개인용 API 토큰(추가 개발 항목 X-5, `decisions.md` D-36) ---

    /**
     * 토큰을 만든다. 이름, 만료(`7`, `30`, `60`, `90`일, `none`, `custom`+`expiresDate`), 범위(`scopes`)를 받는다. 성공하면 새 토큰 값을 **이 응답에서 한 번만** 보여 준다.
     * 잘못된 입력은 400과 이유 메시지이다. `site_admin` 범위는 사이트 관리자만 고를 수 있다.
     */
    @PostMapping("/user/token")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @Transactional
    fun createToken(request: HttpServletRequest, response: HttpServletResponse): Any {
        val user = users.findById(requireNotNull(currentUserProvider.get().user?.id)).get()
        val scopes = try {
            request.getParameterValues("scopes").orEmpty().toList().let { dev.yona.domain.apitoken.ApiScopes.parse(it.joinToString(",")) }
        } catch (e: IllegalArgumentException) {
            return newTokenView(user, "apiToken.error.scope", submittedToken(request)).also { it.status = HttpStatus.BAD_REQUEST }
        }
        val expires = try {
            expiresOf(request.getParameter("expiration"), request.getParameter("expiresDate"))
        } catch (e: IllegalArgumentException) {
            return newTokenView(user, "apiToken.error.expires", submittedToken(request)).also { it.status = HttpStatus.BAD_REQUEST }
        }
        return when (val result = apiTokens.create(user, request.getParameter("name").orEmpty(), scopes, expires.value, accessControl.isSiteManager(user), properties.apiTokenMaxDays)) {
            is dev.yona.domain.apitoken.TokenCreation.Created -> newlyIssuedView(user, result.value, response)
            is dev.yona.domain.apitoken.TokenCreation.Rejected -> newTokenView(user, result.messageKey, submittedToken(request)).also { it.status = HttpStatus.BAD_REQUEST }
        }
    }

    /** 토큰의 이름과 범위를 저장하고 목록으로 돌아간다. 입력 오류는 편집 화면에 400으로 보인다. */
    @PostMapping("/user/token/{id}")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @Transactional
    fun updateToken(@PathVariable id: Long, request: HttpServletRequest, response: HttpServletResponse): Any {
        val user = users.findById(requireNotNull(currentUserProvider.get().user?.id)).get()
        val token = apiTokens.find(user, id) ?: return ErrorViews.notFound()
        val scopes = try {
            dev.yona.domain.apitoken.ApiScopes.parse(request.getParameterValues("scopes").orEmpty().joinToString(","))
        } catch (e: IllegalArgumentException) {
            return editTokenView(user, token, "apiToken.error.scope", submittedToken(request)).also { it.status = HttpStatus.BAD_REQUEST }
        }
        return when (val result = apiTokens.update(user, id, request.getParameter("name").orEmpty(), scopes, accessControl.isSiteManager(user))) {
            is dev.yona.domain.apitoken.TokenEdit.Done -> RedirectSupport.see(request, response, "/user/editform/token")
            is dev.yona.domain.apitoken.TokenEdit.Rejected -> editTokenView(user, token, result.messageKey, submittedToken(request)).also { it.status = HttpStatus.BAD_REQUEST }
            dev.yona.domain.apitoken.TokenEdit.NotFound -> ErrorViews.notFound()
        }
    }

    /** 토큰을 다시 만든다. 새 값을 목록 화면에 한 번만 보이고 옛 값은 즉시 무효이다. */
    @PostMapping("/user/token/{id}/regenerate")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @Transactional
    fun regenerateToken(@PathVariable id: Long, request: HttpServletRequest, response: HttpServletResponse): Any {
        val user = users.findById(requireNotNull(currentUserProvider.get().user?.id)).get()
        val token = apiTokens.find(user, id) ?: return ErrorViews.notFound()
        val expires = try {
            expiresOf(request.getParameter("expiration"), request.getParameter("expiresDate"))
        } catch (e: IllegalArgumentException) {
            return editTokenView(user, token, "apiToken.error.expires", submittedToken(request)).also { it.status = HttpStatus.BAD_REQUEST }
        }
        return when (val result = apiTokens.regenerate(user, id, expires.value, properties.apiTokenMaxDays, siteManager = accessControl.isSiteManager(user))) {
            is dev.yona.domain.apitoken.TokenCreation.Created -> newlyIssuedView(user, result.value, response)
            is dev.yona.domain.apitoken.TokenCreation.Rejected -> editTokenView(user, token, result.messageKey, submittedToken(request)).also { it.status = HttpStatus.BAD_REQUEST }
            null -> ErrorViews.notFound()
        }
    }

    /** 자기 토큰을 지우고 목록으로 돌아간다. 다른 사용자의 토큰이나 없는 토큰은 404이다. */
    @PostMapping("/user/token/{id}/delete")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @Transactional
    fun deleteToken(@PathVariable id: Long, request: HttpServletRequest, response: HttpServletResponse): Any {
        val user = users.findById(requireNotNull(currentUserProvider.get().user?.id)).get()
        if (!apiTokens.delete(user, id)) return ErrorViews.notFound()
        return RedirectSupport.see(request, response, "/user/editform/token")
    }

    /** 만료 선택을 시각으로 바꾼다. `none`은 만료 없음이고 `custom`은 그날 끝(23:59:59)이다. 모르는 값이나 날짜 형식 오류는 [IllegalArgumentException]이다. */
    private class Expiry(val value: java.util.Date?)

    private fun expiresOf(selection: String?, date: String?): Expiry = when (selection) {
        "7", "30", "60", "90" -> Expiry(java.util.Date(System.currentTimeMillis() + selection.toLong() * DAY_MILLIS))
        "none" -> Expiry(null)
        "custom" -> {
            val format = java.text.SimpleDateFormat("yyyy-MM-dd").apply { isLenient = false }
            val day = try { format.parse(date.orEmpty().trim()) } catch (e: java.text.ParseException) { throw IllegalArgumentException("date", e) }
            Expiry(java.util.Date(day.time + DAY_MILLIS - 1000))
        }
        else -> throw IllegalArgumentException("expiration")
    }

    /** 새 토큰의 원문이 든 목록 화면이다. 뒤로 가기로 다시 보이지 않게 브라우저가 저장하지 못하게 한다. */
    private fun newlyIssuedView(user: User, value: String, response: HttpServletResponse): ModelAndView =
        tokenView(user, value).also { response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, must-revalidate") }

    /** 토큰 목록 화면이다. [newToken]이 있으면 방금 만든 값을 한 번만 보인다. */
    private fun tokenView(user: User, newToken: String?): ModelAndView {
        val rows = apiTokens.list(user).map(::rowOf)
        return tabView("user/edit-token", user, "token")
            .addObject("tokens", rows)
            .addObject("newToken", newToken)
    }

    private fun rowOf(it: dev.yona.domain.apitoken.ApiToken) = TokenRow(
        requireNotNull(it.id), it.name.orEmpty(), it.tokenPrefix.orEmpty(), it.scopes.toList(),
        helper.dateString(it.createdDate), it.lastUsedDate?.let(helper::agoOrDateString), it.expiresDate?.let(helper::dateString),
        it.expiresDate != null && it.expiresDate!!.time <= System.currentTimeMillis(), it.isLegacy == true, it.isLegacy == true && it.scopes.isEmpty()
    )

    /** 토큰 편집 화면이다. [error]는 입력 오류의 메시지 키이다. */
    private fun editTokenView(user: User, token: dev.yona.domain.apitoken.ApiToken, error: String?, submitted: SubmittedToken? = null): ModelAndView = tabView("user/edit-token-edit", user, "token")
        .addObject("token", rowOf(token))
        .addObject("tokenScopes", if (submitted?.name != null) submitted.scopes else token.scopes.toList())
        .addObject("scopeOptions", (dev.yona.domain.apitoken.ApiScopes.selectable(accessControl.isSiteManager(user)) + token.scopes).distinct())
        .addObject("maxDays", properties.apiTokenMaxDays)
        .addObject("tokenError", error)
        .addObject("submitted", submitted)

    /** 토큰 폼이 제출한 값이다. 입력 오류로 폼을 다시 그릴 때 되돌려 준다. 다시 만들기 폼은 만료만 보내므로 [name]이 `null`이다. */
    data class SubmittedToken(val name: String?, val scopes: List<String>, val expiration: String?, val expiresDate: String?)

    private fun submittedToken(request: HttpServletRequest) = SubmittedToken(
        request.getParameter("name"), request.getParameterValues("scopes").orEmpty().toList(), request.getParameter("expiration"), request.getParameter("expiresDate")
    )

    /** 토큰 만들기 화면이다. [error]는 입력 오류의 메시지 키이고, [submitted]는 그때 되돌려 줄 값이다. */
    private fun newTokenView(user: User, error: String?, submitted: SubmittedToken? = null): ModelAndView = tabView("user/edit-token-new", user, "token")
        .addObject("scopeOptions", dev.yona.domain.apitoken.ApiScopes.selectable(accessControl.isSiteManager(user)))
        .addObject("maxDays", properties.apiTokenMaxDays)
        .addObject("tokenError", error)
        .addObject("submitted", submitted)


    /** 메시지 키를 보여 줄 문구로 바꾼다. v1.6의 이메일 추가는 중복 안내를 번역한 문구로 flash에 남긴다. */
    private fun messageText(key: String): String = flashTranslator.translate(mapOf(RedirectSupport.WARNING to key)).notices.first()

    private companion object {
        const val SUB_EMAIL_AVATAR_SIZE = 40
        const val DAY_MILLIS = 86_400_000L
    }
}
