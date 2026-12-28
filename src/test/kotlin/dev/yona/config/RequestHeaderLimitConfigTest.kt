package dev.yona.config

import org.apache.catalina.connector.Connector
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory
import kotlin.test.assertEquals

/** 요청 머리의 한도를 기본으로 넓히되 운영자가 정한 값은 덮지 않는지 검증한다. */
class RequestHeaderLimitConfigTest {

    /** 커넥터에 정한 (머리 합의 한도, 머리 개수의 한도)이다. `null`이면 이 설정이 건드리지 않은 것이다. */
    private fun limits(vararg properties: String): Pair<Int, Int> {
        val connector = Connector().also { it.setProperty("maxHttpRequestHeaderSize", "131072") }
        ApplicationContextRunner().withUserConfiguration(RequestHeaderLimitConfig::class.java).withPropertyValues(*properties).run { context ->
            val factory = TomcatServletWebServerFactory()
            context.getBean(RequestHeaderLimitConfig::class.java).customize(factory)
            factory.connectorCustomizers.forEach { it.customize(connector) }
        }
        return (connector.getProperty("maxHttpRequestHeaderSize") as Int) to (connector.getProperty("maxHeaderCount") as Int)
    }

    @Test
    fun `정하지 않으면 64KB와 500개로 넓힌다`() {
        assertEquals(64 * 1024 to 500, limits())
    }

    @Test
    fun `머리 크기를 직접 정했으면 그 값을 덮지 않고 개수만 넓힌다`() {
        assertEquals(131072 to 500, limits("server.max-http-request-header-size=128KB"))
        assertEquals(131072 to 500, limits("server.maxHttpRequestHeaderSize=128KB"))
    }
}
