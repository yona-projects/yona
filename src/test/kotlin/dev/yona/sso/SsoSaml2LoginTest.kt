package dev.yona.sso

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.sso.Saml2Certificates
import dev.yona.domain.sso.Saml2SsoForm
import dev.yona.domain.sso.SsoSaveResult
import dev.yona.domain.sso.SsoSettingsService
import dev.yona.domain.user.LinkedAccountRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.FakeSamlIdp
import dev.yona.util.SiteUrls
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.transaction.TestTransaction
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * SAML 2 SSO 로그인 흐름(X-16 단계 3, `decisions.md` D-80)을 가짜 IdP로 검증한다. 로그인 시작이 IdP로 보내는 AuthnRequest를 확인하고, OpenSAML로 서명한 응답을 ACS에 보내
 * 기존 세션 로그인으로 이어지는지 본다. 서명, 발급자, 대상, 수신 주소, 만료, 요청 ID가 틀린 응답과 이메일 없음, 잠긴 사용자, 꺼진 설정은 로그인시키지 않는다.
 * 암호화한 어설션과 요청 서명, SP 메타데이터도 확인한다.
 */
@AutoConfigureMockMvc
@Transactional
class SsoSaml2LoginTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var settings: SsoSettingsService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var linked: LinkedAccountRepository
    @Autowired private lateinit var replay: SsoReplayCache
    @Autowired private lateinit var logs: dev.yona.domain.audit.AuditLogRepository
    @Autowired private lateinit var siteUrls: SiteUrls
    @Autowired private lateinit var meters: io.micrometer.core.instrument.MeterRegistry

    private val idp = FakeSamlIdp()
    private var n = 0
    private val stamp = System.nanoTime() % 1_000_000

    private val acs get() = siteUrls.origin() + siteUrls.path("/sso/saml2/acs")
    private val spEntityId get() = siteUrls.origin() + siteUrls.path("/sso/saml2/metadata/saml2")

    private fun configure(enabled: Boolean = true, signRequests: Boolean = false, initiate: Boolean = false) {
        if (signRequests) settings.generateSpKeys("yona.example.com", null)
        val result = settings.saveSaml2(
            Saml2SsoForm(
                enabled = enabled, displayName = "회사 SAML", idpEntityId = idp.entityId, idpSsoUrl = idp.ssoUrl, idpCertificates = idp.certificatePem, spEntityId = "", nameIdFormat = "",
                emailAttribute = "email", nameAttribute = "name", loginIdAttribute = "uid", autoCreate = true, linkByEmail = true, nameSync = false,
                initiateEnabled = initiate, signRequests = signRequests, clockSkewSeconds = 60
            ), null
        )
        assertIs<SsoSaveResult.Saved>(result)
    }

    private fun local(email: String, state: UserState = UserState.ACTIVE) =
        users.save(User(loginId = "sa$n-$stamp".also { n++ }, name = "로컬", email = email, state = state, passwordSalt = "s", password = LegacyPasswordHasher.hash("pw", "s")))

    private class Started(val session: MockHttpSession, val location: String, val requestId: String, val cookies: Array<jakarta.servlet.http.Cookie>)

    private fun start(returnTo: String? = null): Started {
        val session = MockHttpSession()
        val first = mockMvc.perform(get("/sso/saml2/login").session(session).apply { returnTo?.let { param("returnTo", it) } }).andExpect(status().is3xxRedirection).andReturn().response.getHeader("Location")!!
        val sent = mockMvc.perform(get(first).session(session)).andExpect(status().is3xxRedirection).andReturn().response
        val location = sent.getHeader("Location")!!
        assertTrue(location.startsWith(idp.ssoUrl), location)
        return Started(session, location, idp.requestId(location), sent.cookies)
    }

    private fun attributes(email: String? = "kim-$stamp@corp.example", name: String? = "김사원", uid: String? = null) =
        listOfNotNull(email?.let { "email" to listOf(it) }, name?.let { "name" to listOf(it) }, uid?.let { "uid" to listOf(it) }).toMap()

    private fun acsPost(s: Started, samlResponse: String) = mockMvc.perform(post("/sso/saml2/acs").session(s.session).apply { if (s.cookies.isNotEmpty()) cookie(*s.cookies) }.param("SAMLResponse", samlResponse)).andReturn().response


    private fun loggedIn(session: MockHttpSession) = mockMvc.perform(get("/user/editform").session(session)).andReturn().response.status == 200

    private fun flushAudit() { TestTransaction.flagForRollback(); TestTransaction.end(); TestTransaction.start() }

    private fun failureRecorded(): Boolean { flushAudit(); return logs.findAll().any { it.action == "auth.sso_failure" } }

    private fun assertRejected(response: org.springframework.mock.web.MockHttpServletResponse, session: MockHttpSession) {
        assertEquals(303, response.status); assertTrue(response.getHeader("Location")!!.startsWith("/users/loginform"), response.getHeader("Location"))
        assertTrue(!loggedIn(session))
    }

    // --- 시작 ---

    @Test
    fun `설정이 꺼져 있으면 로그인 시작은 404이다`() {
        mockMvc.perform(get("/sso/saml2/login")).andExpect(status().isNotFound)
        configure(enabled = false); mockMvc.perform(get("/sso/saml2/login")).andExpect(status().isNotFound)
    }

    @Test
    fun `로그인 시작은 SP의 Entity ID와 ACS 주소를 담은 AuthnRequest를 IdP로 보낸다`() {
        configure()
        val s = start()
        val xml = idp.requestXml(s.location)
        assertTrue(xml.contains("Destination=\"${idp.ssoUrl}\"")); assertTrue(xml.contains(spEntityId)); assertTrue(xml.contains("AssertionConsumerServiceURL=\"$acs\""))
        assertTrue(!s.location.contains("Signature="))
    }

    @Test
    fun `요청 서명을 켜면 AuthnRequest에 서명이 붙는다`() {
        configure(signRequests = true)
        val s = start()
        assertTrue(s.location.contains("Signature=") && s.location.contains("SigAlg="))
    }

    @Test
    fun `SP 메타데이터는 Entity ID와 ACS 주소와 SP 인증서를 알린다`() {
        configure(signRequests = true)
        val body = mockMvc.perform(get("/sso/saml2/metadata/saml2")).andExpect(status().isOk).andReturn().response.contentAsString
        assertTrue(body.contains("entityID=\"$spEntityId\"")); assertTrue(body.contains(acs)); assertTrue(body.contains("X509Certificate"))
        val certificate = settings.saml2().spCertificate!!.lines().filter { !it.startsWith("-----") }.joinToString("")
        assertTrue(body.replace("\n", "").replace("\r", "").contains(certificate.take(60)))
    }

    @Test
    fun `꺼져 있으면 SP 메타데이터도 열리지 않는다`() {
        mockMvc.perform(get("/sso/saml2/metadata/saml2")).andExpect(status().isNotFound)
        configure(enabled = false); mockMvc.perform(get("/sso/saml2/metadata/saml2")).andExpect(status().isNotFound)
    }

    // --- 성공 ---

    @Test
    fun `새 사용자는 만들어져 로그인되고 원래 가려던 주소로 돌아간다`() {
        configure(); val s = start(returnTo = "/user/editform")
        val response = acsPost(s, idp.response(s.requestId, acs, spEntityId, "subject-new", attributes("new-$stamp@corp.example", "신입")))
        assertEquals(302, response.status); assertEquals("/user/editform", response.getHeader("Location"))
        val user = users.findByEmail("new-$stamp@corp.example")!!
        assertEquals("신입", user.name); assertEquals(UserState.ACTIVE, user.state)
        assertTrue(linked.findAll().any { it.providerKey == "sso-saml2" && it.providerUserId == "${idp.entityId}|subject-new" })
        assertTrue(loggedIn(s.session))
    }

    @Test
    fun `같은 이메일의 기존 계정에 연결해 로그인시키고 로그인 ID 속성을 받는다`() {
        configure(); val user = local("link-$stamp@corp.example"); val s = start()
        val response = acsPost(s, idp.response(s.requestId, acs, spEntityId, "subject-link", attributes("link-$stamp@corp.example")))
        assertEquals(302, response.status); assertTrue(loggedIn(s.session)); assertEquals(1, users.findAll().count { it.email == user.email })
        assertTrue(linked.findAll().any { it.providerKey == "sso-saml2" && it.userCredential?.user?.id == user.id })
    }

    @Test
    fun `이메일 속성이 없으면 NameID가 이메일일 때 그것을 쓴다`() {
        configure(); val s = start()
        val response = acsPost(s, idp.response(s.requestId, acs, spEntityId, "nameid-$stamp@corp.example", emptyMap(), nameIdFormat = "urn:oasis:names:tc:SAML:1.1:nameid-format:emailAddress"))
        assertEquals(302, response.status); assertNotNull(users.findByEmail("nameid-$stamp@corp.example")); assertTrue(loggedIn(s.session))
    }

    @Test
    fun `응답 전체에 서명한 경우도 받는다`() {
        configure(); val s = start()
        val response = acsPost(s, idp.response(s.requestId, acs, spEntityId, "subject-r", attributes("resp-$stamp@corp.example"), signAssertion = false, signResponse = true))
        assertEquals(302, response.status); assertTrue(loggedIn(s.session))
    }

    @Test
    fun `암호화된 어설션은 SP 키로 풀어 로그인시킨다`() {
        settings.generateSpKeys("yona.example.com", null); configure(); val s = start()
        val cert = Saml2Certificates.parseCertificate(settings.saml2().spCertificate!!)
        val response = acsPost(s, idp.response(s.requestId, acs, spEntityId, "subject-enc", attributes("enc-$stamp@corp.example"), encryptFor = cert, signResponse = true))
        assertEquals(302, response.status); assertTrue(loggedIn(s.session))
    }

    @Test
    fun `암호화된 어설션은 응답에 서명이 없으면 풀지 않는다`() {
        settings.generateSpKeys("yona.example.com", null); configure(); val s = start()
        val cert = Saml2Certificates.parseCertificate(settings.saml2().spCertificate!!)
        assertRejected(acsPost(s, idp.response(s.requestId, acs, spEntityId, "subject-enc2", attributes("enc2-$stamp@corp.example"), encryptFor = cert)), s.session)
    }

    @Test
    fun `교체 중인 이전 SP 키로 암호화한 어설션도 푼다`() {
        settings.generateSpKeys("yona.example.com", null)
        val oldCert = Saml2Certificates.parseCertificate(settings.saml2().spCertificate!!)
        settings.generateSpKeys("yona.example.com", null); configure(); val s = start()
        val response = acsPost(s, idp.response(s.requestId, acs, spEntityId, "subject-old", attributes("old-$stamp@corp.example"), encryptFor = oldCert, signResponse = true))
        assertEquals(302, response.status); assertTrue(loggedIn(s.session))
    }

    // --- 거절 ---

    @Test
    fun `다른 키로 서명했거나 서명이 없으면 로그인시키지 않는다`() {
        configure()
        for (variant in listOf(true, false)) {
            val s = start()
            val response = acsPost(s, idp.response(s.requestId, acs, spEntityId, "x", attributes("bad-$stamp-$variant@corp.example"), wrongKey = variant, signAssertion = variant))
            assertRejected(response, s.session)
        }
        assertTrue(users.findByEmail("bad-$stamp-true@corp.example") == null && users.findByEmail("bad-$stamp-false@corp.example") == null)
        assertTrue(failureRecorded())
    }

    @Test
    fun `발급자와 대상과 수신 주소와 요청 ID와 유효 시간이 틀린 응답은 로그인시키지 않는다`() {
        configure()
        val cases = mapOf<String, (Started) -> String>(
            "issuer" to { s -> idp.response(s.requestId, acs, spEntityId, "x", attributes(), issuer = "https://evil.example/idp") },
            "audience" to { s -> idp.response(s.requestId, acs, "https://other-sp.example/", "x", attributes()) },
            "destination" to { s -> idp.response(s.requestId, "https://other.example/acs", spEntityId, "x", attributes(), recipient = acs) },
            "recipient" to { s -> idp.response(s.requestId, acs, spEntityId, "x", attributes(), recipient = "https://other.example/acs") },
            "inResponseTo" to { _ -> idp.response("_another-request", acs, spEntityId, "x", attributes()) },
            "expired" to { s -> idp.response(s.requestId, acs, spEntityId, "x", attributes(), notBefore = java.time.Instant.now().minusSeconds(900), notOnOrAfter = java.time.Instant.now().minusSeconds(600)) },
            "notYet" to { s -> idp.response(s.requestId, acs, spEntityId, "x", attributes(), notBefore = java.time.Instant.now().plusSeconds(900), notOnOrAfter = java.time.Instant.now().plusSeconds(1200)) }
        )
        cases.forEach { (name, build) ->
            val s = start()
            val response = acsPost(s, build(s))
            assertRejected(response, s.session)
        }
        assertTrue(failureRecorded())
    }

    @Test
    fun `같은 응답을 다시 보내면 거절한다`() {
        configure(); val s = start()
        val saml = idp.response(s.requestId, acs, spEntityId, "subject-once", attributes("once-$stamp@corp.example"))
        assertEquals(302, acsPost(s, saml).status)
        val second = MockHttpSession()
        assertRejected(acsPost(Started(second, "", s.requestId, emptyArray()), saml), second)
    }

    @Test
    fun `로그인 시작 없이 도착한 응답은 로그인시키지 않는다`() {
        configure()
        val session = MockHttpSession()
        val response = mockMvc.perform(post("/sso/saml2/acs").session(session).param("SAMLResponse", idp.response(null, acs, spEntityId, "x", attributes("none-$stamp@corp.example")))).andReturn().response
        assertRejected(response, session)
    }

    @Test
    fun `이메일을 알 수 없으면 로그인시키지 않는다`() {
        configure(); val s = start()
        assertRejected(acsPost(s, idp.response(s.requestId, acs, spEntityId, "opaque-id", emptyMap())), s.session)
        assertTrue(failureRecorded())
    }

    @Test
    fun `잠긴 사용자는 로그인시키지 않는다`() {
        configure(); local("lock-$stamp@corp.example", UserState.LOCKED); val s = start()
        assertRejected(acsPost(s, idp.response(s.requestId, acs, spEntityId, "subject-lock", attributes("lock-$stamp@corp.example"))), s.session)
    }

    @Test
    fun `IdP가 실패를 알린 응답은 로그인시키지 않는다`() {
        configure(); val s = start()
        assertRejected(acsPost(s, idp.response(s.requestId, acs, spEntityId, "x", attributes(), statusValue = "urn:oasis:names:tc:SAML:2.0:status:AuthnFailed")), s.session)
    }

    // --- IdP가 시작하는 로그인 ---

    private fun unsolicited(session: MockHttpSession, saml: String, relayState: String? = null) =
        mockMvc.perform(post("/sso/saml2/acs").session(session).param("SAMLResponse", saml).apply { relayState?.let { param("RelayState", it) } }).andReturn().response

    @Test
    fun `IdP 시작 로그인을 켜면 요청 없이 도착한 응답으로 로그인되고 감사 기록에 남는다`() {
        configure(initiate = true); val session = MockHttpSession()
        val response = unsolicited(session, idp.response(null, acs, spEntityId, "subject-idp", attributes("idp-$stamp@corp.example", "포털")), relayState = "/user/editform")
        assertEquals(302, response.status); assertEquals("/user/editform", response.getHeader("Location")); assertTrue(loggedIn(session))
        flushAudit()
        assertTrue(logs.findAll().any { it.action == "auth.login_success" && it.details!!.contains("idp") })
    }

    @Test
    fun `IdP 시작 로그인의 RelayState가 바깥 주소이면 첫 화면으로 보낸다`() {
        configure(initiate = true)
        for (relay in listOf("https://evil.example/x", "//evil.example", "javascript:alert(1)")) {
            val session = MockHttpSession()
            val response = unsolicited(session, idp.response(null, acs, spEntityId, "subject-r$relay".take(20), attributes("relay-${relay.hashCode()}-$stamp@corp.example")), relayState = relay)
            assertEquals("/", response.getHeader("Location"), relay)
        }
    }

    @Test
    fun `IdP 시작 로그인을 꺼 두면 요청 없는 응답을 받지 않는다`() {
        configure(initiate = false); val session = MockHttpSession()
        assertRejected(unsolicited(session, idp.response(null, acs, spEntityId, "x", attributes("off-$stamp@corp.example"))), session)
    }

    @Test
    fun `요청 없이 도착한 응답이 요청 ID를 담고 있으면 거절한다`() {
        configure(initiate = true); val session = MockHttpSession()
        assertRejected(unsolicited(session, idp.response("_forged-request", acs, spEntityId, "x", attributes("forged-$stamp@corp.example"))), session)
    }

    @Test
    fun `같은 어설션을 다시 보내면 거절한다`() {
        configure(initiate = true)
        val saml = idp.response(null, acs, spEntityId, "subject-replay", attributes("replay-$stamp@corp.example"), assertionId = "_replay-$stamp")
        val first = MockHttpSession(); assertEquals(302, unsolicited(first, saml).status); assertTrue(loggedIn(first))
        val second = MockHttpSession(); assertRejected(unsolicited(second, saml), second)
    }

    @Test
    fun `IdP 시작 로그인도 서명과 대상과 만료를 검사한다`() {
        configure(initiate = true)
        val cases = listOf(
            idp.response(null, acs, spEntityId, "x", attributes("a-$stamp@corp.example"), wrongKey = true),
            idp.response(null, acs, "https://other-sp.example/", "x", attributes("b-$stamp@corp.example")),
            idp.response(null, acs, spEntityId, "x", attributes("c-$stamp@corp.example"), notBefore = java.time.Instant.now().minusSeconds(900), notOnOrAfter = java.time.Instant.now().minusSeconds(600)),
            idp.response(null, acs, spEntityId, "x", attributes("d-$stamp@corp.example"), issuer = "https://evil.example/idp")
        )
        cases.forEach { saml -> val session = MockHttpSession(); assertRejected(unsolicited(session, saml), session) }
    }

    @Test
    fun `로그인 결과를 프로토콜별 지표로 센다`() {
        configure()
        fun count(result: String) = meters.find("yona.sso.logins").tags("protocol", "saml2", "result", result, "initiated", "false").counter()?.count() ?: 0.0
        val ok = count("success"); val bad = count("failed")
        val s = start(); acsPost(s, idp.response(s.requestId, acs, spEntityId, "subject-m", attributes("metric-$stamp@corp.example")))
        val f = start(); acsPost(f, idp.response(f.requestId, acs, spEntityId, "x", attributes(), wrongKey = true))
        assertEquals(ok + 1, count("success")); assertEquals(bad + 1, count("failed"))
    }

    @Test
    fun `IdP가 다른 사이트에 있어 세션 쿠키 없이 응답이 와도 로그인되고 원래 가려던 주소로 돌아간다`() {
        // 세션 쿠키는 SameSite=Lax라 다른 사이트가 보내는 POST에 실리지 않는다. SAML 요청을 묶는 전용 쿠키만 온다
        configure(); val session = MockHttpSession(); val first = mockMvc.perform(get("/sso/saml2/login").session(session).param("returnTo", "/user/editform")).andReturn().response
        val sent = mockMvc.perform(get(first.getHeader("Location")!!).session(session).secure(true)).andReturn().response
        val cookie = sent.cookies.single { it.name.startsWith("YONA_SAML") }
        assertTrue(cookie.isHttpOnly && cookie.secure); assertEquals("None", cookie.getAttribute("SameSite"))
        val saml = idp.response(idp.requestId(sent.getHeader("Location")!!), acs, spEntityId, "subject-cross", attributes("cross-$stamp@corp.example"))
        // 쿠키가 없는 다른 브라우저의 응답은 받지 않는다
        val stranger = MockHttpSession(); assertRejected(mockMvc.perform(post("/sso/saml2/acs").session(stranger).param("SAMLResponse", saml)).andReturn().response, stranger)
        val arrived = MockHttpSession(); val response = mockMvc.perform(post("/sso/saml2/acs").session(arrived).cookie(cookie).param("SAMLResponse", saml)).andReturn().response
        assertEquals(302, response.status); assertEquals("/user/editform", response.getHeader("Location")); assertTrue(loggedIn(arrived))
    }

    @Test
    fun `받은 어설션은 Conditions에 만료가 없어도 SubjectConfirmationData의 만료까지 기억한다`() {
        configure(initiate = true); val id = "_long-$stamp"
        val saml = idp.response(null, acs, spEntityId, "subject-long", attributes("long-$stamp@corp.example"), assertionId = id, notOnOrAfter = java.time.Instant.now().plusSeconds(3600), conditionsNotOnOrAfter = null)
        val session = MockHttpSession(); assertEquals(302, unsolicited(session, saml).status); assertTrue(loggedIn(session))
        val later = java.time.Instant.now().plusSeconds(3500)
        assertTrue(!replay.firstUse("${idp.entityId}|$id", later.plusSeconds(60), later), "어설션이 아직 유효한 동안에는 잊지 않는다")
    }

    // --- 진행 중인 요청이 있는데 요청 번호 없이 온 응답 ---

    /** 로그인을 시작한 브라우저가 [saml]을 다른 사이트에서 POST로 받는다. 요청을 묶는 쿠키만 실리고 세션은 이어지지 않는다. */
    private fun arrive(started: Started, saml: String, relayState: String? = null): Pair<MockHttpSession, org.springframework.mock.web.MockHttpServletResponse> {
        val session = MockHttpSession()
        return session to mockMvc.perform(post("/sso/saml2/acs").session(session).cookie(*started.cookies).param("SAMLResponse", saml).apply { relayState?.let { param("RelayState", it) } }).andReturn().response
    }

    @Test
    fun `진행 중인 요청의 쿠키가 있어도 IdP 시작 로그인을 꺼 두면 요청 번호 없는 응답을 받지 않는다`() {
        configure(initiate = false); val s = start(returnTo = "/user/editform")
        val saml = idp.response(null, acs, spEntityId, "attacker", attributes("attacker-$stamp@corp.example"))
        val (session, response) = arrive(s, saml)
        assertRejected(response, session)
        assertEquals(null, users.findByEmail("attacker-$stamp@corp.example"), "계정도 만들지 않는다"); assertTrue(failureRecorded())
    }

    @Test
    fun `진행 중인 요청의 쿠키가 있고 IdP 시작 로그인을 켰으면 요청 번호 없는 응답은 IdP가 시작한 로그인이다`() {
        fun initiatedLogins() = logs.findAll().count { it.action == "auth.login_success" && "idp" in it.details.orEmpty() }
        configure(initiate = true); val before = initiatedLogins()
        val relayed = arrive(start(returnTo = "/user/editform"), idp.response(null, acs, spEntityId, "portal-1", attributes("portal1-$stamp@corp.example")), relayState = "/user/editform/emails")
        assertEquals("/user/editform/emails", relayed.second.getHeader("Location")); assertTrue(loggedIn(relayed.first))
        // 돌아갈 곳을 알리지 않으면 그만둔 로그인이 가려던 곳이 아니라 첫 화면이다
        val plain = arrive(start(returnTo = "/user/editform"), idp.response(null, acs, spEntityId, "portal-2", attributes("portal2-$stamp@corp.example")))
        assertEquals("/", plain.second.getHeader("Location")); assertTrue(loggedIn(plain.first))
        flushAudit()
        assertEquals(before + 2, initiatedLogins())
    }

    @Test
    fun `진행 중인 요청의 번호를 담은 응답은 IdP 시작 로그인을 켜고 끄는 것과 관계없이 받고 다른 번호이면 거절한다`() {
        for (initiate in listOf(false, true)) {
            configure(initiate = initiate)
            val s = start(returnTo = "/user/editform")
            val (session, response) = arrive(s, idp.response(s.requestId, acs, spEntityId, "asked-$initiate", attributes("asked-$initiate-$stamp@corp.example")), relayState = "/user/editform/emails")
            assertEquals("/user/editform", response.getHeader("Location"), "요청한 로그인은 RelayState를 따르지 않는다"); assertTrue(loggedIn(session))
            val (other, wrong) = arrive(start(), idp.response("_someone-else", acs, spEntityId, "x", attributes("wrong-$initiate-$stamp@corp.example")))
            assertRejected(wrong, other)
        }
    }
}
