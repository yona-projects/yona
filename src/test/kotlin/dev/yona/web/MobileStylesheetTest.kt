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
    fun `본문 여백은 줄이 바깥으로 나가는 폭보다 커서 가장자리가 잘리지 않는다`() {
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
}
