package dev.yona.repository.hg

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Mercurial(X-7) 지원에 쓰는 hg4j와 그 의존 라이브러리가 클래스패스에 올라와 있는지 확인한다. hg4j를 jar 파일로 연결하는 동안에는 의존이 함께 따라오지
 * 않으므로(`build.gradle.kts`) 하나라도 빠지면 여기서 드러난다. 클래스 이름을 문자열로 찾는 것은 의존성이 빠졌을 때 컴파일 오류가 아니라 시험 실패로
 * 드러나게 하기 위해서이다.
 */
class Hg4jDependencyTest {

    private fun assertPresent(vararg names: String) {
        for (name in names) assertThat(runCatching { Class.forName(name) }.isSuccess).describedAs("$name 클래스").isTrue()
    }

    @Test
    fun `hg4j 1_2의 병합, 그래프트, 서버 진입점이 클래스패스에 있다`() {
        val hg4j = "io.github.search5.hg4j."
        assertPresent(hg4j + "api.Hg", hg4j + "api.SquashCommand", hg4j + "api.GraftCommand", hg4j + "server.HgHttpServer", hg4j + "server.HgSshServer")
    }

    @Test
    fun `hg4j가 쓰는 압축, 서명, 주석 라이브러리가 함께 있다`() {
        assertPresent(
            "com.github.luben.zstd.Zstd", "org.tukaani.xz.XZInputStream", "org.jspecify.annotations.Nullable", "org.bouncycastle.openpgp.PGPSignature"
        )
    }

    /** zstd-jni 1.5.7 계열의 취약점(CVE-2026-124851)을 피하려면 libzstd 1.6.0 이상이어야 한다. */
    @Test
    fun `zstd-jni는 1_6_0 이상이다`() {
        val path = Class.forName("com.github.luben.zstd.Zstd").protectionDomain.codeSource.location.path
        val (major, minor) = Regex("""zstd-jni-(\d+)\.(\d+)\.""").find(path)!!.destructured
        assertThat(major.toInt() * 100 + minor.toInt()).isGreaterThanOrEqualTo(106)
    }

    /**
     * 내장 SSH 서버(X-3)가 쓰는 Apache MINA SSHD의 두 모듈은 버전이 같아야 한다. hg4j가 `sshd-common`을 직접 요구해서, 한 모듈만 Spring의 버전
     * 관리 규칙으로 고정되면 `sshd-core`와 `sshd-common`의 버전이 서로 다르게 올라온다.
     */
    @Test
    fun `sshd-core와 sshd-common의 버전이 같다`() {
        fun version(className: String): String {
            val path = Class.forName(className).protectionDomain.codeSource.location.path
            return Regex("""-(\d+\.\d+\.\d+)\.jar""").find(path)?.groupValues?.get(1) ?: error("버전을 읽지 못했다: $path")
        }
        assertThat(version("org.apache.sshd.server.SshServer")).isEqualTo(version("org.apache.sshd.common.util.buffer.Buffer"))
    }
}
