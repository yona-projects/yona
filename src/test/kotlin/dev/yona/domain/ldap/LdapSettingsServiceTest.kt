package dev.yona.domain.ldap

import dev.yona.domain.sso.SsoSaveError
import dev.yona.domain.sso.SsoSaveResult
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * LDAP 설정의 저장과 읽기(`decisions.md` D-82)를 검증한다. 화면에서 한 번도 저장하지 않았으면 설정 파일 값을 그대로 쓰고(v1.6에서 올라온 사이트가 끊기지 않게), 저장하면 그 뒤로는 화면 값이 이긴다.
 * 켜려면 서버 주소와 포트와 기준 DN이 맞아야 한다.
 */
@Transactional
class LdapSettingsServiceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: LdapSettingsService
    @Autowired private lateinit var properties: dev.yona.config.YonaProperties
    @Autowired private lateinit var audit: dev.yona.domain.audit.AuditRecorder
    @Autowired private lateinit var repository: LdapSettingsRepository
    @Autowired private lateinit var logs: dev.yona.domain.audit.AuditLogRepository

    private fun form(enabled: Boolean = true, host: String = "ldap.corp.example", port: String = "389", baseDn: String = "ou=people,dc=corp,dc=example") = LdapSettingsForm(
        enabled = enabled, protocol = "ldap", host = host, port = port, baseDn = baseDn, distinguishedNamePostfix = "ou=people,dc=corp,dc=example", loginProperty = "uid", displayNameProperty = "displayName",
        userNameProperty = "uid", emailProperty = "mail", useEmailBaseLogin = false, fallbackToLocalLogin = true, englishNameAttributeName = "givenName"
    )

    @Test
    fun `저장한 적이 없으면 설정 파일 값을 그대로 쓴다`() {
        assertFalse(service.isSaved())
        val effective = service.effective()
        assertFalse(effective.enabled); assertEquals("ldap.forumsys.com", effective.host); assertEquals("ldap", service.protocol())
    }

    @Test
    fun `화면에서 저장하면 그 값이 이긴다`() {
        assertIs<SsoSaveResult.Saved>(service.save(form(), null))
        assertTrue(service.isSaved())
        val effective = service.effective()
        assertTrue(effective.enabled); assertEquals("ldap.corp.example", effective.host); assertEquals("389", effective.port); assertEquals("uid", effective.loginProperty)
        assertTrue(effective.fallbackToLocalLogin); assertEquals("ou=people,dc=corp,dc=example", effective.baseDn)
    }

    @Test
    fun `끄는 저장은 서버 정보가 비어 있어도 되고 끈 상태를 파일보다 우선한다`() {
        service.save(form(), null)
        assertIs<SsoSaveResult.Saved>(service.save(form(enabled = false, host = "", port = "", baseDn = ""), null))
        assertFalse(service.effective().enabled)
    }

    @Test
    fun `켜려면 서버 주소와 포트와 기준 DN이 있어야 한다`() {
        assertEquals(SsoSaveError.LDAP_HOST_REQUIRED, assertIs<SsoSaveResult.Rejected>(service.save(form(host = ""), null)).error)
        assertEquals(SsoSaveError.LDAP_PORT_INVALID, assertIs<SsoSaveResult.Rejected>(service.save(form(port = "abc"), null)).error)
        assertEquals(SsoSaveError.LDAP_PORT_INVALID, assertIs<SsoSaveResult.Rejected>(service.save(form(port = "70000"), null)).error)
        assertEquals(SsoSaveError.LDAP_BASE_DN_REQUIRED, assertIs<SsoSaveResult.Rejected>(service.save(form(baseDn = ""), null)).error)
        assertFalse(service.isSaved())
    }

    @Test
    fun `프로토콜은 ldap과 ldaps만 받고 서버 주소에 이상한 글자가 있으면 거절한다`() {
        assertEquals(SsoSaveError.LDAP_PROTOCOL_INVALID, assertIs<SsoSaveResult.Rejected>(service.save(form().copy(protocol = "http"), null)).error)
        assertEquals(SsoSaveError.LDAP_HOST_REQUIRED, assertIs<SsoSaveResult.Rejected>(service.save(form(host = "ldap://evil.example/x"), null)).error)
        assertIs<SsoSaveResult.Saved>(service.save(form().copy(protocol = "ldaps", port = "636"), null)); assertEquals("ldaps", service.protocol())
    }

    @Test
    fun `서버에 연결할 수 있는지 확인한다`() {
        java.net.ServerSocket(0).use { open ->
            service.save(form(host = "127.0.0.1", port = open.localPort.toString()), null)
            assertEquals(null, service.check())
        }
        service.save(form(host = "127.0.0.1", port = "1"), null)
        assertEquals(SsoSaveError.LDAP_UNREACHABLE, service.check())
    }

    @Test
    fun `설정 변경은 감사 기록에 남는다`() {
        service.save(form(), null)
        assertTrue(logs.findAll().any { it.action == "site.sso_changed" && it.details!!.contains("ldap") })
    }

    // --- 조회용 계정(D-133) ---

    @Test
    fun `조회용 계정을 저장하면 적용되는 설정에 DN과 풀어 낸 비밀번호가 들어간다`() {
        assertIs<SsoSaveResult.Saved>(service.save(form().copy(bindDn = "cn=svc,dc=corp,dc=example", bindPassword = "svc-pw"), null))
        assertEquals("cn=svc,dc=corp,dc=example", service.effective().bindDn)
        assertEquals("svc-pw", service.effective().bindPassword)
        assertTrue(service.hasBindPassword())
    }

    @Test
    fun `저장한 비밀번호는 평문이 아니라 암호화한 글이다`() {
        service.save(form().copy(bindDn = "cn=svc,dc=corp,dc=example", bindPassword = "svc-pw"), null)
        val stored = requireNotNull(repository.findById(1L).get().bindPassword)
        assertFalse(stored.contains("svc-pw"))
        assertTrue(stored.startsWith("v1."), "SecretCipher의 봉인 형식이다: $stored")
    }

    @Test
    fun `비밀번호 칸을 비워 저장하면 저장된 비밀번호를 유지한다`() {
        service.save(form().copy(bindDn = "cn=svc,dc=corp,dc=example", bindPassword = "svc-pw"), null)
        assertIs<SsoSaveResult.Saved>(service.save(form().copy(bindDn = "cn=svc2,dc=corp,dc=example", bindPassword = ""), null))
        assertEquals("cn=svc2,dc=corp,dc=example", service.effective().bindDn)
        assertEquals("svc-pw", service.effective().bindPassword, "비밀번호는 바꿀 때만 입력한다")
    }

    @Test
    fun `DN을 비우면 조회용 계정과 비밀번호를 모두 지운다`() {
        service.save(form().copy(bindDn = "cn=svc,dc=corp,dc=example", bindPassword = "svc-pw"), null)
        assertIs<SsoSaveResult.Saved>(service.save(form().copy(bindDn = "", bindPassword = ""), null))
        assertEquals("", service.effective().bindDn); assertEquals("", service.effective().bindPassword)
        assertFalse(service.hasBindPassword())
    }

    @Test
    fun `DN만 있고 저장된 비밀번호도 입력한 비밀번호도 없으면 거절한다`() {
        assertEquals(
            SsoSaveError.LDAP_BIND_PASSWORD_REQUIRED,
            assertIs<SsoSaveResult.Rejected>(service.save(form().copy(bindDn = "cn=svc,dc=corp,dc=example", bindPassword = ""), null)).error
        )
        assertFalse(service.isSaved())
    }

    @Test
    fun `감사 기록에는 조회용 계정의 DN만 남고 비밀번호는 남지 않는다`() {
        service.save(form().copy(bindDn = "cn=svc,dc=corp,dc=example", bindPassword = "svc-pw-secret"), null)
        val details = logs.findAll().first { it.action == "site.sso_changed" && it.details!!.contains("ldap") }.details!!
        assertTrue(details.contains("cn=svc,dc=corp,dc=example"))
        assertFalse(details.contains("svc-pw-secret"))
    }

    @Test
    fun `연결 확인은 조회용 계정이 있으면 그 계정으로 바인드해 본다`() {
        val server = com.unboundid.ldap.listener.InMemoryDirectoryServer(
            com.unboundid.ldap.listener.InMemoryDirectoryServerConfig("dc=corp,dc=example").apply {
                setListenerConfigs(com.unboundid.ldap.listener.InMemoryListenerConfig.createLDAPConfig("default", 0))
                addAdditionalBindCredentials("cn=svc,dc=corp,dc=example", "svc-pw")
            }
        ).also { it.startListening() }
        try {
            val base = form(host = "127.0.0.1", port = server.listenPort.toString())
            service.save(base.copy(bindDn = "cn=svc,dc=corp,dc=example", bindPassword = "svc-pw"), null)
            assertEquals(null, service.check())
            service.save(base.copy(bindDn = "cn=svc,dc=corp,dc=example", bindPassword = "wrong"), null)
            assertEquals(SsoSaveError.LDAP_BIND_FAILED, service.check())
        } finally { server.shutDown(true) }
    }

    @Test
    fun `다른 사이트에서 가져와 풀 수 없는 비밀번호는 조회용 계정이 없는 것으로 보고 로그인을 막지 않는다`() {
        repository.saveAndFlush(LdapSettings(id = 1, enabled = false, bindDn = "cn=reader,dc=example,dc=com", bindPassword = "다른 사이트의 비밀 키로 암호화한 글"))
        assertEquals(false, service.enabled())
        // DN만 두고 비밀번호를 비우면 익명으로 바인드하므로 둘 다 비운다
        assertEquals("" to "", service.effective().let { it.bindDn to it.bindPassword }); assertEquals(false, service.hasBindPassword())
    }

    /** 비밀 키가 다른 사이트에서 가져와 풀 수 없는 조회용 계정이 저장된 상태이다. */
    private fun unreadable(host: String = "ldap.corp.example", port: String = "389") =
        repository.saveAndFlush(LdapSettings(id = 1, enabled = true, protocol = "ldap", host = host, port = port, baseDn = "dc=corp,dc=example", bindDn = "cn=svc,dc=corp,dc=example", bindPassword = "풀 수 없는 글"))

    @Test
    fun `풀 수 없는 조회용 계정도 설정 화면에는 DN을 보여 다른 항목을 저장할 때 지워지지 않게 한다`() {
        unreadable()
        assertEquals("cn=svc,dc=corp,dc=example" to "", service.forForm().let { it.bindDn to it.bindPassword })
    }

    @Test
    fun `저장된 비밀번호를 풀 수 없으면 비밀번호를 다시 입력해야 저장한다`() {
        unreadable()
        assertEquals(SsoSaveError.LDAP_BIND_PASSWORD_REQUIRED, assertIs<SsoSaveResult.Rejected>(service.save(form().copy(bindDn = "cn=svc,dc=corp,dc=example"), null)).error)
        assertIs<SsoSaveResult.Saved>(service.save(form().copy(bindDn = "cn=svc,dc=corp,dc=example", bindPassword = "again"), null))
        assertEquals("again", service.effective().bindPassword)
    }

    @Test
    fun `저장된 비밀번호를 풀 수 없으면 연결 확인이 실패를 알린다`() {
        java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            unreadable("127.0.0.1", server.localPort.toString())
            assertEquals(SsoSaveError.LDAP_BIND_FAILED, service.check())
        }
    }

    @Test
    fun `저장된 비밀번호를 풀 수 없어도 LDAP을 끌 수 있고 저장된 값은 유지한다`() {
        unreadable()
        assertIs<SsoSaveResult.Saved>(service.save(form().copy(enabled = false, bindDn = "cn=svc,dc=corp,dc=example"), null))
        assertEquals(false, service.enabled()); assertEquals("풀 수 없는 글", repository.findById(1L).get().bindPassword)
    }

    private fun rejected(form: LdapSettingsForm) = assertIs<SsoSaveResult.Rejected>(service.save(form, null)).error.messageKey

    @Test
    fun `열보다 긴 값은 500이 아니라 안내로 거절하고 포트는 끄는 저장에서도 확인한다`() {
        val long = "sso.admin.error.tooLong"
        assertEquals(long, rejected(form(baseDn = "ou=" + "a".repeat(500))))
        assertEquals(long, rejected(form(host = "a".repeat(256))))
        assertEquals(long, rejected(form().copy(distinguishedNamePostfix = "a".repeat(501))))
        assertEquals(long, rejected(form().copy(loginProperty = "a".repeat(101)))); assertEquals(long, rejected(form().copy(displayNameProperty = "a".repeat(101))))
        assertEquals(long, rejected(form().copy(userNameProperty = "a".repeat(101)))); assertEquals(long, rejected(form().copy(emailProperty = "a".repeat(101))))
        assertEquals(long, rejected(form().copy(englishNameAttributeName = "a".repeat(101))))
        assertEquals(long, rejected(form().copy(bindDn = "a".repeat(501), bindPassword = "pw")))
        assertEquals(long, rejected(form().copy(bindDn = "cn=a", bindPassword = "p".repeat(1000))), "암호화한 비밀번호가 열에 들어가야 한다")
        assertEquals("sso.admin.error.ldapPort", rejected(form(enabled = false, port = "12345678901")))
        assertFalse(service.isSaved())
    }

    @Test
    fun `화면에서 비운 값은 설정 파일 값으로 되돌아가지 않고 필요한 속성은 기본값을 채워 저장한다`() {
        assertIs<SsoSaveResult.Saved>(service.save(form(enabled = false, host = "", port = "", baseDn = "").copy(distinguishedNamePostfix = "", loginProperty = "", emailProperty = ""), null))
        repository.flush()
        val shown = service.forForm()
        assertEquals(listOf("", "", "", ""), listOf(shown.host, shown.port, shown.baseDn, shown.distinguishedNamePostfix))
        val file = dev.yona.config.YonaProperties.Ldap()
        assertEquals(file.loginProperty to file.emailProperty, shown.loginProperty to shown.emailProperty)
        assertEquals(file.loginProperty, repository.findById(1L).get().loginProperty)
    }

    @Test
    fun `이전에 빈 값을 null로 저장한 행은 계속 설정 파일 값을 쓴다`() {
        repository.saveAndFlush(LdapSettings(id = 1, enabled = true, host = "ldap.corp.example", port = "389", baseDn = "dc=corp"))
        val file = dev.yona.config.YonaProperties.Ldap()
        assertEquals(file.distinguishedNamePostfix to file.loginProperty, service.effective().let { it.distinguishedNamePostfix to it.loginProperty })
    }

    @Test
    fun `감사 기록에 속성 이름과 DN 뒷부분과 조회용 비밀번호를 바꿨는지를 남긴다`() {
        service.save(form().copy(emailProperty = "otherMail", distinguishedNamePostfix = "ou=new", bindDn = "cn=svc", bindPassword = "svc-pw-secret"), null)
        val details = logs.findAll().single { it.action == "site.sso_changed" }.details!!
        for (expected in listOf("otherMail", "ou=new", "\"login_property\":\"uid\"", "\"user_name_property\":\"uid\"", "\"display_name_property\":\"displayName\"", "\"english_name_attribute\":\"givenName\"", "\"bind_password_changed\":true")) assertTrue(details.contains(expected), "$expected: $details")
        assertFalse(details.contains("svc-pw-secret"))
    }

    @Test
    fun `비운 속성 이름을 채울 설정 파일의 값이 너무 길면 저장하지 않고 알린다`() {
        val long = properties.copy(ldap = properties.ldap.copy(loginProperty = "p".repeat(101)))
        val service = LdapSettingsService(repository, long, audit)
        assertEquals(SsoSaveError.TOO_LONG, assertIs<SsoSaveResult.Rejected>(service.save(form().copy(loginProperty = " "), null)).error)
    }
}
