package dev.yona.domain.webhook

import dev.yona.config.YonaProperties
import dev.yona.domain.audit.AuditDetails
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.project.Webhook
import dev.yona.domain.project.WebhookThread
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.time.Duration
import java.util.Date
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** 구글 챗 스레드로 묶을 리소스이다. */
data class ThreadTarget(val type: ResourceType, val id: String)

/**
 * 웹훅 주소로 본문을 POST한다. v1.6 `Webhook.sendRequest`(`app/models/Webhook.java:560-640`)에 해당한다.
 *
 * 헤더는 `Content-Type: application/json; charset=utf-8`(Play WS가 문자열 본문에 붙이는 값), `User-Agent: Yona-Hookshot`이고 토큰(`secret`)이 있으면 `Authorization: token <토큰>`이다(v1.6은 끝에 공백이 붙었다, R-45-3).
 * 응답은 기다리지 않고(`yona.background-async=false`이면 기다린다) 2xx가 아니면 상태 코드와 상태 문구를 로그로 남긴다. 연결하지 못해도 로그만 남긴다.
 * 보내는 본문은 비공개 글일 수 있어 디버그 로그에만 남기고, 주소는 경로와 질의에 비밀 토큰이 있을 수 있어(슬랙, 구글 챗) 호스트까지만 남긴다.
 * 응답은 [MAX_RESPONSE_BYTES]까지만 읽고 연결을 끊는다. 응답을 다 받지 못한 채 [requestTimeout]이 지나도 끊는다.
 * 사이트 관리자가 내부 주소로 가는 웹훅을 막았으면 공인 주소에만 연결하는 [GuardedWebhookClient]로 보낸다. 막은 전송은 지표(`result=blocked`)와 로그에 남긴다.
 * 구글 챗 형식은 응답이 2xx이고 이 리소스의 스레드가 아직 없고 응답에 `thread.name`이 있으면 그 이름을 스레드로 저장해 다음 알림을 같은 스레드로 보낸다.
 */
