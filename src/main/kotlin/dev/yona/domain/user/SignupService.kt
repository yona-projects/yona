package dev.yona.domain.user

import dev.yona.util.LegacyText
import dev.yona.config.YonaProperties
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.notification.UserVerificationRequestedEvent
import dev.yona.domain.project.OrganizationRepository
import dev.yona.util.HtmlSanitizer
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import java.util.UUID

/**
 * 가입 신청 폼의 입력값이다. v1.6은 요청을 `User` 전체에 묶어 `state`, `isGuest`, `token` 같은 항목도 정할 수 있었다.
 * v2는 폼이 보내는 항목만 받는다([decisions.md] A-24).
 */
data class SignupForm(val loginId: String?, val name: String?, val email: String?, val password: String?)

/**
 * 가입과 이메일 인증이다. v1.6 `UserApp.newUser`, `validate`, `createNewUser`, `verifyUser`,
 * `models.UserVerification`에 해당한다.
 */
@Service
@Transactional
class SignupService(
    private val users: UserRepository,
    private val emails: EmailRepository,
    private val verifications: UserVerificationRepository,
    private val organizations: OrganizationRepository,
    private val properties: YonaProperties,
    private val events: ApplicationEventPublisher,
    private val audit: dev.yona.domain.audit.AuditRecorder,
    private val passwords: dev.yona.security.UserPasswordService
) {

    /** 가입 입력이 올바르지 않으면 `true`이다. v1.6처럼 어느 항목이 틀렸는지는 화면에 알리지 않는다. */
    @Transactional(readOnly = true)
    fun hasErrors(form: SignupForm): Boolean {
        val loginId = form.loginId
        // 입력 묶기 단계: 로그인 ID는 필수이고 형식과 예약어를 지켜야 하며, 이메일은 있으면 형식이 맞아야 한다.
        if (loginId.isNullOrEmpty() || !LoginIdRules.isValidFormat(loginId) || LoginIdRules.isReserved(loginId)) return true
        val email = form.email
        // v1.6은 길이를 확인하지 않아 열보다 긴 값이면 저장에서 500이었다. 이름은 저장할 때 정화하며 길어질 수 있어 저장할 값으로 본다
        if (HtmlSanitizer.sanitizeName(form.name).length > MAX_LENGTH || (email?.length ?: 0) > MAX_LENGTH) return true
        if (!email.isNullOrEmpty() && !isValidEmailFormat(email)) return true

        // 폼 검증 단계
        if (LegacyText.trim(loginId).isEmpty() || loginId.contains(" ")) return true
        if (LegacyText.trim(form.password.orEmpty()).isEmpty()) return true
        if (users.existsByLoginIdIgnoreCase(loginId) || organizations.existsByNameIgnoreCase(loginId)) return true
        if (email != null && isEmailExist(email)) return true
        return false
    }

    /** 이메일을 이미 쓰고 있으면 `true`이다. 사용자의 대표 이메일이거나 인증을 마친 보조 이메일이 대상이다 (v1.6 `User.isEmailExist`). */
    @Transactional(readOnly = true)
    fun isEmailExist(email: String): Boolean = users.existsByEmailIgnoreCase(email) || emails.existsByEmailIgnoreCaseAndValid(email, true)

    /** 로그인 ID나 조직 이름으로 이미 쓰고 있으면 `true`이다 (v1.6 `UserApp.isUsed`). */
    @Transactional(readOnly = true)
    fun isLoginIdUsed(name: String): Boolean = users.existsByLoginIdIgnoreCase(name) || organizations.existsByNameIgnoreCase(name)

    /** 허용된 이메일 도메인이면 `true`이다. 설정이 비어 있으면 모두 허용한다 (v1.6 `NotificationMail.isAllowedEmailDomains`). */
    fun isAllowedEmailDomain(email: String?): Boolean {
        val configured = properties.allowedSendingMailDomains
        if (configured.isBlank()) return true
        val domain = email?.substringAfterLast('@', "")?.takeIf { it.isNotEmpty() } ?: return false
        return configured.split(",").map { it.lowercase().trim() }.contains(domain.lowercase())
    }

    /**
     * 이메일의 앞부분 같은 후보로 쓸 수 있는 로그인 ID를 만든다 (v1.6 `generateLoginId`). 겹치면 `-yona`를 붙이고, 또 겹치면 숫자를
     * 이어 붙인다. v1.6 `newLoginIdWithoutDup`은 번호를 바꾸는 것이 아니라 앞 후보 뒤에 이어 붙여(`dup2`, `dup23`, `dup234`) 후보가 길어졌다. 매번 원래 후보에 번호를 붙인다(`dup2`, `dup3`, `dup4`, R-59-5).
     */
    @Transactional(readOnly = true)
    fun generateLoginId(candidate: String): String {
        if (isFree(candidate)) return candidate
        if (isFree("$candidate-yona")) return "$candidate-yona"
        var number = 2
        while (true) {
            val suggestion = "$candidate$number"
            if (isFree(suggestion)) return suggestion
            number++
        }
    }

    /**
     * 로그인 ID로 쓸 수 있으면 `true`이다. 사용자 로그인 ID뿐 아니라 조직 이름과도 겹치지 않아야 하고 예약어가 아니어야 한다. 겹침은 가입 폼처럼 대소문자를 구별하지 않는다.
     * v1.6의 가입 폼과 `isUsed`는 조직 이름과 겹치는 ID를 거부했지만 소셜 로그인의 `newLoginIdWithoutDup`은 사용자만 확인해
     * 조직 페이지가 가려지거나 유니크 제약 위반(500)이 났다. 소셜, SSO, LDAP 신규 생성이 모두 이 메서드를 쓰므로 여기서 함께 막는다.
     */
    private fun isFree(loginId: String): Boolean =
        !LoginIdRules.isReserved(loginId) && !isLoginIdUsed(loginId)

    /** 관리자 승인제이면 `true`이다 (`signup.require.admin.confirm`). */
    fun requiresAdminConfirm(): Boolean = properties.signup.required()

    /** 이메일 인증을 쓰면 `true`이다 (`application.use.email.verification`). */
    fun usesEmailVerification(): Boolean = properties.useEmailVerification

    /**
     * 사용자를 만든다. 승인제이거나 이메일 인증을 쓰면 잠긴 상태로, 아니면 활성 상태로 만든다. 같은 주소의 인증 전 보조 이메일은 지우고,
     * 이메일 인증을 쓰면 인증 정보를 만들어 인증 메일 요청을 알린다.
     */
    fun create(form: SignupForm): User {
        val credentials = passwords.newCredentials(requireNotNull(form.password))
        val user = users.save(
            User(
                loginId = form.loginId, name = HtmlSanitizer.sanitizeName(form.name), email = form.email,
                passwordSalt = credentials.salt, password = credentials.hash,
                state = if (requiresAdminConfirm() || usesEmailVerification()) UserState.LOCKED else UserState.ACTIVE,
                createdDate = Date()
            )
        )
        form.email?.let { address -> emails.findByEmailIgnoreCaseAndValid(address, false).forEach { emails.delete(it) } }
        audit.record(dev.yona.domain.audit.auditUser("account.signup", user, mapOf("state" to user.state?.name)))
        if (usesEmailVerification()) {
            val verification = newVerification(user)
            events.publishEvent(UserVerificationRequestedEvent(user, verification))
        }
        return user
    }

    /** 인증 정보를 만든다. 코드는 무작위 UUID이다 (v1.6 `UserVerification.newVerification`). */
    fun newVerification(user: User): UserVerification = verifications.save(
        UserVerification(user = user, loginId = user.loginId, verificationCode = UUID.randomUUID().toString(), timestamp = System.currentTimeMillis())
    )

    /**
     * 인증 링크를 처리한다. 코드가 맞고 만든 지 하루가 지나지 않았으면 사용자를 활성화하고 인증 정보를 지운다(가입 승인제이면 활성화하지 않는다).
     * 하루가 지난 인증 정보는 지운다. 삭제된 계정과, 가입한 뒤 관리자가 상태를 바꾼 적이 있는데 활성이 아닌 계정은 되살리지 않는다. v1.6은 상태를 보지 않아 관리자가 잠그거나
     * 지운 계정이 남은 링크로 풀렸다.
     *
     * @return 인증된 로그인 ID. 올바르지 않으면 `null`
     */
    fun verify(loginId: String, code: String): String? {
        val verification = verifications.findFirstByLoginIdAndVerificationCode(loginId, code) ?: return null
        val timestamp = verification.timestamp ?: return null
        if (timestamp + ONE_DAY_MILLIS <= System.currentTimeMillis()) {
            verifications.delete(verification)
            return null
        }
        val user = users.findByLoginId(loginId) ?: return null
        if (user.state == UserState.DELETED || (user.state != UserState.ACTIVE && user.lastStateModifiedDate != null)) {
            verifications.delete(verification)
            return null
        }
        // 가입 승인제를 함께 켠 사이트에서는 이메일 인증이 관리자의 승인을 대신하지 않는다. 인증 정보만 소비하고 상태는 그대로 둔다.
        // v1.6은 승인 여부와 무관하게 활성화해 승인 대기 사용자가 스스로 풀었다(보안 점검 M-6)
        if (!requiresAdminConfirm()) {
            user.state = UserState.ACTIVE
            users.save(user)
        }
        verifications.delete(verification)
        return loginId
    }

    companion object {
        private const val ONE_DAY_MILLIS = 60L * 60 * 24 * 1000

        /** 이름과 이메일 열의 길이이다. */
        const val MAX_LENGTH = 255

        /**
         * 외부 로그인 제공자나 디렉터리가 준 이름을 저장할 값으로 바꾼다. [HtmlSanitizer.sanitizeName]으로 정화하고 열보다 길면 자른다. 사용자가 그 자리에서 고칠 수 없는 값이라 거절하지 않는다.
         * 두 코드 단위로 된 글자(이모지 등)의 반쪽은 남기지 않는다.
         */
        fun fitName(name: String?): String {
            val clean = HtmlSanitizer.sanitizeName(name)
            return if (clean.length <= MAX_LENGTH) clean else clean.take(MAX_LENGTH).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it }
        }

        /** 이메일 형식이 Play `@Constraints.Email`과 같으면 `true`이다. */
        fun isValidEmailFormat(email: String): Boolean = EMAIL_PATTERN.matches(email)

        /** Play `@Constraints.Email`와 같은 정규식이다. */
        private val EMAIL_PATTERN = Regex("\\b[a-zA-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*\\b")
    }
}
