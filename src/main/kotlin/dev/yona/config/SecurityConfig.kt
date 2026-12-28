package dev.yona.config

import dev.yona.domain.user.UserRepository
import dev.yona.security.YonaAuthenticationFilter
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.csrf.CookieCsrfTokenRepository
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler
import org.springframework.security.web.firewall.HttpFirewall
import org.springframework.security.web.firewall.StrictHttpFirewall
import org.springframework.security.web.context.SecurityContextHolderFilter

/**
 * Spring Security 설정이다.
 *
 * v1.6은 URL이 아니라 컨트롤러에서 접근 권한을 검사하고(`AccessControl`, `@AnonymousCheck`) 익명 사용자도
 * 하나의 사용자(`User.anonymous`)로 다룬다. 같은 구조를 유지하기 위해 이 설정은 모든 URL을 허용하고,
 * 세션, 쿠키, 토큰으로 사용자를 식별하는 일([YonaAuthenticationFilter])과 응답 보안 헤더만 맡는다.
 *
 * v1.6과 달라지는 점:
 * - CSRF 보호를 켠다(`yona.csrf-protection`, 기본 `true`). v1.6에는 없던 보호이다([refactoring-backlog.md] R-02). 화면이 보내는 상태 변경 요청에는 토큰이 있어야 하고, 새 폼도 토큰을 실어야 한다.
 *   검사할 요청은 [dev.yona.security.YonaCsrfMatcher]가 고른다. `yona.csrf-protection=false`로 끌 수 있다.
 * - `X-Frame-Options`는 `SAMEORIGIN`이다. 레이아웃의 사이드바(`sidebar.scala.html`)가 같은 출처의 iframe을 쓴다.
 * - 캐시 방지 헤더는 켜지 않는다. 켜면 `/assets/` 정적 자원까지 캐시되지 않는다. 캐시를 막아야 하는
 *   응답(로그인 등)은 v1.6처럼 컨트롤러가 직접 헤더를 붙인다.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
class SecurityConfig {

    /**
     * 주소에 `%25`(인코딩된 퍼센트)와 `%2F`를 허용한다. v1.6은 `/`가 든 브랜치 이름 같은 값을 두 번 인코딩해 링크를 만들어(`feature%252Fx`)
     * 주소에 `%2F`가 직접 나오지 않게 한다. 기본 방화벽은 `%25`를 거부하므로 이 링크가 열리지 않는다.
     */
    @Bean
    fun httpFirewall(): HttpFirewall = StrictHttpFirewall().apply {
        setAllowUrlEncodedPercent(true)
        // 두 번 인코딩해 디코딩하면 `%2F`가 남는다. 이 값을 검사에서 거부하지 않는다.
        setAllowUrlEncodedSlash(true)
        // svn 클라이언트는 파일 이름의 `;`를 `%3B`로 보내 커밋한다. 기본 방화벽은 세미콜론이 든 주소를 400으로 막아 이런 이름의 파일을 올릴 수 없다
        setAllowSemicolon(true)
        // Subversion 클라이언트가 보내는 WebDAV 메서드(`PROPFIND`, `MKACTIVITY` 등)를 허용한다. 기본 방화벽은 표준 메서드만 받는다.
        // v1.6 `SvnApp.isWebDavMethod`는 대소문자를 가리지 않으므로 소문자 메서드도 막지 않고 svn 필터로 보낸다. 대소문자를 섞어 쓴 것(`PropFind`)은 보내는 클라이언트가 없어 받지 않는다
        setAllowedHttpMethods(listOf("DELETE", "GET", "HEAD", "OPTIONS", "PATCH", "POST", "PUT") + dev.yona.web.svn.SvnDavService.WEBDAV_METHODS.flatMap { listOf(it, it.lowercase()) })
    }

    @Bean
    fun securityFilterChain(
        http: HttpSecurity, users: UserRepository,
        apiTokens: dev.yona.domain.apitoken.ApiTokenService, tokenFailures: dev.yona.security.TokenFailureLimiter,
        audit: dev.yona.domain.audit.AuditBoundary, properties: YonaProperties,
        oauthTokens: dev.yona.domain.oauth2server.OAuthAccessTokenService, siteSettings: dev.yona.domain.site.SiteSettingService,
        rememberMe: dev.yona.security.YonaRememberMeServices, siteAdmins: dev.yona.domain.user.SiteAdminRepository, authenticator: dev.yona.security.LocalAuthenticator,
        passwordLoginSuccess: dev.yona.web.user.PasswordLoginSuccessHandler, passwordLoginFailure: dev.yona.web.user.PasswordLoginFailureHandler,
        transactions: org.springframework.transaction.support.TransactionTemplate
    ): SecurityFilterChain =
        http
            .csrf { csrf ->
                // 상태를 바꾸는 요청에는 쿠키(XSRF-TOKEN)와 같은 값을 헤더(X-XSRF-TOKEN)나 인자(_csrf)로 보내야 한다. v1.6은 요청 위조 방지가 없었다(R-02)
                if (!properties.csrfProtection) csrf.disable()
                else csrf.csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse()).csrfTokenRequestHandler(CsrfTokenRequestAttributeHandler())
                    .requireCsrfProtectionMatcher(dev.yona.security.YonaCsrfMatcher)
            }
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            .formLogin { it.disable() }
            .httpBasic { it.disable() }
            .logout { it.disable() }
            .headers { headers ->
                // 승인(동의) 화면(X-1)은 다른 곳에 끼워 넣어 클릭을 가로채지 못하도록 DENY이고, 그 밖은 SAMEORIGIN이다
                headers.frameOptions { it.disable() }
                headers.addHeaderWriter { request, response ->
                    response.setHeader("X-Frame-Options", if (request.requestURI.removePrefix(request.contextPath.orEmpty()) == "/oauth2/consent") "DENY" else "SAMEORIGIN")
                }
                headers.cacheControl { it.disable() }
            }
            .addFilterAfter(YonaAuthenticationFilter(users, apiTokens, tokenFailures, audit, oauthTokens, rememberMe), SecurityContextHolderFilter::class.java)
            // 멀티파트 본문은 사용자를 확인한 뒤에 읽는다. 폼의 값을 읽는 요청 위조 검사(CsrfFilter)보다 앞이어야 한다
            .addFilterAfter(dev.yona.web.MultipartBodyFilter(siteAdmins), YonaAuthenticationFilter::class.java)
            .addFilterAfter(dev.yona.security.CsrfCookieFilter(), org.springframework.security.web.csrf.CsrfFilter::class.java)
            // 비밀번호 로그인(POST /users/login)은 스프링의 인증 필터가 처리한다(X-43 3단계, D-129). 요청 위조 검사(CsrfFilter) 뒤에 둔다
            .addFilterBefore(
                dev.yona.web.user.PasswordLoginFilter(authenticator.authenticationManager, passwordLoginSuccess, passwordLoginFailure, transactions),
                org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter::class.java
            )
            .addFilterAfter(dev.yona.mcp.McpAccessFilter(siteSettings, oauthTokens, tokenFailures, audit), YonaAuthenticationFilter::class.java)
            .addFilterAfter(dev.yona.oauth2server.ProtectedResourceChallengeFilter(), YonaAuthenticationFilter::class.java)
            .addFilterAfter(dev.yona.security.AccessDeniedAuditFilter(audit), YonaAuthenticationFilter::class.java)
            .addFilterAfter(dev.yona.observability.UserLogContextFilter(properties.observabilityIdentityInLogs), YonaAuthenticationFilter::class.java)
            .build()
}
