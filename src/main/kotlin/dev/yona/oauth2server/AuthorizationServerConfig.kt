package dev.yona.oauth2server

import dev.yona.domain.apitoken.TokenHasher
import dev.yona.domain.apitoken.ApiTokenService
import dev.yona.domain.audit.AuditBoundary
import dev.yona.domain.oauth2server.RedirectUris
import dev.yona.domain.user.UserRepository
import dev.yona.security.SessionUserCache
import dev.yona.security.TokenFailureLimiter
import dev.yona.security.TwoFactorGate
import dev.yona.security.YonaAuthenticationFilter
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.security.authentication.AuthenticationProvider
import org.springframework.security.config.Customizer
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer
import org.springframework.security.core.AuthenticationException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.core.oidc.OidcScopes
import org.springframework.security.oauth2.server.authorization.authentication.ClientSecretAuthenticationProvider
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationProvider
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationValidator
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationConsentAuthenticationProvider
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationConsentAuthenticationToken
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings
import org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.DelegatingAuthenticationEntryPoint
import org.springframework.security.web.authentication.Http403ForbiddenEntryPoint
import org.springframework.security.web.context.SecurityContextHolderFilter
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.RequestMatcher
import java.security.MessageDigest
import java.util.function.Consumer

/**
 * OAuth2 인가 서버의 보안 설정이다(추가 개발 항목 X-1, `decisions.md` D-71, `architecture/oauth2-server-plan.md`). 인가 서버 엔드포인트(`/oauth2/authorize`, `/oauth2/token`, `/oauth2/revoke`,
 * `/oauth2/introspect`, `/.well-known/oauth-authorization-server`)만 이 체인이 맡고 나머지 요청은 기존 체인([dev.yona.config.SecurityConfig])이 맡는다. 사용자는 기존과 같은
 * [YonaAuthenticationFilter]로 세션에서 식별하고, 로그인하지 않았으면 기존 로그인 화면으로 보낸다(로그인이 끝나면 `/oauth2/resume`으로 돌아와 요청을 이어 간다).
 *
 * 동적 클라이언트 등록(RFC 7591)은 열지 않는다. 앱은 설정 화면에서 등록하고 CIMD로 가져온 앱도 같은 저장소에서 찾는다.
 */
@Configuration(proxyBeanMethods = false)
class AuthorizationServerConfig {

