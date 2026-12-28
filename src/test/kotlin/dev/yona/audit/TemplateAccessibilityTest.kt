package dev.yona.audit

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals

/**
 * 모든 화면 템플릿을 훑어 화면 읽기 도구가 읽을 이름이 있는지 확인한다. 입력란에는 레이블이나 `aria-label`이, 아이콘만 든 단추와 링크에는 이름이, 그림에는 `alt`가 있어야 한다.
 *
 * 렌더링하지 않고 템플릿 소스를 보므로 조건에 따라 그려지는 가지도 빠뜨리지 않는다. 자리 표시 글자(`placeholder`)는 입력하면 사라지므로 이름으로 세지 않는다.
 */
class TemplateAccessibilityTest {

    private val root = File("src/main/resources/templates")
    private val comment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)

    /** 자바스크립트와 스타일이다. 화면 스크립트가 요소로 만드는 틀(`type="text/x-mustache"` 등)은 화면에 나오므로 남겨 두고 본다. */
    private val scriptOrStyle = Regex("<style\\b.*?</style>|<script\\b(?![^>]*type=\"text/x-)[^>]*>.*?</script>", RegexOption.DOT_MATCHES_ALL)
    private val voidTag = Regex("<(img|input|br|hr|meta|link)\\b((?:[^>\"']|\"[^\"]*\"|'[^']*')*?)/?>")

    /** 마크다운으로 그려질 모양을 보이는 예시라 실제 입력란이 아니다. */
    private val samples = setOf("help/markdown.html")

    /** 틀이 넣는 값(`{{name}}`)은 읽을 글자이므로 태그로 읽히지 않는 글자로 바꾼다. */
    private val mustache = Regex("\\{\\{[{#/^&!]?[^}]*}}}?")

    private fun templates(): Map<String, Document> = root.walk().filter { it.extension == "html" }.associate { file ->
        val source = voidTag.replace(mustache.replace(scriptOrStyle.replace(comment.replace(file.readText(), ""), ""), "값")) { "<${it.groupValues[1]}${it.groupValues[2]}></${it.groupValues[1]}>" }
        file.relativeTo(root).invariantSeparatorsPath to Jsoup.parse(source, "", Parser.xmlParser())
    }

    private fun Element.sets(vararg names: String) = names.any { name ->
        hasAttr(name) || hasAttr("th:$name") || Regex("(^|,|\\s)$name=").containsMatchIn(attr("th:attr"))
    }

    private fun Element.isNamed() = sets("aria-label", "aria-labelledby", "title")

    /** 자신이나 자손에 읽을 글자가 있는지이다. 닫기 표시(×)는 이름이 아니다. */
    private fun Element.hasReadableContent(): Boolean = selectStream("*").anyMatch { e ->
        listOf("th:text", "th:utext", "th:replace", "th:insert").any { e.hasAttr(it) } || (e !== this && e.isNamed()) || (e.tagName() == "img" && e.sets("alt") && e.attr("alt").isEmpty() == e.hasAttr("th:alt")) ||
            e.childNodes().filterIsInstance<TextNode>().any { t -> t.text().replace("×", "").replace("&times;", "").isNotBlank() }
    }

    private fun Element.describe() = outerHtml().replace(Regex("\\s+"), " ").take(170)

    private fun offenders(select: (String, Document) -> List<Element>): Map<String, List<String>> =
        templates().filterKeys { it !in samples }.mapValues { (name, doc) -> select(name, doc).map { it.describe() } }.filterValues { it.isNotEmpty() }

    private fun assertNone(found: Map<String, List<String>>) = assertEquals("", found.entries.joinToString("\n") { "${it.key}\n   ${it.value.joinToString("\n   ")}" })

    @Test
    fun `입력란에는 연결된 레이블이나 이름이 있다`() = assertNone(offenders { _, doc ->
        val labelled = doc.select("label").flatMap { listOf(it.attr("for"), it.attr("th:for")) }.filter { it.isNotEmpty() }.toSet()
        doc.select("input, select, textarea").filter { e ->
            e.attr("type") !in setOf("hidden", "submit", "button", "file") && "display:none" !in e.attr("style") && !e.isNamed() &&
                listOf(e.attr("id"), e.attr("th:id")).none { it in labelled } && e.parents().none { it.tagName() == "label" }
        }
    })

    @Test
    fun `레이블은 name이 아니라 for로 입력란과 잇는다`() = assertNone(offenders { _, doc -> doc.select("label[name]") })

    @Test
    fun `아이콘만 있는 단추와 링크에는 이름이 있다`() = assertNone(offenders { _, doc ->
        doc.select("button:not(.hidden), a").filter { !it.isNamed() && !it.hasReadableContent() }
    })

    /** 기본 아바타에 `alt`를 두지 않는 것은 A-118의 결정이다. */
    @Test
    fun `그림에는 대체 글자가 있다`() = assertNone(offenders { _, doc ->
        doc.select("img").filter { !it.sets("alt") && "efaultAvatar" !in it.attr("th:if") }
    })
}
