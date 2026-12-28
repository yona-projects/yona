package dev.yona.domain.user

import java.time.Instant
import dev.yona.domain.audit.AuditEvent
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.misc.AttachmentRepository
import dev.yona.domain.misc.AttachmentService
import dev.yona.domain.notification.EmailValidationRequestedEvent
import dev.yona.domain.project.RecentProjectRepository
import dev.yona.util.HtmlSanitizer
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom

/**
 * 계정 설정이다. v1.6 `UserApp`의 `editUserInfo`, `resetUserPassword`, `resetUserVisitedList`, 토큰, 보조 이메일 관리에 해당한다.
 *
 * 거부 이유는 사용자에게 보여 줄 메시지 키(`String`)로 돌려주고, 성공이면 `null`이다.
 */
@Service
@Transactional
class AccountService(
    private val users: UserRepository,
    private val emails: EmailRepository,
    private val attachmentRepository: AttachmentRepository,
    private val attachments: AttachmentService,
    private val recentProjects: RecentProjectRepository,
    private val signup: SignupService,
    private val events: ApplicationEventPublisher,
    private val audit: dev.yona.domain.audit.AuditRecorder,
    private val passwords: dev.yona.security.UserPasswordService,
    private val credentials: UserCredentialRepository,
    private val mail: dev.yona.domain.notification.MailTransport,
    private val entityManager: jakarta.persistence.EntityManager
) {

    private val random = SecureRandom()

    /**
     * 사용자의 행을 잠그고 지금 값으로 다시 읽는다. 같은 사용자의 이메일을 바꾸는 요청(저장 단추나 메일의 링크를 두 번 누른 때 등)을 하나씩 처리하기 위한 것이다.
     * 잠금을 기다리는 사이에 앞 요청이 바꿨을 수 있으므로 읽어 둔 값을 믿지 않는다.
     */
    private fun locked(user: User): User = requireNotNull(users.lockById(requireNotNull(user.id))).also { entityManager.refresh(it) }

    /** [email]의 주인을 잠그고 행을 지금 값으로 다시 읽는다. 앞 요청이 이미 지웠으면 `null`이다. */
    private fun locked(email: Email): Email? {
        email.user?.id?.let { users.lockById(it) }
        // 다른 사용자가 같은 주소를 차지하며 지울 수도 있으므로 행도 잠근다
        return emails.lockById(requireNotNull(email.id))?.also { entityManager.refresh(it) }
    }

    // --- 프로필 ---

    /**
     * 프로필을 저장한 결과이다.
     *
     * @property denied 거부했으면 안내 문구의 키이다. 이때 이름, 아바타, 대표 이메일은 저장하지 않는다
     * @property confirmationSent 새 이메일로 확인 메일을 보냈으면 `true`이다. 대표 이메일은 그 메일의 링크를 연 뒤에 바뀐다
     */
    data class ProfileUpdate(val denied: String? = null, val confirmationSent: Boolean = false)

    /**
     * 이름과 이메일, 아바타를 저장한다. 이메일이 비었거나 형식이 틀리거나 열보다 길면 `user.wrongEmail.alert`, 바꾸는 이메일이 이미 쓰이고 있으면
     * `user.email.duplicate`로 거부한다.
     *
     * **새 이메일은 바로 대표 이메일이 되지 않는다**(D-165). 인증 전 보조 이메일로 두고 확인 메일을 보내며, 링크를 열어 확인하면 대표 이메일이 된다([confirmEmail]). SSO와 LDAP은 대표 이메일이 같은
     * 계정에 연결하고 커밋 서명도 대표 이메일을 믿으므로, 확인하지 않은 주소를 받으면 남의 회사 이메일을 먼저 적어 그 사람의 첫 로그인을 자기 계정으로 끌어올 수 있다. v1.6은 바로 바꿨다.
     * 이미 인증한 자기 보조 이메일, 연결된 SSO가 확인한 주소, 대소문자만 다른 주소는 확인할 것이 없으므로 바로 바꾼다.
     * 메일을 보낼 수 없는 사이트에서는 확인할 방법이 없으므로 `user.email.cannotConfirm`으로 거부한다.
     *
     * 아바타는 [avatarId]의 첨부가 이미지일 때만 바꾼다. 이전 아바타는 지운다. 이미지가 1MB를 넘으면 `user.avatar.fileSizeAlert`,
     * 본인이 올린 첨부가 아니면 `user.avatar.uploadError`로 거부하고 이름과 이메일도 저장하지 않는다. v1.6은 크기 초과를 폼 오류로만 기록하고
     * 그대로 옮겼으며 첨부의 소유자도 검사하지 않아 남이 올린 첨부도 옮겼다(R-21).
     */
    fun updateProfile(owner: User, name: String?, email: String?, avatarId: String?): ProfileUpdate {
        if (email.isNullOrEmpty() || email.length > SignupService.MAX_LENGTH || !SignupService.isValidEmailFormat(email)) return ProfileUpdate("user.wrongEmail.alert")
        val user = locked(owner)
        val sameMailbox = email.equals(user.email, ignoreCase = true)
        val mine = if (sameMailbox) null else subEmails(user).firstOrNull { email.equals(it.email, ignoreCase = true) }
        if (!sameMailbox && (isMainOfOther(user, email) || mine?.valid != true && signup.isEmailExist(email))) return ProfileUpdate("user.email.duplicate")
        if (!sameMailbox && mine?.valid != true && !isVerifiedByProvider(user, email) && !mail.canSend) return ProfileUpdate("user.email.cannotConfirm")

        val avatar = avatarId?.toLongOrNull()?.let { attachmentRepository.findById(it).orElse(null) }
            ?.takeIf { it.mimeType?.substringBefore('/')?.lowercase() == "image" }
        if (avatar != null) {
            if ((avatar.size ?: 0) > AVATAR_FILE_LIMIT_SIZE) return ProfileUpdate("user.avatar.fileSizeAlert")
            if (!user.loginId.equals(avatar.ownerLoginId, ignoreCase = true)) return ProfileUpdate("user.avatar.uploadError")
        }

        // 이메일을 먼저 바꾼다. 그 사이 다른 사용자가 같은 주소를 차지했으면 이름과 아바타도 저장하지 않는다
        val update = if (sameMailbox) ProfileUpdate() else changeMainEmail(user, email, mine)
        if (update.denied != null) return update
        val before = mapOf("name" to user.name, "email" to user.email)
        if (sameMailbox) user.email = email
        user.name = HtmlSanitizer.sanitizeName(name)

        if (avatar != null) {
            attachments.deleteAll(ResourceType.USER_AVATAR, requireNotNull(user.id))
            attachments.moveTo(avatar, ResourceType.USER_AVATAR, requireNotNull(user.id))
        }

        users.save(user)
        // 바뀐 것만 남긴다(이름과 이메일의 전후). 바뀐 것이 없으면 남기지 않는다
        val changes = linkedMapOf<String, Any?>()
        if (before["name"] != user.name) changes["name"] = mapOf("from" to before["name"], "to" to user.name)
        if (before["email"] != user.email) changes["email"] = mapOf("from" to before["email"], "to" to user.email)
        if (changes.isNotEmpty()) audit.record(dev.yona.domain.audit.auditUser("account.profile_changed", user, changes))
        return update
    }

    /** 대표 이메일을 [address]로 바꾼다. 이미 확인한 주소이면 바로 바꾸고, 아니면 확인 메일을 보낸다. [mine]은 같은 주소의 자기 보조 이메일이다. */
    private fun changeMainEmail(user: User, address: String, mine: Email?): ProfileUpdate {
        if (mine == null) addEmail(user, address)?.let { return ProfileUpdate(it) }
        val email = mine ?: emails.findByEmailIgnoreCaseAndValid(address, false).single { it.user?.id == user.id }
        if (email.valid == true || isVerifiedByProvider(user, address)) {
            return ProfileUpdate(setAsMainEmail(user, email))
        }
        forgetPendingMain(user, except = email)
        requestValidationEmail(email, main = true)
        return ProfileUpdate(confirmationSent = true)
    }

    /** [address]를 다른 사용자가 대표 이메일이나 보조 이메일(인증 전이어도)로 쓰고 있으면 `true`이다. */
    @Transactional(readOnly = true)
    fun isTaken(user: User, address: String): Boolean =
        isMainOfOther(user, address) || emails.existsByEmailIgnoreCaseAndUserIdNot(address, requireNotNull(user.id))

    /** 다른 사용자가 [address]를 대표 이메일로 쓰고 있으면 `true`이다. 둘이 되면 이메일로 사용자를 찾는 곳이 모두 실패한다. */
    private fun isMainOfOther(user: User, address: String): Boolean = users.existsByEmailIgnoreCaseAndIdNot(address, requireNotNull(user.id))

    // --- 비밀번호 ---

    /** 현재 비밀번호가 맞으면 `true`이다. */
    @Transactional(readOnly = true)
    fun isValidPassword(user: User, password: String): Boolean {
        // v1.6 `hashedPassword`처럼 솔트가 없으면 예외이고, 저장된 해시가 없으면 틀린 것으로 본다
        requireNotNull(user.passwordSalt)
        return user.password != null && passwords.matches(user, password)
    }

    /** 비밀번호를 바꾼다. 소금은 그대로 쓴다. 감사 로그에는 바꾼 일만 남기고 값과 해시는 남기지 않는다. */
    fun resetPassword(user: User, newPassword: String) {
        passwords.set(user, newPassword)
        users.save(user)
        audit.record(dev.yona.domain.audit.auditUser("account.password_changed", user, mapOf("via" to "settings")))
    }

    // --- 방문 기록 ---

    /** 최근 방문한 프로젝트 기록을 모두 지운다. */
    fun resetVisitedProjects(user: User) {
        user.id?.let { recentProjects.deleteByUserId(it) }
    }

    // --- 보조 이메일 ---

    /** 사용자의 보조 이메일이다. 입력 순서(번호 순)이다. */
    @Transactional(readOnly = true)
    fun subEmails(user: User): List<Email> = emails.findByUserIdOrderById(requireNotNull(user.id))

    /**
     * 보조 이메일을 인증 전 상태로 추가한다. 형식이 틀리거나 열보다 길면 `error.email`, 비었으면 `error.required`, 이미 쓰이고 있거나
     * 본인의 보조 이메일이면(대소문자 무시) `user.email.duplicate`이다. 다른 사용자가 추가만 하고 인증하지 않은 행은 지운다. 가입과 프로필 저장도 그렇게 한다. 그대로 두면
     * 유일 제약(`email`, `valid`)에 걸려 주소의 실제 주인이 추가할 수 없다.
     */
    fun addEmail(user: User, address: String?): String? {
        if (address.isNullOrEmpty()) return "error.required"
        if (address.length > SignupService.MAX_LENGTH || !SignupService.isValidEmailFormat(address)) return "error.email"
        locked(user)
        val mine = emails.findByUserIdOrderById(requireNotNull(user.id)).any { address.equals(it.email, ignoreCase = true) }
        if (signup.isEmailExist(address) || mine) return "user.email.duplicate"
        emails.deleteUnverified(address)
        emails.save(Email(user = user, email = address, valid = false))
        audit.record(dev.yona.domain.audit.auditUser("account.email_added", user).copy(targetLabel = address))
        return null
    }

    /** 보조 이메일을 지운다. 이미 지워졌으면 할 일이 없다. */
    fun deleteEmail(target: Email) {
        val email = locked(target) ?: return
        emails.delete(email)
        audit.record(AuditEvent("account.email_deleted", targetType = "user", targetId = email.user?.id?.toString(), targetLabel = email.email))
    }

    /**
     * 확인용 숫자 50자 토큰을 만들어 저장하고 확인 메일 요청을 알린다. 앞 10자리는 발급 시각(에폭 초)이고 뒤 40자리는 난수이다.
     * 이메일 표에는 발급 시각을 둘 열이 없으므로(v1.6 표와 같아야 한다) 토큰 안에 담아 만료를 가린다(보안 점검 M-2, `decisions.md` A-664).
     * [main]이면 링크에서 확인한 뒤 대표 이메일로도 올린다. 이 뜻도 저장할 열이 없으므로 발급 시각에 [MAIN_MARK]를 더해 토큰에 담는다. 그래서 확인 메일을 다시 보내도 이어진다.
     *
     * @return 메일을 요청했으면 `true`. 이미 확인했거나 지워진 이메일이면 보내지 않고 `false`이다
     */
    fun requestValidationEmail(target: Email, main: Boolean = false): Boolean {
        // 그 사이 확인되었거나 지워졌으면 보내지 않는다. 읽어 둔 값을 그대로 저장하면 방금 확인한 주소를 인증 전으로 되돌린다
        val email = locked(target)?.takeIf { it.valid != true } ?: return false
        val thenMain = main || isForMain(email.token)
        val issued = (Instant.now().epochSecond + if (thenMain) MAIN_MARK else 0).toString().padStart(TOKEN_TIME_DIGITS, '0')
        email.token = issued + (1..VALIDATION_TOKEN_LENGTH - TOKEN_TIME_DIGITS).map { ('0' + random.nextInt(DIGITS)) }.joinToString("")
        emails.save(email)
        events.publishEvent(EmailValidationRequestedEvent(email, "/user/email/confirm/${email.id}/${email.token}", thenMain))
        return true
    }

    /**
     * 대표 이메일로 올리려고 보낸 확인 링크의 토큰이면 `true`이다. v1.6의 토큰은 같은 길이의 난수라 앞자리가 우연히 [MAIN_MARK]보다 클 수 있다. 표시를 뺀 값이 이 표시를 쓰기 시작한 뒤의
     * 시각일 때만 받는다.
     */
    private fun isForMain(token: String?): Boolean {
        if (token?.length != VALIDATION_TOKEN_LENGTH) return false
        val issued = (token.take(TOKEN_TIME_DIGITS).toLongOrNull() ?: return false) - MAIN_MARK
        return issued in MAIN_MARK_SINCE..Instant.now().epochSecond + CLOCK_SKEW.seconds
    }

    /** 대표 이메일로 올리려고 앞서 보낸 다른 링크를 쓸 수 없게 한다. 잘못 적은 주소의 주인이 나중에 열어도 새 대표 이메일을 덮어쓰지 않는다. */
    private fun forgetPendingMain(user: User, except: Email?) =
        subEmails(user).filter { it.id != except?.id && it.valid != true && isForMain(it.token) }.forEach { it.token = null; emails.save(it) }

    /**
     * 아직 쓸 수 있는 확인 링크가 하려는 일이다. 아무것도 바꾸지 않는다.
     *
     * @property toMain 확인하면 대표 이메일로도 올린다. 그 사이 다른 사용자가 대표 이메일로 쓰게 된 주소이면 보조 이메일로만 두므로 `false`이다
     */
    data class PendingConfirmation(val address: String, val loginId: String, val toMain: Boolean)

    /** [email]의 확인 링크를 열었을 때 화면에 보일 내용이다. [confirmEmail]이 거부할 링크이면 `null`이다. */
    @Transactional(readOnly = true)
    fun pendingConfirmation(email: Email, token: String): PendingConfirmation? =
        if (isUsable(email, token)) PendingConfirmation(requireNotNull(email.email), email.user?.loginId.orEmpty(), isForMain(token) && email.user?.let { !isMainOfOther(it, requireNotNull(email.email)) } == true) else null

    private fun isUsable(email: Email, token: String): Boolean =
        email.token == token && email.valid != true && isFresh(token) && !emails.existsByEmailIgnoreCaseAndValid(requireNotNull(email.email), true)

    /**
     * 토큰이 맞으면 보조 이메일을 인증 상태로 바꾸고 같은 주소의 다른 인증 전 행을 지운다. 틀리거나, 이미 인증되었거나(다른 사용자가 인증한 주소도 그렇다), 발급한 지
     * [TOKEN_VALID]가 지났으면 `false`이다. 대표 이메일로 올리려고 보낸 링크([requestValidationEmail])이면 대표 이메일로도 올린다. 그 사이 다른 사용자가 같은 주소를 대표 이메일로 쓰게 되었으면 보조 이메일로만 둔다. v1.6은 사용한 뒤에도, 시간이 지나도 같은 링크가 계속 유효했다(보안 점검 M-2).
     */
    fun confirmEmail(target: Email, token: String): Boolean {
        val email = locked(target) ?: return false
        if (!isUsable(email, token)) return false
        email.valid = true
        emails.save(email)
        emails.deleteUnverified(requireNotNull(email.email))
        audit.record(AuditEvent("account.email_confirmed", targetType = "user", targetId = email.user?.id?.toString(), targetLabel = email.email))
        val user = email.user
        if (isForMain(token) && user != null) setAsMainEmail(user, email)
        return true
    }

    /** 토큰 앞의 발급 시각이 [TOKEN_VALID] 안이고 미래가 아닌지이다. 형식이 다른 옛 토큰은 만료로 본다. */
    private fun isFresh(token: String): Boolean {
        if (token.length != VALIDATION_TOKEN_LENGTH) return false
        val issued = token.take(TOKEN_TIME_DIGITS).toLongOrNull() ?: return false
        val age = Instant.now().epochSecond - if (isForMain(token)) issued - MAIN_MARK else issued
        return age in -CLOCK_SKEW.seconds..TOKEN_VALID.seconds
    }

    /**
     * 보조 이메일을 대표 이메일로 바꾼다. 인증된 주소만 올릴 수 있고 이는 부르는 쪽이 확인한다(보안 점검 M-1). 다른 사용자가 대표 이메일로 쓰는 주소이면 바꾸지 않고
     * `user.email.duplicate`를 돌려준다. 앞 요청이 이미 바꿨으면 할 일이 없다.
     * 이전 대표 이메일은 보조 이메일이 된다. 대표 이메일은 확인하지 않은 것일 수 있으므로(가입 때 적은 주소 등) SSO나 소셜 로그인이 확인한 주소일 때만 인증된 것으로 두고,
     * 아니면 인증 전으로 두어 확인 메일을 거치게 한다. v1.6은 언제나 인증된 것으로 넣어 남의 주소를 확인 없이 차지할 수 있었다.
     */
    fun setAsMainEmail(owner: User, target: Email): String? {
        val user = locked(owner)
        val email = locked(target) ?: return null
        if (isMainOfOther(user, requireNotNull(email.email))) return "user.email.duplicate"
        forgetPendingMain(user, except = email)
        val oldMain = user.email
        user.email = email.email
        emails.delete(email)
        emails.flush()
        users.save(user)
        keepAsSubEmail(user, oldMain)
        audit.record(dev.yona.domain.audit.auditUser("account.email_main_changed", user, mapOf("from" to oldMain, "to" to user.email)))
        return null
    }

    /**
     * 이전 대표 이메일 [address]를 보조 이메일로 남긴다. 이메일이 없던 계정(이메일이 없는 LDAP 사용자)이면 남길 것이 없다. `(email, valid)`가 유일해야 하므로, 다른 사용자가 이미 인증한
     * 주소는 인증 전으로 두고, 다른 사용자가 추가만 하고 인증하지 않은 행은 [addEmail]과 같이 지운다.
     */
    private fun keepAsSubEmail(user: User, address: String?) {
        if (address.isNullOrBlank()) return
        val verified = isVerifiedByProvider(user, address) && !emails.existsByEmailIgnoreCaseAndValid(address, true)
        if (!verified) emails.deleteUnverified(address)
        emails.save(Email(user = user, email = address, valid = verified))
    }

    /** 연결된 SSO나 소셜 로그인 제공자가 [address]를 이 사용자의 것으로 확인했으면 `true`이다. */
    private fun isVerifiedByProvider(user: User, address: String?): Boolean =
        address != null && credentials.findByUserId(requireNotNull(user.id)).any { it.active == true && it.emailValidated == true && address.equals(it.email, ignoreCase = true) }

    private companion object {
        /** 아바타로 쓸 수 있는 이미지의 최대 크기(바이트)이다. v1.6 `UserApp.AVATAR_FILE_LIMIT_SIZE`는 `1024*1000*1`이라 1MB가 아니라 1,024,000바이트이다. */
        const val AVATAR_FILE_LIMIT_SIZE = 1_024_000L
        const val VALIDATION_TOKEN_LENGTH = 50
        const val TOKEN_TIME_DIGITS = 10
        /** 대표 이메일로 올릴 링크임을 나타내려고 발급 시각에 더하는 값이다. 지금 시각(에폭 초)은 2128년까지 이보다 작다. */
        const val MAIN_MARK = 5_000_000_000L
        /** [MAIN_MARK]를 쓰기 시작한 때(2026-12-01)이다. */
        const val MAIN_MARK_SINCE = 1_796_083_200L
        /** 확인 링크의 유효 시간이다. */
        val TOKEN_VALID: java.time.Duration = java.time.Duration.ofHours(24)
        val CLOCK_SKEW: java.time.Duration = java.time.Duration.ofMinutes(5)
        const val DIGITS = 10
    }
}
