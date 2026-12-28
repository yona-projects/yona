package dev.yona.web

import dev.yona.support.AppSources
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * select2를 3.4.5에서 4.1.0으로 올린 결과를 정적으로 고정한다(`decisions.md` D-95, `architecture/select2-upgrade-plan.md`).
 *
 * - 라이브러리는 공식 배포 파일 4.1.0과 Bootstrap 5 테마(`select2-bootstrap-5-theme` 1.3.0)이다.
 * - 4.x는 숨은 `<input>`을 지원하지 않으므로 select2를 붙이는 곳은 모두 `<select>`이다.
 * - 앱 코드(`common`, `esm`, TypeScript 원본, 템플릿)에 3.x 전용 옵션, 이벤트, 메서드가 남아 있으면 안 된다.
 */
class Select2UpgradeTest {

    private val assets = File("src/main/resources/static/assets")
    private val lib = File(assets, "javascripts/lib/select2")
    private val templates = File("src/main/resources/templates")

    private fun appScripts() = AppSources.scripts()

    private fun templateFiles() = AppSources.templateFiles()

    /** 템플릿을 요소로 읽는다. 속성의 순서나 줄바꿈에 상관없이 선택자로 찾는다. */
    private fun parsed() = templateFiles().map { it to Jsoup.parse(it.readText()) }

