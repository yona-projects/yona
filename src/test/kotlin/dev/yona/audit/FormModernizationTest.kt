package dev.yona.audit

import org.junit.jupiter.api.Test
import org.jsoup.Jsoup
import java.io.File
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 폼 컨트롤을 BS2/브라우저 기본 모양으로 되돌리던 덧입히기를 지우고 Bootstrap 5 기본 모양을 쓰는 것을 지키는 구조 검사이다(X-38i, `decisions.md` D-56).
 */
class FormModernizationTest {

    private fun scss() = File("app/assets/stylesheets/scss").walkTopDown().filter { it.extension == "scss" }.joinToString("\n") { it.readText() }

    @Test
    fun `체크박스와 라디오를 브라우저 기본 모양으로 되돌리는 규칙이 없다`() {
        val css = scss()
        assertFalse(Regex("""\.form-check \.form-check-input \{""").containsMatchIn(css), ".form-check .form-check-input 되돌림 규칙이 남아 있다")
        assertFalse(Regex("""appearance:\s*auto""").containsMatchIn(css), "appearance: auto 되돌림이 남아 있다")
    }

    private val textTypes = setOf("text", "password", "email", "number", "search", "url", "date", "tel", "datetime", "datetime-local", "time", "month", "week", "file")

    /** 검색 막대(`.search-bar`, `.search-box`)는 입력창과 단추를 한 상자로 그린 사이트 고유 위젯이라 `.form-control` 대상이 아니다. */
    private fun ownWidget(e: org.jsoup.nodes.Element) = e.hasClass("textbox") || e.parents().any { it.hasClass("search-box") || it.hasClass("search-bar") }

    @Test
    fun `글자 입력창과 글상자와 선택 상자와 체크박스는 BS5 클래스를 단다`() {
        val missing = mutableListOf<String>()
        File("src/main/resources/templates").walkTopDown().filter { it.isFile && it.extension == "html" }.forEach { f ->
            val doc = Jsoup.parse(f.readText())
            doc.select("input, textarea, select").forEach { e ->
                if (e.hasAttr("th:type") || ownWidget(e)) return@forEach
                val type = e.attr("type").ifEmpty { "text" }.lowercase()
                val need = when {
                    e.tagName() == "textarea" -> "form-control"
                    e.tagName() == "select" -> "form-select"
                    type in setOf("checkbox", "radio") -> "form-check-input"
                    type in textTypes -> "form-control"
                    else -> null
                } ?: return@forEach
                if (!e.hasClass(need)) missing += "${f.name}: <${e.tagName()} ${e.attr("name")} type=$type> 에 $need 가 없다"
            }
        }
        assertTrue(missing.isEmpty(), missing.joinToString("\n"))
    }

    @Test
    fun `BS2 폼 요소 기본값 규칙이 베이스에 남아 있지 않다`() {
        val base = File("app/assets/stylesheets/scss/_base.scss").readText()
        assertFalse(base.contains("text-inputs"), "text-inputs 함수가 남아 있다")
        assertFalse(Regex("""input, textarea \{\s*width""").containsMatchIn(base), "input, textarea 고정 폭 규칙이 남아 있다")
        assertFalse(Regex("""box-shadow: inset 0 1px 1px""").containsMatchIn(base), "BS2 입력창 안쪽 그림자가 남아 있다")
    }

    /**
     * 짧은 한 줄 입력창의 폭은 화면의 틀이 정한다. 처음에는 비밀번호를 `w-25`, 포크의 소유자와 이름을 `w-50`으로 줄였으나(D-59) 지금은 바뀌었다.
     * 비밀번호는 폭 클래스 없이 사용자 설정 틀의 폭(최대 440px)을 쓰고(A-586), 포크의 소유자와 이름은 프로젝트 만들기 폼처럼 `w-100`이다(A-568).
     */
    @Test
    fun `비밀번호 입력창은 w-25로 좁히지 않고 포크의 소유자와 이름은 w-100이다`() {
        fun doc(path: String) = Jsoup.parse(File("src/main/resources/templates/$path").readText())
        listOf("oldPassword", "password", "retypedPassword").forEach { id ->
            assertTrue(doc("user/edit-password.html").getElementById(id)!!.hasClass("w-25").not(), "비밀번호 입력창 #$id 는 w-25로 좁히지 않고 사용자 설정 틀의 폭(최대 440px)을 쓴다(A-586)")
        }
        listOf("project-owner", "inputName").forEach { id ->
            assertTrue(doc("pullrequest/fork.html").getElementById(id)!!.hasClass("w-100"), "포크 입력창 #$id 는 프로젝트 만들기 폼처럼 w-100이다(A-568)")
        }
    }
}
