package dev.yona.domain.sso

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** IdP의 발견 문서와 메타데이터를 내려받을 때 멈춘 서버를 끝없이 기다리지 않고, 평문 주소를 받아들이지 않는지 검증한다. */
class SsoDocumentFetchTest {

    private val release = CountDownLatch(1)
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).also { it.executor = java.util.concurrent.Executors.newCachedThreadPool(); it.start() }
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @AfterEach
    fun stop() { release.countDown(); server.stop(0) }

    private fun serve(path: String, status: Int = 200, body: () -> String) = server.createContext(path) { exchange: HttpExchange ->
        val bytes = body().toByteArray(); exchange.sendResponseHeaders(status, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
    }

    @Test
    fun `머리만 보내고 본문을 보내지 않는 서버는 시간 제한에 걸려 실패한다`() {
        server.createContext("/") { exchange -> exchange.sendResponseHeaders(200, 100); exchange.responseBody.flush(); release.await(60, TimeUnit.SECONDS); exchange.close() }
        val discovery = CompletableFuture.supplyAsync { OidcDiscoveryClient().fetch(base) }; val metadata = CompletableFuture.supplyAsync { Saml2MetadataFetcher().fetch("$base/metadata") }
        assertEquals(SsoSaveError.UNREACHABLE, discovery.get(20, TimeUnit.SECONDS).error); assertNull(metadata.get(20, TimeUnit.SECONDS))
    }

    @Test
    fun `200이 아니거나 너무 큰 응답은 받지 않는다`() {
        serve("/missing", 404) { "<none/>" }; serve("/big") { "a".repeat(1024 * 1024 + 1) }; serve("/ok") { "<ok/>" }
        assertNull(Saml2MetadataFetcher().fetch("$base/missing")); assertNull(Saml2MetadataFetcher().fetch("$base/big")); assertEquals("<ok/>", Saml2MetadataFetcher().fetch("$base/ok"))
    }

    private fun discovery(authorization: String = "https://idp.example/authorize", token: String = "https://idp.example/token", jwks: String = "https://idp.example/jwks", userInfo: String? = null): OidcDiscoveryClient.Result {
        runCatching { server.removeContext("/.well-known/openid-configuration") }
        serve("/.well-known/openid-configuration") {
            """{"issuer":"$base","authorization_endpoint":"$authorization","token_endpoint":"$token","jwks_uri":"$jwks"${userInfo?.let { ""","userinfo_endpoint":"$it"""" }.orEmpty()}}"""
        }
        return OidcDiscoveryClient().fetch(base)
    }

    @Test
    fun `발견 문서가 알린 주소도 https여야 하고 루프백만 http를 받는다`() {
        assertNotNull(discovery().discovery); assertNotNull(discovery(token = "$base/token", jwks = "http://localhost:1/jwks").discovery)
        val http = "http://idp.example/x"
        for (result in listOf(discovery(authorization = http), discovery(token = http), discovery(jwks = http), discovery(userInfo = http), discovery(token = "/token"), discovery(jwks = "ftp://idp.example/jwks"))) assertEquals(SsoSaveError.INVALID_DISCOVERY, result.error)
    }
}
