package dev.yona.domain.upgrade

import org.eclipse.jgit.api.Git
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `scripts/migrate-v16.sh`가 데이터 이관이 끝난 뒤 Git 풀 리퀘스트 숨은 참조의 이름(`refs/yobi/...` → `refs/yona/...`)을 함께 옮기는지 확인한다(D-93, A-397).
 * 서버(`java -jar`)는 실제로 띄우지 않고, `JAVA_HOME/bin/java` 자리에 인자를 기록하고 정해진 종료 코드로 끝나는 가짜 실행 파일을 둔다.
 * 참조를 옮기는 본문은 [dev.yona.repository.GitRefsMigrationScriptTest]가 확인한다.
 */
class MigrateV16GitRefsTest {

    @TempDir lateinit var work: File

    private val script = File("scripts/migrate-v16.sh").absolutePath
    private val argsLog get() = File(work, "java-args.log")

    /** 인자를 한 줄로 기록하고 [exit]로 끝나는 가짜 `java`를 둔 JAVA_HOME을 만든다. */
    private fun fakeJava(exit: Int = 0): File = File(work, "jdk-${System.nanoTime()}").also { home ->
        File(home, "bin").mkdirs()
        File(home, "bin/java").apply {
            writeText("#!/bin/bash\necho \"\$*\" >> '${argsLog.path}'\nexit $exit\n")
            setExecutable(true)
        }
    }

    private val data get() = File(work, "data")

    /** `<data>/repo/git/o/p.git` bare 저장소에 v1.6 방식의 숨은 참조 두 개를 심는다. 커밋 id를 돌려준다. */
    private fun v16Repo(): String {
        val src = File(work, "src").also { Git.init().setDirectory(it).call().close() }
        val id = Git.open(src).use { g ->
            File(src, "a.txt").writeText("a")
            g.add().addFilepattern(".").call()
            g.commit().setMessage("first").setAuthor("t", "t@example.com").setCommitter("t", "t@example.com").setSign(false).call().id.name
        }
        val bare = File(data, "repo/git/o/p.git")
        Git.cloneRepository().setURI(src.toURI().toString()).setDirectory(bare).setBare(true).call().close()
        Git.open(bare).use { g ->
            for (ref in listOf("refs/yobi/pull/1/head", "refs/yobi/pull/1/merged")) g.repository.updateRef(ref).apply { setNewObjectId(g.repository.resolve("HEAD")); update() }
        }
        return id
    }

    private fun refs(prefix: String): Map<String, String> = Git.open(File(data, "repo/git/o/p.git")).use { g ->
        g.repository.refDatabase.getRefsByPrefix(prefix).associate { it.name to it.objectId.name }
    }

    private fun run(java: File, env: Map<String, String> = emptyMap(), vararg args: String): Pair<Int, String> {
        val jar = File(work, "yona.jar").also { it.writeText("not a real jar") }
        val output = File(work, "out-${System.nanoTime()}.log")
        val builder = ProcessBuilder(listOf("bash", script, jar.path) + args).redirectErrorStream(true).redirectOutput(output)
        builder.environment().apply { put("JAVA_HOME", java.path); remove("YONA_DATA_DIR"); putAll(env) }
        val process = builder.start()
        check(process.waitFor(60, TimeUnit.SECONDS)) { "시간 초과" }
        return process.exitValue() to output.readText()
    }

    @Test
    fun `이관이 성공하면 데이터 디렉터리의 Git 숨은 참조를 refs yona로 옮긴다`() {
        val id = v16Repo()
        val (code, out) = run(fakeJava(), emptyMap(), "--yona.data-dir=${data.path}")
        assertEquals(0, code, out)
        assertEquals(emptyMap(), refs("refs/yobi/"))
        assertEquals(mapOf("refs/yona/pull/1/head" to id, "refs/yona/pull/1/merged" to id), refs("refs/yona/"))
        assertTrue(out.contains("Git"), "참조를 옮겼음을 알려야 한다: $out")
    }

    @Test
    fun `이관이 실패하면 참조를 옮기지 않고 같은 종료 코드로 끝난다`() {
        v16Repo()
        val (code, out) = run(fakeJava(exit = 1), emptyMap(), "--yona.data-dir=${data.path}")
        assertEquals(1, code, out)
        assertEquals(setOf("refs/yobi/pull/1/head", "refs/yobi/pull/1/merged"), refs("refs/yobi/").keys)
        assertEquals(emptyMap(), refs("refs/yona/"))
    }

    @Test
    fun `데이터 디렉터리를 알 수 없으면 건너뛰고 직접 돌리라고 알린다`() {
        v16Repo()
        val (code, out) = run(fakeJava(), emptyMap())
        assertEquals(0, code, out)
        assertEquals(setOf("refs/yobi/pull/1/head", "refs/yobi/pull/1/merged"), refs("refs/yobi/").keys)
        assertTrue(out.contains("migrate-git-refs.sh"), "직접 돌릴 스크립트를 알려야 한다: $out")
    }

    @Test
    fun `Git 저장소가 아직 없으면 이관은 성공이고 나중에 돌리라고 알린다`() {
        data.mkdirs()
        val (code, out) = run(fakeJava(), emptyMap(), "--yona.data-dir=${data.path}")
        assertEquals(0, code, out)
        assertTrue(out.contains("migrate-git-refs.sh"), "직접 돌릴 스크립트를 알려야 한다: $out")
    }

    @Test
    fun `환경 변수 YONA_DATA_DIR로도 데이터 디렉터리를 알 수 있다`() {
        v16Repo()
        val (code, out) = run(fakeJava(), mapOf("YONA_DATA_DIR" to data.path))
        assertEquals(0, code, out)
        assertEquals(emptyMap(), refs("refs/yobi/"))
        assertEquals(2, refs("refs/yona/").size)
    }

    @Test
    fun `skip-git-refs를 주면 옮기지 않고 서버에는 그 옵션을 넘기지 않는다`() {
        v16Repo()
        val (code, out) = run(fakeJava(), emptyMap(), "--yona.data-dir=${data.path}", "--skip-git-refs")
        assertEquals(0, code, out)
        assertEquals(2, refs("refs/yobi/").size)
        assertFalse(argsLog.readText().contains("skip-git-refs"), argsLog.readText())
        assertTrue(argsLog.readText().contains("--yona.migrate=v16"), argsLog.readText())
    }

    @Test
    fun `서버에는 이관 옵션과 주어진 옵션을 그대로 넘긴다`() {
        v16Repo()
        run(fakeJava(), emptyMap(), "--yona.data-dir=${data.path}")
        val line = argsLog.readText().trim()
        assertTrue(line.contains("-jar") && line.contains("--yona.migrate=v16") && line.contains("--server.port=0") && line.contains("--yona.data-dir=${data.path}"), line)
    }
}
