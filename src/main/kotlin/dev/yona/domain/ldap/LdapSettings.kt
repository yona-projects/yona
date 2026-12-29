package dev.yona.domain.ldap

import dev.yona.config.YonaProperties
import dev.yona.domain.audit.AuditActor
import dev.yona.domain.audit.AuditActorType
import dev.yona.domain.audit.AuditEvent
import dev.yona.domain.audit.AuditRecorder
import dev.yona.domain.sso.SsoSaveError
import dev.yona.domain.sso.SsoSaveResult
import dev.yona.domain.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Date

/**
 * 사이트의 LDAP 설정이다(추가 개발 항목, `decisions.md` D-82). 사이트에 한 행(번호 1)이며, 행이 없으면 설정 파일(`yona.ldap.*`, `yona.protocol`)의 값을 그대로 쓴다.
 * 열이 `null`이면 화면에서 비운 것이 아니라 정한 적이 없는 것이라 설정 파일의 값을 쓰고, 빈 글이면 비운 그대로이다. 각 열의 뜻은 [YonaProperties.Ldap]과 같다. [protocol]은 `ldap` 또는 `ldaps`이다.
 */
@Entity
@Table(name = "ldap_settings")
class LdapSettings(
    @Id var id: Long = 1,
    var enabled: Boolean? = false,
    @Column(length = 10) var protocol: String? = "ldap",
    @Column(length = 255) var host: String? = null,
    @Column(length = 10) var port: String? = null,
    @Column(name = "base_dn", length = 500) var baseDn: String? = null,
    @Column(name = "distinguished_name_postfix", length = 500) var distinguishedNamePostfix: String? = null,
    @Column(name = "login_property", length = 100) var loginProperty: String? = null,
    @Column(name = "display_name_property", length = 100) var displayNameProperty: String? = null,
    @Column(name = "user_name_property", length = 100) var userNameProperty: String? = null,
    @Column(name = "email_property", length = 100) var emailProperty: String? = null,
    @Column(name = "use_email_base_login") var useEmailBaseLogin: Boolean? = false,
    @Column(name = "fallback_to_local_login") var fallbackToLocalLogin: Boolean? = false,
    @Column(name = "english_name_attribute_name", length = 100) var englishNameAttributeName: String? = null,
    /** 조회용 계정의 DN(D-133). 비어 있으면 익명으로 사용자를 찾는다. */
    @Column(name = "bind_dn", length = 500) var bindDn: String? = null,
    /** 조회용 계정의 비밀번호. `SecretCipher`로 암호화한 글(`v1.…`)이다. */
    @Column(name = "bind_password", length = 1000) var bindPassword: String? = null,
    @Column(name = "updated_date") var updatedDate: Date? = null
)

/** [LdapSettings] 저장소이다. */
interface LdapSettingsRepository : JpaRepository<LdapSettings, Long>

/** 관리자 화면이 보내는 LDAP 설정 입력이다. */
data class LdapSettingsForm(
    val enabled: Boolean, val protocol: String, val host: String, val port: String, val baseDn: String, val distinguishedNamePostfix: String, val loginProperty: String,
    val displayNameProperty: String, val userNameProperty: String, val emailProperty: String, val useEmailBaseLogin: Boolean, val fallbackToLocalLogin: Boolean, val englishNameAttributeName: String,
    /** 조회용 계정의 DN. 비우면 조회용 계정을 쓰지 않고 저장된 비밀번호도 지운다. */
    val bindDn: String = "",
    /** 조회용 계정의 비밀번호. 비어 있으면 저장된 비밀번호를 유지한다. */
    val bindPassword: String? = null
)

