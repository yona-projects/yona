package dev.yona.web.site

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.sso.Saml2Certificates
import dev.yona.domain.sso.SsoSettingsService
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.FakeOidcIdp
import dev.yona.support.FakeSamlIdp
import org.jsoup.Jsoup
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 사이트 관리의 "SSO" 화면(X-16 단계 4, `decisions.md` D-80 6, 15, 19, 21번)을 검증한다. 사이트 관리자만 쓰고, OIDC와 SAML 2 설정을 저장하며, Yona가 IdP에 알릴 값을 보이고,
 * IdP 메타데이터를 가져오고, SP 키를 만들고 올리고 교체한다. 비밀 값(클라이언트 비밀, SP 비밀 키)은 화면에 다시 나오지 않는다.
 */
@AutoConfigureMockMvc
@Transactional
class SiteSsoTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var admins: SiteAdminRepository
    @Autowired private lateinit var settings: SsoSettingsService
    @Autowired private lateinit var ldap: dev.yona.domain.ldap.LdapSettingsService

    private val oidcIdp = FakeOidcIdp()
    private val samlIdp = FakeSamlIdp()
    private var n = 0

    @AfterEach
    fun stop() { oidcIdp.close() }

    private fun user(admin: Boolean = false): User {
        val k = ++n; val salt = LegacyPasswordHasher.generateSalt()
        val u = users.save(User(loginId = "ss$k-${System.nanoTime()}", name = "ss$k", email = "ss$k-${System.nanoTime()}@example.com", state = UserState.ACTIVE, createdDate = Date(), passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        if (admin) admins.save(SiteAdmin(admin = u))
        return u
    }

    private fun login(u: User) = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", u.loginId!!).param("password", "1234")) }

    private fun admin() = login(user(admin = true))

    private fun page(session: MockHttpSession) = Jsoup.parse(mockMvc.perform(get("/sites/sso").session(session)).andReturn().response.contentAsString)

    /** 요청을 보내고 이동 응답을 그대로 돌려준다. */
    private fun flashed(session: MockHttpSession, path: String, vararg params: Pair<String, String>): org.springframework.mock.web.MockHttpServletResponse {
        val request = post(path).session(session); params.forEach { (k, v) -> request.param(k, v) }
        return mockMvc.perform(request).andReturn().response
    }

    /** 요청을 보내고, 이동한 화면을 같은 세션으로 열어 읽는다. 결과 안내는 이 화면에 한 번만 나온다. */
    private fun followed(session: MockHttpSession, path: String, vararg params: Pair<String, String>): String {
        val location = flashed(session, path, *params).getHeader("Location")!!
        return mockMvc.perform(get(java.net.URI.create(location)).session(session)).andExpect(status().isOk).andReturn().response.contentAsString
    }

    private fun assertNotice(html: String, expected: String) {
        val notices = listOf(CHECKED, IDP_UNREACHABLE, LDAP_UNREACHABLE).filter { html.contains(it) }
        assertEquals(listOf(expected), notices)
    }

    /** 바로 연결을 거절하는 로컬 포트이다. */
    private fun closedPort(): Int = java.net.ServerSocket(0).use { it.localPort }

    private fun oidcParams(enabled: Boolean = true, issuer: String = oidcIdp.issuer, secret: String = oidcIdp.clientSecret) = arrayOf(
        "enabled" to enabled.toString(), "displayName" to "회사 계정", "issuerUri" to issuer, "clientId" to oidcIdp.clientId, "clientSecret" to secret, "scopes" to "openid profile email",
        "emailClaim" to "email", "nameClaim" to "name", "loginIdClaim" to "", "autoCreate" to "true", "linkByEmail" to "true", "clockSkewSeconds" to "60"
    )

    private fun samlParams(enabled: Boolean = true, certificates: String = samlIdp.certificatePem, entityId: String = samlIdp.entityId, ssoUrl: String = samlIdp.ssoUrl) = arrayOf(
        "enabled" to enabled.toString(), "displayName" to "회사 SAML", "idpEntityId" to entityId, "idpSsoUrl" to ssoUrl, "idpCertificates" to certificates, "spEntityId" to "", "nameIdFormat" to "",
        "emailAttribute" to "email", "nameAttribute" to "name", "loginIdAttribute" to "", "autoCreate" to "true", "linkByEmail" to "true", "clockSkewSeconds" to "60"
    )

    @Test
    fun `사이트 관리자만 열 수 있다`() {
        mockMvc.perform(get("/sites/sso")).andExpect(status().isForbidden)
        mockMvc.perform(get("/sites/sso").session(login(user()))).andExpect(status().isForbidden)
        mockMvc.perform(post("/sites/sso/oidc").session(login(user()))).andExpect(status().isForbidden)
        mockMvc.perform(post("/sites/sso/saml2/keys/generate").session(login(user()))).andExpect(status().isForbidden)
        mockMvc.perform(get("/sites/sso/saml2/sp-certificate.pem").session(login(user()))).andExpect(status().isForbidden)
        mockMvc.perform(get("/sites/sso").session(admin())).andExpect(status().isOk)
    }

    @Test
    fun `두 구역과 Yona가 IdP에 알릴 값과 사이드 메뉴를 보인다`() {
        val doc = page(admin())
        assertNotNull(doc.selectFirst("ul li a[href\$=/sites/sso]"))
        assertNotNull(doc.selectFirst("form#sso-oidc-form")); assertNotNull(doc.selectFirst("form#sso-saml2-form"))
        assertTrue(doc.selectFirst("#oidc-redirect-uri")!!.text().endsWith("/sso/oidc/callback/oidc"))
        assertTrue(doc.selectFirst("#saml2-acs-url")!!.text().endsWith("/sso/saml2/acs")); assertTrue(doc.selectFirst("#saml2-entity-id")!!.text().endsWith("/sso/saml2/metadata/saml2"))
        assertTrue(doc.selectFirst("#saml2-metadata-url")!!.text().endsWith("/sso/saml2/metadata/saml2"))
    }

    @Test
    fun `화면은 탭으로 나뉘고 저장한 뒤에는 같은 탭이 열린다`() {
        val s = admin()
        val doc = page(s)
        assertEquals(listOf("sso-tab-general", "sso-tab-ldap", "sso-tab-oidc", "sso-tab-saml2", "sso-tab-saml2-keys"), doc.select("#sso-tabs button").map { it.id() })
        assertEquals(listOf("sso-pane-general"), doc.select(".tab-pane.active").map { it.id() })
        for (tab in listOf("ldap", "oidc", "saml2", "saml2-keys")) {
            val active = Jsoup.parse(mockMvc.perform(get("/sites/sso?tab=$tab").session(s)).andReturn().response.contentAsString).select(".tab-pane.active").map { it.id() }
            assertEquals(listOf("sso-pane-$tab"), active)
        }
        assertEquals(listOf("sso-pane-general"), Jsoup.parse(mockMvc.perform(get("/sites/sso?tab=nope").session(s)).andReturn().response.contentAsString).select(".tab-pane.active").map { it.id() })
        assertEquals("/sites/sso?tab=oidc", flashed(s, "/sites/sso/oidc", *oidcParams()).getHeader("Location"))
        assertEquals("/sites/sso?tab=saml2", flashed(s, "/sites/sso/saml2", *samlParams()).getHeader("Location"))
        assertEquals("/sites/sso?tab=saml2-keys", flashed(s, "/sites/sso/saml2/keys/generate").getHeader("Location"))
    }

    private fun ldapParams(enabled: Boolean = true, host: String = "ldap.corp.example", port: String = "389", baseDn: String = "ou=people,dc=corp,dc=example") = arrayOf(
        "enabled" to enabled.toString(), "protocol" to "ldap", "host" to host, "port" to port, "baseDn" to baseDn, "distinguishedNamePostfix" to "ou=people,dc=corp,dc=example", "loginProperty" to "uid",
        "displayNameProperty" to "displayName", "userNameProperty" to "uid", "emailProperty" to "mail", "englishNameAttributeName" to "givenName", "fallbackToLocalLogin" to "true"
    )

    @Test
    fun `LDAP 탭은 저장한 적이 없으면 설정 파일 값임을 알리고 저장하면 화면 값을 보인다`() {
        val s = admin()
        val before = Jsoup.parse(mockMvc.perform(get("/sites/sso?tab=ldap").session(s)).andReturn().response.contentAsString)
        assertNotNull(before.selectFirst("#ldap-from-file")); assertEquals("ldap.forumsys.com", before.selectFirst("input[name=host]")!!.attr("value"))
        val response = flashed(s, "/sites/sso/ldap", *ldapParams())
        assertEquals("/sites/sso?tab=ldap", response.getHeader("Location")); assertTrue(ldap.enabled()); assertEquals("ldap.corp.example", ldap.effective().host)
        val after = Jsoup.parse(mockMvc.perform(get("/sites/sso?tab=ldap").session(s)).andReturn().response.contentAsString)
        assertNull(after.selectFirst("#ldap-from-file")); assertEquals("ldap.corp.example", after.selectFirst("input[name=host]")!!.attr("value")); assertNotNull(after.selectFirst("#ldap-form input[name=enabled][checked]"))
    }

    @Test
    fun `SSO 설정 화면의 글 입력란은 칸 너비를 채우도록 폭 클래스를 가진다 (A-377의 206px 고정 규칙 대상이 아니다)`() {
        // 폭 클래스(w-*)가 없는 글 입력란은 v1.6 모양을 재현하는 규칙(_page.scss, A-377)이 206px로 고정한다. 이 화면은 v2에서 새로 만든 격자 배치라 칸을 채워야 한다
        val s = admin()
        for (tab in listOf("general", "ldap", "oidc", "saml2", "saml2-keys")) {
            val doc = Jsoup.parse(mockMvc.perform(get("/sites/sso?tab=$tab").session(s)).andReturn().response.contentAsString)
            assertNotNull(doc.selectFirst(".tab-content.sso-form"), "$tab 탭: 화면 너비를 한 값으로 맞추는 영역 클래스")
            val narrow = doc.select(".tab-content input.form-control").filter { it.attr("type") in setOf("text", "email", "password", "") }.filterNot { it.hasClass("w-100") }
            assertEquals(emptyList(), narrow.map { it.id().ifEmpty { it.attr("name") } }, "$tab 탭에서 폭 클래스가 없는 글 입력란")
        }
    }

    @Test
    fun `LDAP 탭의 조회용 계정은 DN을 보이고 비밀번호는 다시 보이지 않는다 (D-133)`() {
        val s = admin()
        val before = Jsoup.parse(mockMvc.perform(get("/sites/sso?tab=ldap").session(s)).andReturn().response.contentAsString)
        assertEquals("", before.selectFirst("#ldap-bind-dn")!!.attr("value"))
        assertEquals("password", before.selectFirst("#ldap-bind-password")!!.attr("type"))
        flashed(s, "/sites/sso/ldap", *ldapParams(), "bindDn" to "cn=svc,dc=corp,dc=example", "bindPassword" to "svc-pw-visible?")
        assertEquals("cn=svc,dc=corp,dc=example", ldap.effective().bindDn); assertEquals("svc-pw-visible?", ldap.effective().bindPassword)
        val html = mockMvc.perform(get("/sites/sso?tab=ldap").session(s)).andReturn().response.contentAsString
        val after = Jsoup.parse(html)
        assertEquals("cn=svc,dc=corp,dc=example", after.selectFirst("#ldap-bind-dn")!!.attr("value"))
        assertEquals("", after.selectFirst("#ldap-bind-password")!!.attr("value"), "저장된 비밀번호는 입력란에 채우지 않는다")
        assertTrue(after.selectFirst("#ldap-bind-password")!!.attr("placeholder").isNotBlank(), "저장되어 있음을 알린다")
        assertFalse(html.contains("svc-pw-visible?"), "비밀번호는 화면에 나오지 않는다")
        // 비밀번호 칸을 비워 다시 저장해도 유지된다
        flashed(s, "/sites/sso/ldap", *ldapParams(), "bindDn" to "cn=svc,dc=corp,dc=example", "bindPassword" to "")
        assertEquals("svc-pw-visible?", ldap.effective().bindPassword)
    }

    @Test
    fun `조회용 계정 DN만 보내고 비밀번호가 없으면 저장하지 않는다`() {
        val s = admin()
        flashed(s, "/sites/sso/ldap", *ldapParams(), "bindDn" to "cn=svc,dc=corp,dc=example", "bindPassword" to "")
        assertFalse(ldap.isSaved())
    }

    @Test
    fun `잘못된 LDAP 설정은 저장하지 않는다`() {
        val s = admin()
        flashed(s, "/sites/sso/ldap", *ldapParams(host = "")); flashed(s, "/sites/sso/ldap", *ldapParams(port = "x")); flashed(s, "/sites/sso/ldap", *ldapParams(baseDn = ""))
        assertFalse(ldap.isSaved())
    }

    @Test
    fun `LDAP 연결 확인은 결과를 알린다`() {
        val s = admin()
        java.net.ServerSocket(0).use { open ->
            followed(s, "/sites/sso/ldap", *ldapParams(host = "127.0.0.1", port = open.localPort.toString()))
            assertNotice(followed(s, "/sites/sso/ldap/check"), CHECKED)
        }
        followed(s, "/sites/sso/ldap", *ldapParams(host = "127.0.0.1", port = closedPort().toString()))
        assertNotice(followed(s, "/sites/sso/ldap/check"), LDAP_UNREACHABLE)
        assertEquals("/sites/sso?tab=ldap", flashed(s, "/sites/sso/ldap/check").getHeader("Location"))
    }

    @Test
    fun `일반 탭은 켜진 사내 로그인 방식을 요약해 보인다`() {
        val s = admin()
        flashed(s, "/sites/sso/ldap", *ldapParams())
        val doc = page(s)
        assertEquals("on", doc.selectFirst("#sso-summary-ldap")!!.attr("data-state")); assertEquals("off", doc.selectFirst("#sso-summary-oidc")!!.attr("data-state")); assertEquals("off", doc.selectFirst("#sso-summary-saml2")!!.attr("data-state"))
    }

    @Test
    fun `OIDC 설정을 저장하면 반영되고 클라이언트 비밀 값은 화면에 다시 나오지 않는다`() {
        val s = admin()
        val response = flashed(s, "/sites/sso/oidc", *oidcParams())
        assertTrue(response.status in 300..399); assertTrue(settings.oidc().enabled == true); assertEquals(oidcIdp.issuer, settings.oidc().issuerUri)
        val html = mockMvc.perform(get("/sites/sso").session(s)).andReturn().response.contentAsString
        assertFalse(html.contains(oidcIdp.clientSecret)); assertFalse(html.contains(settings.oidc().clientSecret!!))
        val doc = Jsoup.parse(html)
        assertEquals(oidcIdp.clientId, doc.selectFirst("input[name=clientId]")!!.attr("value")); assertEquals("", doc.selectFirst("input[name=clientSecret]")!!.attr("value"))
        assertNotNull(doc.selectFirst("input[name=enabled][checked]"))
        // 비밀 값을 비워 다시 저장하면 이전 값을 유지한다
        flashed(s, "/sites/sso/oidc", *oidcParams(secret = "")); assertEquals(oidcIdp.clientSecret, settings.oidcClientSecret())
    }

    @Test
    fun `연결할 수 없는 발급자는 저장하지 않고 이유를 알린다`() {
        val s = admin()
        assertNotice(followed(s, "/sites/sso/oidc", *oidcParams(issuer = "http://127.0.0.1:${closedPort()}/nothing")), IDP_UNREACHABLE)
        assertTrue(settings.oidc().enabled != true)
    }

    @Test
    fun `OIDC 연결 확인은 결과를 알린다`() {
        val s = admin(); followed(s, "/sites/sso/oidc", *oidcParams())
        assertNotice(followed(s, "/sites/sso/oidc/check"), CHECKED)
        oidcIdp.close()
        assertNotice(followed(s, "/sites/sso/oidc/check"), IDP_UNREACHABLE)
    }

    @Test
    fun `SAML 2 설정을 저장하고 IdP 인증서 만료일을 보인다`() {
        val s = admin()
        assertTrue(flashed(s, "/sites/sso/saml2", *samlParams()).status in 300..399)
        assertTrue(settings.saml2().enabled == true); assertEquals(samlIdp.entityId, settings.saml2().idpEntityId)
        val doc = page(s)
        assertEquals(samlIdp.ssoUrl, doc.selectFirst("input[name=idpSsoUrl]")!!.attr("value"))
        assertNotNull(doc.selectFirst("#saml2-idp-certificates .idp-cert")); assertFalse(doc.select("#saml2-idp-certificates .idp-cert.expiring").any())
    }

    @Test
    fun `곧 만료되는 인증서에는 경고를 붙인다`() {
        val soon = Saml2Certificates.generate("soon.example.com", java.time.Instant.now().minus(java.time.Duration.ofDays(5 * 365L - 10)))
        val s = admin(); flashed(s, "/sites/sso/saml2", *samlParams(certificates = soon.certificatePem))
        assertTrue(page(s).select("#saml2-idp-certificates .idp-cert.expiring").isNotEmpty())
    }

    @Test
    fun `잘못된 SAML 설정은 저장하지 않는다`() {
        val s = admin()
        flashed(s, "/sites/sso/saml2", *samlParams(certificates = "not a cert")); assertTrue(settings.saml2().enabled != true)
        flashed(s, "/sites/sso/saml2", *samlParams(entityId = "")); assertTrue(settings.saml2().enabled != true)
    }

    @Test
    fun `IdP 메타데이터를 붙여 넣으면 발급자와 주소와 인증서가 채워진다`() {
        val s = admin()
        val xml = """<md:EntityDescriptor xmlns:md="urn:oasis:names:tc:SAML:2.0:metadata" xmlns:ds="http://www.w3.org/2000/09/xmldsig#" entityID="${samlIdp.entityId}"><md:IDPSSODescriptor protocolSupportEnumeration="urn:oasis:names:tc:SAML:2.0:protocol"><md:KeyDescriptor use="signing"><ds:KeyInfo><ds:X509Data><ds:X509Certificate>${samlIdp.certificatePem.lines().filter { !it.startsWith("-----") }.joinToString("")}</ds:X509Certificate></ds:X509Data></ds:KeyInfo></md:KeyDescriptor><md:SingleSignOnService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect" Location="${samlIdp.ssoUrl}"/></md:IDPSSODescriptor></md:EntityDescriptor>"""
        assertTrue(flashed(s, "/sites/sso/saml2/metadata", "metadataXml" to xml).status in 300..399)
        assertEquals(samlIdp.entityId, settings.saml2().idpEntityId); assertEquals(samlIdp.ssoUrl, settings.saml2().idpSsoUrl); assertEquals(1, settings.saml2IdpCertificates().size)
        assertTrue(settings.saml2().enabled != true)
        flashed(s, "/sites/sso/saml2/metadata", "metadataXml" to "<broken"); assertEquals(samlIdp.entityId, settings.saml2().idpEntityId)
        page(s) // 앞의 안내를 읽어 비운다
        assertNotice(followed(s, "/sites/sso/saml2/metadata", "metadataUrl" to "http://127.0.0.1:${closedPort()}/metadata"), IDP_UNREACHABLE); assertEquals(samlIdp.entityId, settings.saml2().idpEntityId)
    }

    @Test
    fun `SP 키를 만들면 인증서를 내려받을 수 있고 비밀 키는 화면에 나오지 않는다`() {
        val s = admin()
        assertNull(settings.saml2().spCertificate)
        flashed(s, "/sites/sso/saml2/keys/generate")
        assertNotNull(settings.saml2().spCertificate)
        val html = mockMvc.perform(get("/sites/sso").session(s)).andReturn().response.contentAsString
        val keyBody = java.util.Base64.getEncoder().encodeToString(settings.saml2SpPrivateKey()!!.encoded).take(80)
        assertFalse(html.contains(keyBody)); assertFalse(html.contains(settings.saml2().spPrivateKey!!))
        assertNotNull(Jsoup.parse(html).selectFirst("#saml2-sp-fingerprint"))
        val pem = mockMvc.perform(get("/sites/sso/saml2/sp-certificate.pem").session(s)).andExpect(status().isOk).andReturn().response
        assertTrue(pem.contentAsString.startsWith("-----BEGIN CERTIFICATE-----")); assertTrue(pem.getHeader("Content-Disposition")!!.contains("attachment"))
    }

    @Test
    fun `키를 다시 만들면 이전 키가 교체 중으로 남고 지울 수 있다`() {
        val s = admin(); flashed(s, "/sites/sso/saml2/keys/generate"); val first = settings.saml2().spCertificate
        flashed(s, "/sites/sso/saml2/keys/generate")
        assertNotEquals(first, settings.saml2().spCertificate); assertEquals(first, settings.saml2().spPreviousCertificate)
        assertNotNull(page(s).selectFirst("#saml2-sp-previous"))
        flashed(s, "/sites/sso/saml2/keys/remove-previous"); assertNull(settings.saml2().spPreviousCertificate)
        assertNull(page(s).selectFirst("#saml2-sp-previous"))
    }

    @Test
    fun `외부 키와 인증서를 올릴 수 있고 짝이 맞지 않으면 거절한다`() {
        val s = admin(); val a = Saml2Certificates.generate("a.example.com"); val b = Saml2Certificates.generate("b.example.com")
        flashed(s, "/sites/sso/saml2/keys/upload", "privateKey" to a.privateKeyPem, "certificate" to b.certificatePem); assertNull(settings.saml2().spCertificate)
        flashed(s, "/sites/sso/saml2/keys/upload", "privateKey" to a.privateKeyPem, "certificate" to a.certificatePem); assertEquals(a.certificatePem.trim(), settings.saml2().spCertificate!!.trim())
    }

    @Test
    fun `요청 서명은 SP 키가 있어야 켤 수 있다`() {
        val s = admin()
        flashed(s, "/sites/sso/saml2", *samlParams(), "signRequests" to "true"); assertTrue(settings.saml2().signRequests != true)
        flashed(s, "/sites/sso/saml2/keys/generate")
        flashed(s, "/sites/sso/saml2", *samlParams(), "signRequests" to "true"); assertTrue(settings.saml2().signRequests == true)
    }

    private companion object {
        /** 연결 확인의 결과로 화면에 나오는 안내이다(영어 문구). */
        const val CHECKED = "The connection was verified."
        const val IDP_UNREACHABLE = "The identity provider could not be reached."
        const val LDAP_UNREACHABLE = "The LDAP server could not be reached."
    }
}
