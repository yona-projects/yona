package dev.yona.domain.webhook

import java.net.URI
import java.net.URISyntaxException

/**
 * 웹훅을 보낼 주소의 규칙이다. `http`와 `https`이고 서버 이름이 있어야 한다. 보내는 쪽([WebhookSender])이 다루지 못하는 주소는 저장해도 한 번도 전송되지 않으므로 등록할 때
 * 거절한다. v1.6은 어떤 글자든 저장했다. 사내 서버로 보내는 정상 사용이 있어 내부 주소는 막지 않는다.
 */
object WebhookAddress {

    /** [url]이 웹훅을 보낼 수 있는 주소이면 `true`이다. */
    fun isValid(url: String): Boolean {
        val uri = try { URI(url) } catch (e: URISyntaxException) { return false }
        return uri.scheme?.lowercase() in SCHEMES && !uri.host.isNullOrEmpty()
    }

    private val SCHEMES = setOf("http", "https")
}
