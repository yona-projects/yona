package dev.yona.audit

import org.junit.jupiter.api.Test
import java.util.Properties
import kotlin.test.assertTrue

/**
 * 다섯 언어 번들의 HTML 문구가 온전한지 확인한다. 이런 문구는 `th:utext`로 화면과 메일에 그대로 들어가므로, 태그가 닫히지 않으면 뒤의 마크업까지 태그로 읽힌다.
 * 꺾쇠와 이름 사이에 공백이 있는 `</ strong>`도 브라우저는 닫는 태그로 보지 않는다.
 *
 * v1.6의 러시아어와 우즈베크어 번들은 HTML 문구 여덟 개가 첫 `=`에서 잘려 있었다(`<span class`).
 */
class MessageMarkupTest {

    private val translations = listOf("messages_ko_KR.properties", "messages_ja_JP.properties", "messages_ru_RU.properties", "messages_uz_UZ.properties")

    /** 번역이 원문보다 줄을 더 나누는 문구이다. 태그 구조가 달라도 화면이 깨지지 않는다. */
    private val extraLineBreaks = setOf("label.confirm.delete")

    /** 꺾쇠를 태그가 아닌 뜻으로 쓰는 문구이다(`MessageFormat`의 `choice` 구분자, 글자로 보이는 `<your value>`). */
    private val notMarkup = setOf("lfs.usage", "project.webhook.secret.help")

    private val tag = Regex("<(/?)([A-Za-z][A-Za-z0-9]*)((?:\\s+[A-Za-z-]+=\"[^\"]*\")*)\\s*/?>")
    private val void = setOf("br", "img", "hr", "input")

    private fun load(file: String): Map<String, String> = Properties().apply { MessageMarkupTest::class.java.getResourceAsStream("/$file")!!.reader(Charsets.UTF_8).use { load(it) } }
        .let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } }

    /** 태그의 이름과 속성을 글자 순서로 모은다. 언어마다 어순이 다르므로 나오는 순서는 보지 않는다. */
    private fun structure(value: String): List<String> = tag.findAll(value).map { it.groupValues[1] + it.groupValues[2].lowercase() + it.groupValues[3].replace(Regex("\\s+"), " ") }.sorted().toList()

    private fun unbalanced(value: String): Boolean {
        val open = ArrayDeque<String>()
        for (match in tag.findAll(value)) {
            val name = match.groupValues[2].lowercase()
            if (name in void) continue
            if (match.groupValues[1].isEmpty()) open.addLast(name) else if (open.removeLastOrNull() != name) return true
        }
        return open.isNotEmpty() || Regex("</?\\s*[A-Za-z]").containsMatchIn(tag.replace(value, ""))
    }

    @Test
    fun `모든 언어의 HTML 문구는 태그를 닫는다`() {
        val broken = (translations + "messages.properties").flatMap { file -> load(file).filter { (key, value) -> key !in notMarkup && unbalanced(value) }.map { (key, value) -> "$file $key = $value" } }
        assertTrue(broken.isEmpty(), "닫히지 않은 태그가 있다:\n${broken.joinToString("\n")}")
    }

    @Test
    fun `번역한 HTML 문구의 태그와 속성은 영어 문구와 같다`() {
        val english = load("messages.properties")
        val different = translations.flatMap { file ->
            load(file).filter { (key, value) -> key in english && key !in extraLineBreaks && key !in notMarkup && structure(value) != structure(english.getValue(key)) }.map { (key, value) -> "$file $key = $value" }
        }
        assertTrue(different.isEmpty(), "영어 문구와 태그 구조가 다르다:\n${different.joinToString("\n")}")
    }

    @Test
    fun `HTML 문구는 영어 문구가 쓰는 인자를 빠뜨리지 않는다`() {
        val arguments = { value: String -> Regex("\\{(\\d+)").findAll(value).map { it.groupValues[1] }.toSet() }
        val english = load("messages.properties").filter { (key, value) -> key !in notMarkup && tag.containsMatchIn(value) }
        val missing = translations.flatMap { file -> load(file).filter { (key, value) -> key in english && !arguments(value).containsAll(arguments(english.getValue(key))) }.map { (key, value) -> "$file $key = $value" } }
        assertTrue(missing.isEmpty(), "인자가 빠졌다:\n${missing.joinToString("\n")}")
    }

    @Test
    fun `일본어 로그인 화면의 제목도 번역되어 있다`() {
        // v1.6 일본어 번들은 이 문구를 `title.signupFor`라는 이름으로 두 번 적어, 로그인 화면의 제목이 영어로 나왔다
        assertTrue(load("messages_ja_JP.properties")["title.loginFor"].orEmpty().contains("ログイン"))
    }

    @Test
    fun `화면이 쓰는 문구가 비어 있지 않다`() {
        // v1.6 러시아어 번들에서 값이 비어 단추와 안내가 글자 없이 나오던 것이다
        val used = listOf("button.setDefaultLoginPage", "button.setDefaultLoginPage.desc", "button.show.original", "button.signup", "post.comment.empty", "search.title")
        val blank = (translations + "messages.properties").flatMap { file -> val messages = load(file); used.filter { it in messages && messages.getValue(it).isBlank() }.map { "$file $it" } }
        assertTrue(blank.isEmpty(), "빈 문구가 있다: $blank")
    }
}
