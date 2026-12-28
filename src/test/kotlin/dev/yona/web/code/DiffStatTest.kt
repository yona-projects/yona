package dev.yona.web.code

import dev.yona.domain.vcs.FileChangeType
import dev.yona.repository.diff.FileDiff
import org.eclipse.jgit.diff.RawText
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** 비교 화면의 변경 요약이 추가하거나 지운 파일의 줄도 세는지 확인한다. */
class DiffStatTest {

    private fun text(content: String) = RawText(content.toByteArray())

    @Test
    fun `추가한 파일과 지운 파일의 줄도 센다`() {
        val added = FileDiff().apply { changeType = FileChangeType.ADD; pathB = "new.txt"; b = text("1\n2\n") }
        val deleted = FileDiff().apply { changeType = FileChangeType.DELETE; pathA = "old.txt"; a = text("1\n2\n3\n") }

        assertEquals(DiffStat(2, 2, 3), DiffStat.of(listOf(added, deleted)))
    }

    @Test
    fun `내용을 읽지 않은 파일은 파일 수에만 들어간다`() {
        val binary = FileDiff().apply { changeType = FileChangeType.ADD; pathB = "a.bin"; isBinaryB = true }

        assertEquals(DiffStat(1, 0, 0), DiffStat.of(listOf(binary)))
    }

    @Test
    fun `패치에서 내용이 더하기나 빼기로 시작하는 줄도 센다`() {
        val patch = """
            Index: a.sql
            ===================================================================
            --- a.sql	(revision 1)
            +++ a.sql	(revision 2)
            @@ -1,3 +1,3 @@
             select 1;
            --- 지운 설명
            --- 지운 설명 2
            +++ 더한 줄
            +Index: 본문
            Index: b.txt
            ===================================================================
            --- b.txt	(revision 1)
            +++ b.txt	(revision 2)
            @@ -0,0 +1 @@
            +한 줄
        """.trimIndent()
        assertEquals(DiffStat(2, 3, 2), DiffStat.ofPatch(patch))
        assertEquals(DiffStat(0, 0, 0), DiffStat.ofPatch(null))
    }
}
