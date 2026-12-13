package dev.yona.repository.hg

import dev.yona.config.YonaProperties
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.repository.DataDirectory
import dev.yona.support.HgTestSupport
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * topic(hg-evolve의 가벼운 기능 브랜치)을 읽는 것을 확인한다(D-148). draft인 topic 커밋은 `topic/<브랜치>/<이름>` 브랜치로 보이고 `default`의 끝이 되지 않는다.
 * public이 되면 topic은 사라지고 `default`의 커밋이 된다.
 */
class HgTopicsTest {

    @TempDir lateinit var dataDir: File
    private lateinit var repos: HgRepositories
    private lateinit var reader: HgRefReader
    private val project = Project(owner = "tester", name = "proj", vcs = "Mercurial")
    private lateinit var dir: File
    private lateinit var base: String

    @BeforeEach
    fun setUp() {
        assumeTrue(HgTestSupport.available, "hg가 설치되어 있어야 한다")
        repos = HgRepositories(DataDirectory(YonaProperties(dataDir = dataDir.path)))
        reader = HgRefReader(repos, HgTagWriter(repos))
        repos.create("tester", "proj")
        dir = repos.directoryOf("tester", "proj")
        base = HgTestSupport.commit(dir, "기반", mapOf("a.txt" to "a\n"))
        HgTestSupport.hg(dir, "phase", "-p", "-r", base)
    }

    private fun resolve(spec: String) = repos.open("tester", "proj").use { HgRevisions.resolve(it, spec) }

    private fun branches() = reader.branches(project).associate { it.name to it.headCommitId }

    @Test
    fun `draft topic은 topic 이름의 브랜치이고 default의 끝은 public 커밋이다`() {
        HgTestSupport.commitTopic(dir, "feature", "첫 작업", mapOf("t.txt" to "1\n"))
        val tip = HgTestSupport.commitTopic(dir, "feature", "둘째 작업", mapOf("t.txt" to "2\n"), "2026-11-03 10:00 +0900")

        assertThat(branches()).containsEntry("refs/heads/default", base).containsEntry("refs/heads/topic/default/feature", tip).hasSize(2)
        assertThat(reader.headBranch(project)!!.headCommitId).isEqualTo(base)
        assertThat(resolve("default")).isEqualTo(base)
        assertThat(resolve("HEAD")).isEqualTo(base)
        assertThat(resolve("refs/heads/topic/default/feature")).isEqualTo(tip)
        assertThat(repos.refNames("tester", "proj")).contains("refs/heads/topic/default/feature")
    }

    @Test
    fun `public이 된 topic은 default의 커밋이고 브랜치 목록에서 빠진다`() {
        val tip = HgTestSupport.commitTopic(dir, "done", "끝난 작업", mapOf("t.txt" to "1\n"))
        HgTestSupport.hg(dir, "phase", "-p", "-r", tip)

        assertThat(branches().keys).containsExactly("refs/heads/default")
        assertThat(resolve("default")).isEqualTo(tip)
    }

    @Test
    fun `default에 커밋을 화면에서 만들면 topic 위가 아니라 public 끝에 쌓고 public이 된다`() {
        val topic = HgTestSupport.commitTopic(dir, "feature", "작업", mapOf("t.txt" to "1\n"))

        val node = HgOnlineCommit(repos).commitTextFile(project, User(loginId = "w", name = "w", email = "w@example.com"), "default", "a.txt", "b\n", "화면 수정")

        assertThat(HgTestSupport.hg(dir, "log", "-r", node, "--template", "{p1node}|{phase}")).isEqualTo("$base|public")
        assertThat(HgTestSupport.phase(dir, topic)).isEqualTo("draft")
    }

    @Test
    fun `topic 커밋을 가리키는 이름표에는 화면에서 커밋하지 않는다`() {
        val topic = HgTestSupport.commitTopic(dir, "feature", "작업", mapOf("t.txt" to "1\n"))
        HgTestSupport.bookmark(dir, "onTopic", topic)

        assertThatThrownBy {
            HgOnlineCommit(repos).commitTextFile(project, User(loginId = "w", name = "w", email = "w@example.com"), "onTopic", "a.txt", "b\n", "화면 수정")
        }.isInstanceOf(IllegalStateException::class.java)
        assertThat(HgTestSupport.phase(dir, topic)).isEqualTo("draft")
    }
}
