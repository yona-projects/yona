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

/** 화면에서 파일을 고쳐 Mercurial 저장소에 커밋하는 일을 실제 `hg`로 확인한다. Git의 온라인 커밋([dev.yona.repository.OnlineCommit])과 같게 동작한다. */
class HgOnlineCommitTest {

    @TempDir lateinit var dataDir: File
    private lateinit var repos: HgRepositories
    private lateinit var online: HgOnlineCommit
    private lateinit var dir: File
    private val project = Project(owner = "tester", name = "proj", vcs = "Mercurial")
    private val actor = User(loginId = "writer", name = "글쓴이", email = "writer@example.com")

    @BeforeEach
    fun setUp() {
        assumeTrue(HgTestSupport.available, "hg가 설치되어 있어야 한다")
        repos = HgRepositories(DataDirectory(YonaProperties(dataDir = dataDir.path)))
        online = HgOnlineCommit(repos)
        repos.create("tester", "proj")
        dir = repos.directoryOf("tester", "proj")
    }

    private fun hg(vararg args: String) = HgTestSupport.hg(dir, *args)

    private fun content(rev: String, path: String) = hg("cat", "-r", rev, path)

    @Test
    fun `빈 저장소의 첫 커밋은 default 브랜치에 만들고 이름표를 만들지 않는다`() {
        val node = online.commitRootFile(project, actor, "README.md", "# 제목", "README를 만든다")

        assertThat(hg("log", "-r", "default", "--template", "{node}|{author}|{desc}")).isEqualTo("$node|글쓴이 <writer@example.com>|README를 만든다")
        assertThat(content("default", "README.md")).isEqualTo("# 제목\n")
        assertThat(hg("bookmarks")).contains("no bookmarks")
        assertThat(HgTestSupport.verifies(dir)).isTrue()
    }

    @Test
    fun `최상위 파일은 default 끝에 커밋하고 그 파일의 줄바꿈을 따른다`() {
        HgTestSupport.commit(dir, "처음", mapOf("a.txt" to "a\n", "ISSUE_TEMPLATE.md" to "old\r\n"))

        online.commitRootFile(project, actor, "ISSUE_TEMPLATE.md", "one\ntwo", "템플릿")

        assertThat(content("default", "ISSUE_TEMPLATE.md")).isEqualTo("one\r\ntwo\r\n")
        assertThat(content("default", "a.txt")).isEqualTo("a\n")
        assertThat(hg("log", "-r", "default^", "--template", "{desc}")).isEqualTo("처음")
    }

    @Test
    fun `지정한 이름표의 임의 경로 파일을 가공 없이 커밋하고 읽는다`() {
        HgTestSupport.commit(dir, "처음", mapOf("src/a.txt" to "a\n"))
        HgTestSupport.bookmark(dir, "main"); HgTestSupport.bookmark(dir, "feature")

        online.commitTextFile(project, actor, "feature", "src/a.txt", "changed", "고친다")

        assertThat(content("feature", "src/a.txt")).isEqualTo("changed")
        assertThat(content("main", "src/a.txt")).isEqualTo("a\n")
        assertThat(online.readTextFile(project, "feature", "src/a.txt")).isEqualTo("changed")
        assertThat(online.readTextFile(project, "feature", "없는 파일")).isNull()
        assertThat(online.readTextFile(project, "없는 이름표", "src/a.txt")).isNull()
    }

    @Test
    fun `default를 지정하면 default의 끝에 커밋하고 다른 이름표는 옮기지 않는다`() {
        val base = HgTestSupport.commit(dir, "처음", mapOf("a.txt" to "a\n"))
        HgTestSupport.bookmark(dir, "main")

        val node = online.commitTextFile(project, actor, "default", "a.txt", "b\n", "고친다")

        assertThat(hg("log", "-r", "default", "--template", "{node}|{p1node}|{branch}")).isEqualTo("$node|$base|default")
        assertThat(hg("log", "-r", "main", "--template", "{node}")).isEqualTo(base)
    }

    @Test
    fun `내용이 같아도 Git처럼 커밋을 남긴다`() {
        HgTestSupport.commit(dir, "처음", mapOf("a.txt" to "a\n"))
        HgTestSupport.bookmark(dir, "main")

        online.commitTextFile(project, actor, "main", "a.txt", "a\n", "그대로")

        assertThat(hg("log", "-r", "main", "--template", "{desc}")).isEqualTo("그대로")
    }

    @Test
    fun `Mercurial이 관리하는 파일과 없는 이름표에는 커밋하지 않는다`() {
        val head = HgTestSupport.commit(dir, "처음", mapOf("a.txt" to "a\n"))
        HgTestSupport.bookmark(dir, "main")

        assertThatThrownBy { online.commitTextFile(project, actor, "main", ".hg/hgrc", "x", "m") }.isInstanceOf(Exception::class.java)
        assertThatThrownBy { online.commitTextFile(project, actor, "nothing", "a.txt", "x", "m") }.isInstanceOf(IllegalStateException::class.java)
        assertThat(hg("log", "-r", "tip", "--template", "{node}")).isEqualTo(head)
    }

    @Test
    fun `이름표에 커밋하면 default도 움직이고 옛 커밋의 이름표이면 강제 갱신이다`() {
        assertThat(online.movedRefs(project, "refs/heads/work").map { it.ref }).containsExactly("refs/heads/work", "refs/heads/default") // 빈 저장소의 첫 커밋은 default의 첫 커밋이다
        HgTestSupport.commit(dir, "처음", mapOf("a.txt" to "a\n")); hg("bookmark", "-r", "tip", "-i", "old")
        assertThat(online.movedRefs(project, "refs/heads/old").map { it.ref to it.type }).containsExactly("refs/heads/old" to dev.yona.domain.vcs.RefUpdateType.UPDATE, "refs/heads/default" to dev.yona.domain.vcs.RefUpdateType.UPDATE)
        HgTestSupport.commit(dir, "다음", mapOf("a.txt" to "b\n"))
        assertThat(online.movedRefs(project, "refs/heads/old").last().type).isEqualTo(dev.yona.domain.vcs.RefUpdateType.FORCE_UPDATE)
        assertThat(online.movedRefs(project, "refs/heads/default").map { it.ref }).containsExactly("refs/heads/default")
    }

    @Test
    fun `편집을 시작한 뒤 같은 파일이 바뀌었으면 거절하고 다른 파일만 바뀌었으면 받는다`() {
        val empty = online.baseOf(project)
        HgTestSupport.commit(dir, "처음", mapOf("README.md" to "처음\n", "a.txt" to "a\n")); HgTestSupport.bookmark(dir, "main")
        for (branch in listOf("default", "main")) {
            val base = online.baseOf(project, branch)
            online.commitTextFile(project, actor, branch, "README.md", "$branch 을\n", "을")
            assertThatThrownBy { online.commitTextFile(project, actor, branch, "README.md", "갑", "갑", base) }.isInstanceOf(dev.yona.repository.ConcurrentEditException::class.java)
            online.commitTextFile(project, actor, branch, "a.txt", "$branch\n", "갑", base)
            assertThat(content(branch, "README.md")).isEqualTo("$branch 을\n"); assertThat(content(branch, "a.txt")).isEqualTo("$branch\n")
        }
        assertThatThrownBy { online.commitRootFile(project, actor, "README.md", "갑", "갑", empty) }.isInstanceOf(dev.yona.repository.ConcurrentEditException::class.java)
        online.commitRootFile(project, actor, "README.md", "갑", "갑", online.baseOf(project))
        assertThat(content("default", "README.md")).isEqualTo("갑\n")
    }
}
