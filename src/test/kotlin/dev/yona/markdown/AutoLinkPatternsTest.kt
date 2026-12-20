package dev.yona.markdown

import java.util.Random
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 자동 링크 정규식을 선형 시간으로 바꾸면서 일치하는 위치와 그룹이 달라지지 않았는지 이전 정규식과 견주어 확인한다(보안 점검 M-16).
 */
class AutoLinkPatternsTest {

    private val path = "[a-zA-Z0-9-_.가-힣/]+"
    private val sha = "[a-f0-9]{7,40}"

    /** v1.6과 같은 이전 정규식이다. 새 정규식의 결과가 이것과 같아야 한다. */
    private val oldIssue: Pattern = Pattern.compile("@?($path)#(\\d+)")
    private val oldSha: Pattern = Pattern.compile("($path)@?($sha)")

    private fun matches(pattern: Pattern, text: String): List<List<Any?>> {
        val m = pattern.matcher(text)
        val found = mutableListOf<List<Any?>>()
        while (m.find()) found += listOf(m.start(), m.end(), m.group(1), m.group(2))
        return found
    }

    private fun assertSame(oldPattern: Pattern, newPattern: Pattern, text: String, label: String) =
        assertEquals(matches(oldPattern, text), matches(newPattern, text), "$label: '$text'")

    @Test
    fun `손으로 고른 입력에서 이전 정규식과 같은 결과를 낸다`() {
        val inputs = listOf(
            "a/b#12", "@a/b#12", "x@a/b#12", "ab@cd#1", "ab@cdef123", "@abc1234", "abc1234", "a/b@abcdef1234567", "한글/경로#3", "한글/경로1234567",
            "#12", "@", "@@a#1", "a#1#2", "a1234567b1234567", "x.y-z_w#99 q/r#7", "a@@abcdef1", "  a#1", "a#"
        )
        for (text in inputs) {
            assertEquals(matches(oldIssue, text), matches(AutoLinkPatterns.PATH_WITH_ISSUE, text), "issue: $text")
            assertEquals(matches(oldSha, text), matches(AutoLinkPatterns.PATH_WITH_SHA, text), "sha: $text")
        }
    }

    @Test
    fun `무작위 입력 20만 개에서 이전 정규식과 같은 결과를 낸다`() {
        val alphabet = "a1g@#/. 가"
        val random = Random(20261218)
        repeat(200_000) {
            val text = buildString { repeat(random.nextInt(16)) { append(alphabet[random.nextInt(alphabet.length)]) } }
            assertSame(oldIssue, AutoLinkPatterns.PATH_WITH_ISSUE, text, "issue")
            assertSame(oldSha, AutoLinkPatterns.PATH_WITH_SHA, text, "sha")
        }
    }

    @Test
    fun `해시 문자가 많은 입력도 이전 정규식과 같은 결과를 낸다`() {
        val alphabet = "ab1f@#/"
        val random = Random(7)
        repeat(100_000) {
            val text = buildString { repeat(random.nextInt(48)) { append(alphabet[random.nextInt(alphabet.length)]) } }
            assertSame(oldSha, AutoLinkPatterns.PATH_WITH_SHA, text, "sha")
            assertSame(oldIssue, AutoLinkPatterns.PATH_WITH_ISSUE, text, "issue")
        }
    }

    @Test
    fun `경로는 255자까지만 인정한다 (그보다 긴 경로는 이름 한도를 넘어 참조가 될 수 없다)`() {
        val ok = "a".repeat(255) + "#7"
        assertEquals(matches(oldIssue, ok), matches(AutoLinkPatterns.PATH_WITH_ISSUE, ok))
        val tooLong = "가".repeat(300) + "#7"
        assertEquals(listOf(listOf(45, 302, "가".repeat(255), "7")), matches(AutoLinkPatterns.PATH_WITH_ISSUE, tooLong))
    }
}