/**
 * LDAP 설정의 읽기와 저장이다(`decisions.md` D-82). 화면에서 한 번도 저장하지 않았으면 설정 파일 값을 그대로 쓰고(v1.6에서 올라온 사이트의 로그인이 끊기지 않게), 저장하면 그 뒤로는 화면 값이 이긴다.
 * 사용자의 비밀번호는 저장하지 않는다(로그인하는 사용자가 입력한 비밀번호로 바인드한다). 조회용 계정(D-133)의 비밀번호만 `SecretCipher`로 암호화해 저장하고 화면에 다시 보이지 않는다.
 */
@Service
class LdapSettingsService(private val repository: LdapSettingsRepository, private val properties: YonaProperties, private val audit: AuditRecorder) {

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    private val cipher by lazy { dev.yona.domain.twofactor.SecretCipher(properties.secret, "yona.ldap.secret") }

    /** 화면에서 저장한 적이 있으면 `true`이다. */
    @Transactional(readOnly = true)
    fun isSaved(): Boolean = repository.existsById(ROW)

    /** 지금 적용되는 LDAP 설정이다(저장한 값, 없으면 설정 파일 값). */
    @Transactional(readOnly = true)
    fun effective(): YonaProperties.Ldap {
        val row = repository.findById(ROW).orElse(null) ?: return properties.ldap
        val file = properties.ldap
        val password = bindPassword(row)
        return YonaProperties.Ldap(
            enabled = row.enabled == true, host = row.host ?: file.host, port = row.port ?: file.port, baseDn = row.baseDn ?: file.baseDn,
            distinguishedNamePostfix = row.distinguishedNamePostfix ?: file.distinguishedNamePostfix, loginProperty = row.loginProperty ?: file.loginProperty,
            displayNameProperty = row.displayNameProperty ?: file.displayNameProperty, userNameProperty = row.userNameProperty ?: file.userNameProperty, emailProperty = row.emailProperty ?: file.emailProperty,
            useEmailBaseLogin = row.useEmailBaseLogin == true, fallbackToLocalLogin = row.fallbackToLocalLogin == true, englishNameAttributeName = row.englishNameAttributeName ?: file.englishNameAttributeName,
            bindDn = if (password == null) "" else row.bindDn.orEmpty(), bindPassword = password.orEmpty()
        )
    }

    /**
     * 조회용 계정의 비밀번호를 푼 값이다. 저장하지 않았으면 빈 글이고, 비밀 키(`yona.secret`)가 다른 사이트에서 가져와 풀 수 없으면 `null`이다. 로그인할 때마다 읽으므로 풀 수 없어도
     * 예외를 내지 않는다. 이때 DN만 쓰면 익명으로 바인드하므로 호출하는 쪽은 조회용 계정이 없는 것으로 본다.
     */
    private fun bindPassword(row: LdapSettings): String? {
        val sealed = row.bindPassword?.takeIf { it.isNotBlank() } ?: return ""
        return try {
            String(cipher.decrypt(sealed))
        } catch (e: Exception) {
            log.warn("LDAP 조회용 계정의 비밀번호를 풀 수 없어 조회용 계정을 쓰지 않는다. 사이트 관리의 SSO 화면에서 비밀번호를 다시 입력해야 한다")
            null
        }
    }

    /**
     * 설정 화면을 채울 값이다. 비밀번호는 비운다. 조회용 계정의 DN은 비밀번호를 풀 수 없어 쓰지 않을 때에도 저장된 값이다. 화면이 빈 DN을 보내면 계정을 지우라는 뜻이기 때문이다.
     */
    @Transactional(readOnly = true)
    fun forForm(): YonaProperties.Ldap {
        val config = effective().copy(bindPassword = "")
        return repository.findById(ROW).orElse(null)?.let { config.copy(bindDn = it.bindDn.orEmpty()) } ?: config
    }

    /** 조회용 계정의 비밀번호가 저장되어 있으면 `true`이다. 화면은 값을 보이지 않고 이 여부만 알린다. */
    @Transactional(readOnly = true)
    fun hasBindPassword(): Boolean = repository.findById(ROW).orElse(null)?.let { !bindPassword(it).isNullOrEmpty() } == true