@Component
class WebhookSender(
    private val properties: YonaProperties,
    private val threads: WebhookThreadRepository,
    private val webhooks: WebhookRepository,
    transactionManager: PlatformTransactionManager,
    private val metrics: dev.yona.observability.CollaborationMetrics,
    private val siteSettings: dev.yona.domain.site.SiteSettingService
) {

    private val log = LoggerFactory.getLogger(javaClass)
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS)).build()
    private val guarded by lazy { GuardedWebhookClient(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS), requestTimeout) }
    private val transaction = TransactionTemplate(transactionManager)
    private val mapper = JsonMapper.builder().build()

    /** 전송 하나에 쓰는 시간의 한도이다. 시험에서 줄인다. */
    internal var requestTimeout: Duration = Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS)

    /** `Authorization` 머리글 값이다. v1.6은 끝에 공백이 붙어 서버가 잘라 내야 했다(R-45-3). */
    internal fun authorizationValue(secret: String): String = "token $secret"

    /**
     * [webhook]에 [payload]를 보낸다. [target]이 있으면 응답에서 스레드를 저장한다.
     *
     * 호출한 트랜잭션이 있으면 커밋된 뒤에 보내고, 되돌리면 보내지 않는다. 먼저 보내면 받는 쪽이 아직 없는 이슈를 조회하거나 생기지 않은 일을 알리게 된다(A-697).
     * `yona.background-async=false`(시험용)이면 바로 보낸다.
     */
    fun send(webhook: Webhook, payload: String, target: ThreadTarget? = null) {
        val url = webhook.payloadUrl.orEmpty()
        val secret = webhook.secret
        val webhookId = requireNotNull(webhook.id)
        val dispatch = if (siteSettings.webhookBlockInternal()) ::dispatchGuarded else ::dispatch
        if (properties.backgroundAsync && TransactionSynchronizationManager.isActualTransactionActive() && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                override fun afterCommit() = dispatch(webhookId, url, secret, payload, target)
            })
        } else {
            dispatch(webhookId, url, secret, payload, target)
        }
    }

    private fun dispatch(webhookId: Long, url: String, secret: String?, payload: String, target: ThreadTarget?) {
        log.debug("[Webhook] Request payload of the webhook {}: {}", webhookId, payload)
        try {
            val builder = HttpRequest.newBuilder(URI.create(url)).timeout(requestTimeout)
                .header("Content-Type", "application/json; charset=utf-8").header("User-Agent", "Yona-Hookshot").POST(HttpRequest.BodyPublishers.ofString(payload))
            if (!secret.isNullOrBlank()) builder.header("Authorization", authorizationValue(secret))
            val request = builder.build()
            if (properties.backgroundAsync) {
                val exchange = client.sendAsync(request, BODY)
                // 요청의 제한 시간은 응답 머리글까지만 센다. 본문을 조금씩 흘리는 서버와의 연결이 쌓이지 않게 본문까지 센 시간이 지나면 끊는다
                exchange.copy().orTimeout(requestTimeout.toMillis(), TimeUnit.MILLISECONDS).whenComplete { response, error ->
                    if (error is TimeoutException) exchange.cancel(true)
                    if (error != null) unreachable(webhookId, url) else handle(webhookId, response, target)
                }
            } else {
                handle(webhookId, client.send(request, BODY), target)
            }
        } catch (e: Exception) {
            unreachable(webhookId, url)
        }
    }

    /** 공인 주소에만 보낸다. `yona.background-async=true`이면 응답을 기다리지 않도록 별도 스레드에서 보낸다. */
    private fun dispatchGuarded(webhookId: Long, url: String, secret: String?, payload: String, target: ThreadTarget?) {
        val headers = linkedMapOf("Content-Type" to "application/json; charset=utf-8", "User-Agent" to "Yona-Hookshot")
        if (!secret.isNullOrBlank()) headers["Authorization"] = authorizationValue(secret)
        val work = Runnable {
            try {
                val response = guarded.post(url, headers, payload)
                handle(webhookId, response.status, response.body, target)
            } catch (e: WebhookAddressBlockedException) {
                metrics.webhookBlocked()
                log.warn("[Webhook] Blocked a request to an internal address: {} (webhook {})", URI.create(url).host, webhookId)
            } catch (e: Exception) {
                unreachable(webhookId, url)
            }
        }
        if (properties.backgroundAsync) Thread.ofVirtual().name("webhook-$webhookId").start(work) else work.run()
    }

    private fun unreachable(webhookId: Long, url: String) {
        metrics.webhookUnreachable()
        log.info("[Webhook] Request failed at given payload URL: {} (webhook {})", AuditDetails.safeUrl(url)?.let { ORIGIN.find(it)?.value }.orEmpty(), webhookId)
    }

    private fun handle(webhookId: Long, response: HttpResponse<String>, target: ThreadTarget?) = handle(webhookId, response.statusCode(), response.body(), target)

    private fun handle(webhookId: Long, status: Int, body: String, target: ThreadTarget?) {
        metrics.webhook(status)
        if (status < 200 || status >= 300) {
            // v1.6는 두 번째 값으로 응답 본문이 아니라 상태 문구(getStatusText)를 기록한다
            log.info("[Webhook] Request responded code  {}: {}", status, statusText(status))
            return
        }
        if (target == null) return
        try {
            val name = mapper.readTree(body).path("thread").path("name").asString("")
            // 이름이 없는 스레드를 저장하면 다음 알림이 빈 이름으로 나가고 나중에 온 이름도 저장하지 못한다
            if (name.isBlank()) return
            transaction.executeWithoutResult {
                if (threads.findFirstByWebhookIdAndResourceTypeAndResourceId(webhookId, target.type, target.id) == null) {
                    threads.save(WebhookThread(webhook = webhookReference(webhookId), resourceType = target.type, resourceId = target.id, threadId = name, createdAt = Date()))
                }
            }
        } catch (e: Exception) {
            log.info("[Webhook] Failed to keep the thread of the webhook {}", webhookId, e)
        }
    }

    private fun webhookReference(id: Long): Webhook = webhooks.getReferenceById(id)

    private companion object {
        const val CONNECT_TIMEOUT_SECONDS = 10L
        const val REQUEST_TIMEOUT_SECONDS = 120L

        /** 응답 본문에서 읽는 최대 바이트이다. 쓰는 값은 구글 챗의 스레드 이름뿐이다. */
        const val MAX_RESPONSE_BYTES = 1L shl 20

        /** 응답을 [MAX_RESPONSE_BYTES]까지만 읽는다. 넘으면 연결을 끊고 읽은 데까지를 돌려준다. */
        val BODY = HttpResponse.BodyHandler { LimitedText(MAX_RESPONSE_BYTES.toInt()) }

        /** 주소의 스킴과 호스트, 포트이다. */
        val ORIGIN = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://[^/]*")
    }

    /** HTTP 상태 문구이다 (예: `Not Found`). 알 수 없는 코드는 빈 문자열이다 (v1.6 `WSResponse.getStatusText`). */
    private fun statusText(status: Int): String = org.springframework.http.HttpStatus.resolve(status)?.reasonPhrase.orEmpty()
}

/** 응답 본문을 [limit]바이트까지만 UTF-8 글로 모으는 수신기이다. 더 오면 받기를 그만두고 모은 글로 끝낸다. */
private class LimitedText(private val limit: Int) : HttpResponse.BodySubscriber<String> {

    private val result = CompletableFuture<String>()
    private val buffer = ByteArrayOutputStream()
    private lateinit var subscription: Flow.Subscription

    override fun getBody(): CompletionStage<String> = result

    override fun onSubscribe(subscription: Flow.Subscription) {
        this.subscription = subscription
        subscription.request(1)
    }

    override fun onNext(item: List<ByteBuffer>) {
        for (part in item) {
            val bytes = ByteArray(minOf(part.remaining(), limit - buffer.size()))
            part.get(bytes)
            buffer.writeBytes(bytes)
        }
        if (buffer.size() < limit) subscription.request(1) else { subscription.cancel(); onComplete() }
    }

    override fun onError(error: Throwable) { result.completeExceptionally(error) }

    override fun onComplete() { result.complete(buffer.toString(Charsets.UTF_8)) }
}
