package dev.yona.domain.sso

import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.FakeOidcIdp
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * OIDC 설정의 저장과 연결 확인(X-16 단계 2, `decisions.md` D-80 3, 4, 5번)을 검증한다: 기본은 꺼짐이고, 저장할 때 발견 문서를 확인해 결과를 캐시하며(발급자가 설정과 같아야 한다),
 * 클라이언트 비밀 값은 암호화해 저장하고(비워 두면 유지), https가 아닌 발급자는 루프백이 아니면 받지 않는다. 사용을 켜려면 연결 확인이 성공해야 하고, 바꾼 설정은 감사 기록에 남지만 비밀 값은 남기지 않는다.
 */
@Transactional
class SsoSettingsServiceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: SsoSettingsService
    @Autowired private lateinit var siteSettings: dev.yona.domain.site.SiteSettingService
    @Autowired private lateinit var repository: OidcSsoSettingsRepository
    @Autowired private lateinit var logs: dev.yona.domain.audit.AuditLogRepository

    private val idp = FakeOidcIdp()

    @AfterEach
    fun stop() { idp.close() }

    private fun form(enabled: Boolean = true, issuer: String = idp.issuer, secret: String? = idp.clientSecret, clientId: String = idp.clientId) = OidcSsoForm(
        enabled = enabled, displayName = "회사 계정", issuerUri = issuer, clientId = clientId, clientSecret = secret, scopes = "openid profile email",
        emailClaim = "email", nameClaim = "name", loginIdClaim = "preferred_username", autoCreate = true, linkByEmail = true, allowUnverifiedEmail = false, nameSync = false, initiateEnabled = false, clockSkewSeconds = 60
    )

    @Test
    fun `기본은 꺼져 있고 정책은 기본값이다`() {
        assertFalse(service.oidc().enabled == true); assertEquals(SsoPolicy(), service.oidcPolicy()); assertNull(service.oidcClientSecret())
    }

    @Test
    fun `저장하면 발견 문서를 확인해 캐시하고 비밀 값은 암호화해 저장한다`() {
        assertIs<SsoSaveResult.Saved>(service.saveOidc(form(), null))
        val stored = repository.findAll().single()
        assertTrue(stored.enabled == true); assertEquals("회사 계정", stored.displayName); assertEquals(idp.issuer, stored.issuerUri)
        assertNotEquals(idp.clientSecret, stored.clientSecret); assertTrue(stored.clientSecret!!.startsWith("v1.")); assertEquals(idp.clientSecret, service.oidcClientSecret())
        val discovery = service.oidcDiscovery()!!
        assertEquals("${idp.issuer}/authorize", discovery.authorizationEndpoint); assertEquals("${idp.issuer}/token", discovery.tokenEndpoint); assertEquals("${idp.issuer}/jwks", discovery.jwksUri)
        assertEquals(idp.issuer, discovery.issuer)
    }

    @Test
    fun `비밀 값을 비워 두면 이전 값을 유지하고 새 값을 주면 바꾼다`() {
        service.saveOidc(form(), null)
        service.saveOidc(form(secret = ""), null); assertEquals(idp.clientSecret, service.oidcClientSecret())
        service.saveOidc(form(secret = "new-secret"), null); assertEquals("new-secret", service.oidcClientSecret())
    }

    @Test
    fun `발견 문서의 발급자가 설정과 다르면 거절하고 저장하지 않는다`() {
        idp.discoveryIssuer = "https://evil.example"
        assertEquals(SsoSaveError.ISSUER_MISMATCH, assertIs<SsoSaveResult.Rejected>(service.saveOidc(form(), null)).error)
        assertTrue(repository.findAll().isEmpty())
    }

    @Test
    fun `연결할 수 없는 주소와 https가 아닌 바깥 주소는 거절한다`() {
        assertEquals(SsoSaveError.UNREACHABLE, assertIs<SsoSaveResult.Rejected>(service.saveOidc(form(issuer = "http://127.0.0.1:1"), null)).error)
        assertEquals(SsoSaveError.HTTPS_REQUIRED, assertIs<SsoSaveResult.Rejected>(service.saveOidc(form(issuer = "http://idp.corp.example"), null)).error)
        assertEquals(SsoSaveError.INVALID_ISSUER, assertIs<SsoSaveResult.Rejected>(service.saveOidc(form(issuer = "not a url"), null)).error)
        assertEquals(SsoSaveError.INVALID_ISSUER, assertIs<SsoSaveResult.Rejected>(service.saveOidc(form(issuer = "ftp://idp.corp.example"), null)).error)
    }

    @Test
    fun `필수 값이 없으면 거절하고 끄는 저장은 연결 확인 없이 된다`() {
        assertEquals(SsoSaveError.MISSING_CLIENT, assertIs<SsoSaveResult.Rejected>(service.saveOidc(form(clientId = ""), null)).error)
        assertEquals(SsoSaveError.MISSING_CLIENT, assertIs<SsoSaveResult.Rejected>(service.saveOidc(form(secret = null), null)).error)
        service.saveOidc(form(), null)
        idp.close()
        assertIs<SsoSaveResult.Saved>(service.saveOidc(form(enabled = false), null)); assertFalse(service.oidc().enabled == true)
    }

    @Test
    fun `정책 값이 설정에서 그대로 나온다`() {
        service.saveOidc(form().copy(autoCreate = false, linkByEmail = false, allowUnverifiedEmail = true, nameSync = true), null)
        assertEquals(SsoPolicy(autoCreate = false, linkByEmail = false, allowUnverifiedEmail = true, nameSync = true), service.oidcPolicy())
    }

    @Test
    fun `바꾼 설정은 감사 기록에 남지만 비밀 값은 남기지 않는다`() {
        service.saveOidc(form(), null)
        val event = logs.findAll().single { it.action == "site.sso_changed" }
        assertTrue(event.details!!.contains("oidc")); assertTrue(event.details!!.contains("\"secret_changed\":true"), "바꿨는지는 알 수 있어야 한다"); assertFalse(event.details!!.contains(idp.clientSecret)); assertFalse((event.details + event.targetLabel).contains("v1."))
    }

    private fun saml2(enabled: Boolean) = dev.yona.support.FakeSamlIdp().let { Saml2SsoForm(enabled, "사내 SAML", it.entityId, it.ssoUrl, it.certificatePem, "", "", "email", "name", "", true, true, false, false, false, 60) }

    @Test
    fun `SSO 전용 모드에서는 마지막으로 켜진 SSO를 끌 수 없다`() {
        assertIs<SsoSaveResult.Saved>(service.saveOidc(form(), null))
        assertTrue(siteSettings.setSsoOnly(true))
        assertEquals("sso.admin.error.lastProvider", assertIs<SsoSaveResult.Rejected>(service.saveOidc(form(enabled = false), null)).error.messageKey)
        assertTrue(service.oidc().enabled == true, "끄면 사이트 관리자를 뺀 모두가 로그인하지 못한다")
        // 다른 SSO가 켜져 있으면 끌 수 있고, 그러면 남은 쪽이 마지막이다
        assertIs<SsoSaveResult.Saved>(service.saveSaml2(saml2(enabled = true), null))
        assertIs<SsoSaveResult.Saved>(service.saveOidc(form(enabled = false), null))
        assertEquals("sso.admin.error.lastProvider", assertIs<SsoSaveResult.Rejected>(service.saveSaml2(saml2(enabled = false), null)).error.messageKey)
        // 전용 모드를 끄면 모두 끌 수 있다
        assertTrue(siteSettings.setSsoOnly(false))
        assertIs<SsoSaveResult.Saved>(service.saveSaml2(saml2(enabled = false), null))
    }

    private fun rejected(form: OidcSsoForm) = assertIs<SsoSaveResult.Rejected>(service.saveOidc(form, null)).error.messageKey

    @Test
    fun `켤 때 범위에 openid가 없거나 쓸 수 없는 글자가 있으면 거절한다`() {
        for (scopes in listOf("profile email", "openid \"x\"", "openid 한글")) assertEquals("sso.admin.error.invalidScopes", rejected(form().copy(scopes = scopes)), scopes)
        assertIs<SsoSaveResult.Saved>(service.saveOidc(form().copy(scopes = "openid,email"), null))
        assertIs<SsoSaveResult.Saved>(service.saveOidc(form(enabled = false).copy(scopes = "profile"), null))
    }

    @Test
    fun `열보다 긴 값은 500이 아니라 안내로 거절한다`() {
        val base = form(enabled = false)
        for (long in listOf(
            base.copy(issuerUri = "https://idp.example/" + "a".repeat(500)), base.copy(clientId = "a".repeat(256)), base.copy(scopes = "openid " + "a".repeat(255)), base.copy(emailClaim = "a".repeat(101)),
            base.copy(nameClaim = "a".repeat(101)), base.copy(loginIdClaim = "a".repeat(101)), base.copy(clientSecret = "s".repeat(2000))
        )) assertEquals("sso.admin.error.tooLong", rejected(long))
        assertTrue(repository.findAll().isEmpty())
    }

    @Test
    fun `끄는 저장은 확인 시각을 바꾸지 않고 발급자를 바꾸면 이전 발견 값을 지운다`() {
        service.saveOidc(form(), null)
        val checked = java.util.Date(1_000_000_000_000L); repository.findAll().single().let { it.discoveryCheckedDate = checked; repository.saveAndFlush(it) }
        service.saveOidc(form(enabled = false), null)
        assertEquals(checked.time, service.oidc().discoveryCheckedDate!!.time, "연결을 확인하지 않았다"); assertTrue(service.oidcDiscovery() != null)
        service.saveOidc(form(enabled = false, issuer = "https://other.example"), null)
        assertNull(service.oidcDiscovery()); assertNull(service.oidc().discoveryCheckedDate)
    }
}
