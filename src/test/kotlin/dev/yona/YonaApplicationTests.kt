package dev.yona

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import dev.yona.support.AbstractIntegrationTest
import org.springframework.core.env.Environment
import kotlin.test.assertEquals

/**
 * 애플리케이션 컨텍스트가 기동되는지 확인하는 스모크 테스트이다. 데이터베이스는 `-Dyona.it.db`로 고른 것이며([dev.yona.support.TestDatabase]) 어느 것이든 같다.
 */
class YonaApplicationTests : AbstractIntegrationTest() {

    @Autowired
    private lateinit var environment: Environment

    @Test
    fun `컨텍스트가 기동되고 애플리케이션 이름을 읽는다`() {
        assertEquals("yona", environment.getProperty("spring.application.name"))
    }
}
