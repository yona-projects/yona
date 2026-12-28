package dev.yona.audit

import org.junit.jupiter.api.Test
import java.util.Properties
import kotlin.test.assertTrue

/**
 * 메시지 번들의 값이 화면에 온전히 나오는지 확인한다. 메시지는 `always-use-message-format: true`로 `MessageFormat`을 거치므로 작은따옴표 하나는 화면에서 사라지고,
 * 그 뒤의 `{0}`은 치환되지 않는다(두 개여야 하나로 보인다). 값이 비어 있으면 있는 키로 보아 영어로 대신하지 않는다.
 * v1.6 러시아어 번들은 값이 빈 문구가 있어 단추와 안내가 글자 없이 나왔다.
 */
class MessageApostropheTest {

    private val files = listOf("messages.properties", "messages_ko_KR.properties", "messages_ja_JP.properties", "messages_ru_RU.properties", "messages_uz_UZ.properties")

    private fun load(file: String): Map<String, String> =
        Properties().apply { MessageApostropheTest::class.java.getResourceAsStream("/$file")!!.reader(Charsets.UTF_8).use { load(it) } }.entries.associate { (key, value) -> key.toString() to value.toString() }

    @Test
    fun `모든 메시지에는 홀로 있는 작은따옴표가 없다`() {
        val lone = Regex("(?<!')'(?!')")
        val offenders = files.flatMap { file -> load(file).filterValues { lone.containsMatchIn(it) }.map { "$file: ${it.key}" } }
        assertTrue(offenders.isEmpty(), "홀로 있는 작은따옴표가 있는 메시지: $offenders")
    }

    @Test
    fun `값이 빈 메시지가 없다`() {
        val blank = files.flatMap { file -> load(file).filterValues { it.isBlank() }.map { "$file: ${it.key}" } }
        assertTrue(blank.isEmpty(), "빈 메시지: $blank")
    }

    @Test
    fun `언어마다 같은 인자를 쓴다`() {
        val argument = Regex("\\{(\\d)")
        fun arguments(value: String) = argument.findAll(value).map { it.groupValues[1] }.toSet()
        val english = load(files.first())
        val different = files.drop(1).flatMap { file -> load(file).filter { (key, value) -> english[key]?.let { arguments(it) != arguments(value) } == true }.map { "$file: ${it.key}" } }
        assertTrue(different.isEmpty(), "영어와 인자가 다른 메시지: $different")
    }

    @Test
    fun `한 파일에 같은 키를 두 번 적지 않는다`() {
        val repeated = files.flatMap { file ->
            java.io.File("src/main/resources/$file").readLines().filter { it.isNotBlank() && !it.startsWith("#") && '=' in it }.groupingBy { it.substringBefore('=').trim() }.eachCount().filterValues { it > 1 }.keys.map { "$file: $it" }
        }
        assertTrue(repeated.isEmpty(), "두 번 적은 키: $repeated")
    }
}
