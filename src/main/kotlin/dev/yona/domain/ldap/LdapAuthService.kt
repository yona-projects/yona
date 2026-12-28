package dev.yona.domain.ldap

import dev.yona.config.YonaProperties
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.LoginIdRules
import dev.yona.domain.user.SignupForm
import dev.yona.domain.user.SignupService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserLookup
import dev.yona.domain.user.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import javax.naming.AuthenticationException
import javax.naming.CommunicationException
import javax.naming.NamingException

/**
 * LDAP 인증의 결과이다.
 *
 * @property user 인증된 로컬 사용자. 실패하거나 가입 승인 대기이면 `null`. 잠기거나 삭제된 계정일 수 있으므로 부르는 쪽이 상태를 확인한다
 * @property flash 다음 화면에 한 번만 보일 안내(키: `warning`, `info`, 값: 메시지 키)
 */
data class LdapAuthResult(val user: User? = null, val flash: Map<String, String> = emptyMap())

/**
 * LDAP으로 인증하고 결과를 로컬 사용자와 맞춘다. v1.6 `UserApp.authenticateWithLdap`, `createNewUser(String, LdapUser)`,
 * `createUserDelegate`(`app/controllers/UserApp.java:1156-1200`, `454-475`)와 `LdapService.guessedUser`에 해당한다.
 *
 * 로컬 사용자는 앞서 남긴 연결(LDAP 로그인 ID와 이메일)로 먼저 찾고, 없으면 이메일로, 그것도 없으면 이메일 없이 남긴 연결로 찾는다. 있으면 이름과 영문 이름을 LDAP 값으로 고친다. 로컬 비밀번호는 바꾸지 않는다(R-60-8).
 * 없으면 입력한 비밀번호로 새로 만든다. 서버에 연결하지 못했을 때만 `fallbackToLocalLogin`이 켜져 있으면 로컬 비밀번호로 다시 시도한다(A-665).
 *
 * LDAP 서버와 통신하는 동안에는 트랜잭션을 열지 않는다. 열어 두면 서버가 응답하지 않을 때 로그인 요청마다 데이터베이스 연결을 쥐고 기다려 연결 풀이 바닥난다. 로컬 사용자를 읽고 쓰는
 * 부분만 짧은 트랜잭션으로 묶는다. 이 클래스를 부르는 쪽도 바깥 트랜잭션을 열지 않아야 한다.
 */