    @Bean
    @Order(1)
    fun authorizationServerSecurityFilterChain(
        http: HttpSecurity, properties: dev.yona.config.YonaProperties, users: UserRepository, sessionUsers: SessionUserCache, apiTokens: ApiTokenService, tokenFailures: TokenFailureLimiter, audit: AuditBoundary, oauthTokens: dev.yona.domain.oauth2server.OAuthAccessTokenService,
        registeredClients: YonaRegisteredClientRepository, authorizations: YonaOAuth2AuthorizationService, consents: YonaOAuth2AuthorizationConsentService,
        siteSettings: dev.yona.domain.site.SiteSettingService, rememberMe: dev.yona.security.YonaRememberMeServices, idTokenGenerator: org.springframework.beans.factory.ObjectProvider<org.springframework.security.oauth2.server.authorization.token.JwtGenerator>
    ): SecurityFilterChain {
        val configurer = OAuth2AuthorizationServerConfigurer()
        http.securityMatcher(configurer.endpointsMatcher)
            .with(configurer) { server ->
                server.registeredClientRepository(registeredClients).authorizationService(authorizations).authorizationConsentService(consents)
                    .tokenGenerator(DelegatingOAuth2TokenGenerator(*listOfNotNull(YonaTokenGenerator(), idTokenGenerator.getIfAvailable()).toTypedArray()))
                    // 클라이언트 ID 메타데이터 문서(CIMD)를 받는지 알린다(IETF 초안 6절). 관리자 설정을 따른다
                    .authorizationServerMetadataEndpoint { metadata -> metadata.authorizationServerMetadataCustomizer { builder -> builder.claim("client_id_metadata_document_supported", siteSettings.oauthCimdEnabled()) } }
                    .authorizationEndpoint { endpoint -> endpoint.consentPage(CONSENT_PAGE).authorizationRequestConverters { it.add(0, ResourceJoiningConverter()) }.authenticationProviders { providers -> providers.forEach { useRequestValidator(it); useDenial(it, authorizations) } } }
                    .clientAuthentication { auth ->
                        auth.authenticationConverters { it.add(0, PublicClientTokenConverter()) }
                            .authenticationProviders { providers -> providers.forEach { provider -> useSecretHash(provider) }; providers.add(0, PublicClientTokenProvider(registeredClients)) }
                    }
            }
            // 이 체인의 주소는 파일을 받지 않는다. 큰 멀티파트 본문을 읽지 않게 한다
            .addFilterBefore(dev.yona.web.MultipartBodyFilter(null), SecurityContextHolderFilter::class.java)
            .csrf { it.disable() }
            .authorizeHttpRequests { it.requestMatchers(HttpMethod.GET, "/.well-known/oauth-authorization-server", "/.well-known/oauth-authorization-server/**").permitAll().anyRequest().authenticated() }
            .exceptionHandling { exceptions ->
                val entryPoints = linkedMapOf<RequestMatcher, AuthenticationEntryPoint>(PathPatternRequestMatcher.withDefaults().matcher("/oauth2/authorize") to OAuthLoginEntryPoint())
                exceptions.authenticationEntryPoint(DelegatingAuthenticationEntryPoint(entryPoints).also { it.setDefaultEntryPoint(Http403ForbiddenEntryPoint()) })
            }
            .addFilterAfter(YonaAuthenticationFilter(users, sessionUsers, apiTokens, tokenFailures, audit, oauthTokens, rememberMe), SecurityContextHolderFilter::class.java)
            .addFilterAfter(CimdLoginFirstFilter(), YonaAuthenticationFilter::class.java)
        // 동의 폼 제출(POST /oauth2/authorize)만 요청 위조 방지를 건다(oauth-F4). 다른 사이트가 로그인한 사용자 대신 동의를 누르게 하는 길을 막는다.
        // 인가 서버 설정기는 자기 엔드포인트를 CSRF 검사에서 빼므로 설정이 아니라 같은 필터를 이 경로에만 직접 단다. 토큰 교환처럼 외부 클라이언트가 부르는
        // 엔드포인트는 브라우저 요청이 아니므로 대상이 아니다. 동의 화면은 기존 체인이 그리며 같은 쿠키 토큰(XSRF-TOKEN)을 쓴다
        if (properties.csrfProtection) {
            val csrfFilter = org.springframework.security.web.csrf.CsrfFilter(org.springframework.security.web.csrf.CookieCsrfTokenRepository.withHttpOnlyFalse())
            csrfFilter.setRequireCsrfProtectionMatcher(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/oauth2/authorize"))
            csrfFilter.setRequestHandler(org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler())
            http.addFilterBefore(csrfFilter, YonaAuthenticationFilter::class.java)
        }
        return http.build()
    }

    @Bean
    fun authorizationServerSettings(): AuthorizationServerSettings = AuthorizationServerSettings.builder().build()

    private fun useRequestValidator(provider: AuthenticationProvider) {
        if (provider !is OAuth2AuthorizationCodeRequestAuthenticationProvider) return
        provider.setAuthenticationValidator(authorizationRequestValidator())
        // 라이브러리의 기본 조건은 openid 하나만 요청하면 승인을 건너뛴다. 그러면 사용자가 모르는 사이에 앱이 사용자 번호와 토큰을 받으므로, 저장된 승인이 요청 범위를 모두 담을 때만 건너뛴다
        provider.setAuthorizationConsentRequired { context ->
            context.registeredClient.clientSettings.isRequireAuthorizationConsent &&
                context.authorizationConsent?.scopes?.containsAll(requireNotNull(context.authorizationRequest).scopes) != true
        }
    }

    /**
     * 승인 화면의 거부를 처리한다. 거부는 범위 없이 제출된다(허용은 요청한 범위 전체를 보낸다, D-71 10번). 라이브러리는 전에 승인한 범위가 있으면 그것을 합쳐 거부로 보지 않고 인가 코드를 내주므로,
     * 범위가 없으면 그 요청의 인가를 지우고 `access_denied`를 앱에 돌려보낸다. 전에 승인한 범위는 그대로 둔다.
     */
    private fun useDenial(provider: AuthenticationProvider, authorizations: YonaOAuth2AuthorizationService) {
        if (provider !is OAuth2AuthorizationConsentAuthenticationProvider) return
        provider.setAuthorizationConsentCustomizer { context ->
            val submitted = context.getAuthentication<OAuth2AuthorizationConsentAuthenticationToken>()
            if (submitted.scopes.isNotEmpty()) return@setAuthorizationConsentCustomizer
            authorizations.remove(requireNotNull(context.authorization))
            val request = requireNotNull(context.authorizationRequest)
            throw OAuth2AuthorizationCodeRequestAuthenticationException(
                OAuth2Error(OAuth2ErrorCodes.ACCESS_DENIED, "OAuth 2.0 Parameter: client_id", ERROR_URI),
                OAuth2AuthorizationCodeRequestAuthenticationToken(request.authorizationUri, request.clientId, submitted.principal as org.springframework.security.core.Authentication,
                    request.redirectUri?.takeIf { it.isNotBlank() } ?: requireNotNull(context.registeredClient).redirectUris.first(), request.state, request.scopes, null)
            )
        }
    }

    /** 기밀 앱의 비밀 값은 SHA-256 해시로 저장하므로 같은 방식으로 비교한다(비밀 값이 충분히 무작위라 느린 해시가 필요 없다). */
    private fun useSecretHash(provider: AuthenticationProvider) {
        if (provider is ClientSecretAuthenticationProvider) provider.setPasswordEncoder(SecretHashEncoder)
    }

    /**
     * 승인 요청 검증이다. 요청한 리디렉션 주소가 등록한 주소와 맞아야 하고(루프백은 포트를 무시한다, [RedirectUris.matches]), 틀리면 사용자를 그 주소로 보내지 않고 오류 화면을 낸다.
     * 주소를 적지 않으면 등록한 주소가 하나일 때만 그 주소로 보고, `openid` 범위를 요청하면 꼭 적어야 한다(OpenID Connect Core 3.1.2.1).
     * 범위 검증은 라이브러리 기본 규칙(앱의 허용 범위 안)을 그대로 쓴다.
     */
    private fun authorizationRequestValidator(): Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> = Consumer { context ->
        val request = context.getAuthentication<OAuth2AuthorizationCodeRequestAuthenticationToken>()
        val registered = context.registeredClient.redirectUris.toList()
        val requested = request.redirectUri
        val accepted = if (requested.isNullOrBlank()) registered.size == 1 && OidcScopes.OPENID !in request.scopes else RedirectUris.matches(registered, requested)
        if (!accepted) throw redirectUriError(request)
        OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_SCOPE_VALIDATOR.accept(context)
        val resources = ProtectedResources.requested(request.additionalParameters)
        if (resources.isNotEmpty() && !ProtectedResources.allowed(resources)) throw invalidTarget(request, requested?.takeIf { it.isNotBlank() } ?: registered.single())
    }

    /** 요청한 `resource`가 이 서버의 보호 자원이 아니면 앱의 리디렉션 주소로 `invalid_target` 오류를 돌려보낸다(RFC 8707 2절). */
    private fun invalidTarget(request: OAuth2AuthorizationCodeRequestAuthenticationToken, redirectUri: String) = OAuth2AuthorizationCodeRequestAuthenticationException(
        OAuth2Error("invalid_target", "OAuth 2.0 Parameter: resource", ERROR_URI),
        OAuth2AuthorizationCodeRequestAuthenticationToken(request.authorizationUri, request.clientId, request.principal as org.springframework.security.core.Authentication, redirectUri, request.state, request.scopes, request.additionalParameters)
    )

    private fun redirectUriError(request: OAuth2AuthorizationCodeRequestAuthenticationToken) = OAuth2AuthorizationCodeRequestAuthenticationException(
        OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST, "OAuth 2.0 Parameter: redirect_uri", ERROR_URI),
        OAuth2AuthorizationCodeRequestAuthenticationToken(request.authorizationUri, request.clientId, request.principal as org.springframework.security.core.Authentication, null, request.state, request.scopes, request.additionalParameters)
    )

