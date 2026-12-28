package dev.yona.domain.sso

import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * IdP의 문서(OIDC 발견 문서, SAML 2 메타데이터)를 내려받는다. 이름 풀이부터 본문을 모두 읽을 때까지를 [TIMEOUT] 안에 끝내고, 본문은 [MAX_BYTES]까지만 받으며, 다른 주소로의 이동은 따르지 않는다.
 * `HttpRequest`의 시간 제한은 응답 머리가 올 때까지만 재므로 본문을 보내지 않는 서버를 막지 못한다. 그래서 전체 시간을 따로 재고 넘으면 요청을 취소한다.
 */
internal object SsoDocumentDownloader {

    /** 요청 전체의 시간 제한이다. */
    val TIMEOUT: Duration = Duration.ofSeconds(10)

    /** 본문의 최대 크기이다. */
    const val MAX_BYTES = 1024 * 1024

    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build()

    /** 내려받은 결과이다. */
    sealed interface Result {
        /** 상태 코드 200으로 받은 본문이다. */
        class Body(val bytes: ByteArray) : Result

        /** 본문이 [MAX_BYTES]보다 크다. */
        data object TooLarge : Result

        /** 연결하지 못했거나 시간이 넘었거나 상태 코드가 200이 아니다. */
        data object Unreachable : Result
    }

    /** [uri]를 받는다. [accept]는 `Accept` 머리의 값이다. */
    fun fetch(uri: URI, accept: String): Result {
        val request = try { HttpRequest.newBuilder(uri).timeout(TIMEOUT).header("Accept", accept).GET().build() } catch (e: IllegalArgumentException) { return Result.Unreachable }
        val deadline = System.nanoTime() + TIMEOUT.toNanos()
        val pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
        return try {
            // 200이 아니거나 시간이 넘으면 본문을 읽지 않고 닫는다. 닫으면 연결이 끊기고 읽던 스레드도 풀려난다
            pending.get(TIMEOUT.toNanos(), TimeUnit.NANOSECONDS).let { response -> response.body().use { body -> if (response.statusCode() == 200) read(body, deadline) else Result.Unreachable } }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            Result.Unreachable
        } catch (e: Exception) {
            Result.Unreachable
        } finally {
            pending.cancel(true)
        }
    }

    /** [body]를 [deadline](`System.nanoTime` 기준)까지 다른 스레드에서 읽고 기다린다. 넘으면 예외이다. */
    private fun read(body: InputStream, deadline: Long): Result {
        val reading = FutureTask { body.readNBytes(MAX_BYTES + 1) }
        Thread.ofVirtual().name("sso-document").start(reading)
        val bytes = reading.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
        return if (bytes.size > MAX_BYTES) Result.TooLarge else Result.Body(bytes)
    }
}

/** IdP의 주소를 받는 규칙이다. */
internal object SsoAddresses {

    private val LOOPBACK = setOf("localhost", "127.0.0.1", "[::1]", "::1")

    /** 주소의 형식 오류를 돌려준다. 맞으면 `null`이다. `https`여야 하고 루프백 주소만 `http`를 받으며 조각이 없어야 한다. 질의는 [allowQuery]일 때만 받는다. */
    fun problem(value: String, allowQuery: Boolean = false): SsoSaveError? {
        val uri = runCatching { URI(value) }.getOrNull()
        val host = uri?.host
        if (uri == null || host == null || uri.scheme?.lowercase() !in setOf("http", "https") || (!allowQuery && uri.rawQuery != null) || uri.rawFragment != null) return SsoSaveError.INVALID_ISSUER
        if (uri.scheme.equals("http", ignoreCase = true) && host.lowercase() !in LOOPBACK) return SsoSaveError.HTTPS_REQUIRED
        return null
    }
}
