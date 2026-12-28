package dev.yona.web.wiki

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.selectFirst
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 프로젝트 위키 화면(로드맵 X-17 W4, `decisions.md` D-60)을 검증한다: 보기, 만들기, 고치기와 이름 바꾸기, 지우기, 이력과 두 리비전 비교. 화면은 GitHub 위키 모양이다
 * (오른쪽 `Pages` 사이드바, `Edit`/`New Page`, 편집 메시지와 `Save Page`, `Revisions`의 두 리비전 비교). 읽기는 프로젝트를 읽을 수 있으면 되고 쓰기는 구성원이다.
 */
@AutoConfigureMockMvc
@Transactional
class WikiViewTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var roles: RoleRepository

    private var sequence = 0
    private val stamp = System.nanoTime()

    private fun user(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "wv$n-$stamp", name = "위키$n", email = "wv$n-$stamp@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }

    private fun project(scope: ProjectScope = ProjectScope.PUBLIC): Project {
        val n = ++sequence
        val p = projects.save(Project(owner = "wvo$n-$stamp", name = "wvp$n", vcs = "GIT", projectScope = scope, lastIssueNumber = 0, lastPostingNumber = 0))
        menuSettings.save(ProjectMenuSetting(project = p, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true))
        return p
    }

    private fun member(p: Project): MockHttpSession = login(user().also { projectUsers.save(ProjectUser(user = it, project = p, role = roles.findById(RoleType.MEMBER.id).get())) })

    private fun outsider(): MockHttpSession = login(user())

    private fun base(p: Project) = "/${p.owner}/${p.name}/wiki"

    private fun getPage(session: MockHttpSession, uri: String, vararg vars: Any): ResultActions = mockMvc.perform(get(uri, *vars).session(session))

    private fun doc(result: ResultActions): Document = Jsoup.parse(result.andReturn().response.contentAsString)

    private fun postForm(session: MockHttpSession, uri: String, vararg vars: Any, params: Map<String, String>): ResultActions =
        mockMvc.perform(post(uri, *vars).session(session).apply { params.forEach { (k, v) -> param(k, v) } })

    private fun create(session: MockHttpSession, p: Project, title: String, content: String, message: String = "") =
        postForm(session, base(p), params = mapOf("title" to title, "content" to content, "message" to message))

    // --- 비어 있는 위키와 메뉴 ---

    @Test
    fun `비어 있는 위키는 안내를 보이고 구성원에게만 첫 페이지 만들기를 보인다`() {
        val p = project(); val writer = member(p); val reader = outsider()
        val asWriter = doc(getPage(writer, base(p)).andExpect(status().isOk))
        assertNotNull(asWriter.selectFirst("a.wiki-create-first[href^=${base(p)}/_new]"))
        val asReader = doc(getPage(reader, base(p)).andExpect(status().isOk))
        assertNull(asReader.selectFirst("a.wiki-create-first"))
        assertTrue(asReader.select(".wiki-empty").isNotEmpty())
        assertNotNull(asWriter.selectFirst(".wiki-empty .error-wrap i.ico-err1 + p"), "다른 빈 화면과 같은 틀(그림과 안내 문구)이다(A-576)")
    }

    @Test
    fun `프로젝트 메뉴에 위키 탭이 있다`() {
        val p = project()
        val menu = doc(getPage(outsider(), "/${p.owner}/${p.name}").andExpect(status().isOk))
        assertNotNull(menu.selectFirst("nav.shell-sidebar a.nav-link[href=${base(p)}]"))
    }

    // --- 만들기와 보기 ---

    @Test
    fun `페이지를 만들면 그 페이지로 이동하고 마크다운이 렌더링된다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Home", "# 안녕하세요\n\n본문 **굵게**", "첫 글").andExpect(status().isSeeOther).andExpect { assertEquals("${base(p)}/Home", it.response.getHeader("Location")) }
        val page = doc(getPage(writer, "${base(p)}/Home").andExpect(status().isOk))
        assertEquals("안녕하세요", page.selectFirst(".wiki-body h1")?.text()?.removeSuffix("#"))
        assertEquals("굵게", page.selectFirst(".wiki-body strong")?.text())
        assertEquals("Home", page.selectFirst(".wiki-page-title")?.text())
        assertTrue(page.selectFirst(".wiki-last-edited")!!.text().contains("위키"))
    }

    @Test
    fun `홈 페이지가 있으면 위키 첫 화면이 그 페이지이다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Home", "홈 본문")
        val home = doc(getPage(writer, base(p)).andExpect(status().isOk))
        assertEquals("Home", home.selectFirst(".wiki-page-title")?.text())
        assertTrue(home.selectFirst(".wiki-body")!!.text().contains("홈 본문"))
    }

    @Test
    fun `한글과 공백 제목은 하이픈 이름의 주소로 이동한다`() {
        val p = project(); val writer = member(p)
        val location = create(writer, p, "시작 하기", "내용").andExpect(status().isSeeOther).andReturn().response.getHeader("Location")
        assertEquals("${base(p)}/%EC%8B%9C%EC%9E%91-%ED%95%98%EA%B8%B0", location)
        val page = doc(getPage(writer, "${base(p)}/{name}", "시작-하기").andExpect(status().isOk))
        assertEquals("시작 하기", page.selectFirst(".wiki-page-title")?.text())
    }

    @Test
    fun `없는 페이지는 404이다`() {
        val p = project()
        getPage(member(p), "${base(p)}/Nope").andExpect(status().isNotFound)
    }

    @Test
    fun `쓰기 단추는 구성원에게만 보이고 이력 단추는 모두에게 보인다`() {
        val p = project(); val writer = member(p); val reader = outsider()
        create(writer, p, "Home", "x")
        val asWriter = doc(getPage(writer, "${base(p)}/Home"))
        assertNotNull(asWriter.selectFirst("a.wiki-edit[href=${base(p)}/Home/_edit]"))
        assertNotNull(asWriter.selectFirst("a.wiki-new[href=${base(p)}/_new]"))
        assertNotNull(asWriter.selectFirst("a.wiki-history[href=${base(p)}/Home/_history]"))
        val asReader = doc(getPage(reader, "${base(p)}/Home"))
        assertNull(asReader.selectFirst("a.wiki-edit"))
        assertNull(asReader.selectFirst("a.wiki-new"))
        assertNotNull(asReader.selectFirst("a.wiki-history"))
    }

    // --- 사이드바와 푸터 ---

    @Test
    fun `사이드바에 페이지 목록이 제목순으로 나오고 현재 페이지가 강조되며 특수 페이지는 따로 보인다`() {
        val p = project(); val writer = member(p)
        listOf("banana", "Apple").forEach { create(writer, p, it, "x") }
        create(writer, p, "_Sidebar", "**사이드 메뉴**")
        create(writer, p, "_Footer", "푸터 글")
        val page = doc(getPage(writer, "${base(p)}/Apple"))
        assertEquals(listOf("Apple", "banana"), page.select(".wiki-pages-list a").map { it.text() })
        assertEquals("Apple", page.selectFirst(".wiki-pages-list a.active")?.text())
        assertNotNull(page.selectFirst(".wiki-pages-filter"))
        assertEquals("사이드 메뉴", page.selectFirst(".wiki-custom-sidebar strong")?.text())
        assertTrue(page.selectFirst(".wiki-custom-footer")!!.text().contains("푸터 글"))
    }

    @Test
    fun `사이드바는 로컬 복제 영역이 맨 위에 있고 그 아래에 페이지 제목, 검색, 목록이 이어진다(A-532)`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Apple", "x")
        val side = doc(getPage(writer, "${base(p)}/Apple")).selectFirst(".wiki-sidebar")!!
        val kids = side.children()
        val clone = kids.indexOfFirst { it.hasClass("wiki-clone") }
        val title = kids.indexOfFirst { it.hasClass("wiki-sidebar-title") }
        val filter = kids.indexOfFirst { it.hasClass("wiki-pages-filter") }
        val list = kids.indexOfFirst { it.hasClass("wiki-pages-list") }
        assertTrue(clone >= 0 && clone < title && title < filter && filter < list, "복제 $clone, 제목 $title, 검색 $filter, 목록 $list")
    }

    @Test
    fun `새 페이지의 파일 첨부는 브라우저 기본 입력이 아니라 사이트의 파일 올리기 단추이다(A-533)`() {
        val p = project(); val writer = member(p)
        val page = doc(getPage(writer, "${base(p)}/_new"))
        val btn = page.selectFirst(".wiki-attach .fake-file-wrap.wiki-attach-button")
        assertNotNull(btn, "파일 올리기 단추")
        assertTrue(btn.text().isNotBlank(), "단추에 글자가 있다")
        val input = btn.selectFirst("input[type=file].wiki-attach-input.file")
        assertNotNull(input, "단추 안의 투명한 파일 입력")
        assertFalse(input.hasClass("form-control-sm"), "브라우저 기본 모양의 작은 입력이 아니다")
        assertTrue(input.attr("data-upload-url").isNotBlank(), "업로드 주소는 그대로")
        // A-576: "파일 첨부" 라벨은 없애고 게시글 등록의 파일 올리기처럼 회색 상자 안에 단추와 안내를 둔다
        assertTrue(page.select(".wiki-attach > label").isEmpty(), "파일 첨부 라벨은 없다")
        assertNotNull(page.selectFirst(".wiki-attach .upload-wrap .attach-wrap .btn-wrap .fake-file-wrap.wiki-attach-button"), "게시글 등록과 같은 파일 올리기 상자")
        assertTrue(page.selectFirst(".wiki-attach .upload-wrap .attach-wrap span.plain")!!.text().isNotBlank(), "버튼을 눌러 고르라는 안내")
    }

    @Test
    fun `복제 결과 글자는 입력 묶음 밖의 별도 줄이다(A-533)`() {
        val p = project(); val writer = member(p)
        val clone = doc(getPage(writer, "${base(p)}/Apple".also { create(writer, p, "Apple", "x") })).selectFirst(".wiki-clone")!!
        assertNull(clone.selectFirst(".input-group .wiki-clone-feedback"), "피드백이 입력 묶음 안에 있다")
        assertNotNull(clone.selectFirst("> .wiki-clone-feedback"), "묶음 밖의 별도 줄")
    }

    // --- 만들기 화면과 오류 ---

    @Test
    fun `새 페이지 화면은 구성원에게만 열린다`() {
        val p = project()
        val form = doc(getPage(member(p), "${base(p)}/_new").andExpect(status().isOk))
        assertNotNull(form.selectFirst("form[action=${base(p)}] input[name=title]"))
        assertNotNull(form.selectFirst("form textarea[name=content]"))
        assertNotNull(form.selectFirst("form input[name=message]"))
        assertNotNull(form.selectFirst("form button.wiki-save"))
        getPage(outsider(), "${base(p)}/_new").andExpect(status().isForbidden)
    }

    @Test
    fun `잘못된 제목과 중복 제목은 폼을 다시 보여 주고 입력을 보존한다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "A", "1")
        val invalid = doc(create(writer, p, "a/b", "내용 보존").andExpect(status().isBadRequest))
        assertNotNull(invalid.selectFirst(".wiki-error"))
        assertEquals("a/b", invalid.selectFirst("input[name=title]")?.attr("value"))
        assertTrue(invalid.selectFirst("textarea[name=content]")!!.text().contains("내용 보존"))
        val duplicate = doc(create(writer, p, "A", "2").andExpect(status().isConflict))
        assertNotNull(duplicate.selectFirst(".wiki-error"))
    }

    @Test
    fun `구성원이 아니면 만들 수 없다`() {
        val p = project()
        create(outsider(), p, "A", "1").andExpect(status().isForbidden)
    }

    // --- 고치기와 이름 바꾸기와 지우기 ---

    @Test
    fun `고치기 화면은 현재 내용을 채우고 저장하면 반영된다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Home", "v1")
        val form = doc(getPage(writer, "${base(p)}/Home/_edit").andExpect(status().isOk))
        assertEquals("Home", form.selectFirst("input[name=title]")?.attr("value")?.replace(" ", "-"))
        assertTrue(form.selectFirst("textarea[name=content]")!!.text().contains("v1"))
        assertNotNull(form.selectFirst("form[action=${base(p)}/Home/_edit]"))
        assertNotNull(form.selectFirst("form[action=${base(p)}/Home/_delete]"))
        postForm(writer, "${base(p)}/Home/_edit", params = mapOf("title" to "Home", "content" to "v2", "message" to "고침")).andExpect(status().isSeeOther)
        assertTrue(doc(getPage(writer, "${base(p)}/Home")).selectFirst(".wiki-body")!!.text().contains("v2"))
    }

    @Test
    fun `제목을 바꾸면 새 이름의 주소로 이동한다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Old", "body")
        val location = postForm(writer, "${base(p)}/Old/_edit", params = mapOf("title" to "New Name", "content" to "body", "message" to "")).andExpect(status().isSeeOther).andReturn().response.getHeader("Location")
        assertEquals("${base(p)}/New-Name", location)
        getPage(writer, "${base(p)}/Old").andExpect(status().isNotFound)
        getPage(writer, "${base(p)}/New-Name").andExpect(status().isOk)
    }

    @Test
    fun `이미 있는 이름으로 바꾸면 고치기 폼을 다시 보여 준다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "A", "1"); create(writer, p, "B", "2")
        val form = doc(postForm(writer, "${base(p)}/A/_edit", params = mapOf("title" to "B", "content" to "1", "message" to "")).andExpect(status().isConflict))
        assertNotNull(form.selectFirst(".wiki-error"))
    }

    @Test
    fun `구성원이 아니면 고치거나 지울 수 없다`() {
        val p = project(); val writer = member(p); val reader = outsider()
        create(writer, p, "Home", "x")
        getPage(reader, "${base(p)}/Home/_edit").andExpect(status().isForbidden)
        postForm(reader, "${base(p)}/Home/_edit", params = mapOf("title" to "Home", "content" to "y", "message" to "")).andExpect(status().isForbidden)
        postForm(reader, "${base(p)}/Home/_delete", params = emptyMap()).andExpect(status().isForbidden)
    }

    @Test
    fun `지우면 위키 첫 화면으로 돌아가고 페이지는 사라진다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "A", "1"); create(writer, p, "B", "2")
        val location = postForm(writer, "${base(p)}/A/_delete", params = mapOf("message" to "정리")).andExpect(status().isSeeOther).andReturn().response.getHeader("Location")
        assertEquals(base(p), location)
        getPage(writer, "${base(p)}/A").andExpect(status().isNotFound)
        assertEquals(listOf("B"), doc(getPage(writer, "${base(p)}/B")).select(".wiki-pages-list a").map { it.text() })
    }

    // --- 위키 링크 (D-61) ---

    @Test
    fun `대괄호 두 겹 링크는 페이지 링크가 되고 없는 페이지는 만들기로 간다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Install Guide", "설치")
        create(writer, p, "Home", "보기 [[Install Guide]] 와 [[글자|Install Guide]] 와 [[Missing Page]] 와 `[[코드]]`")
        val body = doc(getPage(writer, "${base(p)}/Home")).selectFirst(".wiki-body")!!
        assertEquals(listOf("${base(p)}/Install-Guide", "${base(p)}/Install-Guide", "${base(p)}/_new?title=Missing%20Page"), body.select("a").map { it.attr("href") })
        assertEquals(listOf("Install Guide", "글자", "Missing Page"), body.select("a").map { it.text() })
        assertTrue(body.selectFirst("code")!!.text().contains("[[코드]]"))
    }

    @Test
    fun `위키 첫 화면의 상대 링크도 위키 페이지로 간다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Install Guide", "설치")
        create(writer, p, "Home", "[설치 방법](Install-Guide) [FAQ](FAQ#top) [밖](https://example.com/x)")
        val hrefs = doc(getPage(writer, base(p)).andExpect(status().isOk)).select(".wiki-body a").map { it.attr("href") }
        assertEquals(listOf("${base(p)}/Install-Guide", "${base(p)}/FAQ#top", "https://example.com/x"), hrefs)
    }

    @Test
    fun `사이드바와 푸터의 위키 링크도 바뀐다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Home", "x")
        create(writer, p, "_Sidebar", "[[Home]] [안내](Guide)")
        create(writer, p, "_Footer", "[[Home]]")
        val page = doc(getPage(writer, "${base(p)}/Home"))
        assertEquals(listOf("${base(p)}/Home", "${base(p)}/Guide"), page.select(".wiki-custom-sidebar a").map { it.attr("href") })
        assertEquals("${base(p)}/Home", page.selectFirst(".wiki-custom-footer a")?.attr("href"))
    }

    // --- 첨부 파일 (D-61) ---

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0xFF.toByte())

    private fun upload(session: MockHttpSession, p: Project, name: String, bytes: ByteArray = png, type: String = "image/png") =
        mockMvc.perform(multipart("${base(p)}/_upload").file(MockMultipartFile("file", name, type, bytes)).session(session))

    @Test
    fun `구성원이 이미지를 올리면 마크다운 조각과 주소를 돌려받는다`() {
        val p = project(); val writer = member(p)
        upload(writer, p, "photo.png").andExpect(status().isCreated)
            .andExpect(jsonPath("$.name").value("photo.png")).andExpect(jsonPath("$.path").value("uploads/photo.png"))
            .andExpect(jsonPath("$.markdown").value("![photo.png](uploads/photo.png)")).andExpect(jsonPath("$.url").value("${base(p)}/_uploads/photo.png"))
    }

    @Test
    fun `이미지가 아닌 파일은 링크 조각이고 공백과 괄호는 인코딩한다`() {
        val p = project(); val writer = member(p)
        upload(writer, p, "설명서 (최종).pdf", "x".toByteArray(), "application/pdf").andExpect(status().isCreated)
            .andExpect(jsonPath("$.markdown").value("[설명서 (최종).pdf](uploads/설명서%20%28최종%29.pdf)"))
    }

    @Test
    fun `구성원이 아니면 올릴 수 없고 파일이 없으면 400이다`() {
        val p = project(); val writer = member(p)
        upload(outsider(), p, "photo.png").andExpect(status().isForbidden)
        mockMvc.perform(multipart("${base(p)}/_upload").session(writer)).andExpect(status().isBadRequest)
        upload(writer, p, "..").andExpect(status().isBadRequest)
    }

    @Test
    fun `올린 이미지는 누구나 내려받고 이미지는 화면에 보인다`() {
        val p = project(); val writer = member(p)
        upload(writer, p, "photo.png")
        val result = getPage(outsider(), "${base(p)}/_uploads/photo.png").andExpect(status().isOk).andExpect(header().string("Content-Type", "image/png")).andReturn()
        assertTrue(png.contentEquals(result.response.contentAsByteArray))
        assertTrue(result.response.getHeader("Content-Disposition")!!.startsWith("inline"))
        assertEquals("nosniff", result.response.getHeader("X-Content-Type-Options"))
        create(writer, p, "Home", "![사진](uploads/photo.png) [[photo.png]]")
        val images = doc(getPage(writer, "${base(p)}/Home")).select(".wiki-body img").map { it.attr("src") }
        assertEquals(listOf("${base(p)}/_uploads/photo.png", "${base(p)}/_uploads/photo.png"), images)
    }

    @Test
    fun `이미지가 아니거나 svg이면 내려받기로만 준다`() {
        val p = project(); val writer = member(p)
        upload(writer, p, "doc.pdf", "x".toByteArray(), "application/pdf"); upload(writer, p, "pic.svg", "<svg/>".toByteArray(), "image/svg+xml")
        for (name in listOf("doc.pdf", "pic.svg")) {
            assertTrue(getPage(writer, "${base(p)}/_uploads/$name").andExpect(status().isOk).andReturn().response.getHeader("Content-Disposition")!!.startsWith("attachment"), name)
        }
    }

    @Test
    fun `없는 첨부 파일은 404이고 비공개 프로젝트는 구성원만 내려받는다`() {
        val p = project(ProjectScope.PRIVATE); val writer = member(p)
        getPage(writer, "${base(p)}/_uploads/none.png").andExpect(status().isNotFound)
        upload(writer, p, "photo.png")
        getPage(writer, "${base(p)}/_uploads/photo.png").andExpect(status().isOk)
        assertFalse(getPage(outsider(), "${base(p)}/_uploads/photo.png").andReturn().response.status == 200)
    }

    @Test
    fun `편집 화면에 파일 첨부 입력이 있다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Home", "x")
        for (path in listOf("${base(p)}/_new", "${base(p)}/Home/_edit")) {
            assertEquals("${base(p)}/_upload", doc(getPage(writer, path)).selectFirst("input.wiki-attach-input")?.attr("data-upload-url"), path)
        }
    }

    // --- 복제 주소 ---

    @Test
    fun `사이드바에 위키 복제 주소가 Forgejo 방식으로 보인다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Home", "x")
        val panel = doc(getPage(outsider(), "${base(p)}/Home")).selectFirst(".wiki-clone input.wiki-clone-url")
        assertNotNull(panel)
        assertTrue(panel.attr("value").endsWith("/${p.owner}/${p.name}.wiki.git"), panel.attr("value"))
        assertTrue(panel.attr("value").startsWith("http"))
        assertNotNull(doc(getPage(writer, base(p))).selectFirst(".wiki-clone input.wiki-clone-url"))
    }

    // --- 이력과 비교 ---

    @Test
    fun `로그인하지 않은 사람이 쓰기 화면을 열면 403이 아니라 로그인 화면으로 보낸다 (wiki-F2, 게시글 쓰기와 같다)`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Home", "a\n", "첫 글")
        for (path in listOf("${base(p)}/_new", "${base(p)}/Home/_edit")) {
            val result = mockMvc.perform(get(path)).andReturn().response
            assertEquals(303, result.status, "$path 상태")
            assertTrue(result.getHeader("Location")!!.startsWith("/users/loginform"), "$path 이동 위치 ${result.getHeader("Location")}")
        }
        // 로그인했지만 구성원이 아니면 그대로 403이다
        getPage(outsider(), "${base(p)}/_new").andExpect(status().isForbidden)
    }

    @Test
    fun `구성원이 아닌 사람의 파일 올리기 거부는 화면이 아니라 JSON이다 (wiki-F3, 편집기 스크립트가 JSON으로 읽는다)`() {
        val p = project()
        val response = upload(outsider(), p, "photo.png").andExpect(status().isForbidden).andReturn().response
        assertTrue(response.contentType!!.contains("json"), "거부 응답 형식 ${response.contentType}")
    }

    @Test
    fun `리비전이 하나뿐인 이력에는 비교 단추가 없다 (wiki-F1, 눌러도 비교할 두 리비전이 없어 400이었다)`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Home", "a\n", "첫 글")
        val history = doc(getPage(outsider(), "${base(p)}/Home/_history").andExpect(status().isOk))
        assertEquals(1, history.select("tr.wiki-revision").size)
        assertNotNull(history.selectFirst(".wiki-page-header.wiki-history-header h2"), "이력 제목 줄은 이력 전용 틀이다(A-576)")
        assertNull(history.selectFirst("form.wiki-compare-form button[type=submit]"), "비교할 수 없는데 단추가 보인다")
    }

    @Test
    fun `위키 화면의 문서 제목은 보는 사람의 언어를 따른다 (wiki-F5, 한국어 화면에서도 영어 상수였다)`() {
        val p = project(); val writer = member(p)
        fun title(uri: String, lang: String) = mockMvc.perform(get(uri).session(writer).header("Accept-Language", lang)).andReturn().modelAndView!!.model["title"]
        assertEquals("위키", title(base(p), "ko-KR"))
        assertEquals("Wiki", title(base(p), "en-US"))
        assertEquals("새 페이지", title("${base(p)}/_new", "ko-KR"))
        assertEquals("New Page", title("${base(p)}/_new", "en-US"))
        create(writer, p, "Home", "a\n", "첫 글")
        assertEquals("편집 Home", title("${base(p)}/Home/_edit", "ko-KR"))
        assertEquals("Edit Home", title("${base(p)}/Home/_edit", "en-US"))
        assertEquals("Home - 리비전", title("${base(p)}/Home/_history", "ko-KR"))
        assertEquals("Home - Revisions", title("${base(p)}/Home/_history", "en-US"))
    }

    @Test
    fun `이력은 최신순이고 두 리비전을 골라 비교한다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Home", "a\n", "첫 글")
        postForm(writer, "${base(p)}/Home/_edit", params = mapOf("title" to "Home", "content" to "b\n", "message" to "둘째"))
        postForm(writer, "${base(p)}/Home/_edit", params = mapOf("title" to "Home", "content" to "c\n", "message" to "셋째"))
        val history = doc(getPage(outsider(), "${base(p)}/Home/_history").andExpect(status().isOk))
        assertEquals(listOf("셋째", "둘째", "첫 글"), history.select("tr.wiki-revision .wiki-revision-message").map { it.text() })
        val ids = history.select("tr.wiki-revision input[name=from]").map { it.attr("value") }
        assertEquals(3, ids.size)
        assertNotNull(history.selectFirst("form.wiki-compare-form[action=${base(p)}/Home/_compare] button"))
        val compare = doc(getPage(outsider(), "${base(p)}/Home/_compare?from=${ids[2]}&to=${ids[0]}").andExpect(status().isOk))
        assertTrue(compare.select(".wiki-diff .diff-add").any { it.text().contains("c") })
        assertTrue(compare.select(".wiki-diff .diff-del").any { it.text().contains("a") })
        val single = doc(getPage(outsider(), "${base(p)}/Home/_compare?commit=${ids[1]}").andExpect(status().isOk))
        assertTrue(single.select(".wiki-diff .diff-add").any { it.text().contains("b") })
    }

    @Test
    fun `비교에 필요한 값이 없거나 리비전이 틀리면 오류이다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Home", "a")
        getPage(writer, "${base(p)}/Home/_compare").andExpect(status().isBadRequest)
        getPage(writer, "${base(p)}/Home/_compare?commit=${"0".repeat(40)}").andExpect(status().isNotFound)
    }

    // --- 접근 ---

    @Test
    fun `비공개 프로젝트의 위키는 구성원만 본다`() {
        val p = project(ProjectScope.PRIVATE); val writer = member(p)
        create(writer, p, "Home", "x")
        getPage(writer, base(p)).andExpect(status().isOk)
        assertFalse(getPage(outsider(), base(p)).andReturn().response.status == 200)
        assertFalse(getPage(outsider(), "${base(p)}/Home").andReturn().response.status == 200)
    }

    @Test
    fun `이름이 점 wiki 인 프로젝트와 겹치는 위키는 쓸 수 없다고 알린다`() {
        val p = project(); val writer = member(p)
        projects.save(Project(owner = p.owner, name = "${p.name}.wiki", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 0, lastPostingNumber = 0))
        create(writer, p, "Home", "x").andExpect(status().isConflict)
    }

    // --- 편집을 시작한 리비전 ---

    private fun revisionOf(session: MockHttpSession, p: Project, page: String): String =
        doc(getPage(session, "${base(p)}/$page/_edit").andExpect(status().isOk)).selectFirst("form.wiki-form input[type=hidden][name=revision]")?.attr("value") ?: "없음"

    @Test
    fun `편집하는 사이 다른 사람이 저장했으면 덮어쓰지 않고 쓴 내용을 돌려준다`() {
        val p = project(); val first = member(p); val second = member(p)
        create(first, p, "Home", "처음")
        val stale = revisionOf(second, p, "Home")
        postForm(first, "${base(p)}/Home/_edit", params = mapOf("title" to "Home", "content" to "갑의 수정", "revision" to revisionOf(first, p, "Home"))).andExpect(status().isSeeOther)
        val rejected = postForm(second, "${base(p)}/Home/_edit", params = mapOf("title" to "Home", "content" to "을의 수정", "message" to "을의 메시지", "revision" to stale)).andExpect(status().isConflict)
        val form = doc(rejected)
        assertEquals("을의 수정", form.selectFirst("textarea[name=content]")!!.wholeText().trim())
        assertEquals("을의 메시지", form.selectFirst("input[name=message]")!!.attr("value"))
        assertEquals(stale, form.selectFirst("form.wiki-form input[name=revision]")!!.attr("value"), "다시 눌러도 조용히 덮어쓰지 않는다")
        assertTrue(form.select(".wiki-error").isNotEmpty())
        assertTrue(doc(getPage(first, "${base(p)}/Home")).selectFirst(".wiki-body")!!.text().contains("갑의 수정"))
    }

    @Test
    fun `다른 페이지만 바뀌었거나 리비전을 보내지 않으면 저장한다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Home", "처음"); val revision = revisionOf(writer, p, "Home")
        create(writer, p, "Other", "다른 페이지")
        postForm(writer, "${base(p)}/Home/_edit", params = mapOf("title" to "Home", "content" to "둘째", "revision" to revision)).andExpect(status().isSeeOther)
        postForm(writer, "${base(p)}/Home/_edit", params = mapOf("title" to "Home", "content" to "셋째")).andExpect(status().isSeeOther)
    }

    @Test
    fun `편집하는 사이 페이지가 지워졌거나 이름이 바뀌어도 쓴 내용을 돌려준다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Home", "처음"); val revision = revisionOf(writer, p, "Home")
        postForm(writer, "${base(p)}/Home/_delete", params = emptyMap()).andExpect(status().isSeeOther)
        val form = doc(postForm(writer, "${base(p)}/Home/_edit", params = mapOf("title" to "Home", "content" to "긴 글", "revision" to revision)).andExpect(status().isConflict))
        assertEquals("긴 글", form.selectFirst("textarea[name=content]")!!.wholeText().trim())
        postForm(writer, "${base(p)}/Home/_edit", params = mapOf("title" to "Home", "content" to "긴 글")).andExpect(status().isNotFound)
    }

    @Test
    fun `이력은 쪽 사이에서 커밋을 빠뜨리지 않는다`() {
        val p = project(); val writer = member(p)
        create(writer, p, "Home", "0", "c1")
        (2..32).forEach { postForm(writer, "${base(p)}/Home/_edit", params = mapOf("title" to "Home", "content" to "$it", "message" to "c$it")).andExpect(status().isSeeOther) }
        fun messages(n: Int) = doc(getPage(writer, "${base(p)}/Home/_history?number=$n").andExpect(status().isOk)).select("tr.wiki-revision .wiki-revision-message").map { it.text() }
        assertEquals((32 downTo 3).map { "c$it" }, messages(0))
        assertEquals(listOf("c2", "c1"), messages(1))
        assertEquals(emptyList(), messages(Int.MAX_VALUE))
    }

    @Test
    fun `쓸 수 없는 위키에서 삭제하면 저장과 같은 이유와 상태로 답한다`() {
        val p = project(); val writer = member(p)
        projects.save(Project(owner = p.owner, name = "${p.name}.wiki", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 0, lastPostingNumber = 0))
        val saved = create(writer, p, "Home", "x").andExpect(status().isConflict).andReturn().response.contentAsString
        val deleted = postForm(writer, "${base(p)}/Home/_delete", params = emptyMap()).andExpect(status().isConflict).andReturn().response.contentAsString
        val reason = "This wiki cannot be used"
        assertTrue(reason in saved && reason in deleted, deleted)
    }

    @Test
    fun `한도를 넘는 첨부는 내용을 읽지 않고 413으로 거절한다`() {
        val p = project(); val writer = member(p)
        val huge = object : MockMultipartFile("file", "big.bin", "application/octet-stream", byteArrayOf(1)) {
            override fun getSize() = 1L shl 30
            override fun getBytes(): ByteArray = throw AssertionError("내용을 읽으면 안 된다")
        }
        mockMvc.perform(multipart("${base(p)}/_upload").file(huge).session(writer)).andExpect(status().isPayloadTooLarge)
    }
}