    /** 지금 적용되는 접속 프로토콜(`ldap` 또는 `ldaps`)이다. */
    @Transactional(readOnly = true)
    fun protocol(): String = repository.findById(ROW).orElse(null)?.protocol?.takeIf { it.isNotBlank() } ?: properties.ldap.protocol?.takeIf { it.isNotBlank() } ?: properties.protocol

    /** LDAP으로 로그인하도록 켜져 있으면 `true`이다. */
    @Transactional(readOnly = true)
    fun enabled(): Boolean = effective().enabled

    /** [form]을 저장할 수 없으면 그 까닭이다. 아무것도 바꾸지 않는다. 규칙은 [save]에 있다. */
    fun rejection(form: LdapSettingsForm): SsoSaveError? {
        val host = form.host.trim(); val port = form.port.trim(); val bindDn = form.bindDn.trim()
        fun validPort() = port.toIntOrNull()?.let { it in 1..65535 } == true
        fun tooLong(max: Int, vararg values: String) = values.any { it.trim().length > max }
        val password = form.bindPassword?.takeIf { it.isNotEmpty() }
        val file = properties.ldap // 비운 속성 이름은 설정 파일의 값으로 채워 저장한다
        return when {
            form.protocol.trim().lowercase() !in setOf("ldap", "ldaps") -> SsoSaveError.LDAP_PROTOCOL_INVALID
            (form.enabled || host.isNotEmpty()) && !HOST.matches(host) -> SsoSaveError.LDAP_HOST_REQUIRED
            (form.enabled || port.isNotEmpty()) && !validPort() -> SsoSaveError.LDAP_PORT_INVALID
            form.enabled && form.baseDn.isBlank() -> SsoSaveError.LDAP_BASE_DN_REQUIRED
            tooLong(255, host) || tooLong(10, port) || tooLong(500, form.baseDn, form.distinguishedNamePostfix, bindDn) ||
                tooLong(
                    100, form.loginProperty.ifBlank { file.loginProperty }, form.displayNameProperty.ifBlank { file.displayNameProperty }, form.userNameProperty.ifBlank { file.userNameProperty },
                    form.emailProperty.ifBlank { file.emailProperty }, form.englishNameAttributeName
                ) ||
                (bindDn.isNotEmpty() && password != null && cipher.encrypt(password.toByteArray()).length > 1000) -> SsoSaveError.TOO_LONG
            bindDn.isNotEmpty() && password == null && (repository.findById(ROW).orElse(null)?.bindPassword.isNullOrBlank() || (form.enabled && !hasBindPassword())) -> SsoSaveError.LDAP_BIND_PASSWORD_REQUIRED
            else -> null
        }
    }

