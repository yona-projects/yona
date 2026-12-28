package dev.yona.support

import java.io.File

/**
 * Mercurial 시험이 쓰는 도우미이다. 설치된 실제 `hg`로 저장소를 만들고 커밋해서, hg4j가 읽는 저장소가 실제 Mercurial이 만든 것과 같도록 한다.
 * `hg`가 없으면 [available]이 거짓이다. 시험은 [org.junit.jupiter.api.Assumptions.assumeTrue]로 건너뛴다.
 */
object HgTestSupport {

    /** 실제 `hg` 실행 파일을 쓸 수 있으면 `true`이다. */
    val available: Boolean by lazy { runCatching { ProcessBuilder("hg", "--version").start().waitFor() == 0 }.getOrDefault(false) }

    /** [dir]에서 `hg [args]`를 실행하고 출력(오류 포함)을 돌려준다. 실패하면 [IllegalStateException]이다. */
    fun hg(dir: File, vararg args: String): String {
        val builder = ProcessBuilder(listOf("hg") + args.toList()).directory(dir).redirectErrorStream(true)
        builder.environment()["HGPLAIN"] = "1"
        builder.environment()["HGUSER"] = "Tester <tester@example.com>"
        val process = builder.start()
        val out = String(process.inputStream.readBytes())
        check(process.waitFor() == 0) { "hg ${args.joinToString(" ")} 실패: $out" }
        return out
    }

    /** [dir]에 저장소를 만든다. */
    fun init(dir: File) {
        dir.mkdirs()
        hg(dir, "init", ".")
    }

    /**
     * [files]를 쓰고(값이 `null`이면 지운다) 추가, 삭제한 뒤 [message]로 커밋한다. [date]는 `YYYY-MM-DD HH:MM +ZZZZ` 꼴이다. 커밋한 노드(40자)를 돌려준다.
     */
    fun commit(dir: File, message: String, files: Map<String, String?>, date: String = "2026-11-01 10:00 +0900", user: String? = null): String {
        for ((path, content) in files) {
            val file = File(dir, path)
            if (content == null) {
                hg(dir, "remove", "-f", path)
            } else {
                file.parentFile.mkdirs(); file.writeText(content)
            }
        }
        hg(dir, "addremove")
        val args = mutableListOf("commit", "-m", message, "-d", date)
        if (user != null) args += listOf("-u", user)
        hg(dir, *args.toTypedArray())
        return hg(dir, "log", "-r", ".", "--template", "{node}")
    }

    /** [commit]과 같지만 파일 내용이 바이트이다(이진 파일 시험용). */
    fun commitBytes(dir: File, message: String, files: Map<String, ByteArray>, date: String = "2026-11-01 10:00 +0900", user: String? = null): String {
        for ((path, content) in files) File(dir, path).also { it.parentFile.mkdirs() }.writeBytes(content)
        hg(dir, "addremove")
        val args = mutableListOf("commit", "-m", message, "-d", date)
        if (user != null) args += listOf("-u", user)
        hg(dir, *args.toTypedArray())
        return hg(dir, "log", "-r", ".", "--template", "{node}")
    }

    /** hg-evolve의 `topic`, `evolve` 확장을 켜는 인자이다. 실제 topic 클라이언트와의 호환을 확인하는 시험이 쓴다. */
    val evolveArgs: Array<String> = arrayOf("--config", "extensions.topic=", "--config", "extensions.evolve=")

    /**
     * 배포판의 `mercurial-evolve`가 설치된 Mercurial과 맞지 않을 때, 다른 판을 푼 폴더를 환경 변수 `YONA_TEST_HG_EVOLVE`로 알려 준다
     * (`pip install --no-deps --target <폴더> hg-evolve==12.0.0`). 그 폴더를 `PYTHONPATH`에 더한다.
     */
    fun useEvolve(builder: ProcessBuilder) {
        System.getenv("YONA_TEST_HG_EVOLVE")?.takeIf { it.isNotBlank() }?.let { builder.environment()["PYTHONPATH"] = it }
    }

    /** `topic`, `evolve` 확장을 로딩할 수 있으면 `true`이다. */
    val evolveAvailable: Boolean by lazy {
        available && runCatching {
            val process = ProcessBuilder(listOf("hg") + evolveArgs + listOf("version", "-v")).redirectErrorStream(true).also(::useEvolve).start()
            val out = String(process.inputStream.readBytes())
            process.waitFor() == 0 && "failed to" !in out
        }.getOrDefault(false)
    }

    /** 커밋에 topic을 적는 시험 전용 확장(`hg/yona_test_topic.py`)을 켜는 인자이다. */
    fun topicArgs(topic: String): Array<String> = arrayOf(
        "--config", "extensions.yonatesttopic=" + File(HgTestSupport::class.java.getResource("/hg/yona_test_topic.py")!!.toURI()).absolutePath,
        "--config", "yonatest.topic=$topic"
    )

    /** [commit]과 같지만 changeset에 [topic]을 적는다. */
    fun commitTopic(dir: File, topic: String, message: String, files: Map<String, String>, date: String = "2026-11-02 10:00 +0900"): String {
        for ((path, content) in files) File(dir, path).also { it.parentFile.mkdirs() }.writeText(content)
        hg(dir, "addremove")
        hg(dir, *topicArgs(topic), "commit", "-m", message, "-d", date)
        return hg(dir, "log", "-r", ".", "--template", "{node}")
    }

    /** [rev]의 phase(`public`, `draft`, `secret`)이다. */
    fun phase(dir: File, rev: String): String = hg(dir, "log", "-r", rev, "--template", "{phase}").trim()

    /** 현재 위치(또는 [rev])에 이름표를 만든다. */
    fun bookmark(dir: File, name: String, rev: String? = null) { hg(dir, *(listOf("bookmark", name) + (rev?.let { listOf("-r", it) } ?: emptyList())).toTypedArray()) }

    /** [rev]에 태그를 단다(태그를 단 커밋이 하나 더 생긴다). */
    fun tag(dir: File, name: String, rev: String, date: String = "2026-11-03 10:00 +0900") { hg(dir, "tag", "-r", rev, "-d", date, "-m", "태그 $name", name) }

    /** 파일 이름을 바꾼다(복사 기록이 커밋에 남는다). */
    fun rename(dir: File, from: String, to: String) { File(dir, to).parentFile.mkdirs(); hg(dir, "rename", from, to) }

    /** 실제 `hg verify`가 통과하면 `true`이다. */
    fun verifies(dir: File): Boolean = runCatching { hg(dir, "verify"); true }.getOrDefault(false)

    /** 지금 커밋과 내용이 같지만 바뀐 파일 목록에는 [files]만 적은 커밋을 만들고 노드를 돌려준다(시험 전용 확장 `hg/yona_test_forge.py`). */
    fun forgeCommit(dir: File, message: String, user: String, vararg files: String): String = hg(
        dir, "--config", "extensions.yonatestforge=" + File(HgTestSupport::class.java.getResource("/hg/yona_test_forge.py")!!.toURI()).absolutePath,
        "forgecommit", "-m", message, "-u", user, *files
    ).trim()
}
