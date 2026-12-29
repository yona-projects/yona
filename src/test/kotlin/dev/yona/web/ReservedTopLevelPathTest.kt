package dev.yona.web

import dev.yona.domain.user.LoginIdRules
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 새 최상위 주소를 만들면 그 이름의 사용자나 조직이 생기지 않도록 예약어에 더해야 한다(A-28). 등록된 주소의 첫 구간을 모두 모아 확인한다. */
class ReservedTopLevelPathTest : AbstractIntegrationTest() {

    @Autowired @Qualifier("requestMappingHandlerMapping") private lateinit var mapping: RequestMappingHandlerMapping

    @Test
    fun `로그인 ID로 쓸 수 있는 최상위 주소는 모두 예약어이다`() {
        val patterns = mapping.handlerMethods.keys.flatMap { it.patternValues } + dev.yona.mcp.McpAccessFilter.PATH + dev.yona.oauth2server.AuthorizationServerConfig.CONSENT_PAGE
        val first = patterns.map { it.trim('/').substringBefore('/') }.filter { it.isNotEmpty() && '{' !in it && '*' !in it && LoginIdRules.isValidFormat(it) }.toSortedSet()
        assertTrue("users" in first && "oauth2" in first, "$first")
        assertEquals(emptyList(), first.filterNot { LoginIdRules.isReserved(it) })
    }
}
