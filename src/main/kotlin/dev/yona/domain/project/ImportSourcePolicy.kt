package dev.yona.domain.project

import dev.yona.oauth2server.cimd.AddressPolicy
import java.net.InetAddress
import java.net.URI

/**
 * 프로젝트 가져오기가 받는 원격 저장소 주소의 범위를 정한다(R-46-3, 보안 점검 M-12).
 *
 * `http`, `https`, `ssh`, `git` 스킴과 `사용자@호스트:경로`(scp 형식)만 받고, 호스트가 내부 주소로 풀리면 거절한다. 서버가 내부 서비스에 대신
 * 연결하게 만드는 공격(SSRF)을 막기 위해서이다. 내부 주소의 기준은 CIMD 문서를 가져올 때 쓰는 [AddressPolicy.isPublic]과 같다(RFC 6890의 특수 용도 주소 전체).
 * 이전에는 Java의 `isLoopbackAddress`, `isLinkLocalAddress`, `isSiteLocalAddress`만 보아 공유 주소 공간(`100.64.0.0/10`)과 IPv6 고유 로컬(`fc00::/7`)을 놓쳤다.
 *
 * 리디렉션으로 넘겨받은 주소는 연결할 때 [dev.yona.repository.GuardedHttpConnections](Git)와 hg4j의 주소 정책(Mercurial)이 본다. 한계: 검사 뒤에 이름을 다시 풀기 때문에 DNS
 * 재바인딩은 막지 못한다. 명세는 `web/import.md`를 본다.
 */
object ImportSourcePolicy {

    private val SCP_FORM = Regex("^[\\w.-]+@([\\w.-]+):.+")
    private val SCHEMES = setOf("http", "https", "ssh", "git")

    /** [url]이 가져올 수 있는 원격 저장소 주소이면 `true`이다. 앞뒤 공백은 뗀다. */
    fun isAllowed(url: String): Boolean {
        val text = url.trim()
        val host = SCP_FORM.matchEntire(text)?.groupValues?.get(1) ?: run {
            val uri = runCatching { URI(text) }.getOrNull() ?: return false
            if (uri.scheme?.lowercase() !in SCHEMES) return false
            uri.host ?: return false
        }
        // 연결은 JGit이 한다. `git://공인주소?@내부주소`처럼 두 해석기가 다른 호스트로 보는 주소는 검사를 속이려는 것이므로 거절한다
        val connected = runCatching { org.eclipse.jgit.transport.URIish(text) }.getOrNull() ?: return false
        if (!connected.host.orEmpty().removeSurrounding("[", "]").equals(host.removeSurrounding("[", "]"), ignoreCase = true)) return false
        return isPublicHost(host)
    }

    /** 호스트를 풀어서 나온 주소가 모두 공인 주소이면 `true`이다. 풀 수 없는 이름은 복제 단계에서 실패하므로 허용한다. */
    private fun isPublicHost(host: String): Boolean {
        val addresses = runCatching { InetAddress.getAllByName(host).toList() }.getOrNull() ?: return true
        return addresses.all { AddressPolicy.isPublic(it) }
    }
}
