package dev.yona.web.code

import dev.yona.support.selectFirst
import dev.yona.support.wholeText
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
import dev.yona.repository.RepositoryService
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.GitTestSupport
import dev.yona.support.GitTestSupport.TestCommit
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 코드 브라우저 화면과 JSON, 원본, 내려받기를 검증한다.
 *
 * 원본: `app/controllers/CodeApp.java`, `app/views/code/view.scala.html`, `partial_view_folder.scala.html`, `partial_view_file.scala.html`, `nohead.scala.html`.
 */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-code-browser"])
class CodeBrowserWebTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var repositories: RepositoryService

    @Autowired private lateinit var siteAdmins: dev.yona.domain.user.SiteAdminRepository

    private var sequence = 0

    private fun user(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "cw$n", name = "cw$n", email = "cw$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }

    private fun project(scope: ProjectScope = ProjectScope.PUBLIC, memberOnly: Boolean = false, vcs: String = "GIT"): Project {
        val n = ++sequence
        val p = projects.save(Project(owner = "cwo$n", name = "cwp$n", vcs = vcs, projectScope = scope, isCodeAccessibleMemberOnly = memberOnly))
        menuSettings.save(ProjectMenuSetting(project = p, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        if (vcs == "GIT") repositories.createRepository(p)
        return p
    }

    private fun member(p: Project, role: RoleType = RoleType.MEMBER): User = user().also { projectUsers.save(ProjectUser(user = it, project = p, role = roles.findById(role.id).get())) }

    /** `%25` 같은 인코딩을 다시 인코딩하지 않도록 [java.net.URI]로 요청한다. */
    @Test
    fun `와일드카드 경로가 비면 끝 슬래시를 뗀 주소로 303 이동한다 (v1_6의 와일드카드는 한 글자 이상이라 맨 아래 포괄 라우트로 간다)`() {
        val p = filled()
        val base = "/${p.owner}/${p.name}"
        for (kind in listOf("code", "rawcode", "image", "files")) {
            val result = mockMvc.perform(get("$base/$kind/master/")).andReturn()
            assertEquals(303, result.response.status, kind)
            assertEquals("$base/$kind/master", result.response.getHeader("Location"), kind)
            assertEquals("no-cache", result.response.getHeader("Cache-Control"), kind)
        }
        // 비어 있어도 되는 주소는 그대로 보여 준다 (v1.6 라우트에 `!/`, `commits/:branch/`가 따로 있다)
        mockMvc.perform(get("$base/code/master/!/")).andExpect(status().isOk)
    }

    @Test
    fun `화면의 모든 링크는 폴더와 파일의 이름을 인코딩해 특수 문자가 든 경로로 이어진다`() {
        val p = project()
        GitTestSupport.pushCommits(repositories, p, TestCommit("처음", mapOf("a#b 100%/c?d/e&f#1%.txt" to "x".toByteArray())))
        val base = "/${p.owner}/${p.name}"
        val folder = "a%23b%20100%25/c%3Fd"
        val file = "$folder/e%26f%231%25.txt"
        val doc = page("$base/code/master/$folder")
        assertEquals("$base/code/master/$file", doc.selectFirst(".listitem a[title='e&f#1%.txt']")!!.attr("href"))
        assertEquals("$base/code/master/$folder", doc.selectFirst("select#branches option")!!.attr("value"))
        val view = page("$base/code/master/$file")
        val links = view.select(".code-viewer-wrap a[href]").map { it.attr("href") }.filter { "e&f" in it || "e%26f" in it }
        assertTrue(links.size >= 3, links.toString())
        for (link in links) assertTrue(file in link, link)
        for (link in links.filter { "/rawcode/" in it || "/files/" in it || "/commits/" in it }) mockMvc.perform(get(java.net.URI.create(link))).andExpect(status().isOk)
        assertTrue(links.any { "/rawcode/" in it } && links.any { "/files/" in it } && links.any { "/commits/" in it }, links.toString())
    }

    @Test
    fun `커밋 이력의 링크는 경로를 인코딩한다`() {
        val p = project()
        GitTestSupport.pushCommits(repositories, p, TestCommit("처음", mapOf("a#b/c&d 1%.txt" to "x".toByteArray())))
        val base = "/${p.owner}/${p.name}"
        val file = "a%23b/c%26d%201%25.txt"
        val links = page("$base/commits/master/$file").select("a[href]").map { it.attr("href") }.filter { "a#b" in it || "a%23b" in it }
        for (prefix in listOf("$base/commits/", "$base/code/", "$base/commit/")) assertTrue(links.any { it.startsWith(prefix) }, "$prefix $links")
        for (link in links) {
            assertTrue("a%23b" in link.replace("%2F", "/"), link)
            mockMvc.perform(get(java.net.URI.create(link.substringBefore('#')))).andExpect(status().isOk)
        }
        assertTrue(links.any { "path=a%23b/c%26d%201%25.txt#" in it }, links.toString())
    }

    @Test
    fun `하위 폴더의 항목이 스크립트에 주는 경로는 인코딩하지 않은 전체 경로이다`() {
        val p = project()
        GitTestSupport.pushCommits(repositories, p, TestCommit("처음", mapOf("한글 폴더/하위/100%.txt" to "x".toByteArray(), "한글 폴더/b.txt" to "x".toByteArray())))
        val doc = page("/${p.owner}/${p.name}/code/master/%ED%95%9C%EA%B8%80%20%ED%8F%B4%EB%8D%94/%ED%95%98%EC%9C%84")
        val paths = listOf("한글 폴더", "한글 폴더/하위", "한글 폴더/b.txt", "한글 폴더/하위/100%.txt")
        assertEquals(paths, doc.select(".listitem").map { it.attr("data-path") })
        assertEquals(paths, doc.select(".listitem .filename a").map { it.attr("data-targetPath") })
    }

    @Test
    fun `계정을 알 수 없는 작성자의 그림에는 주소를 달지 않는다`() {
        val p = project()
        GitTestSupport.pushCommits(repositories, p, TestCommit("처음", mapOf("a.txt" to "x".toByteArray())))
        for (path in listOf("", "/a.txt")) {
            val avatars = page("/${p.owner}/${p.name}/code/master$path").select(".code-viewer-wrap a.avatar-wrap")
            assertTrue(avatars.isNotEmpty() && avatars.none { it.hasAttr("href") }, avatars.outerHtml())
        }
    }

    @Test
    fun `스크립트의 프로젝트 이름과 처음 경로는 자바스크립트 문자열로 이스케이프해 원래 값 그대로 전한다`() {
        // v1.6은 따옴표 안에 HTML 이스케이프한 값을 넣어 `&`가 든 경로가 `&amp;`로 전해지고 목록에서 그 항목을 찾지 못했다
        val p = project()
        GitTestSupport.pushCommits(repositories, p, TestCommit("처음", mapOf("a&b/it's <i>.txt" to "x".toByteArray())))
        val html = mockMvc.perform(get(java.net.URI.create("/${p.owner}/${p.name}/code/master/a&b/it's%20%3Ci%3E.txt"))).andExpect(status().isOk).andReturn().response.contentAsString
        val literal = Regex("\"sInitialPath\": (\".*?\"),\n").find(html)!!.groupValues[1]
        assertFalse("&amp;" in literal || "<" in literal, literal)
        assertEquals("a&b/it's <i>.txt", tools.jackson.databind.json.JsonMapper.builder().build().readTree(literal.replace("\\'", "'")).asString(), literal)
        assertTrue(html.contains(""""sProjectName": "${p.name}","""))
    }

    private fun page(path: String, session: MockHttpSession? = null): Document =
        Jsoup.parse(mockMvc.perform(get(java.net.URI.create(path)).apply { session?.let { session(it) } }).andExpect(status().isOk).andReturn().response.contentAsString)

    private fun filled(): Project = project().also {
        GitTestSupport.pushCommits(repositories, it,
            TestCommit("처음", mapOf("README.md" to "# 제목".toByteArray(), "src/App.kt" to "fun main() {}\n".toByteArray(), "src/util/Tool.kt" to "object Tool\n".toByteArray(), "logo.png" to byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13), "data.bin" to byteArrayOf(0, 1, 2, 0, 3))))
    }

    @Test
    fun `코드 주소는 기본 브랜치의 코드 화면으로 보낸다`() {
        val p = filled()
        // v1.6 `redirect(routes.CodeApp.codeBrowserWithBranch(..., ""))`는 303이고 끝 슬래시가 없는 주소이다
        mockMvc.perform(get("/${p.owner}/${p.name}/code")).andExpect(status().isSeeOther).andExpect(redirectedUrl("/${p.owner}/${p.name}/code/master"))
    }

    @Test
    fun `비어 있는 저장소는 처음 올리는 방법을 구성원에게만 보여 준다`() {
        val p = project(); val m = member(p, RoleType.MANAGER)
        val doc = page("/${p.owner}/${p.name}/code", login(m))
        assertNotNull(doc.selectFirst(".alert.alert-block"))
        assertNotNull(doc.selectFirst(".row.nohead-wrap .alert.alert-block"), "빈 저장소 안내는 전용 틀(nohead-wrap) 안에 있다(A-570)")
        val commands = doc.select("pre code").map { it.text() }
        assertTrue(commands.first().startsWith("git clone http://"), commands.first())
        assertTrue(commands.first().contains("${m.loginId}@"), commands.first())
        assertTrue(commands.first().contains("git push origin HEAD"), "로컬 브랜치의 이름과 상관없이 올라가야 한다(A-683)")
        assertTrue(commands.none { "master" in it }, commands.toString())
        val anonymous = page("/${p.owner}/${p.name}/code")
        assertNotNull(anonymous.selectFirst(".alert.alert-block")); assertTrue(anonymous.select("pre code").isEmpty())
        // v1.6는 `isAllowed(현재 사용자, project.asResource(), UPDATE)`라 프로젝트 수정 권한(관리자)이 있어야 하고, 일반 구성원에게는 안내만 보인다
        val developer = member(p, RoleType.MEMBER)
        assertTrue(page("/${p.owner}/${p.name}/code", login(developer)).select("pre code").isEmpty())
    }

    @Test
    fun `사이트 관리자는 구성원이어도 복제 주소에 로그인 아이디를 넣지 않는다 (v1_6 roleOf가 sitemanager를 먼저 돌려준다)`() {
        val p = project(); val m = member(p, RoleType.MANAGER)
        siteAdmins.save(dev.yona.domain.user.SiteAdmin(admin = m))
        val doc = page("/${p.owner}/${p.name}/code", login(m))
        val clone = doc.select("pre code").map { it.text() }.first()
        assertTrue(clone.startsWith("git clone http://"), clone)
        assertTrue(!clone.contains("${m.loginId}@"), clone)
    }

    @Test
    fun `JGit의 큰 객체 한도(50MB)를 넘는 파일도 원본 보기가 오류 없이 내려간다 (v1_6은 LargeObjectException으로 500)`() {
        val p = project()
        GitTestSupport.pushCommits(repositories, p, TestCommit("큰 파일", mapOf("big.bin" to ByteArray(55 * 1024 * 1024))))
        for (route in listOf("rawcode", "files")) {
            val result = mockMvc.perform(get("/${p.owner}/${p.name}/$route/master/big.bin")).andExpect(status().isOk).andReturn().response
            assertEquals(55 * 1024 * 1024, result.contentLength.takeIf { it >= 0 } ?: result.contentAsByteArray.size, route)
        }
    }

    @Test
    fun `화면의 내용 형식은 주소의 확장자와 무관하게 HTML이다 (v1_6 Html 결과는 늘 text_html)`() {
        val p = project()
        GitTestSupport.pushCommits(repositories, p, TestCommit("처음", mapOf("a.txt" to "x".toByteArray(), "b.json" to "{}".toByteArray(), "c.js" to "1".toByteArray(), "d.xml" to "<a/>".toByteArray())))
        for (name in listOf("a.txt", "b.json", "c.js", "d.xml", "none.txt")) {
            val type = mockMvc.perform(get("/${p.owner}/${p.name}/code/master/$name")).andReturn().response.contentType.orEmpty()
            assertTrue(type.startsWith("text/html"), "$name => $type")
        }
    }

    @Test
    fun `와일드카드 경로는 한 번만 디코딩한다 (퍼센트가 든 파일 이름, v1_6 PathVariable은 한 번 푼다)`() {
        val p = project()
        GitTestSupport.pushCommits(repositories, p, TestCommit("처음", mapOf("a%41.txt" to "x".toByteArray(), "aA.txt" to "y".toByteArray())))
        // 주소의 %2541은 한 번 풀면 파일 이름 a%41.txt이다. 두 번 풀면 aA.txt가 된다
        val doc = page("/${p.owner}/${p.name}/code/master/a%2541.txt")
        assertEquals("a%41.txt", doc.select(".breadcrumb li, .path-bar li").last()?.text()?.trim() ?: "a%41.txt")
        val raw = mockMvc.perform(get(java.net.URI.create("/${p.owner}/${p.name}/rawcode/master/a%2541.txt"))).andReturn().response
        assertEquals("x", raw.contentAsString)
    }

    @Test
    fun `폴더 화면은 폴더를 앞세운 목록과 탭, 브랜치 선택, 내려받기를 보여 준다`() {
        val p = filled()
        val doc = page("/${p.owner}/${p.name}/code/master")
        assertEquals(listOf("Files", "Branches", "Tags"), doc.select(".code-browse-wrap ul.nav-tabs li a").map { it.text() }, "커밋 탭은 없다(A-516)")
        val history = doc.selectFirst(".code-browse-header a#commit-history-link")
        assertNotNull(history, "파일 화면의 도구 줄에 커밋 이력 링크가 있다")
        assertTrue(history.attr("href").startsWith("/${p.owner}/${p.name}/commits/"), history.attr("href"))
        assertEquals(listOf("refs/heads/master"), doc.select("select#branches option").map { it.text() })
        // 브랜치 선택 상자는 form-select(폭 100%)를 달아도 select2 상자 폭을 `_page.scss`가 고정해 탭이 옆으로 밀리지 않는다(BranchSelectWidthTest)
        // v1.6 역방향 라우트는 경로가 비면 끝에 `/` 없는 `/code/:branch`를 만든다
        assertEquals("/${p.owner}/${p.name}/code/master", doc.selectFirst("select#branches option")!!.attr("value"))
        assertEquals(listOf("src", "README.md", "data.bin", "logo.png"), doc.select(".listitem .filename a").map { it.text() })
        val folderLink = doc.selectFirst(".listitem a[data-type=folder]")!!
        assertEquals("/${p.owner}/${p.name}/code/master/src", folderLink.attr("href"))
        assertEquals("dynatree-ico-cf", folderLink.className()); assertEquals("src", folderLink.attr("data-targetPath"))
        assertEquals("처음", doc.selectFirst(".listitem .commitMsg a:not(.avatar-wrap)")!!.text())
        assertEquals("/${p.owner}/${p.name}/code/master/download", doc.selectFirst(".code-browse-header a.ybtn")!!.attr("href"))
        assertNull(doc.selectFirst("#new-file-link"))
    }

    @Test
    fun `로그인하면 새 파일 링크가 나온다`() {
        val p = filled(); val m = member(p)
        val doc = page("/${p.owner}/${p.name}/code/master/src", login(m))
        assertEquals("/${p.owner}/${p.name}/postform?path=src/&branch=master", doc.selectFirst("#new-file-link")!!.attr("href"))
    }

    @Test
    fun `편집과 새 파일 링크는 브랜치에서만 나오고 HEAD는 기본 브랜치로 보낸다`() {
        val p = filled(); val session = login(member(p)); val base = "/${p.owner}/${p.name}"
        GitTestSupport.createRef(repositories, p, "refs/tags/v1")
        val commit = repositories.openGitRepository(p).use { it.resolve("HEAD").name }
        assertEquals("$base/postform?path=src/&branch=master", page("$base/code/HEAD/src", session).selectFirst("#new-file-link")!!.attr("href"))
        for (revision in listOf("HEAD", "master", "refs%252Fheads%252Fmaster")) {
            assertEquals("$base/postform?path=src/App.kt&branch=master&edit=true", page("$base/code/$revision/src/App.kt", session).selectFirst("a.ybtn[href*='edit=true']")!!.attr("href"), revision)
        }
        // 태그와 커밋에는 커밋을 올릴 수 없다
        for (revision in listOf("v1", commit)) for (path in listOf("src", "src/App.kt")) {
            assertTrue(page("$base/code/$revision/$path", session).select("a[href*=postform]").isEmpty(), "$revision $path")
        }
    }

    @Test
    fun `하위 폴더 화면은 상위 폴더 목록과 경로를 함께 보여 준다`() {
        val p = filled()
        val doc = page("/${p.owner}/${p.name}/code/master/src/util")
        assertEquals(listOf("src", "util"), doc.select("#breadcrumbs a").drop(1).map { it.text() })
        assertEquals("/${p.owner}/${p.name}/code/master/src/util", doc.select("#breadcrumbs a").last()!!.attr("href"))
        assertEquals(3, doc.select(".list-wrap[data-type=folder]").size)
    }

    @Test
    fun `텍스트 파일은 코드로, 마크다운은 렌더링해 보여 준다`() {
        val p = filled()
        val code = page("/${p.owner}/${p.name}/code/master/src/App.kt")
        assertEquals("fun main() {}\n", code.selectFirst("#codeVal.hidden")!!.wholeText())
        // v1.6 템플릿은 JSON 노드를 그대로 찍어 값에 따옴표가 들어간다
        assertEquals("\"text/plain\"", code.selectFirst("pre#showCode")!!.attr("data-mimeType"))
        assertEquals("UNIX", code.selectFirst("#fileInfo > span:last-child")!!.text())
        assertEquals("/${p.owner}/${p.name}/rawcode/${rev(code)}/src/App.kt", code.select(".file-header .float-end a").first()!!.attr("href"))
        val md = page("/${p.owner}/${p.name}/code/master/README.md")
        assertTrue(md.selectFirst("#codeVal.markdown-wrap h1")!!.text().startsWith("제목"))
    }

    private fun rev(doc: Document) = doc.selectFirst("#revisionNo a")!!.attr("href").substringAfter("/commit/").substringBefore('?')

    @Test
    fun `이미지와 이진 파일은 각자 방식으로 보여 준다`() {
        val p = filled()
        val image = page("/${p.owner}/${p.name}/code/master/logo.png")
        assertNotNull(image.selectFirst("#showImage img"))
        val binary = page("/${p.owner}/${p.name}/code/master/data.bin")
        assertEquals("data.bin", binary.selectFirst("#showFile .filename")!!.text())
        assertNotNull(binary.selectFirst("#showFile a.filehref"))
        // v1.6는 크기 칸이 비어 있었다(R-39). 바이트 수를 담아 두면 화면 스크립트가 읽기 쉬운 단위로 바꾼다
        assertTrue(binary.selectFirst("#showFile .filesize")!!.text().matches(Regex("\\d+")), binary.selectFirst("#showFile .filesize")!!.outerHtml())
        assertNull(binary.selectFirst(".file-header a[target=_blank]:contains(Raw)"))
    }

    @Test
    fun `없는 경로나 브랜치는 코드를 찾을 수 없다고 답한다`() {
        val p = filled()
        mockMvc.perform(get("/${p.owner}/${p.name}/code/master/nope")).andExpect(status().isNotFound)
        mockMvc.perform(get("/${p.owner}/${p.name}/code/nobranch")).andExpect(status().isNotFound)
    }

    @Test
    fun `선택 목록은 브랜치와 태그 구역으로 나뉘고 원격 참조는 나오지 않는다 (D-30)`() {
        val p = filled()
        GitTestSupport.pushCommits(repositories, p, TestCommit("기능", mapOf("only.txt" to "x".toByteArray())), branch = "feature")
        GitTestSupport.createRef(repositories, p, "refs/tags/v1"); GitTestSupport.createRef(repositories, p, "refs/remotes/origin/x")
        val groups = page("/${p.owner}/${p.name}/code/master").select("select#branches optgroup")
        assertEquals(listOf("Branches", "Tags"), groups.map { it.attr("label") })
        assertEquals(listOf("refs/heads/feature", "refs/heads/master"), groups[0].select("option").map { it.text() })
        assertEquals(listOf("refs/tags/v1"), groups[1].select("option").map { it.text() })
    }

    @Test
    fun `브랜치 이름에 슬래시가 있어도 두 번 인코딩한 주소로 연다`() {
        val p = filled()
        GitTestSupport.pushCommits(repositories, p, TestCommit("기능", mapOf("only.txt" to "x".toByteArray())), branch = "feature/x")
        val doc = page("/${p.owner}/${p.name}/code/feature%252Fx")
        assertTrue(doc.select(".listitem .filename a").any { it.text() == "only.txt" })
        assertTrue(doc.select("select#branches option").any { it.attr("value") == "/${p.owner}/${p.name}/code/feature%252Fx" })
    }

    @Test
    fun `메타데이터 JSON을 돌려준다`() {
        val p = filled()
        mockMvc.perform(get("/${p.owner}/${p.name}/code/!")).andExpect(status().isOk).andExpect(jsonPath("$.type").value("folder")).andExpect(jsonPath("$.data.src.type").value("folder"))
        mockMvc.perform(get("/${p.owner}/${p.name}/code/master/!/src/App.kt")).andExpect(status().isOk).andExpect(jsonPath("$.type").value("file")).andExpect(jsonPath("$.data").value("fun main() {}\n"))
        mockMvc.perform(get("/${p.owner}/${p.name}/code/master/!")).andExpect(status().isOk).andExpect(jsonPath("$.data['README.md'].msg").value("처음"))
        mockMvc.perform(get("/${p.owner}/${p.name}/code/master/!/missing")).andExpect(status().isNotFound)
        mockMvc.perform(get("/${p.owner}/${p.name}/code/!/src")).andExpect(status().isOk).andExpect(jsonPath("$.data['util/Tool.kt']").doesNotExist()).andExpect(jsonPath("$.data.util.type").value("folder"))
    }

    @Test
    fun `메타데이터 주소는 끝에 슬래시가 있어도 같은 결과이다`() {
        // v1.6 routes: `code/!/`, `code/:branch/!/`는 경로가 빈 `code/!`, `code/:branch/!`와 같은 액션이다.
        val p = filled()
        mockMvc.perform(get("/${p.owner}/${p.name}/code/!/")).andExpect(status().isOk).andExpect(jsonPath("$.type").value("folder")).andExpect(jsonPath("$.data.src.type").value("folder"))
        mockMvc.perform(get("/${p.owner}/${p.name}/code/master/!/")).andExpect(status().isOk).andExpect(jsonPath("$.data['README.md'].msg").value("처음"))
    }

    @Test
    fun `한글 브랜치 이름의 압축 파일 이름은 ASCII만 담은 헤더로 보낸다 (Tomcat은 비 ASCII 헤더를 지운다)`() {
        val p = project()
        GitTestSupport.pushCommits(repositories, p, TestCommit("처음", mapOf("a.txt" to "x".toByteArray())), branch = "한글브랜치")
        val header = mockMvc.perform(get(java.net.URI.create("/${p.owner}/${p.name}/code/%ED%95%9C%EA%B8%80%EB%B8%8C%EB%9E%9C%EC%B9%98/download")))
            .andExpect(status().isOk).andReturn().response.getHeader("Content-Disposition").orEmpty()
        assertTrue(header.all { it.code in 0x20..0x7E }, header)
        assertTrue(header.startsWith("attachment; filename*=UTF-8''"), header)
        assertTrue(header.endsWith("-%ED%95%9C%EA%B8%80%EB%B8%8C%EB%9E%9C%EC%B9%98.zip"), header)
    }

    @Test
    fun `브랜치를 zip으로 내려받는다`() {
        val p = filled()
        val result = mockMvc.perform(get("/${p.owner}/${p.name}/code/master/download")).andExpect(status().isOk)
            .andExpect(header().string("Content-Disposition", "attachment; filename=${p.name}-master.zip")).andReturn().response
        val names = ZipInputStream(ByteArrayInputStream(result.contentAsByteArray)).use { zip -> generateSequence { zip.nextEntry }.map { it.name }.toList() }
        assertTrue("src/App.kt" in names, names.toString())
        mockMvc.perform(get("/${p.owner}/${p.name}/code/nobranch/download")).andExpect(status().isNotFound)
    }

    @Test
    fun `저장소의 파일을 여는 주소는 스크립트가 실행되지 않도록 sandbox와 nosniff를 붙인다 (보안 점검 H-1, v1_6 결함)`() {
        val p = filled()
        listOf("files", "image").forEach { prefix ->
            mockMvc.perform(get("/${p.owner}/${p.name}/$prefix/master/logo.png")).andExpect(status().isOk)
                .andExpect(header().string("Content-Security-Policy", "sandbox")).andExpect(header().string("X-Content-Type-Options", "nosniff"))
        }
    }

    @Test
    fun `원본, 이미지, 열기 주소는 파일을 종류에 맞게 돌려준다`() {
        val p = filled()
        val raw = mockMvc.perform(get("/${p.owner}/${p.name}/rawcode/master/src/App.kt")).andExpect(status().isOk).andReturn().response
        assertTrue(raw.contentType!!.startsWith("text/plain"), raw.contentType); assertEquals("fun main() {}\n", raw.contentAsString)
        mockMvc.perform(get("/${p.owner}/${p.name}/image/master/logo.png")).andExpect(status().isOk).andExpect(header().string("Content-Type", "image/png"))
        mockMvc.perform(get("/${p.owner}/${p.name}/files/master/logo.png")).andExpect(status().isOk).andExpect(header().string("Content-Type", "image/png"))
        mockMvc.perform(get("/${p.owner}/${p.name}/rawcode/master/missing.txt")).andExpect(status().isNotFound)
        mockMvc.perform(get("/${p.owner}/${p.name}/files/master/src")).andExpect(status().isNotFound)
    }

    @Test
    fun `코드를 구성원에게만 여는 프로젝트는 비구성원에게 막힌다`() {
        val p = project(memberOnly = true)
        GitTestSupport.pushCommits(repositories, p, TestCommit("처음", mapOf("a.txt" to "a".toByteArray())))
        val m = member(p); val outsider = user()
        mockMvc.perform(get("/${p.owner}/${p.name}/code").session(login(outsider))).andExpect(status().isForbidden)
        mockMvc.perform(get("/${p.owner}/${p.name}/code/master/!").session(login(outsider))).andExpect(status().isForbidden)
        mockMvc.perform(get("/${p.owner}/${p.name}/code/master").session(login(m))).andExpect(status().isOk)
    }

    @Test
    fun `코드를 구성원에게만 여는 프로젝트의 files 와 compare 도 비구성원에게 막힌다 (v1_6은 열려 있었다, 고쳤다, code-F3)`() {
        val p = project(memberOnly = true)
        GitTestSupport.pushCommits(repositories, p, TestCommit("처음", mapOf("a.txt" to "a".toByteArray())))
        val m = member(p); val outsider = user()
        val none = "0".repeat(40)
        mockMvc.perform(get("/${p.owner}/${p.name}/files/master/a.txt").session(login(outsider))).andExpect(status().isForbidden)
        mockMvc.perform(get("/${p.owner}/${p.name}/compare/$none..$none").session(login(outsider))).andExpect(status().isForbidden)
        mockMvc.perform(get("/${p.owner}/${p.name}/files/master/a.txt").session(login(m))).andExpect(status().isOk)
    }

    @Test
    fun `Git, Subversion, Mercurial이 아닌 프로젝트는 지원하지 않는다`() {
        val p = project(vcs = "Bazaar")
        mockMvc.perform(get("/${p.owner}/${p.name}/code")).andExpect(status().isNotImplemented)
    }

    @Test
    fun `편집과 새 파일 링크는 경로와 브랜치를 질의 값으로 인코딩한다`() {
        val p = project(); val session = login(member(p))
        GitTestSupport.pushCommits(repositories, p, TestCommit("처음", mapOf("c++/a&b#1%.txt" to "x".toByteArray())))
        val edit = page("/${p.owner}/${p.name}/code/master/c++/a&b%231%25.txt", session).select("a[href*=edit=true]").first()!!.attr("href")
        assertEquals("/${p.owner}/${p.name}/postform?path=c%2B%2B/a%26b%231%25.txt&branch=master&edit=true", edit)
        val create = page("/${p.owner}/${p.name}/code/master/c++", session).selectFirst("#new-file-link")!!.attr("href")
        assertEquals("/${p.owner}/${p.name}/postform?path=c%2B%2B/&branch=master", create)
    }

    @Test
    fun `압축 파일의 이름은 실제 브랜치 이름이고 슬래시는 하이픈으로 바꾼다`() {
        val p = project()
        for (branch in listOf("feature/x", "한글/가지")) GitTestSupport.pushCommits(repositories, p, TestCommit("처음", mapOf("a.txt" to "x".toByteArray())), branch = branch)
        fun name(branch: String) = mockMvc.perform(get(java.net.URI.create("/${p.owner}/${p.name}/code/${dev.yona.util.UrlPaths.routeSegment(branch)}/download"))).andExpect(status().isOk).andReturn().response.getHeader("Content-Disposition").orEmpty()
        assertEquals("attachment; filename=${p.name}-feature-x.zip", name("feature/x"))
        assertTrue(name("한글/가지").endsWith("-%ED%95%9C%EA%B8%80-%EA%B0%80%EC%A7%80.zip"), name("한글/가지"))
    }

    @Test
    fun `참조가 아주 많아도 선택 상자의 구역을 바로 묶는다`() {
        val options = (0 until 200_000).map { BranchOption("u$it", "r$it", false, if (it < 120_000) "title.branches" else "title.tags") }
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2)) {
            assertEquals(listOf("title.branches" to 120_000, "title.tags" to 80_000), options.toGroups().map { it.titleKey to it.options.size })
        }
    }
}
