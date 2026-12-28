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

    private val tagger = dev.yona.repository.TagAuthor("태그", "tag@example.com")

    @Test
    fun `default의 끝 위에 topic이 있어도 태그를 만들고 지운다`() {
        val topic = HgTestSupport.commitTopic(dir, "feature", "작업", mapOf("t.txt" to "1\n"))
        val writer = HgTagWriter(repos)

        assertThat(writer.create("tester", "proj", "v1", null, null, tagger)).isNull()
        assertThat(repos.open("tester", "proj").use { HgRevisions.tags(it) }).containsEntry("v1", base)
        val tagged = resolve("default")!!
        assertThat(HgTestSupport.hg(dir, "log", "-r", tagged, "--template", "{p1node}|{phase}")).isEqualTo("$base|public")
        assertThat(writer.create("tester", "proj", "v1", topic, null, tagger)).isEqualTo(dev.yona.repository.TagCreateError.ALREADY_EXISTS)
        assertThat(writer.delete("tester", "proj", "v1", tagger)).isTrue()
        assertThat(repos.open("tester", "proj").use { HgRevisions.tags(it) }).doesNotContainKey("v1")
        assertThat(HgTestSupport.phase(dir, topic)).isEqualTo("draft")
        assertThat(HgTestSupport.verifies(dir)).isTrue()
    }

    @Test
    fun `default에 topic 커밋만 있으면 그 위에 최상위 파일을 커밋하거나 태그를 만들지 않는다`() {
        repos.create("tester", "only"); val only = repos.directoryOf("tester", "only"); val other = Project(owner = "tester", name = "only", vcs = "Mercurial")
        val topic = HgTestSupport.commitTopic(only, "feature", "작업", mapOf("t.txt" to "1\n"))

        assertThatThrownBy { HgOnlineCommit(repos).commitRootFile(other, User(loginId = "w", name = "w", email = "w@example.com"), "README.md", "x", "README") }.isInstanceOf(IllegalStateException::class.java)
        assertThat(HgTagWriter(repos).create("tester", "only", "v1", null, null, tagger)).isEqualTo(dev.yona.repository.TagCreateError.EMPTY_REPOSITORY)
        assertThat(HgTestSupport.phase(only, topic)).isEqualTo("draft")
        assertThat(HgTestSupport.hg(only, "log", "--template", "{node}\n").trim()).isEqualTo(topic)
    }

    /** 이름을 읽을 때(기준을 읽은 뒤, 커밋하기 전) 다른 사람의 커밋이 끼어드는 사용자이다. */
    private fun <T : Any> interrupted(type: Class<T>, name: (T) -> String?, email: (T) -> String?): T {
        val actor = org.mockito.Mockito.mock(type); var done = false
        org.mockito.Mockito.`when`(name(actor)).thenAnswer { if (!done) { done = true; HgTestSupport.commit(dir, "끼어든 커밋", mapOf("other.txt" to "o\n"), "2026-11-03 10:00 +0900") }; "w" }
        org.mockito.Mockito.`when`(email(actor)).thenReturn("w@example.com")
        return actor
    }

    private fun defaultHeads() = HgTestSupport.hg(dir, "heads", "default", "--template", "{desc|firstline}\n").trim().lines()

    @Test
    fun `기준을 읽은 뒤 default가 움직였으면 화면의 커밋을 만들지 않는다`() {
        val online = HgOnlineCommit(repos)
        assertThatThrownBy { online.commitTextFile(project, interrupted(User::class.java, { it.name }, { it.email }), "default", "a.txt", "b\n", "화면 수정") }.isInstanceOf(IllegalStateException::class.java)
        assertThat(defaultHeads()).containsExactly("끼어든 커밋")
        assertThatThrownBy { online.commitRootFile(project, interrupted(User::class.java, { it.name }, { it.email }), "README.md", "b\n", "화면 수정") }.isInstanceOf(IllegalStateException::class.java)
        assertThat(defaultHeads()).hasSize(1)
        assertThat(HgTestSupport.verifies(dir)).isTrue()
    }

    @Test
    fun `기준을 읽은 뒤 default가 움직였으면 태그는 새 끝에서 다시 만든다`() {
        assertThat(HgTagWriter(repos).create("tester", "proj", "v1", base, "태그 커밋", interrupted(dev.yona.repository.TagAuthor::class.java, { it.name }, { it.email }))).isNull()
        assertThat(defaultHeads()).containsExactly("태그 커밋")
        assertThat(HgTestSupport.hg(dir, "log", "-r", "default^", "--template", "{desc}")).isEqualTo("끼어든 커밋")
    }

    @Test
    fun `갈라진 default의 머리와 끝은 관련 없는 topic이 있어도 그대로이다`() {
        // a의 커밋 시각이 더 늦지만 나중에 생긴 b가 끝이다
        val a = HgTestSupport.commit(dir, "a", mapOf("x.txt" to "a\n"), "2026-11-09 10:00 +0900")
        HgTestSupport.hg(dir, "update", "-C", "-r", base)
        val b = HgTestSupport.commit(dir, "b", mapOf("y.txt" to "b\n"), "2026-11-05 10:00 +0900")
        HgTestSupport.hg(dir, "phase", "-p", "-r", "$a+$b")
        fun heads() = repos.open("tester", "proj").use { HgTopics.plainHeads(it, "default") }
        assertThat(heads()).containsExactly(b, a)
        HgTestSupport.hg(dir, "update", "-C", "-r", base)
        HgTestSupport.commitTopic(dir, "aside", "관련 없는 작업", mapOf("t.txt" to "1\n"))
        assertThat(heads()).containsExactly(b, a); assertThat(resolve("default")).isEqualTo(b)
        // 끝을 가리는 topic이 있어도 같다
        HgTestSupport.hg(dir, "update", "-C", "-r", b)
        HgTestSupport.commitTopic(dir, "over", "끝 위의 작업", mapOf("t.txt" to "2\n"))
        assertThat(heads()).containsExactly(b, a); assertThat(resolve("default")).isEqualTo(b)
    }
}
