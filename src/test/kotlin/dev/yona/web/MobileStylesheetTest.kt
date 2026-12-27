package dev.yona.web

import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 좁은 화면의 모양(D-155)과, 스크립트가 실행 중에 붙이는 클래스의 규칙이 남아 있는지(A-678) 확인한다.
 */
class MobileStylesheetTest {

    private val scss = File("app/assets/stylesheets/scss")
    private val mobile = File(scss, "_mobile.scss").readText()

    @Test
    fun `모바일 규칙은 모두 폭 제한 안에 있어 넓은 화면을 바꾸지 않는다`() {
        var depth = 0
        val outside = mutableListOf<String>()
        mobile.lineSequence().map { it.substringBefore("//").replace(Regex("#\\{[^}]*}"), "").trim() }.filter { it.isNotEmpty() }.forEach { line ->
            if (depth == 0 && !line.startsWith("$") && !line.startsWith("@media (max-width:")) outside += line
            depth += line.count { it == '{' } - line.count { it == '}' }
        }
        assertEquals(emptyList(), outside)
        assertEquals(0, depth)
    }

    @Test
    fun `모바일 규칙은 다른 스타일보다 뒤에 온다`() {
        val imports = Regex("@import \"([^\"]+)\"").findAll(File("app/assets/stylesheets/yobi.scss").readText()).map { it.groupValues[1] }.toList()
        assertEquals("scss/mobile", imports.last())
    }

    @Test
    fun `본문 여백은 줄이 바깥으로 나가는 폭 이상이라 가장자리가 잘리지 않는다`() {
        val gutter = Regex("\\\$grid-gutter-width: (\\d+)px").find(File(scss, "_bs-variables.scss").readText())!!.groupValues[1].toInt()
        val padding = Regex("\\\$mobile-gutter: (\\d+)px").find(mobile)!!.groupValues[1].toInt()
        assertTrue(padding >= gutter / 2)
    }

    @Test
    fun `스위치 스크립트가 붙이는 클래스의 규칙이 있다`() {
        val script = File("src/main/resources/static/assets/bootstrap/js/bootstrap-switch.js").readText()
        val css = scss.listFiles { f -> f.extension == "scss" }!!.joinToString("\n") { it.readText() }
        listOf("has-switch", "switch-animate", "switch-on", "switch-off", "switch-left", "switch-right").forEach {
            assertTrue(script.contains(it), "$it: 스크립트가 쓰지 않는다")
            assertTrue(css.contains(".$it"), "$it: 규칙이 없다")
        }
    }

    @Test
    fun `이슈의 담당자 칸을 좁은 화면에서 보이고 본문과 댓글 사이에 둔다 (D-156)`() {
        val rule = mobile.substringAfter(".board-body:has(#issueUpdateForm) {").substringBefore("\n    }\n")
        assertTrue(rule.contains("display: block !important"), "숨김 규칙(_responsive.scss)을 덮어야 한다")
        val view = File("src/main/resources/templates/issue/view.html").readText()
        assertTrue(view.contains("id=\"issueUpdateForm\""), "규칙이 기대는 폼이 있어야 한다")
        assertTrue(rule.contains("> .board-comment-wrap { order: 2; }") && rule.contains("order: 1;"))
    }

    @Test
    fun `이슈 활동 기록의 라벨은 글 안에 놓이는 상자이다 (A-679)`() {
        val css = File(scss, "_yobiUI.scss").readText()
        assertTrue(css.substringAfter(".event div.issue-label {", "").substringBefore("}").contains("display: inline-block"))
    }

    @Test
    fun `이슈의 라벨은 고유 색을 덮는 회색 배경 클래스를 쓰지 않는다 (A-680)`() {
        val broken = File("src/main/resources/templates").walkTopDown().filter { it.extension == "html" }
            .filter { Regex("class=\"[^\"]*issue-label[^\"]*bg-secondary").containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertEquals(emptyList(), broken)
    }

    @Test
    fun `라벨에 직접 적는 글자색은 밝은 바탕이면 어둡고 어두운 바탕이면 희다`() {
        val paths = TemplatePaths()
        assertEquals("dimgray", paths.labelTextColor("#fef2c0"))
        assertEquals("white", paths.labelTextColor("#b60205"))
        assertEquals("dimgray", paths.labelTextColor(null))
    }

    @Test
    fun `GitHub로 옮기기의 경고 문구는 종류 이름을 끼워 넣는다 (A-681)`() {
        val script = File("src/main/resources/static/assets/javascripts/esm/service/Migration.js").readText()
        assertTrue(script.contains("""replace("{{type}}", this.type"""))
        assertTrue(script.contains("""v-html="warnExists""""))
    }
}
