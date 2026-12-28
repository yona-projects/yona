package dev.yona.repository.hg

import dev.yona.config.YonaProperties
import dev.yona.domain.project.Project
import dev.yona.domain.vcs.VcsCapabilities
import dev.yona.domain.vcs.VcsCapability
import dev.yona.repository.DataDirectory
import dev.yona.support.HgTestSupport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Mercurial의 기본 브랜치는 항상 이름 붙은 브랜치 `default`이다(선생님 지시 2026-12-12). Git의 `HEAD`처럼 바꾸는 설정은 없고, 이름표(bookmark)는
 * `default`와 함께 브랜치로 보이되 기본이 되지 않는다. 실제 `hg`로 만든 저장소에서 확인한다.
 */
class HgDefaultBranchTest {

    @TempDir lateinit var dataDir: File
    private lateinit var repos: HgRepositories
    private lateinit var reader: HgRefReader
    private val project = Project(owner = "tester", name = "proj", vcs = "Mercurial")
    private lateinit var dir: File

    @BeforeEach
    fun setUp() {
        assumeTrue(HgTestSupport.available, "hg가 설치되어 있어야 한다")
        repos = HgRepositories(DataDirectory(YonaProperties(dataDir = dataDir.path)))
        reader = HgRefReader(repos, HgTagWriter(repos))
        repos.create("tester", "proj")
        dir = repos.directoryOf("tester", "proj")
    }

    private fun head() = repos.open("tester", "proj").use { HgRevisions.head(it) }

    private fun resolve(spec: String) = repos.open("tester", "proj").use { HgRevisions.resolve(it, spec) }

    @Test
    fun `Mercurial은 기본 브랜치를 바꾸는 능력이 없다`() {
        assertThat(VcsCapabilities.supports("Mercurial", VcsCapability.DEFAULT_BRANCH)).isFalse()
    }

    @Test
    fun `빈 저장소의 기본 브랜치도 default이고 브랜치 목록은 비어 있다`() {
        assertThat(repos.defaultBranch("tester", "proj")).isEqualTo("refs/heads/default")
        assertThat(reader.headBranch(project)).isNull()
        assertThat(reader.branches(project)).isEmpty()
    }

    @Test
    fun `이름표 main이 있어도 기본 브랜치는 default의 끝이다`() {
        HgTestSupport.commit(dir, "첫째", mapOf("a.txt" to "a\n"), "2026-11-01 10:00 +0900")
        HgTestSupport.bookmark(dir, "main")
        val tip = HgTestSupport.commit(dir, "둘째", mapOf("a.txt" to "b\n"), "2026-11-02 10:00 +0900")
        HgTestSupport.hg(dir, "bookmark", "-f", "-r", "0", "main")

        assertThat(repos.defaultBranch("tester", "proj")).isEqualTo("refs/heads/default")
        assertThat(reader.headBranch(project)!!.name).isEqualTo("refs/heads/default")
        assertThat(reader.headBranch(project)!!.headCommitId).isEqualTo(tip)
        assertThat(head()).isEqualTo(tip)
        assertThat(resolve("default")).isEqualTo(tip)
        assertThat(resolve("refs/heads/default")).isEqualTo(tip)
        assertThat(reader.branches(project).map { it.name }).containsExactlyInAnyOrder("refs/heads/default", "refs/heads/main")
        assertThat(repos.refNames("tester", "proj")).contains("refs/heads/default", "refs/heads/main")
    }

    @Test
    fun `default 브랜치는 지울 수 없고 요청은 아무것도 바꾸지 않는다`() {
        val tip = HgTestSupport.commit(dir, "첫째", mapOf("a.txt" to "a\n"), "2026-11-01 10:00 +0900")

        org.assertj.core.api.Assertions.assertThatThrownBy { reader.deleteBranch(project, "refs/heads/default") }.isInstanceOf(dev.yona.repository.DefaultBranchDeletionException::class.java)

        assertThat(head()).isEqualTo(tip)
        assertThat(reader.branches(project).map { it.name }).containsExactly("refs/heads/default")
    }

    @Test
    fun `default가 아닌 이름 붙은 브랜치만 있으면 저장소의 끝을 기본 위치로 본다`() {
        HgTestSupport.hg(dir, "branch", "stable")
        val tip = HgTestSupport.commit(dir, "stable의 커밋", mapOf("a.txt" to "a\n"), "2026-11-01 10:00 +0900")

        assertThat(head()).isEqualTo(tip)
        assertThat(reader.headBranch(project)!!.name).isEqualTo("HEAD")
    }
}
