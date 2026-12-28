package dev.yona.sso

import dev.yona.domain.audit.AuditBoundary
import dev.yona.domain.sso.SsoAccountService
import dev.yona.domain.sso.SsoIdentity
import dev.yona.domain.sso.SsoPolicy
import dev.yona.domain.sso.SsoProtocol
import dev.yona.domain.sso.SsoSignInResult
import dev.yona.domain.user.User
import dev.yona.observability.SsoMetrics
import dev.yona.security.LoginSessionService
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.`when`
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.Test
import kotlin.test.assertEquals

/** SSO 로그인을 마친 뒤 돌아갈 주소를 검증한다. 하위 경로에 배포한 서버에서 컨텍스트 경로를 두 번 붙이면 없는 주소로 간다. */
class SsoSignInReturnTest {

    private val identity = SsoIdentity(SsoProtocol.OIDC, "https://idp.example", "sub", "a@example.com", true, "a")
    private val policy = SsoPolicy()

    private val audit = mock(AuditBoundary::class.java)

    private fun landing(contextPath: String, returnTo: String?, started: Boolean = true): String? {
        val accounts = mock(SsoAccountService::class.java)
        `when`(accounts.signIn(identity, policy)).thenReturn(SsoSignInResult.Success(User(id = 1, loginId = "a"), created = false, linked = false))
        val request = MockHttpServletRequest().also { it.contextPath = contextPath }
        returnTo?.let { request.getSession(true)!!.setAttribute(SsoReturn.RETURN_TO, it) }
        val response = MockHttpServletResponse()
        SsoSignInCompleter(accounts, mock(LoginSessionService::class.java) { started }, audit, mock(SsoMetrics::class.java)).complete(request, response, identity, policy)
        return response.redirectedUrl
    }

    @Test
    fun `이미 컨텍스트 경로가 붙은 주소에는 다시 붙이지 않는다`() {
        assertEquals("/yona/owner/project", landing("/yona", "/yona/owner/project"))
        assertEquals("/yona?tab=1", landing("/yona", "/yona?tab=1"))
        assertEquals("/yona", landing("/yona", "/yona"))
    }

    @Test
    fun `컨텍스트 경로가 없는 주소에는 붙인다`() {
        assertEquals("/yona/oauth2/resume", landing("/yona", "/oauth2/resume"))
        assertEquals("/yona/yonaproject/x", landing("/yona", "/yonaproject/x"))
        assertEquals("/yona/", landing("/yona", null))
    }

    @Test
    fun `루트에 배포한 서버에서는 그대로이다`() {
        assertEquals("/owner/project", landing("", "/owner/project"))
    }

    @Test
    fun `로그인시킬 사용자를 정한 뒤에 계정이 잠기면 성공을 남기지 않고 잠김으로 거절한다`() {
        assertEquals("/users/loginform", landing("", "/owner/project", started = false))
        assertEquals(listOf("ssoFailure" to "locked"), mockingDetails(audit).invocations.map { it.method.name to it.arguments[1] })
    }
}