    private fun sha256(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    @Test
    fun `select2는 공식 4_1_0 파일이다`() {
        val js = File(lib, "select2.js")
        assertTrue(js.isFile)
        assertTrue(js.readText().take(200).contains("Select2 4.1.0"), js.readText().take(120))
        assertTrue(File(lib, "select2.css").readText().contains(".select2-container--default"), "4.x 기본 테마 CSS여야 한다")
        assertTrue(File(lib, "select2-bootstrap-5-theme.css").readText().take(200).contains("Bootstrap 5 theme v1.3.0"))
    }

    @Test
    fun `3_x 전용 파일은 지웠다`() {
        for (old in listOf("select2-bootstrap.css", "select2.png", "select2x2.png", "select2-spinner.gif", "select2.jquery.json", "select2.min.js")) {
            assertTrue(!File(lib, old).exists(), "$old 가 남아 있다")
        }
    }

    @Test
    fun `기준 목록에 select2 4_1_0 파일과 테마의 sha256이 있고 파일과 같다`() {
        val rows = File("src/test/resources/js-vendor-manifest.tsv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
        val byPath = rows.associateBy { it[0] }
        for ((path, version) in listOf("select2/select2.js" to "4.1.0", "select2/select2.css" to "4.1.0", "select2/select2-bootstrap-5-theme.css" to "1.3.0")) {
            val row = byPath[path]
            assertTrue(row != null, "$path 가 기준 목록에 없다")
            assertEquals(version, row!![2], path)
            assertEquals(row[3], sha256(File(assets, "javascripts/lib/$path")), path)
        }
    }

    @Test
    fun `앱 코드에 select2 3_x 전용 표현이 없다`() {
        val banned = listOf(
            "formatResult", "formatSelection", "initSelection", "select2-selecting", "select2-removing", "select2-open",
            "adaptContainerCssClass", "\\.select2\\(\\s*[\"']val[\"']", "data\\([\"']select2[\"']\\)",
            "evt\\.added", "evt\\.removed", "quietMillis"
        ).map { Regex(it) }
        // 주석(옮긴 내용을 설명하는 글)은 제외하고 코드만 본다
        val hits = (appScripts() + templateFiles()).flatMap { f ->
            val text = f.readLines().filterNot { line -> line.trim().let { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") || it.startsWith("<!--") } }.joinToString("\n")
            banned.filter { it.containsMatchIn(text) }.map { "${f.path}: ${it.pattern}" }
        }
        assertEquals(emptyList(), hits, "3.x 전용 표현이 남은 곳")
    }

    @Test
    fun `select2를 붙이는 담당자, 공유자, 리뷰 요청 입력은 select 요소이다`() {
        val pages = parsed()
        for (id in listOf("assignee", "issueSharer", "review-request")) {
            assertTrue(pages.any { (_, doc) -> doc.select("select#$id").isNotEmpty() }, "#$id select가 있는 템플릿이 없다")
            assertEquals(emptyList(), pages.filter { (_, doc) -> doc.select("input#$id").isNotEmpty() }.map { it.first.path }, "input에는 4.x select2를 붙일 수 없다: #$id")
        }
    }

    @Test
    fun `common select2 조각은 4_x 로케일과 테마를 싣고 옛 클래스 복사 설정이 없다`() {
        val text = File(templates, "common/select2.html").readText()
        assertTrue(!text.contains("adaptContainerCssClass"))
        assertTrue(text.contains("/select2/i18n/{lang}.js(lang=\${s2lang})") && text.contains("defaults.set(\"language\""), "언어 파일을 싣고 기본 언어로 정한다")
        assertTrue(text.contains("select2-bootstrap-5-theme.css") || File(templates, "layout/layout.html").readText().contains("select2-bootstrap-5-theme.css"),
            "테마 CSS를 불러와야 한다")
    }

    @Test
    fun `문구는 공식 4_1_0 i18n 파일이고 v1_6 문구를 맞추려고 직접 쓴 locale 파일은 없다 (D-99)`() {
        val manifest = File("src/test/resources/js-vendor-manifest.tsv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }.associateBy { it[0] }
        for (lang in listOf("ko", "ja", "ru", "en")) {
            val file = File(lib, "i18n/$lang.js")
            assertTrue(file.isFile, "i18n/$lang.js 가 있어야 한다")
            assertTrue(file.readText().contains("Select2 4.1.0") && file.readText().contains("select2/i18n/$lang"), "공식 4.1.0 i18n 파일이어야 한다: $lang")
            val row = manifest["select2/i18n/$lang.js"]
            assertTrue(row != null, "기준 목록에 select2/i18n/$lang.js 가 없다")
            assertEquals("4.1.0", row!![2])
            assertEquals(row[3], sha256(file), "select2/i18n/$lang.js")
        }
        for (old in listOf("select2_locale_ko.js", "select2_locale_ja.js", "select2_locale_en.js")) {
            assertTrue(!File(lib, old).exists(), "$old 가 남아 있다")
        }
    }

    @Test
    fun `select2의 폭은 data-width로 정하고 fullsize와 고정 폭 CSS 임시 처리는 없다 (D-100)`() {
        val scss = File("app/assets/stylesheets/scss")
        // 템플릿: fullsize 클래스 대신 data-width="100%"
        val fullsize = templateFiles().filter { f -> Regex("""data-container-css-class="[^"]*fullsize""").containsMatchIn(f.readText()) }.map { it.path }
        assertEquals(emptyList(), fullsize, "data-container-css-class에 fullsize가 남은 템플릿")
        val widthFull = parsed().sumOf { (_, doc) -> doc.select("select[data-toggle=select2][data-width=100%]").size }
        assertTrue(widthFull >= 11, "data-width=\"100%\"가 $widthFull 곳뿐이다(이전 fullsize 11곳)")
        // 브랜치 선택 상자: CSS의 `width:220px !important` 대신 data-width="220px"
        for (name in listOf("code/view.html", "code/history.html")) {
            val tag = Regex("""<select id="branches"[^>]*>""").find(File(templates, name).readText())?.value ?: error("$name 에 #branches가 없다")
            assertTrue(tag.contains("""data-width="220px""""), "$name: 브랜치 선택 상자에 data-width=\"220px\"가 없다 ($tag)")
        }
        // SCSS: 폭을 억지로 맞추던 규칙이 없다
        val override = File(scss, "_override.scss").readText()
        assertTrue(!Regex("""\.fullsize""").containsMatchIn(override.lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")), "_override.scss에 .fullsize 규칙이 남아 있다")
        val page = File(scss, "_page.scss").readText()
        assertTrue(!Regex("""select2-container[^{]*\{\s*width\s*:\s*220px\s*!important""").containsMatchIn(page), "_page.scss에 select2 고정 폭 !important가 남아 있다")
    }
}
