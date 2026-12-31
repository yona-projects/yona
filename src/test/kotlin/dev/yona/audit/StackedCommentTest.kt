package dev.yona.audit

import dev.yona.support.AppSources
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals

/** API 문서의 주석 두 개가 잇따르지 않는지 검증한다(I-90). 잇따르면 앞의 것은 어느 선언의 문서도 아니게 된다. 주석과 선언 사이에 새 함수를 끼워 넣을 때 생긴다. */
class StackedCommentTest {

    @Test
    fun `문서 주석 바로 뒤에 다른 문서 주석이 오지 않는다`() {
        val stacked = listOf("src/main/kotlin", "src/test/kotlin").flatMap { AppSources.files(File(it), "kt") }.flatMap { file ->
            val text = file.readText()
            Regex("""(?m)^[ \t]*/\*\*(?:(?!\*/)[\s\S])*\*/[ \t]*\n\s*/\*\*""").findAll(text).map { "${file.name}:${text.substring(0, it.range.first).count { c -> c == '\n' } + 1}" }
        }
        assertEquals(emptyList(), stacked)
    }
}
