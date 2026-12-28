package dev.yona.observability

import com.sun.net.httpserver.HttpServer
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.logging.LoggingSystem
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 수집기 주소를 설정하면 지표, 추적, 로그가 OTLP(HTTP)로 나가는지 모의 수집기로 확인한다(로드맵 X-10 C4, `decisions.md` D-64).
 * 신호별 경로(`/v1/metrics`, `/v1/traces`, `/v1/logs`)와 인증 헤더가 맞아야 한다.
 */
@AutoConfigureMockMvc
// 컨텍스트가 닫힐 때(`@DirtiesContext`) 내보내기를 멈춘다. DB는 컨텍스트마다 고유하다(`TestDatabase`)
@TestPropertySource(properties = ["yona.test.otlp-export=true"])
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OtlpExportTest : AbstractIntegrationTest() {

    companion object {
        private val received = ConcurrentHashMap<String, MutableList<Map<String, String>>>()

        /** 수집기가 받은 본문(모든 신호)이다. 비밀값이 새지 않았는지 검사한다. */
        private val bodies = java.util.Collections.synchronizedList(mutableListOf<ByteArray>())

        /** 신호별 본문이다(경로 -> 본문 목록). */
        private val bodiesByPath = ConcurrentHashMap<String, MutableList<ByteArray>>()
        private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                val body = exchange.requestBody.readAllBytes()
                bodies += body
                bodiesByPath.computeIfAbsent(exchange.requestURI.path) { java.util.Collections.synchronizedList(mutableListOf()) } += body
                received.computeIfAbsent(exchange.requestURI.path) { java.util.Collections.synchronizedList(mutableListOf()) }
                    .add(exchange.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() })
                exchange.responseHeaders.add("Content-Type", "application/x-protobuf")
                exchange.sendResponseHeaders(200, -1); exchange.close()
            }
            start()
        }

        /**
         * 환경 후처리기(`ObservabilityActivation`)는 컨텍스트가 뜨기 전에 환경을 읽으므로 시스템 속성으로 준다(`@DynamicPropertySource`는 그 뒤에 들어간다).
         * 값은 컨텍스트가 만들어지기 전인 클래스 초기화 때 정해진다.
         */
        private val keys = mapOf(
            "otel.exporter.otlp.endpoint" to "http://127.0.0.1:${server.address.port}", "otel.exporter.otlp.headers" to "Authorization=Basic dGVzdA==",
            "management.otlp.metrics.export.step" to "2s", "management.tracing.sampling.probability" to "1.0"
        ).also { it.forEach { (k, v) -> System.setProperty(k, v) } }

        init {
            // 로그 설정은 JVM에서 한 번만 읽는다. 앞선 시험의 컨텍스트가 이미 읽었으면 로그를 내보내는 프로파일(`otlp-logs`)이 적용되지 않으므로 다시 읽게 한다
            resetLogging()
        }

        private fun resetLogging() = LoggingSystem.get(OtlpExportTest::class.java.classLoader).cleanUp()

        @JvmStatic
        @AfterAll
        fun stop() {
            keys.keys.forEach { System.clearProperty(it) }
            server.stop(0)
            resetLogging()
        }
    }

    @Autowired private lateinit var mockMvc: MockMvc

    private fun await(path: String): List<Map<String, String>> {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            received[path]?.let { if (it.isNotEmpty()) return it.toList() }
            mockMvc.perform(get("/nosuch/nosuch/issues")); LoggerFactory.getLogger("dev.yona.test.OtlpExportTest").warn("otlp probe")
            Thread.sleep(500)
        }
        return emptyList()
    }

    @Test
    fun `추적이 수집기 경로로 나가고 인증 헤더가 실린다`() {
        val sent = await("/v1/traces")
        assertTrue(sent.isNotEmpty(), "추적이 나가지 않았다: ${received.keys}")
        assertEquals("Basic dGVzdA==", sent.first()["authorization"])
    }

    @Test
    fun `지표가 수집기 경로로 나가고 인증 헤더가 실린다`() {
        val sent = await("/v1/metrics")
        assertTrue(sent.isNotEmpty(), "지표가 나가지 않았다: ${received.keys}")
        assertEquals("Basic dGVzdA==", sent.first()["authorization"])
    }

    @Test
    fun `경고 로그가 수집기 경로로 나가고 인증 헤더가 실린다`() {
        val sent = await("/v1/logs")
        assertTrue(sent.isNotEmpty(), "로그가 나가지 않았다: ${received.keys}")
        assertEquals("Basic dGVzdA==", sent.first()["authorization"])
    }

    @Test
    fun `쿼리와 Authorization과 Cookie 헤더의 값이 어느 신호에도 새지 않는다`() {
        val secrets = listOf("SECRETQUERYVALUE", "SECRETAUTHVALUE", "SECRETCOOKIEVALUE")
        fun texts(path: String) = bodiesByPath[path].orEmpty().toList().map { String(it, Charsets.ISO_8859_1) }
        // 다른 시험이 보낸 신호와 구별되도록 이 요청만의 경로와 요청 번호를 쓴다
        val marker = "secret-probe-${System.nanoTime()}"; val path = "/nosuch/$marker/issues"
        mockMvc.perform(
            get("$path?token=SECRETQUERYVALUE").header("X-Request-Id", marker).header("Authorization", "token SECRETAUTHVALUE").header("Cookie", "yobi.session=SECRETCOOKIEVALUE")
        )
        LoggerFactory.getLogger("dev.yona.test.OtlpExportTest").warn("otlp secret probe {}", marker)
        // 지표에는 표식이 없다. 요청 전에 모은 묶음이 늦게 올 수 있으므로 요청 뒤에 두 번 더 올 때까지 기다린다
        val metricsBefore = texts("/v1/metrics").size
        fun traced() = texts("/v1/traces").any { it.contains(path) && it.contains(marker) }
        fun logged() = texts("/v1/logs").any { it.contains(marker) }
        fun measured() = texts("/v1/metrics").size >= metricsBefore + 2
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline && !(traced() && logged() && measured())) Thread.sleep(200)
        assertTrue(traced(), "비밀 요청의 추적이 도착하지 않았다: ${received.keys}")
        assertTrue(logged(), "비밀 요청 뒤의 로그가 도착하지 않았다: ${received.keys}")
        assertTrue(measured(), "비밀 요청 뒤의 지표가 도착하지 않았다: ${received.keys}")
        val sent = synchronized(bodies) { bodies.map { String(it, Charsets.ISO_8859_1) } }
        secrets.forEach { secret -> assertTrue(sent.none { it.contains(secret) }, "$secret 이(가) 수집기로 나갔다") }
    }

    @Test
    fun `요청 번호와 서비스 이름과 버전이 추적에 실린다`() {
        val deadline = System.currentTimeMillis() + 30_000
        fun traces() = bodiesByPath["/v1/traces"].orEmpty().toList().map { String(it, Charsets.ISO_8859_1) }
        while (System.currentTimeMillis() < deadline && traces().none { it.contains("trace-req-77") }) {
            mockMvc.perform(get("/nosuch/nosuch/issues").header("X-Request-Id", "trace-req-77")); Thread.sleep(500)
        }
        val text = traces()
        assertTrue(text.any { it.contains("trace-req-77") }, "추적에 요청 번호가 없다")
        assertTrue(text.any { it.contains("service.name") && it.contains("yona") }, "추적에 service.name이 없다")
        assertTrue(text.any { it.contains("service.version") }, "추적에 service.version이 없다")
    }
}
