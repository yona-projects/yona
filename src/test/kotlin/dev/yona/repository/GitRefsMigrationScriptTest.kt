package dev.yona.repository

import org.eclipse.jgit.api.Git
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 운영자가 한 번 돌리는 스크립트 `tools/migrate-git-refs.sh`(D-93)를 검증한다.
 * v1.6 저장소의 PR 숨은 참조 `refs/yobi/...`를 `refs/yona/...`로 옮긴다. 가리키는 커밋은 그대로이고 이름만 바뀐다.
 */
class GitRefsMigrationScriptTest {
    @TempDir
    lateinit var data: File

    private val script = File("tools/migrate-git-refs.sh").absolutePath

    /** `<data>/repo/git/<owner>/<name>.git` bare 저장소를 만들고 커밋 하나와 숨은 참조를 심는다. 커밋 id를 돌려준다. */
    private fun repo(owner: String, name: String, vararg refs: String, pack: Boolean = false): String {
        val work = File(data, "work-$owner-$name")
        val id = Git.init().setDirectory(work).call().use { git ->
            File(work, "a.txt").writeText("a")
            git.add().addFilepattern(".").call()
            git.commit().setMessage("first").setAuthor("t", "t@example.com").setCommitter("t", "t@example.com").setSign(false).call().id.name
        }
        val bare = File(data, "repo/git/$owner/$name.git")
        Git.cloneRepository().setURI(work.toURI().toString()).setDirectory(bare).setBare(true).call().close()
        Git.open(bare).use { g ->
            for (ref in refs) g.repository.updateRef(ref).apply { setNewObjectId(g.repository.resolve("HEAD")); update() }
        }
        if (pack) ProcessBuilder("git", "-C", bare.path, "pack-refs", "--all").redirectErrorStream(true).start().also { it.inputStream.readBytes() }.waitFor()
        return id
    }