    /**
     * 설정을 저장한다. 켤 때는 서버 주소(글자, 숫자, `.`, `-`, `_`, `:`, 대괄호만), 포트(1~65535), 기준 DN이 맞아야 하고 프로토콜은 `ldap`이나 `ldaps`여야 한다. 끄는 저장은 서버 정보가 비어 있어도 된다.
     * 열보다 긴 값은 받지 않는다. 비운 서버 정보는 빈 값으로 저장해 설정 파일의 값으로 되돌아가지 않게 하고, 비울 수 없는 속성 이름은 설정 파일의 값(없으면 기본값)으로 채운다.
     */
    @Transactional
    fun save(form: LdapSettingsForm, actor: User?): SsoSaveResult {
        rejection(form)?.let { return SsoSaveResult.Rejected(it) }
        val protocol = form.protocol.trim().lowercase(); val host = form.host.trim(); val port = form.port.trim(); val baseDn = form.baseDn.trim()
        val file = properties.ldap
        fun property(value: String, default: String) = value.trim().ifEmpty { default }
        val postfix = form.distinguishedNamePostfix.trim(); val login = property(form.loginProperty, file.loginProperty); val displayName = property(form.displayNameProperty, file.displayNameProperty)
        val userName = property(form.userNameProperty, file.userNameProperty); val email = property(form.emailProperty, file.emailProperty); val englishName = form.englishNameAttributeName.trim()
        val existing = repository.findById(ROW).orElse(null)
        val bindDn = form.bindDn.trim()
        val newPassword = form.bindPassword?.takeIf { it.isNotEmpty() }
        val sealedPassword = newPassword?.takeIf { bindDn.isNotEmpty() }?.let { cipher.encrypt(it.toByteArray()) }
        val row = existing ?: LdapSettings()
        row.enabled = form.enabled; row.protocol = protocol; row.host = host; row.port = port; row.baseDn = baseDn
        row.distinguishedNamePostfix = postfix; row.loginProperty = login; row.displayNameProperty = displayName; row.userNameProperty = userName; row.emailProperty = email
        row.useEmailBaseLogin = form.useEmailBaseLogin; row.fallbackToLocalLogin = form.fallbackToLocalLogin; row.englishNameAttributeName = englishName
        row.bindDn = bindDn.ifEmpty { null }
        // DN을 비우면 비밀번호도 지운다. 비밀번호 칸이 비어 있으면 저장된 값을 유지한다
        if (bindDn.isEmpty()) row.bindPassword = null else sealedPassword?.let { row.bindPassword = it }
        row.updatedDate = Date()
        repository.save(row)
        audit.record(
            AuditEvent(
                "site.sso_changed", targetType = "site", details = mapOf("protocol" to "ldap", "enabled" to form.enabled, "host" to host, "port" to port, "base_dn" to baseDn, "ldap_protocol" to protocol,
                    "use_email_base_login" to form.useEmailBaseLogin, "fallback_to_local_login" to form.fallbackToLocalLogin, "bind_dn" to bindDn,
                    // 이메일 속성이 바뀌면 LDAP 사용자가 붙는 로컬 계정이 달라지므로 속성 이름도 남긴다. 비밀번호는 바꿨는지만 남긴다
                    "bind_password_changed" to (sealedPassword != null), "dn_postfix" to postfix, "login_property" to login, "user_name_property" to userName, "display_name_property" to displayName,
                    "email_property" to email, "english_name_attribute" to englishName),
                actor = actor?.let { AuditActor(AuditActorType.USER, it.id, it.loginId) }
            )
        )
        return SsoSaveResult.Saved(row)
    }

    /**
     * 서버의 주소와 포트로 연결할 수 있는지 본다(5초 안에). 연결하지 못하면 [SsoSaveError.LDAP_UNREACHABLE]이다. 조회용 계정이 있으면 그 계정으로 바인드해 보고
     * 실패하면 [SsoSaveError.LDAP_BIND_FAILED]이다(설정 오류가 로그인 실패로만 드러나지 않게). 모두 되면 `null`이다. 사용자 바인드는 하지 않는다.
     */
    fun check(): SsoSaveError? {
        val config = effective()
        try {
            Socket().use { it.connect(InetSocketAddress(config.host, config.port.toInt()), TIMEOUT_MILLIS) }
        } catch (e: Exception) {
            return SsoSaveError.LDAP_UNREACHABLE
        }
        // 비밀번호를 풀 수 없으면 조회용 계정 없이 도는 것이므로 확인에 성공한 것처럼 알리지 않는다
        if (repository.findById(ROW).orElse(null)?.let { bindPassword(it) == null } == true) return SsoSaveError.LDAP_BIND_FAILED
        if (config.bindDn.isBlank()) return null
        return try {
            SpringLdapDirectory(config, protocol()).checkServiceAccount()
            null
        } catch (e: javax.naming.NamingException) {
            SsoSaveError.LDAP_BIND_FAILED
        }
    }

    private companion object {
        const val ROW = 1L
        const val TIMEOUT_MILLIS = 5000
        val HOST = Regex("[A-Za-z0-9._:\\[\\]-]+")
    }
}
