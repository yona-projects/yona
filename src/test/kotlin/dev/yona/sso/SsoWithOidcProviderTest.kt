package dev.yona.sso

import dev.yona.domain.oauth2server.OAuthClientService
import dev.yona.domain.sso.OidcSsoForm
import dev.yona.domain.sso.SsoSettingsService
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.FakeOidcIdp
import dev.yona.support.OAuthProviderFlow
import org.jsoup.Jsoup
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.util.UriComponentsBuilder
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Yona가 OIDC 제공자이면서(X-40) 사내 IdP로 로그인하는 사이트(X-16)인 조합을 검증한다. Woodpecker 같은 외부 앱이 Yona로 로그인을 요청하면 Yona가 로그인 화면으로 보내고,
 * 사용자가 사내 IdP 단추로 로그인한 뒤 원래의 승인 요청이 이어져 외부 앱이 인가 코드와 ID 토큰을 받는다.
 */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-sso-provider", "yona.oauth2.oidc.signing-key-file=src/test/resources/oauth2/oidc-test-key.pem"])
class SsoWithOidcProviderTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var clientService: OAuthClientService
    @Autowired private lateinit var sso: SsoSettingsService

    private val idp = FakeOidcIdp()
    private val stamp = System.nanoTime() % 1_000_000

    @AfterEach
    fun stop() { idp.close() }

    private fun configureSso() = sso.saveOidc(
        OidcSsoForm(true, "사내 계정", idp.issuer, idp.clientId, idp.clientSecret, "openid profile email", "email", "name", "", true, true, false, false, false, 60), null
    )

    /** 외부 앱(Woodpecker)이다. 승인 요청과 토큰 교환은 로그인 수단에 상관없이 같으므로 공통 흐름을 쓴다. */
    private fun woodpecker() = OAuthProviderFlow(mockMvc, users, clientService, "$stamp")

    /** [start]에서 시작한 사내 IdP 로그인을 가짜 IdP까지 따라가 [token]이 만든 ID 토큰으로 돌아온 응답이다. */
    private fun signInAtIdp(session: MockHttpSession, start: String, token: (nonce: String) -> String): MockHttpServletResponse {
        val first = mockMvc.perform(get(start).session(session)).andReturn().response.getHeader("Location")!!
        val authorizeUrl = if (first.startsWith(idp.issuer)) first else mockMvc.perform(get(first).session(session)).andReturn().response.getHeader("Location")!!
        val params = UriComponentsBuilder.fromUriString(authorizeUrl).build().queryParams
        fun decoded(name: String) = URLDecoder.decode(params.getFirst(name)!!, StandardCharsets.UTF_8)
        idp.nextIdToken = token(decoded("nonce"))
        return mockMvc.perform(get("/sso/oidc/callback/oidc").session(session).param("code", "c1").param("state", decoded("state"))).andReturn().response
    }

    @Test
    fun `외부 앱의 로그인 요청은 사내 IdP 단추로 로그인한 뒤 이어져 인가 코드와 ID 토큰을 받는다`() {
        configureSso(); val app = woodpecker(); val session = MockHttpSession()

        // 로그인하지 않은 사용자의 승인 요청은 로그인 화면으로 가고, 그 화면의 사내 IdP 단추에 돌아갈 곳이 이어 붙는다
        val page = Jsoup.parse(mockMvc.perform(get(app.begin(session)).session(session)).andReturn().response.contentAsString)
        val href = page.selectFirst(".page.full a.sso-login-btn")!!.attr("href")
        assertTrue(href.startsWith("/sso/oidc/login"), href)

        val back = signInAtIdp(session, href) { idp.idToken(it, subject = "corp-sub-1", email = "kim-$stamp@corp.example", name = "김사원") }
        assertEquals(302, back.status); assertEquals("/oauth2/resume", back.getHeader("Location"))

        // ID 토큰의 주체는 SSO로 로그인한 Yona 사용자이다
        assertEquals(users.findByEmail("kim-$stamp@corp.example")!!.id.toString(), app.finish(session).subject)
    }

    @Test
    fun `사내 IdP 로그인이 실패하면 외부 앱에 코드를 주지 않는다`() {
        configureSso(); val app = woodpecker(); val session = MockHttpSession()
        app.begin(session)
        val back = signInAtIdp(session, "/sso/oidc/login?returnTo=/oauth2/resume") { idp.idToken(it, subject = "corp-sub-2", email = "unv-$stamp@corp.example", emailVerified = false) }
        assertTrue(back.getHeader("Location")!!.startsWith("/users/loginform"))
        val resumed = mockMvc.perform(get("/oauth2/resume").session(session)).andReturn().response.getHeader("Location")!!
        assertTrue(resumed.startsWith("/users/loginform"), "로그인하지 않았으면 승인 요청이 이어지지 않는다: $resumed")
    }
}
