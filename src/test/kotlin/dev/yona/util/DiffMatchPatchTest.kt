package dev.yona.util

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 변경 이력과 알림 메일이 쓰는 글의 차이 계산에서 원문이 바뀌거나 글자가 깨지지 않는지 검증한다. */
class DiffMatchPatchTest {

    private fun diff(before: String, after: String): List<diff_match_patch.Diff> {
        val dmp = diff_match_patch()
        val diffs = dmp.diff_main(before, after).also { dmp.diff_cleanupEfficiency(it) }
        assertEquals(before, dmp.diff_text1(diffs)); assertEquals(after, dmp.diff_text2(diffs))
        return diffs
    }

    @Test
    fun `서로 다른 줄이 65535개를 넘어도 결과에서 두 글이 그대로 나온다`() {
        diff((1..70_000).joinToString("\n") { "가 $it" }, (1..70_000).joinToString("\n") { if (it % 7 == 0) "나 $it" else "가 $it" })
        diff((1..35_000).joinToString("\n") { "가 $it" }, (1..35_000).joinToString("\n") { "나 $it" })
    }

    @Test
    fun `이모지처럼 두 자리로 적는 글자를 가운데에서 가르지 않는다`() {
        val pairs = listOf(
            "a😀b" to "a😁b", "😀" to "😁", "😀😀" to "😀😁😀", "😀" to "😀X😀", "x😀" to "x", "끝 \uD83D\uDE00" to "끝 \uD83E\uDE00",
            "앞 문장 😀 뒤 문장\n".repeat(20) to "앞 문장 😁 뒤 문장\n".repeat(20)
        )
        for ((before, after) in pairs + pairs.map { it.second to it.first }) {
            val diffs = diff(before, after)
            assertTrue(diffs.none { it.text.isEmpty() || it.text.first().isLowSurrogate() || it.text.last().isHighSurrogate() }, "$before -> $after: $diffs")
        }
    }

    @Test
    fun `이모지가 갈리지 않는 글의 결과는 그대로이다`() {
        assertEquals("[Diff(EQUAL,\"a😀\"), Diff(DELETE,\"b\"), Diff(INSERT,\"c\")]", diff("a😀b", "a😀c").toString())
    }
}
