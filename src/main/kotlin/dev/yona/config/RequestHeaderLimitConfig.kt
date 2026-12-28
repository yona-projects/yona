package dev.yona.config

import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory
import org.springframework.boot.web.server.WebServerFactoryCustomizer
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment

/**
 * 요청 머리의 한도를 Mercurial 클라이언트에 맞게 넓힌다. Mercurial은 긴 인자(머리가 많은 저장소의 `getbundle`)를 `X-HgArg-N` 머리 여럿에 나눠 보내는데,
 * Tomcat 기본값(머리 합 8KB, 100개)을 넘으면 400으로 거절되어 큰 저장소를 복제하거나 가져오지 못한다. 합은 `server.max-http-request-header-size`,
 * 개수는 커넥터 설정으로만 바꿀 수 있어 함께 여기에서 정한다.
 * 운영자가 `server.max-http-request-header-size`를 직접 정했으면 그 값을 덮지 않는다(스프링 부트가 이미 커넥터에 넣었다).
 */
@Configuration
class RequestHeaderLimitConfig(private val environment: Environment) : WebServerFactoryCustomizer<TomcatServletWebServerFactory> {

    override fun customize(factory: TomcatServletWebServerFactory) {
        val sizeChosen = Binder.get(environment).bind("server.max-http-request-header-size", String::class.java).isBound
        factory.addConnectorCustomizers({ connector ->
            if (!sizeChosen) connector.setProperty("maxHttpRequestHeaderSize", MAX_HEADER_BYTES.toString())
            connector.setProperty("maxHeaderCount", MAX_HEADER_COUNT.toString())
        })
    }

    private companion object {
        const val MAX_HEADER_BYTES = 64 * 1024
        const val MAX_HEADER_COUNT = 500
    }
}
