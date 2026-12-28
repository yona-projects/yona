package dev.yona.audit

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 사이드바 이동으로 본문(`.shell-main`)만 바꿔 끼울 수 있다고 표시한 화면(`data-swap-safe`)의 템플릿을 확인한다(D-136).
 *
 * 본문만 바뀌므로 본문 밖에 둔 창, 스크립트, 스타일은 다른 화면에서 사이드바로 들어왔을 때 문서에 없다. 창을 여는 단추가 오류를 내거나 화면의 모양과 동작이 빠진다.
 * 사이드바와 조직 머리말은 같은 영역의 화면이 함께 그리므로 본문 밖에 둔다.
 */
class SwapSafeTemplateTest {

    private val root = File("src/main/resources/templates")
    private val comment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val voidTag = Regex("<(img|input|br|hr|meta|link)\\b((?:[^>\"']|\"[^\"]*\"|'[^']*')*?)/?>")
    private val scriptBody = Regex("(<script\\b[^>]*>).*?(</script>)", RegexOption.DOT_MATCHES_ALL)
    private val fragment = Regex("~\\{([\\w/-]+) :: (\\w+)")

    /** 화면마다 하나씩 있어야 하는 것들이다. */
    private val pageParts = ".modal, script, style, link"

    /** 영역의 모든 화면이 함께 그리는 조각이라 본문을 바꿔도 문서에 남아 있다. */
    private val shared = setOf("project/menu", "organization/menu", "organization/header", "user/partial-edit-tabmenu")

    private fun parse(file: File): Document {
        val source = scriptBody.replace(comment.replace(file.readText(), "")) { it.groupValues[1] + it.groupValues[2] }
        return Jsoup.parse(voidTag.replace(source) { "<${it.groupValues[1]}${it.groupValues[2]}></${it.groupValues[1]}>" }, "", Parser.xmlParser())
    }

    private fun Element.isOutsideMain() = !hasClass("shell-main") && parents().none { it.hasClass("shell-main") }

    /** 조각이 창이나 스크립트를 그리는지 본다. */
    private fun bringsPageParts(path: String, name: String): Boolean {
        val part = parse(root.resolve("$path.html")).allElements.firstOrNull { it.attr("th:fragment").substringBefore('(').trim() == name } ?: return false
        return part.`is`(pageParts) || part.select(pageParts).isNotEmpty()
    }

    @Test
    fun `본문 교체가 안전하다고 표시한 화면은 창과 스크립트와 스타일을 본문 안에 둔다`() {
        val pages = root.walk().filter { it.extension == "html" }.associate { it.relativeTo(root).invariantSeparatorsPath to parse(it) }.filterValues { it.selectFirst("[data-swap-safe]") != null }
        // 사이트 관리 화면은 레이아웃이 본문(.shell-main)을 그려 조각 전체가 그 안에 들어간다
        val own = pages.filterValues { it.selectFirst(".shell-main") != null }
        assertTrue(own.size > 30, "표시한 화면을 찾지 못했다: ${own.size}")
        val offenders = own.mapValues { (_, doc) ->
            val direct = doc.select(pageParts).filter { it.isOutsideMain() && !it.hasAttr("th:replace") }.map { "<${it.tagName()} id=\"${it.id()}\">" }
            val replaced = doc.select("[th:replace]").filter { it.isOutsideMain() }.mapNotNull { fragment.find(it.attr("th:replace")) }
                .filter { it.groupValues[1] !in shared && !it.groupValues[1].startsWith("layout/") && bringsPageParts(it.groupValues[1], it.groupValues[2]) }.map { it.value + "}" }
            direct + replaced
        }.filterValues { it.isNotEmpty() }
        assertEquals("", offenders.entries.joinToString("\n") { "${it.key}: ${it.value.joinToString()}" })
    }

    @Test
    fun `본문 교체가 안전하다고 표시한 화면은 그 화면만의 클래스를 본문 안에 둔다`() {
        // 본문을 감싼 상자는 앞 화면의 것이 그대로 남는다. 화면만의 클래스를 거기에 두면 사이드바로 들어왔을 때 그 화면의 모양이 빠진다.
        // user-screen은 사용자 설정의 모든 화면이 함께 쓴다.
        val frame = setOf("page-wrap-outer", "page-wrap", "project-page-wrap", "shell", "shell-below-banner", "user-screen")
        val offenders = root.walk().filter { it.extension == "html" }.associate { it.relativeTo(root).invariantSeparatorsPath to parse(it) }.filterValues { it.selectFirst("[data-swap-safe]") != null }
            .mapValues { (_, doc) -> doc.selectFirst(".shell-main")?.parents().orEmpty().flatMap { it.classNames() }.filter { it.isNotEmpty() && it !in frame } }.filterValues { it.isNotEmpty() }
        assertEquals("", offenders.entries.joinToString("\n") { "${it.key}: ${it.value.joinToString()}" })
    }
}