    companion object {
        /** 승인 화면의 주소이다. 라이브러리가 사용자의 승인이 필요하면 여기로 보낸다. */
        const val CONSENT_PAGE = "/oauth2/consent"
        private const val ERROR_URI = "https://datatracker.ietf.org/doc/html/rfc6749#section-4.1.2.1"
    }
}

/** 비밀 값 비교기이다. 저장값은 SHA-256 16진수이고 상수 시간으로 비교한다. 새로 인코딩하는 일은 없다(앱을 만들 때 서비스가 직접 해시한다). */
object SecretHashEncoder : PasswordEncoder {
    override fun encode(rawPassword: CharSequence?): String = TokenHasher.sha256Hex(rawPassword.toString())
    override fun matches(rawPassword: CharSequence?, encodedPassword: String?): Boolean =
        encodedPassword != null && rawPassword != null && MessageDigest.isEqual(encodedPassword.toByteArray(), TokenHasher.sha256Hex(rawPassword.toString()).toByteArray())
}

/**
 * 로그인하지 않고 승인 요청이 오면 요청 전체(주소와 질의)를 세션에 보관하고 기존 로그인 화면으로 보낸다. 로그인 화면은 이동할 주소의 질의를 인코딩해 망가뜨리므로(v1.6 동작) 주소를
 * 직접 넘기지 않고 `/oauth2/resume`을 넘긴다. 로그인(2단계 인증 포함)이 끝나면 그 주소가 보관한 요청으로 돌려보낸다.
 */
class OAuthLoginEntryPoint : AuthenticationEntryPoint {

