package dev.yona.domain.webhook

import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyStore
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 공인 주소에만 연결하는 웹훅 전송을 실제 서버로 검증한다: 검사한 주소로만 연결하기, 섞인 주소와 숫자 주소 거절, 리디렉션을 따라가지 않기, 응답 크기 제한. */
class GuardedWebhookClientTest {

    private val received = CopyOnWriteArrayList<Triple<String, Map<String, String>, String>>()
    private lateinit var server: HttpServer
    private val port get() = server.address.port

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { e ->
            received += Triple(e.requestURI.toString(), e.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString() }, e.requestBody.readBytes().decodeToString())
            when (e.requestURI.path) {
                "/redirect" -> { e.responseHeaders.add("Location", "http://127.0.0.1:$port/inside"); e.sendResponseHeaders(302, -1) }
                "/endless" -> { e.sendResponseHeaders(200, 0); val block = ByteArray(1 shl 16) { 'a'.code.toByte() }; try { while (true) e.responseBody.write(block) } catch (stop: java.io.IOException) { /* 받는 쪽이 끊었다 */ } }
                "/drip" -> { e.sendResponseHeaders(200, 0); try { repeat(100) { e.responseBody.write('a'.code); e.responseBody.flush(); Thread.sleep(200) } } catch (stop: java.io.IOException) { /* 받는 쪽이 끊었다 */ } }
                else -> { val body = """{"thread":{"name":"t"}}""".toByteArray(); e.sendResponseHeaders(201, body.size.toLong()); e.responseBody.write(body) }
            }
            e.close()
        }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool { Thread(it).also { t -> t.isDaemon = true } }
        server.start()
    }

    @AfterEach
    fun stop() = server.stop(0)

    private val loopback = InetAddress.getByAddress("hooks.example.com", byteArrayOf(127, 0, 0, 1))
    private val public = InetAddress.getByAddress("hooks.example.com", byteArrayOf(8, 8, 8, 8))

    /** 시험 서버(127.0.0.1)를 공인 주소로 여기는 전송이다. */
    private fun allowingTestServer(resolver: (String) -> List<InetAddress>) = GuardedWebhookClient(TIMEOUT, TIMEOUT, resolver, { it.isLoopbackAddress })

    @Test
    fun `이름을 한 번만 풀어 그 주소로 연결하고 원래 이름과 머리글과 본문을 보낸다`() {
        val asked = mutableListOf<String>()
        val client = allowingTestServer { asked += it; listOf(loopback) }
        val response = client.post("http://hooks.example.com:$port/hook?a=1", mapOf("Content-Type" to "application/json; charset=utf-8", "User-Agent" to "Yona-Hookshot", "Authorization" to "token s"), """{"text":"한글"}""")
        assertEquals(WebhookResponse(201, """{"thread":{"name":"t"}}"""), response)
        assertEquals(listOf("hooks.example.com"), asked)
        val (uri, headers, body) = received.single()
        assertEquals("/hook?a=1", uri); assertEquals("""{"text":"한글"}""", body)
        assertEquals("hooks.example.com:$port", headers["host"]); assertEquals("application/json; charset=utf-8", headers["content-type"])
        assertEquals("Yona-Hookshot", headers["user-agent"]); assertEquals("token s", headers["authorization"])
    }

    @Test
    fun `보낼 때마다 다시 검사하므로 뒤에 내부 주소로 바뀐 이름은 막는다`() {
        val answers = ArrayDeque(listOf(listOf(loopback), listOf(InetAddress.getByName("10.0.0.5"))))
        val client = allowingTestServer { answers.removeFirst() }
        client.post("http://hooks.example.com:$port/hook", emptyMap(), "{}")
        assertFailsWith<WebhookAddressBlockedException> { client.post("http://hooks.example.com:$port/hook", emptyMap(), "{}") }
        assertEquals(1, received.size)
    }

    @Test
    fun `공인 주소와 내부 주소가 섞인 이름과 숫자로 적은 내부 주소는 연결하지 않는다`() {
        assertFailsWith<WebhookAddressBlockedException> { GuardedWebhookClient(TIMEOUT, TIMEOUT, { listOf(public, loopback) }).post("http://hooks.example.com:$port/hook", emptyMap(), "{}") }
        val client = GuardedWebhookClient(TIMEOUT, TIMEOUT)
        for (host in listOf("127.0.0.1", "localhost", "[::1]", "[::ffff:127.0.0.1]")) assertFailsWith<WebhookAddressBlockedException>(host) { client.post("http://$host:$port/hook", emptyMap(), "{}") }
        assertTrue(received.isEmpty())
    }

    @Test
    fun `리디렉션을 따라가지 않는다`() {
        assertEquals(302, allowingTestServer { listOf(loopback) }.post("http://hooks.example.com:$port/redirect", emptyMap(), "{}").status)
        assertEquals(listOf("/redirect"), received.map { it.first })
    }

    @Test
    fun `끝없는 응답은 정해진 크기까지만 읽는다`() {
        assertEquals(GuardedWebhookClient.MAX_BODY, allowingTestServer { listOf(loopback) }.post("http://hooks.example.com:$port/endless", emptyMap(), "{}").body.length)
    }

    @Test
    fun `TLS 인증서는 연결한 주소가 아니라 원래 서버 이름으로 확인한다`() {
        val keys = KeyStore.getInstance("PKCS12").also { store -> javaClass.getResourceAsStream("/oauth2/cimd-test.p12").use { store.load(it, "changeit".toCharArray()) } }
        val context = SSLContext.getInstance("TLS").apply {
            init(KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, "changeit".toCharArray()) }.keyManagers, TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }.trustManagers, null)
        }
        val tls = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { httpsConfigurator = HttpsConfigurator(context); createContext("/hook") { e -> e.requestBody.readBytes(); e.sendResponseHeaders(200, -1); e.close() }; start() }
        try {
            val client = GuardedWebhookClient(TIMEOUT, TIMEOUT, { listOf(InetAddress.getByAddress(it, byteArrayOf(127, 0, 0, 1))) }, { true }, context)
            assertEquals(200, client.post("https://localhost:${tls.address.port}/hook", emptyMap(), "{}").status)
            assertFailsWith<SSLException> { client.post("https://hooks.example.com:${tls.address.port}/hook", emptyMap(), "{}") }
        } finally { tls.stop(0) }
    }

    @Test
    fun `풀 수 없는 이름은 내부 주소로 세지 않는다`() {
        val failure = assertFailsWith<java.net.UnknownHostException> { GuardedWebhookClient(TIMEOUT, TIMEOUT, { throw java.net.UnknownHostException(it) }).post("http://nowhere.example/hook", emptyMap(), "{}") }
        assertTrue(failure !is WebhookAddressBlockedException)
    }

    private companion object {
        val TIMEOUT: Duration = Duration.ofSeconds(5)
    }

    @Test
    fun `응답을 조금씩 흘리는 서버는 정해진 시간이 지나면 끊는다`() {
        val client = GuardedWebhookClient(TIMEOUT, TIMEOUT, { listOf(loopback) }, { it.isLoopbackAddress }, totalTimeout = Duration.ofSeconds(1))
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(8)) {
            assertFailsWith<java.io.IOException> { client.post("http://hooks.example.com:$port/drip", emptyMap(), "{}") }
        }
        // 끊은 뒤에도 다음 전송은 그대로 된다
        assertEquals(201, client.post("http://hooks.example.com:$port/hook", emptyMap(), "{}").status)
    }
}
