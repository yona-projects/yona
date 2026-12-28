package dev.yona.domain.webhook

import dev.yona.oauth2server.cimd.AddressPolicy
import org.apache.hc.client5.http.DnsResolver
import org.apache.hc.client5.http.classic.methods.HttpPost
import org.apache.hc.client5.http.config.ConnectionConfig
import org.apache.hc.client5.http.config.RequestConfig
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient
import org.apache.hc.client5.http.impl.classic.HttpClients
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy
import org.apache.hc.core5.http.ContentType
import org.apache.hc.core5.http.io.entity.StringEntity
import org.apache.hc.core5.util.Timeout
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.time.Duration
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext

/** 웹훅의 서버 이름이 내부 주소로 풀려 연결하지 않았다. */
class WebhookAddressBlockedException(host: String) : UnknownHostException("내부 주소로 풀리는 서버입니다: $host")

/** 웹훅을 받은 서버의 응답이다. [body]는 [GuardedWebhookClient.MAX_BODY]바이트까지이다. */
data class WebhookResponse(val status: Int, val body: String)

/**
 * 공인 주소에만 연결하는 웹훅 전송이다. 사이트 관리자가 내부 주소로 가는 웹훅을 막았을 때([dev.yona.domain.site.SiteSettingService.webhookBlockInternal]) 쓴다.
 *
 * - 서버 이름을 풀어 나온 **모든** 주소가 공인 주소([AddressPolicy])여야 하고 하나라도 아니면 [WebhookAddressBlockedException]이다. 숫자로 적은 주소도 같은 검사를 거친다.
 * - 연결은 검사한 바로 그 주소로만 한다. 이름을 다시 풀지 않으므로 검사와 연결 사이에 DNS의 답을 바꿔 피할 수 없다. TLS의 인증서와 서버 이름은 원래 이름으로 확인한다.
 * - 리디렉션을 따라가지 않고 `3xx` 응답을 그대로 돌려준다.
 * - 연결을 다시 쓰지 않으므로 보낼 때마다 새로 검사한다.
 * - 연결을 기다리기 시작한 때부터 [totalTimeout]이 지나면 끊는다. 응답을 조금씩 흘리는 서버가 모든 프로젝트가 함께 쓰는 연결을 계속 쥐지 못하게 하고, 한 서버가 연결을 모두 차지하지도 못하게 한다.
 * - 시스템의 프록시 설정을 쓰지 않는다. 프록시가 이름을 풀면 어느 주소로 가는지 알 수 없다.
 *
 * @param resolver 서버 이름을 주소로 푸는 함수이다. 시험에서 바꾼다
 * @param isAllowed 연결해도 되는 주소인지 정하는 함수이다. 시험에서 바꾼다
 * @param sslContext 서버 인증서를 확인할 TLS 설정이다. 시험에서 바꾼다
 * @param totalTimeout 전송 하나에 쓰는 시간의 한도이다. 응답 본문을 모두 읽을 때까지를 센다
 */
class GuardedWebhookClient(
    connectTimeout: Duration,
    responseTimeout: Duration,
    private val resolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val isAllowed: (InetAddress) -> Boolean = AddressPolicy::isPublic,
    sslContext: SSLContext = SSLContext.getDefault(),
    private val totalTimeout: Duration = responseTimeout
) {

    private val client: CloseableHttpClient = HttpClients.custom()
        .setConnectionManager(
            PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(GuardedResolver()).setTlsSocketStrategy(DefaultClientTlsStrategy(sslContext)).setMaxConnTotal(MAX_CONNECTIONS).setMaxConnPerRoute(MAX_CONNECTIONS_PER_SERVER)
                .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.of(connectTimeout)).build()).build()
        )
        .setDefaultRequestConfig(RequestConfig.custom().setResponseTimeout(Timeout.of(responseTimeout)).build())
        .setConnectionReuseStrategy { _, _, _ -> false }
        .disableRedirectHandling().disableAutomaticRetries().disableContentCompression().disableCookieManagement().disableAuthCaching()
        .build()

    /** [url]에 [payload]를 POST하고 응답을 돌려준다. 내부 주소이면 [WebhookAddressBlockedException], 그 밖의 연결 실패와 시간 초과는 [java.io.IOException]이다. */
    fun post(url: String, headers: Map<String, String>, payload: String): WebhookResponse {
        val request = HttpPost(URI.create(url))
        headers.forEach { (name, value) -> request.setHeader(name, value) }
        request.entity = StringEntity(payload, ContentType.APPLICATION_JSON)
        val expired = AtomicBoolean()
        val deadline = DEADLINES.schedule({ expired.set(true); request.abort() }, totalTimeout.toMillis(), TimeUnit.MILLISECONDS)
        try {
            return receive(request)
        } catch (e: Exception) {
            throw if (expired.get()) SocketTimeoutException("전송이 ${totalTimeout.toSeconds()}초 안에 끝나지 않았습니다.").apply { initCause(e) } else e
        } finally {
            deadline.cancel(false)
        }
    }

    private fun receive(request: HttpPost): WebhookResponse {
        // 본문을 끝까지 읽지 않고 닫을 수 있도록 응답 처리기를 쓰지 않는다
        val response = client.executeOpen(null, request, null)
        try {
            return WebhookResponse(response.code, response.entity?.content?.readNBytes(MAX_BODY)?.toString(Charsets.UTF_8).orEmpty())
        } finally {
            // 먼저 연결을 끊는다. 그대로 닫으면 남은 본문을 끝까지 읽으려 하고, 끊은 뒤에 닫으면 소켓이 닫혔다는 예외가 날 수 있다
            request.abort()
            runCatching { response.close() }
        }
    }

    private inner class GuardedResolver : DnsResolver {

        override fun resolve(host: String): Array<InetAddress> {
            val addresses = resolver(host)
            if (addresses.isEmpty()) throw UnknownHostException(host)
            if (!addresses.all(isAllowed)) throw WebhookAddressBlockedException(host)
            return addresses.toTypedArray()
        }

        override fun resolveCanonicalHostname(host: String): String = host
    }

    companion object {
        /** 응답 본문에서 읽는 최대 바이트이다. */
        const val MAX_BODY = 1 shl 20

        /** 동시에 여는 연결의 최대 수이다. */
        const val MAX_CONNECTIONS = 50

        /** 한 서버에 동시에 여는 연결의 최대 수이다. */
        const val MAX_CONNECTIONS_PER_SERVER = 20

        /** 마감 시간이 지난 전송을 끊는 스레드이다. 끊는 일은 소켓을 닫는 것뿐이라 하나로 충분하다. */
        private val DEADLINES = ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().name("webhook-deadline").factory()).apply { removeOnCancelPolicy = true }
    }
}
