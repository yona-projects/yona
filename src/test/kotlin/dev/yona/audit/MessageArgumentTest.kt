package dev.yona.audit

import org.junit.jupiter.api.Test
import java.io.File
import java.util.Properties
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 템플릿이 메시지에 넘기는 인자가 문구의 자리표시자(`{0}`, `{1}`)를 모두 채우는지 대조한다. 모자라면 화면에 `{0}`이 글자로 나온다.
 *
 * 이름을 식으로 만드는 메시지(`#{'audit.outcome.' + ...}`)는 어느 키인지 알 수 없어 보지 않는다.
 */
class MessageArgumentTest {

    private val bundles = listOf("messages.properties", "messages_ko_KR.properties", "messages_ja_JP.properties", "messages_ru_RU.properties", "messages_uz_UZ.properties")
        .associateWith { file -> Properties().also { props -> File("src/main/resources/$file").reader(Charsets.UTF_8).use { props.load(it) } } }
    private val comment = Regex("<!--/\\*.*?\\*/-->", RegexOption.DOT_MATCHES_ALL)
    private val call = Regex("([A-Za-z0-9_.\\-]+)\\s*(?:\\((.*)\\))?", RegexOption.DOT_MATCHES_ALL)
    private val placeholder = Regex("\\{(\\d+)[^}]*}")

    /** 메시지를 부른 곳 하나이다. */
    private data class Call(val file: String, val key: String, val arguments: Int)

    /** [text]의 [start] 자리에서 시작한 괄호가 닫히는 자리이다. 따옴표 안의 괄호는 세지 않는다. */
    private fun closing(text: String, start: Int): Int {
        var depth = 0; var quoted = false
        for (i in start until text.length) when (text[i]) {
            '\'' -> quoted = !quoted
            '{', '(', '[' -> if (!quoted) depth++
            '}', ')', ']' -> if (!quoted && --depth == 0) return i
        }
        return text.length
    }

    private fun countArguments(list: String): Int {
        if (list.isBlank()) return 0
        var depth = 0; var quoted = false
        return 1 + list.count { c ->
            when (c) {
                '\'' -> quoted = !quoted
                '{', '(', '[' -> if (!quoted) depth++
                '}', ')', ']' -> if (!quoted) depth--
            }
            c == ',' && !quoted && depth == 0
        }
    }

    private fun calls(): List<Call> = File("src/main/resources/templates").walk().filter { it.extension == "html" }.flatMap { file ->
        val text = comment.replace(file.readText(), "")
        Regex("#\\{").findAll(text).mapNotNull { found ->
            val inner = text.substring(found.range.last + 1, closing(text, found.range.last)).trim()
            call.matchEntire(inner)?.let { Call(file.name, it.groupValues[1], countArguments(it.groupValues[2])) }
        }
    }.toList()

    @Test
    fun `템플릿은 문구의 자리표시자를 모두 채운다`() {
        val calls = calls()
        assertTrue(calls.any { it.key == "code.nohead.clone" && it.arguments == 1 } && calls.size > 1000, "메시지를 부르는 곳을 읽지 못했다: ${calls.size}")
        val missing = calls.flatMap { c ->
            bundles.mapNotNull { (file, props) ->
                val needed = placeholder.findAll(props.getProperty(c.key).orEmpty()).maxOfOrNull { it.groupValues[1].toInt() + 1 } ?: 0
                if (needed > c.arguments) "${c.file}: ${c.key} 인자 ${c.arguments}개, $file 은 ${needed}개" else null
            }
        }.distinct()
        assertEquals("", missing.joinToString("\n"))
    }
}
