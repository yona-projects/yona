package dev.yona.markdown

import dev.yona.config.YonaProperties
import org.springframework.stereotype.Component
import java.net.URI

/**
 * 이 사이트의 호스트 이름이다. v1.6 `utils.Config.getHostname()`에 해당한다.
 *
 * 설정 `yona.hostname`이 있으면 그 값을, 없으면 서버의 기본 호스트 이름을 쓰고, 알 수 없으면 `localhost`이다.
 */
@Component
class SiteHostname(private val properties: YonaProperties) {

    /** 호스트 이름이다. */
    fun name(): String {
        if (properties.hostname.isNotEmpty()) return properties.hostname
        return try {
            dev.yona.util.ServerAddress.default().hostName
        } catch (e: Exception) {
            "localhost"
        }
    }

    companion object {
        /**
         * [uri]가 [hostname]이 아닌 다른 호스트를 가리키는지이다. 호스트가 없는 상대 주소와 `mailto:`는 아니다. 이름은 대소문자 없이 전체를 비교한다.
         * 밑줄처럼 이름 규칙에 없는 글자가 든 호스트는 [URI.getHost]가 비어 있으므로 호스트 자리가 있는지로 본다.
         */
        fun external(uri: URI, hostname: String): Boolean = uri.rawAuthority != null && !hostname.equals(uri.host, ignoreCase = true)
    }
}