    override fun commence(request: HttpServletRequest, response: HttpServletResponse, authException: AuthenticationException) {
        val query = request.queryString?.let { "?$it" }.orEmpty()
        // 컨텍스트 경로를 뺀 주소를 보관한다. 이어 갈 때 응답이 다시 붙인다(LocationEncodingFilter)
        request.getSession(true).setAttribute(SAVED_REQUEST, request.requestURI.removePrefix(request.contextPath.orEmpty()) + query)
        response.sendRedirect(request.contextPath + "/users/loginform?redirectUrl=" + RESUME_PATH)
    }

    companion object {
        const val SAVED_REQUEST = "dev.yona.oauth2server.SavedAuthorizationRequest"
        const val RESUME_PATH = "/oauth2/resume"
    }
}

/**
 * 로그인하지 않은 승인 요청의 클라이언트 ID가 문서 주소(CIMD)이면 앱을 찾기 전에 로그인 화면으로 보낸다. 라이브러리는 로그인 여부보다 앱을 먼저 확인하므로, 그대로 두면 처음 보는 앱은
 * 없는 앱이라는 오류가 된다(처음 보는 문서는 로그인한 사용자의 요청에서만 가져온다, [dev.yona.oauth2server.cimd.CimdClientResolver]).
 */
class CimdLoginFirstFilter : org.springframework.web.filter.OncePerRequestFilter() {

    private val authorize = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/oauth2/authorize")
    private val login = OAuthLoginEntryPoint()

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: jakarta.servlet.FilterChain) {
        val signedIn = org.springframework.security.core.context.SecurityContextHolder.getContext().authentication is dev.yona.security.YonaAuthentication
        if (!signedIn && authorize.matches(request) && dev.yona.oauth2server.cimd.CimdDocument.isClientIdUrl(request.getParameter("client_id").orEmpty())) {
            login.commence(request, response, org.springframework.security.authentication.InsufficientAuthenticationException("로그인이 필요하다"))
            return
        }
        chain.doFilter(request, response)
    }
}

/**
 * 이 서버의 보호 자원이다(RFC 8707, 추가 개발 항목 X-6, `decisions.md` D-72 6번): 외부 API(`<출처>/-_-api/v1`)와 MCP 서버(`<출처>/mcp`).
 * 출처는 지금 요청에서 얻는다(역방향 프록시 뒤에서도 [WebAuthnContexts]와 같은 규칙).
 */
object ProtectedResources {

    /** 지금 요청 기준의 서버 주소(출처와 컨텍스트 경로)이다. */
    fun base(request: jakarta.servlet.http.HttpServletRequest): String = dev.yona.web.user.WebAuthnContexts.of(request).origin + request.contextPath.orEmpty()

    fun api(request: jakarta.servlet.http.HttpServletRequest): String = base(request) + "/-_-api/v1"
    fun mcp(request: jakarta.servlet.http.HttpServletRequest): String = base(request) + "/mcp"

    /** 승인 요청의 추가 매개변수에서 `resource` 값들을 읽는다. 반복한 매개변수는 [ResourceJoiningConverter]가 공백으로 이어 한 값으로 만든다. */
    fun requested(additionalParameters: Map<String, Any?>): Set<String> =
        additionalParameters["resource"]?.toString().orEmpty().split(' ').filter { it.isNotBlank() }.toSet()

    /** [resources]가 모두 이 서버의 보호 자원인지이다. 조각(`#`)이 있거나 다른 주소면 거짓이다. */
    fun allowed(resources: Set<String>): Boolean {
        val request = (org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() as? org.springframework.web.context.request.ServletRequestAttributes)?.request ?: return false
        val known = setOf(api(request), mcp(request))
        return resources.all { it in known }
    }
}

/**
 * 반복한 `resource` 매개변수(RFC 8707은 여러 개를 허용한다)를 공백으로 이은 한 값으로 바꾼다. 주소에는 공백이 없으므로 안전하고, 승인 요청의 추가 매개변수가 문자열 배열이면
 * 인가 저장소의 직렬화가 거부하기 때문이다.
 */
class ResourceJoiningConverter : org.springframework.security.web.authentication.AuthenticationConverter {

    private val delegate = org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2AuthorizationCodeRequestAuthenticationConverter()

    override fun convert(request: jakarta.servlet.http.HttpServletRequest): org.springframework.security.core.Authentication? {
        val token = delegate.convert(request) as? OAuth2AuthorizationCodeRequestAuthenticationToken ?: return null
        val raw = token.additionalParameters["resource"] ?: return token
        val joined = (raw as? Array<*>)?.joinToString(" ") ?: (raw as? Collection<*>)?.joinToString(" ") ?: return token
        val parameters = LinkedHashMap(token.additionalParameters).also { it["resource"] = joined }
        return OAuth2AuthorizationCodeRequestAuthenticationToken(token.authorizationUri, token.clientId, token.principal as org.springframework.security.core.Authentication, token.redirectUri, token.state, token.scopes, parameters)
    }
}
