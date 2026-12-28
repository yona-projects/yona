package dev.yona.domain.webhook

import dev.yona.oauth2server.cimd.AddressPolicy
import java.net.URI
import java.net.URISyntaxException

/**
 * 웹훅을 보낼 주소의 규칙이다. `http`와 `https`이고 서버 이름이 있어야 한다. 보내는 쪽([WebhookSender])이 다루지 못하는 주소는 저장해도 한 번도 전송되지 않으므로 등록할 때
 * 거절한다. v1.6은 어떤 글자든 저장했다. 사내 서버로 보내는 정상 사용이 있어 내부 주소([isInternal])는 사이트 관리자가 막았을 때만 거절한다
 * ([dev.yona.domain.site.SiteSettingService.webhookBlockInternal]).
 */
object WebhookAddress {

    /** [url]이 웹훅을 보낼 수 있는 주소이면 `true`이다. */
    fun isValid(url: String): Boolean {
        val uri = try { URI(url) } catch (e: URISyntaxException) { return false }
        return uri.scheme?.lowercase() in SCHEMES && !uri.host.isNullOrEmpty()
    }

    /** [url]의 서버가 공인 주소가 아닌 곳으로 풀리면 `true`이다. 풀 수 없는 이름은 `false`이다. 보낼 때는 [GuardedWebhookClient]가 연결할 주소로 다시 본다. */
    fun isInternal(url: String): Boolean = !AddressPolicy.isPublicHost(URI(url).host)

    private val SCHEMES = setOf("http", "https")
}