    private fun run(vararg args: String): Pair<Int, String> {
        val p = ProcessBuilder(listOf("bash", script) + args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        return p.waitFor() to out
    }

    private fun refs(owner: String, name: String, prefix: String): Map<String, String> =
        Git.open(File(data, "repo/git/$owner/$name.git")).use { g ->
            g.repository.refDatabase.getRefsByPrefix(prefix).associate { it.name to it.objectId.name }
        }

    @Test
    fun `refs yobi 아래 참조를 refs yona 아래로 옮기고 커밋은 그대로다`() {
        val id = repo("alice", "p1", "refs/yobi/pull/1/head", "refs/yobi/pull/1/merged", "refs/yobi/pull-check/bob/p/x")
        val (code, out) = run(data.path)
        assertEquals(0, code, out)
        assertEquals(emptyMap(), refs("alice", "p1", "refs/yobi/"))
        assertEquals(
            mapOf("refs/yona/pull/1/head" to id, "refs/yona/pull/1/merged" to id, "refs/yona/pull-check/bob/p/x" to id),
            refs("alice", "p1", "refs/yona/"),
        )
        assertTrue(out.contains("3"), "옮긴 개수를 알려야 한다: $out")
    }

    @Test
    fun `packed refs에 든 참조도 옮기고 브랜치는 건드리지 않는다`() {
        val id = repo("alice", "p2", "refs/yobi/pull/7/head", pack = true)
        val before = refs("alice", "p2", "refs/heads/")
        val (code, out) = run(data.path)
        assertEquals(0, code, out)
        assertEquals(mapOf("refs/yona/pull/7/head" to id), refs("alice", "p2", "refs/yona/"))
        assertEquals(emptyMap(), refs("alice", "p2", "refs/yobi/"))
        assertEquals(before, refs("alice", "p2", "refs/heads/"))
    }

    @Test
    fun `여러 저장소를 한 번에 옮기고 다시 돌려도 결과가 같다 (멱등)`() {
        repo("alice", "a", "refs/yobi/pull/1/head")
        repo("bob", "b", "refs/yobi/pull/2/head")
        repo("bob", "c")
        assertEquals(0, run(data.path).first)
        val first = listOf(refs("alice", "a", "refs/yona/"), refs("bob", "b", "refs/yona/"), refs("bob", "c", "refs/yona/"))
        val (code, out) = run(data.path)
        assertEquals(0, code, out)
        assertEquals(first, listOf(refs("alice", "a", "refs/yona/"), refs("bob", "b", "refs/yona/"), refs("bob", "c", "refs/yona/")))
        assertEquals(1, first[0].size); assertEquals(1, first[1].size); assertEquals(0, first[2].size)
    }

    @Test
    fun `새 서버가 이미 만든 참조는 옛 커밋으로 되돌리지 않고 옛 참조만 지운다`() {
        val old = repo("alice", "e", "refs/yobi/pull/5/head", "refs/yobi/pull/6/head")
        val fresh = Git.open(File(data, "repo/git/alice/e.git")).use { g ->
            val person = org.eclipse.jgit.lib.PersonIdent("t", "t@example.com")
            val id = g.repository.newObjectInserter().use { i -> i.insert(org.eclipse.jgit.lib.CommitBuilder().apply { setTreeId(g.repository.resolve("HEAD^{tree}")); setParentId(g.repository.resolve("HEAD")); author = person; committer = person; message = "second" }).also { i.flush() } }
            g.repository.updateRef("refs/yona/pull/5/head").apply { setNewObjectId(id); update() }; id.name
        }
        val (code, out) = run(data.path)
        assertEquals(0, code, out)
        assertEquals(mapOf("refs/yona/pull/5/head" to fresh, "refs/yona/pull/6/head" to old), refs("alice", "e", "refs/yona/"))
        assertEquals(emptyMap(), refs("alice", "e", "refs/yobi/")); assertTrue("refs/yona/pull/5/head" in out, "지킨 참조를 알려야 한다: $out")
    }

    @Test
    fun `참조를 읽지 못한 저장소는 실패로 센다`() {
        repo("alice", "broken", "refs/yobi/pull/1/head", pack = true); repo("bob", "ok", "refs/yobi/pull/2/head")
        File(data, "repo/git/alice/broken.git/packed-refs").writeText("깨진 내용\n")
        val (code, out) = run(data.path)
        assertEquals(1, code, out); assertTrue("실패한 저장소 1곳" in out, out)
        assertEquals(1, refs("bob", "ok", "refs/yona/").size, "나머지는 계속한다")
    }

    @Test
    fun `dry-run은 아무것도 바꾸지 않는다`() {
        repo("alice", "d", "refs/yobi/pull/1/head")
        val (code, out) = run("--dry-run", data.path)
        assertEquals(0, code, out)
        assertEquals(1, refs("alice", "d", "refs/yobi/").size)
        assertEquals(0, refs("alice", "d", "refs/yona/").size)
        assertTrue(out.contains("refs/yobi/pull/1/head"), "옮길 참조를 보여 줘야 한다: $out")
    }

    @Test
    fun `dry-run도 새 참조가 이미 있어 지우기만 할 참조를 알리고 옮긴 수와 지운 수를 따로 센다`() {
        repo("alice", "k", "refs/yobi/pull/1/head", "refs/yona/pull/1/head", "refs/yobi/pull/2/head")
        val (code, preview) = run("--dry-run", data.path)
        assertEquals(0, code, preview)
        assertTrue("refs/yobi/pull/1/head -> " !in preview && "refs/yobi/pull/2/head -> refs/yona/pull/2/head" in preview, preview)
        assertTrue("refs/yona/pull/1/head 가 이미 있어 지키고 refs/yobi/pull/1/head 만 지운다" in preview, preview)
        assertEquals(2, refs("alice", "k", "refs/yobi/").size)
        for (out in listOf(preview, run(data.path).second)) assertTrue("옮긴 참조 1개, 지우기만 한 옛 참조 1개" in out, out)
    }

    @Test
    fun `데이터 디렉터리가 없거나 인자가 없으면 실패한다`() {
        assertTrue(run().first != 0)
        assertTrue(run(File(data, "none").path).first != 0)
    }
}
