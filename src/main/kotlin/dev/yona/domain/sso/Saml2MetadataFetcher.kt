package dev.yona.domain.sso

import org.springframework.stereotype.Component
import java.net.URI

/**
 * IdP 메타데이터 주소에서 XML을 내려받는다(X-16). 사이트 관리자가 정한 주소만 받으며 https만 허용한다(개발용 루프백만 http). 응답의 크기와 시간 제한은 [SsoDocumentDownloader]가 지키며
 * 다른 주소로의 이동은 따르지 않는다. 사내 IdP를 쓰는 곳이 많아 사설 주소는 막지 않는다([OidcDiscoveryClient]와 같다).
 */
@Component
class Saml2MetadataFetcher {

    /** [url]의 본문이다. 주소가 맞지 않거나 받지 못하면 `null`이다. */
    fun fetch(url: String): String? {
        val uri = runCatching { URI.create(url.trim()) }.getOrNull() ?: return null
        if (SsoAddresses.problem(uri.toString(), allowQuery = true) != null) return null
        return (SsoDocumentDownloader.fetch(uri, "application/samlmetadata+xml, application/xml, text/xml") as? SsoDocumentDownloader.Result.Body)?.bytes?.toString(Charsets.UTF_8)
    }
}