@Service
class LdapAuthService(
    private val directory: LdapDirectory,
    private val users: UserRepository,
    private val lookup: UserLookup,
    private val signup: SignupService,
    private val properties: YonaProperties,
    private val settings: LdapSettingsService,
    private val passwords: dev.yona.security.UserPasswordService,
    private val credentials: dev.yona.domain.user.UserCredentialRepository,
    private val linkedAccounts: dev.yona.domain.user.LinkedAccountRepository,
    transactionManager: PlatformTransactionManager
) {

    private val transactions = TransactionTemplate(transactionManager)

    private val log = LoggerFactory.getLogger(javaClass)
    private val config get() = settings.effective()

    /** LDAP으로 로그인할 수 있도록 설정되어 있으면 `true`이다 (v1.6 `LdapService.useLdap`). */
    val enabled: Boolean get() = config.enabled

    /**
     * @param loginIdOrEmail 사용자가 입력한 로그인 ID 또는 이메일
     * @param password 입력한 평문 비밀번호
     * 인증은 됐지만 LDAP에서 사용자를 찾지 못했거나, 로그인 ID를 만들어야 하는데 이메일도 없으면 로그인 실패(`user.login.invalid` 안내)로 답한다.
     * v1.6은 같은 조건에서 NPE나 문자열 범위 오류로 HTTP 500이었다(C001, R-60-4, R-60-5).
     */
    fun authenticate(loginIdOrEmail: String, password: String): LdapAuthResult {
        try {
            val ldapUser = bind(loginIdOrEmail, password)
            if (ldapUser == null) {
                log.warn("LDAP 서버에서 사용자를 찾지 못했습니다: {}", loginIdOrEmail)
                // LDAP이 응답했는데 사용자가 없으면 폴백하지 않는다. 해지된 사용자가 예전 로컬 비밀번호로 계속 들어오던 결함이다(보안 점검 M-5)
                return LdapAuthResult(null, mapOf("warning" to "user.login.invalid"))
            }
            return inTransaction { synchronize(ldapUser, password) }
        } catch (e: CommunicationException) {
            log.error("Cannot connect to ldap server: {}", e.message)
            return inTransaction { fallback(loginIdOrEmail, password) }
        } catch (e: AuthenticationException) {
            log.warn("login failed: {}", e.message)
            // LDAP이 인증을 거부했으면 폴백하지 않는다. v1.6은 폴백해서 LDAP에서 해지되거나 비밀번호를 바꾼 사용자가 로컬에 남은 옛 비밀번호로 계속 로그인했다(보안 점검 M-5).
            // 폴백은 LDAP 서버에 연결하지 못했을 때의 장애 대비로만 쓴다
            return LdapAuthResult(null, mapOf("warning" to "user.login.invalid"))
        } catch (e: NamingException) {
            // 연결은 되었지만 조회용 계정의 비밀번호나 기준 DN 같은 설정이 틀린 경우이다. 연결 실패와 나눠 적어야 운영자가 원인을 바로 짚는다
            log.error("LDAP error: {}", e.message)
            return LdapAuthResult()
        }
    }

    private fun inTransaction(action: () -> LdapAuthResult): LdapAuthResult = requireNotNull(transactions.execute { action() })

    /**
     * 후보 이름([bindNames])으로 차례로 인증한다. 앞 후보가 거부되거나 없는 사용자이면 다음 후보로 한다. 모두 안 되면, 거부된 것이 있으면 그 예외를 던지고 없으면 `null`이다.
     * LDAP이 한 번이라도 답했으면 다음 후보에서 연결이 끊겨도 그 답을 따른다. 연결 실패로 알리면 LDAP이 거부한 사용자나 해지된 사용자를 로컬 비밀번호로 다시 확인하게 된다(A-665).
     */
    private fun bind(loginIdOrEmail: String, password: String): LdapUser? {
        var answered = false
        var rejected: AuthenticationException? = null
        for (name in bindNames(loginIdOrEmail)) {
            try {
                directory.authenticate(name, password)?.let { return it }
                answered = true
            } catch (e: AuthenticationException) {
                answered = true
                rejected = e
            } catch (e: CommunicationException) {
                if (!answered) throw e
                log.error("Cannot connect to ldap server while trying another name of the user: {}", e.message)
                break
            }
        }
        rejected?.let { throw it }
        return null
    }

    /**
     * LDAP에 보낼 이름의 후보이다. `useEmailBaseLogin`이면 로그인 ID로 찾은 사용자의 이메일로 바꾼다 (v1.6 `guessedUser`). 대표 이메일을 다른 주소로 바꾼 사용자가 있으므로 앞서 LDAP으로
     * 로그인할 때 적어 둔 LDAP의 이메일을 먼저, 디렉터리의 이메일이 바뀐 사용자가 있으므로 대표 이메일을 다음으로 한다.
     */
    private fun bindNames(username: String): List<String> {
        if (!config.useEmailBaseLogin) return listOf(username)
        val user = users.findByLoginId(username) ?: return listOf(username)
        return listOfNotNull(credentials.findLinkedEmails(LDAP_PROVIDER, requireNotNull(user.id)).lastOrNull(), user.email)
            .filter { it.isNotBlank() }.distinctBy { it.lowercase() }.ifEmpty { listOf(username) }
    }

    /** LDAP 서버에 연결하지 못했을 때 로컬 비밀번호로 확인한다. 설정이 꺼져 있거나 맞지 않으면 사용자가 없는 결과이고, 화면은 틀린 비밀번호와 같게 안내한다. */
    private fun fallback(loginIdOrEmail: String, password: String): LdapAuthResult {
        if (!config.fallbackToLocalLogin) return LdapAuthResult()
        log.warn("fallback to local login: {}", loginIdOrEmail)
        // v1.6 `authenticateWithPlainPassword`는 로그인 ID로만 찾고 계정 상태는 보지 않았다. 로그인 ID나 이메일로 찾고 활성 계정만 받는다(R-60-7)
        val user = users.findByLoginKey(loginIdOrEmail)?.takeIf { it.state == UserState.ACTIVE }
            ?.takeIf { passwords.matchesLenient(it, password) }
        return LdapAuthResult(user)
    }

    private fun synchronize(ldapUser: LdapUser, password: String): LdapAuthResult {
        val links = links(ldapUser)
        val sameEmail = links.firstOrNull { it.email.orEmpty().equals(ldapUser.email, ignoreCase = true) }
        val byEmail = if (sameEmail == null) lookup.findByEmail(ldapUser.email) else null
        // 이메일로 찾은 계정이 있으면 그 계정의 것만 쓴다. 이메일을 적어 두어야 로그인 ID를 물려받은 사람이 이 연결로 들어오지 못한다
        val link = sameEmail ?: links.firstOrNull { it.email.isNullOrBlank() && (byEmail == null || it.user?.id == byEmail.id) }
        if (link == null && byEmail == null && ldapUser.email.isBlank() && links.isNotEmpty()) {
            // 이 로그인 ID로 이은 계정이 있는데 견줄 이메일이 없다. 같은 사람인지 알 수 없으므로 들여보내지도, 빈 계정을 새로 만들지도 않는다. 이메일 속성의 설정이나 읽기 권한이 틀린 경우가 많다
            log.warn("LDAP이 이메일을 주지 않아 이미 이은 계정과 견줄 수 없습니다. 이메일 속성의 설정과 읽기 권한을 확인하세요: {}", ldapUser.loginId)
            return LdapAuthResult(null, mapOf("warning" to "user.login.invalid"))
        }
        val local = link?.user ?: byEmail ?: return create(ldapUser, password)
        // 삭제된 계정은 고치지 않는다. 이름을 다시 쓰면 삭제하며 붙인 표시가 사라진다. 로그인은 부르는 쪽이 상태를 보고 거절한다
        if (local.state == UserState.DELETED) return LdapAuthResult(local)
        // v1.6은 입력한 비밀번호가 로컬과 다르면 로컬 비밀번호를 LDAP 비밀번호로 바꿨다. 로컬 비밀번호는 바꾸지 않는다(R-60-8).
        // 이름은 LDAP 값이 다를 때만 쓴다. LDAP이 이름의 기준이라 로컬에서 고친 이름은 다음 LDAP 로그인에 LDAP 값으로 돌아온다
        // 디렉터리의 이름도 사용자가 고칠 수 있는 값이라 정화한다
        val name = SignupService.fitName(ldapUser.displayNameWithDepartment)
        if (local.name != name) local.name = name
        if (ldapUser.englishName.isNotBlank()) local.englishName = SignupService.fitName(ldapUser.englishName)
        local.isGuest = isGuestUser(ldapUser)
        if (link == null) link(local, ldapUser) else if (link.email.isNullOrBlank() && ldapUser.email.isNotBlank() && ldapUser.email.length <= SignupService.MAX_LENGTH) link.email = ldapUser.email
        return LdapAuthResult(users.save(local))
    }

    /**
     * 앞서 이 LDAP 로그인 ID로 로그인할 때 남긴 연결들이다. 이메일이 없는 LDAP 사용자와 대표 이메일을 다른 주소로 바꾼 사용자는 로컬 이메일로 찾을 수 없어 로그인할 때마다 새 계정이 생겼다.
     * 로컬의 로그인 ID가 같다는 것만으로 붙이면 로컬에서 만든 남의 계정에 들어가므로 적어 둔 연결([LDAP_PROVIDER])만 믿는다. 디렉터리가 로그인 ID를 다른 사람에게 다시 줄 수 있으므로 그때 적은
     * LDAP의 이메일도 같은 연결, 이메일로 찾은 계정, 이메일 없이 남긴 연결의 차례로 고른다([synchronize]).
     */
    private fun links(ldapUser: LdapUser): List<dev.yona.domain.user.UserCredential> =
        if (ldapUser.loginId.isBlank()) emptyList() else credentials.findActiveByProvider(LDAP_PROVIDER, ldapUser.loginId.lowercase())

    /** 다음에도 같은 계정을 찾도록 LDAP의 로그인 ID와 이메일을 [user]에 잇는다. 로그인 ID가 없거나 열보다 길면 남기지 않는다. */
    private fun link(user: User, ldapUser: LdapUser) {
        if (ldapUser.loginId.isBlank() || ldapUser.loginId.length > SignupService.MAX_LENGTH) return
        val credential = credentials.save(dev.yona.domain.user.UserCredential(user = user, loginId = user.loginId, email = ldapUser.email.ifBlank { null }, name = user.name, active = true))
        linkedAccounts.save(dev.yona.domain.user.LinkedAccount(userCredential = credential, providerKey = LDAP_PROVIDER, providerUserId = ldapUser.loginId.lowercase()))
    }

    companion object {
        /** LDAP으로 로그인한 계정의 연결을 나타내는 제공자 키이다. SSO와 소셜 로그인의 키와 겹치지 않는다. */
        const val LDAP_PROVIDER = "ldap"
    }

    /** 새 로컬 사용자를 만든다. 가입 승인제 등으로 잠기면 안내만 남기고 로그인시키지 않는다. */
    private fun create(ldapUser: LdapUser, password: String): LdapAuthResult {
        // 이메일이 없으면 로그인 ID를 연결의 식별자로 저장한다. 식별하는 값은 자르면 다른 사람의 값과 같아질 수 있어 열보다 길면 받지 않는다
        if (ldapUser.email.ifBlank { ldapUser.loginId }.length > SignupService.MAX_LENGTH) {
            log.warn("LDAP의 이메일이나 로그인 ID가 {}자를 넘어 계정을 만들 수 없습니다", SignupService.MAX_LENGTH)
            return LdapAuthResult(null, mapOf("warning" to "user.login.invalid"))
        }
        val loginId = if (ldapUser.loginId.isBlank() || config.useEmailBaseLogin) {
            if (!ldapUser.email.contains('@')) {
                log.warn("이메일이 없어 로그인 ID를 만들 수 없습니다: {}", ldapUser.loginId)
                return LdapAuthResult(null, mapOf("warning" to "user.login.invalid"))
            }
            signup.generateLoginId(validLoginId(ldapUser.email.substringBefore('@')))
        } else {
            // 다른 로컬 사용자가 같은 로그인 ID를 쓰고 있으면 v1.6은 유일 제약 위반으로 500이었다(R-60-9). 겹치지 않는 ID로 만든다
            signup.generateLoginId(validLoginId(ldapUser.loginId, ldapUser.email.substringBefore('@')))
        }
        val created = signup.create(SignupForm(loginId, SignupService.fitName(ldapUser.displayNameWithDepartment), ldapUser.email, password))
        // v1.6 createNewUser: 게스트 여부는 사용자를 만들 때 함께 저장한다. 잠긴 사용자(가입 승인 대기)도 마찬가지이다
        created.isGuest = isGuestUser(ldapUser)
        users.save(created)
        link(created, ldapUser)
        if (created.state == UserState.LOCKED) return LdapAuthResult(null, mapOf("info" to "user.signup.requested"))
        return LdapAuthResult(created)
    }

    /** [candidates]에서 로그인 ID 형식에 맞는 첫 값이다. 형식에 맞는 값은 그대로 쓰고 아니면 정리한 값을 쓴다. 모두 쓸 수 없으면 `user`이다. */
    private fun validLoginId(vararg candidates: String): String =
        candidates.firstNotNullOfOrNull { value -> value.takeIf { LoginIdRules.isValidFormat(it) } ?: LoginIdRules.sanitize(value).ifEmpty { null } } ?: "user"

    /**
     * LDAP 로그인 ID가 설정한 게스트 접두어로 시작하면 게스트이다 (v1.6 `LdapUser.isGuestUser`). 접두어는 쉼표로 나누고 공백을 없애 소문자로 비교하며
     * 비어 있는 접두어는 버린다. 설정이 비어 있으면 게스트가 없다.
     */
    private fun isGuestUser(ldapUser: LdapUser): Boolean {
        val prefixes = properties.guestUserLoginIdPrefix.replace(" ", "").split(",").map { it.lowercase().trim() }.filter { it.isNotBlank() }
        val loginId = ldapUser.loginId.lowercase()
        return prefixes.any { loginId.startsWith(it) }
    }
}
