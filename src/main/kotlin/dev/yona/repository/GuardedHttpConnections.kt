package dev.yona.repository

import dev.yona.oauth2server.cimd.AddressPolicy
import org.eclipse.jgit.api.TransportConfigCallback
import org.eclipse.jgit.transport.TransportHttp
import org.eclipse.jgit.transport.http.HttpConnection
import org.eclipse.jgit.transport.http.HttpConnectionFactory
import org.eclipse.jgit.transport.http.JDKHttpConnectionFactory
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.URL
import java.net.UnknownHostException

/**
 * 다른 서버의 Git 저장소를 가져올 때 HTTP 연결마다 주소를 검사한다(A-716). 입력한 주소는 [dev.yona.domain.project.ImportSourcePolicy]가 먼저 보지만, 그 서버가 `302`로 내부 주소를
 * 가리키면 JGit이 따라가 서버가 내부 서비스에 대신 연결하게 된다. JGit은 넘겨받은 주소로도 이 공장에서 새 연결을 만들므로 여기서 다시 본다.
 *
 * 검사한 뒤 Java가 연결하면서 이름을 다시 풀므로, 그 짧은 사이에 답이 바뀌는 DNS 재바인딩은 막지 못한다.
 */
class GuardedHttpConnections(private val trustProxyDns: Boolean = false) : HttpConnectionFactory {

    private val delegate = JDKHttpConnectionFactory()

    /** 원격 명령에 이 검사를 거는 설정이다. HTTP가 아닌 전송에는 영향이 없다. */
    val callback = TransportConfigCallback { transport -> if (transport is TransportHttp) transport.httpConnectionFactory = this }

    override fun create(url: URL): HttpConnection = guarded(url, null) { delegate.create(url) }

    override fun create(url: URL, proxy: Proxy?): HttpConnection = guarded(url, proxy) { if (proxy == null) delegate.create(url) else delegate.create(url, proxy) }

    private fun guarded(url: URL, proxy: Proxy?, open: () -> HttpConnection): HttpConnection {
        val addresses = try {
            InetAddress.getAllByName(url.host).toList()
        } catch (e: UnknownHostException) {
            // 프록시가 이름을 풀면 내부 주소인지 알 수 없다. 프록시로만 나가는 망에서 관리자가 허용했을 때만 맡긴다
            if (!trustProxyDns || proxy == null || proxy.type() == Proxy.Type.DIRECT) throw e
            emptyList()
        }
        if (addresses.any { !AddressPolicy.isPublic(it) }) throw IOException("가져올 수 없는 주소입니다: ${url.host}")
        // Java가 스스로 따라가면 여기를 거치지 않으므로 JGit이 따라가게 한다
        return open().also { it.setInstanceFollowRedirects(false) }
    }
}
