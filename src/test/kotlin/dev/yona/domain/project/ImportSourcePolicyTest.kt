package dev.yona.domain.project

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 프로젝트 가져오기가 받는 주소의 범위를 고정한다(R-46-3, 보안 점검 M-12). 이름 풀이에 기대지 않도록 주소 그대로 쓴 입력만 쓴다.
 */
class ImportSourcePolicyTest {

    private fun allowed(url: String) = ImportSourcePolicy.isAllowed(url)

    @Test
    fun `공인 주소는 허용한다`() {
        for (url in listOf("https://8.8.8.8/repo.git", "http://93.184.216.34/x.git", "ssh://git@8.8.4.4/x.git", "git://1.1.1.1/x.git", "git@8.8.8.8:org/repo.git", "https://[2606:4700:4700::1111]/x.git")) {
            assertEquals(true, allowed(url), url)
        }
    }

    @Test
    fun `사설망, 공유 주소, 루프백, 링크 로컬 주소는 거절한다`() {
        for (url in listOf(
            "http://10.0.0.1/x.git", "http://172.16.5.4/x.git", "http://192.168.1.1/x.git", "http://127.0.0.1/x.git", "http://0.0.0.0/x.git",
            "http://169.254.169.254/latest/meta-data", "http://100.64.0.1/x.git", "http://100.100.100.200/x.git", "ssh://git@100.127.255.254/x.git",
            "git@100.64.0.5:org/repo.git", "git@10.1.2.3:org/repo.git"
        )) {
            assertEquals(false, allowed(url), url)
        }
    }

    @Test
    fun `IPv6의 고유 로컬, 링크 로컬, 루프백과 IPv4 매핑 주소도 거절한다 (v1_6과 이전 판정은 fc00 대역을 통과시켰다)`() {
        for (url in listOf("http://[fc00::1]/x.git", "http://[fd12:3456::1]/x.git", "http://[fe80::1]/x.git", "http://[::1]/x.git", "http://[::ffff:10.0.0.1]/x.git", "http://[::ffff:100.64.0.1]/x.git", "http://[64:ff9b::a00:1]/x.git")) {
            assertEquals(false, allowed(url), url)
        }
    }

    @Test
    fun `허용하지 않는 스킴, 경로, 호스트 없는 주소는 거절한다`() {
        for (url in listOf("file:///srv/repo.git", "/srv/repo.git", "ftp://8.8.8.8/x.git", "http:///x.git", "not a url", "")) {
            assertEquals(false, allowed(url), url)
        }
    }

    @Test
    fun `앞뒤 공백은 떼고 판정한다`() {
        assertEquals(true, allowed("  https://8.8.8.8/x.git  "))
        assertEquals(false, allowed("  http://100.64.0.1/x.git "))
    }

    @Test
    fun `연결하는 쪽과 다르게 해석되는 주소는 거절한다`() {
        // java.net.URI는 앞의 공인 주소를, JGit의 URIish는 뒤의 내부 주소를 호스트로 본다
        for (url in listOf("git://8.8.8.8:9418?@127.0.0.1/repo", "ssh://8.8.8.8?@10.0.0.5:22/repo", "https://8.8.8.8#@127.0.0.1/repo", "a@8.8.8.8:x@127.0.0.1:repo", "http://8.8.8.8?@169.254.169.254/x")) kotlin.test.assertFalse(allowed(url), url)
        for (url in listOf("https://user:pw@8.8.8.8/a.git", "ssh://git@8.8.8.8:22/a.git", "git@8.8.8.8:a/b.git", "git://8.8.8.8/a.git")) kotlin.test.assertTrue(allowed(url), url)
    }
}
