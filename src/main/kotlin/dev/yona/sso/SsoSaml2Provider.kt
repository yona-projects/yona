package dev.yona.sso

import dev.yona.domain.sso.SsoSettingsService
import org.opensaml.saml.saml2.core.Assertion
import org.opensaml.saml.saml2.core.Response
import org.opensaml.saml.saml2.assertion.SAML2AssertionValidationParameters
import org.springframework.security.authentication.AuthenticationProvider
import org.springframework.security.core.Authentication
import org.springframework.security.saml2.core.Saml2Error
import org.springframework.security.saml2.provider.service.authentication.AbstractSaml2AuthenticationRequest
import org.springframework.security.saml2.provider.service.authentication.OpenSaml5AuthenticationProvider
import org.springframework.security.saml2.provider.service.authentication.Saml2AuthenticationException
import org.springframework.security.saml2.provider.service.authentication.Saml2AuthenticationToken
import java.time.Duration
import java.time.Instant
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes

/**
 * SAML 2 응답을 검증하는 인증 제공자이다(X-16, `decisions.md` D-80 15, 23번). 서명(응답 또는 어설션), 발급자, 대상(Audience), 수신 주소(Destination, Recipient), 요청 ID(InResponseTo),
 * 유효 시간 검증은 스프링 시큐리티의 [OpenSaml5AuthenticationProvider]에 맡기고 허용 시계 오차만 설정에서 읽어 준다.
 *
 * 우리가 보낸 요청에 대한 응답은 요청 ID로 짝을 짓는다. **요청 없이 도착한 응답(IdP가 시작한 로그인)은 관리자가 켠 경우에만** 받고, 이때는 요청 ID가 없어야 하며
 * 같은 어설션의 재사용을 [SsoReplayCache]로 막는다. 진행 중인 요청이 있어도 응답이 그 요청의 ID를 담지 않았으면 요청 없이 도착한 응답이다. 스프링 시큐리티는 ID가 틀린 것만 거절하고
 * 없는 것은 통과시키므로 여기서 가린다. 그대로 두면 공격자가 자기 응답을 로그인을 시작한 다른 사람의 브라우저에 보내 자기 계정으로 로그인시킬 수 있다.
 */
class SsoSaml2Provider(private val settings: SsoSettingsService, private val replay: SsoReplayCache) : AuthenticationProvider {

    private val delegate = OpenSaml5AuthenticationProvider().apply {
        setAssertionValidator(OpenSaml5AuthenticationProvider.createDefaultAssertionValidatorWithParameters { parameters ->
            parameters[SAML2AssertionValidationParameters.CLOCK_SKEW] = Duration.ofSeconds(skew())
        })
        val standard = OpenSaml5AuthenticationProvider.createDefaultResponseAuthenticationConverter()
        setResponseAuthenticationConverter { token ->
            // 서명과 유효 시간을 확인하고 암호를 푼 뒤이다. 어설션을 쓴 것으로 적기 전에 요청과 짝이 맞는지부터 본다
            if (!answers(token.response, token.token.authenticationRequest)) acceptInitiated()
            token.response.assertions.forEach { assertion ->
                val issuer = assertion.issuer?.value.orEmpty()
                if (!replay.firstUse("$issuer|${assertion.id}", expiryOf(assertion).plusSeconds(skew()))) throw Saml2AuthenticationException(Saml2Error("assertion_replayed", "이미 받은 어설션이다"))
            }
            standard.convert(token)
        }
    }

    /**
     * 어설션을 기억해야 하는 시각이다. IdP는 만료를 `Conditions`와 `SubjectConfirmationData`에 따로 적을 수 있고 한쪽만 적기도 하므로 가장 늦은 값을 쓴다. 어디에도 없으면 [MAX_REMEMBER_SECONDS]초이다.
     */
    private fun expiryOf(assertion: Assertion): Instant =
        (assertion.subject?.subjectConfirmations.orEmpty().mapNotNull { it.subjectConfirmationData?.notOnOrAfter } + listOfNotNull(assertion.conditions?.notOnOrAfter)).maxOrNull() ?: Instant.now().plusSeconds(MAX_REMEMBER_SECONDS)

    private fun skew() = (settings.saml2().clockSkewSeconds ?: 60).toLong()

    override fun authenticate(authentication: Authentication): Authentication? {
        val token = authentication as? Saml2AuthenticationToken ?: return null
        // 진행 중인 요청이 없으면 응답을 읽어 볼 것도 없이 요청 없는 응답이다
        if (token.authenticationRequest == null) requireInitiateEnabled()
        return delegate.authenticate(authentication)
    }

    /** [response]나 그 어설션이 [request]의 ID를 담아 그 요청의 답임을 밝혔으면 `true`이다. ID가 다른 응답은 앞선 검증이 이미 거절했다. */
    private fun answers(response: Response, request: AbstractSaml2AuthenticationRequest?): Boolean {
        val id = request?.id ?: return false
        return response.inResponseTo == id || response.assertions.any { assertion ->
            assertion.subject?.subjectConfirmations.orEmpty().any { it.subjectConfirmationData?.inResponseTo == id }
        }
    }

    private fun requireInitiateEnabled() {
        if (settings.saml2().initiateEnabled != true) throw Saml2AuthenticationException(Saml2Error("unsolicited_response", "요청 없이 도착한 응답은 받지 않는다"))
    }

    /** 요청 없이 도착한 응답을 받아도 되는지 확인하고 IdP가 시작한 로그인으로 표시한다. 그만둔 로그인이 가려던 곳은 이 로그인과 무관하므로 버린다. */
    private fun acceptInitiated() {
        requireInitiateEnabled()
        val request = (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request ?: return
        request.setAttribute(SsoReturn.INITIATED, true)
        request.removeAttribute(SsoReturn.RETURN_TO)
        request.getSession(false)?.removeAttribute(SsoReturn.RETURN_TO)
    }

    override fun supports(authentication: Class<*>): Boolean = delegate.supports(authentication)

    private companion object { const val MAX_REMEMBER_SECONDS = 600L }
}
