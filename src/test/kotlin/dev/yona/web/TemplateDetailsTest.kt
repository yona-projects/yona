package dev.yona.web

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.repository.RepositoryService
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.GitTestSupport
import dev.yona.support.GitTestSupport.TestCommit
import dev.yona.support.ruleset
import jakarta.persistence.EntityManager
import java.io.File
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 토큰, 프로젝트 만들기, 풀 리퀘스트, 사용자 관리 화면이 제출한 값을 되돌려 주고 바른 마크업과 문구를 만드는지 확인한다. */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-template-details", "yona.project-default-scope=private", "yona.project-default-menus=code, issue"])
class TemplateDetailsTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var entityManager: EntityManager

    private var sequence = 0

    @AfterEach
    fun clean() { File("build/tmp/it-template-details").deleteRecursively() }

    private fun <T : Any> save(entity: T): T = entity.also { entityManager.persist(it); entityManager.flush() }

    private fun user(): User {
        val n = ++sequence; val salt = LegacyPasswordHasher.generateSalt()
        return save(User(loginId = "td$n", name = "td$n", email = "td$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User) = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }

    private fun project(member: User): Project {
        val n = ++sequence
        val project = save(Project(owner = "tdo$n", name = "tdp$n", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 9, lastPostingNumber = 9))
        save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        save(ProjectUser(user = member, project = project, role = roles.findById(RoleType.MANAGER.id).get()))
        return project
    }

    private fun base(project: Project) = "/${project.owner}/${project.name}"

    private fun page(path: String, session: MockHttpSession, language: String = "en"): Document =
        Jsoup.parse(mockMvc.perform(get(path).session(session).header("Accept-Language", language)).andReturn().response.contentAsString)

    private fun submit(path: String, session: MockHttpSession, vararg params: Pair<String, String>): Document {
        val response = mockMvc.perform(post(path).session(session).apply { params.forEach { (k, v) -> param(k, v) } }).andReturn().response
        assertEquals(400, response.status, path)
        return Jsoup.parse(response.contentAsString)
    }

    private fun checked(doc: Document, selector: String) = doc.select("$selector[checked]").eachAttr("value")

    @Test
    fun `토큰 만들기가 입력 오류로 다시 그려지면 이름과 범위와 만료를 되돌려 준다`() {
        val session = login(user())
        val wrongDate = submit("/user/token", session, "name" to "배포용", "scopes" to "repo", "scopes" to "read:org", "expiration" to "custom", "expiresDate" to "내일")
        assertEquals(listOf("배포용", "custom", "내일"), listOf(wrongDate.selectFirst("#token-name")!!.attr("value"), wrongDate.selectFirst("select[name=expiration] option[selected]")!!.attr("value"), wrongDate.selectFirst("[name=expiresDate]")!!.attr("value")))
        assertEquals(setOf("repo", "read:org"), checked(wrongDate, "[name=scopes]").toSet())
        val noName = submit("/user/token", session, "name" to " ", "scopes" to "repo", "expiration" to "90")
        assertEquals("90", noName.selectFirst("select[name=expiration] option[selected]")!!.attr("value")); assertEquals(listOf("repo"), checked(noName, "[name=scopes]"))
        val fresh = page("/user/editform/token/new", session)
        assertEquals("30", fresh.selectFirst("select[name=expiration] option[selected]")!!.attr("value")); assertEquals(emptyList(), checked(fresh, "[name=scopes]"))
    }

    @Test
    fun `토큰 편집이 입력 오류로 다시 그려지면 고른 범위를 되돌려 준다`() {
        val session = login(user())
        mockMvc.perform(post("/user/token").session(session).param("name", "하나").param("scopes", "repo").param("expiration", "30"))
        val id = page("/user/editform/token", session).selectFirst("a[href^=/user/editform/token/]:not(#token-new)")!!.attr("href").substringAfterLast('/')
        assertEquals(listOf("read:org"), checked(submit("/user/token/$id", session, "name" to " ", "scopes" to "read:org"), "[name=scopes]"))
        val regenerate = submit("/user/token/$id/regenerate", session, "expiration" to "custom", "expiresDate" to "내일")
        assertEquals(listOf("하나", "내일"), listOf(regenerate.selectFirst("#token-name")!!.attr("value"), regenerate.selectFirst("[name=expiresDate]")!!.attr("value"))); assertEquals(listOf("repo"), checked(regenerate, "[name=scopes]"))
    }

    @Test
    fun `프로젝트 만들기와 가져오기를 다시 그리면 고른 메뉴와 공개 범위가 남고, 처음 열 때만 기본값을 쓴다`() {
        val me = user(); val session = login(me)
        for ((form, action) in listOf("/projectform" to "/projects", "/_import" to "/_import")) {
            assertEquals(listOf("PRIVATE"), checked(page(form, session), "[name=projectScope]"), form)
            val again = submit(action, session, "owner" to me.loginId!!, "name" to "bad name!", "projectScope" to "PUBLIC", "vcs" to "GIT", "url" to "https://example.com/a.git", "wiki" to "true")
            assertEquals(listOf("PUBLIC"), checked(again, "[name=projectScope]"), action)
            assertEquals(listOf("menuSettingWiki"), again.select("input[id^=menuSetting][checked]").eachAttr("id"), action)
        }
        assertEquals(listOf("menuSettingCode", "menuSettingIssue"), page("/projectform", session).select("input[id^=menuSetting][checked]").eachAttr("id"))
    }

    @Test
    fun `기본 병합 방식이 리베이스이면 커밋 제목과 본문 입력란을 처음부터 숨기고, 선택 상자 조각은 한 번만 넣는다`() {
        val me = user(); val session = login(me); val project = project(me); repositories.createRepository(project)
        GitTestSupport.pushCommits(repositories, project, TestCommit("기반", mapOf("a.txt" to "1\n".toByteArray())))
        repositories.openGitRepository(project).use { git -> org.eclipse.jgit.api.Git(git).branchCreate().setName("topic").call() }
        val pull = save(PullRequest(title = "요청", body = "본문", toProject = project, fromProject = project, toBranch = "refs/heads/master", fromBranch = "refs/heads/topic", contributor = me, state = dev.yona.domain.enumeration.State.OPEN, number = 1L, created = java.util.Date(), isMerging = false, isConflict = false))
        for ((method, hidden) in listOf("rebase" to true, "merge" to false)) {
            project.allowRebaseMerge = true; project.allowMergeCommit = true; project.defaultMergeMethod = method; entityManager.flush()
            val doc = page("${base(project)}/pullRequest/${pull.number}", session)
            assertEquals(hidden, "display:none" in doc.selectFirst("#merge-message-fields")!!.attr("style").replace(" ", ""), method)
            assertEquals(emptyMap(), doc.select("script[id]").eachAttr("id").groupingBy { it }.eachCount().filterValues { it > 1 }, "같은 id의 조각을 두 번 넣었다")
        }
    }

    @Test
    fun `README 탭은 마크다운 스크립트를 한 번만 싣는다`() {
        val me = user(); val project = project(me); repositories.createRepository(project)
        val sources = page(base(project), login(me)).select("script[src]").eachAttr("src"); assertEquals(1, sources.count { it.endsWith("/lib/marked.js") }, sources.toString())
        assertEquals(emptyMap(), sources.groupingBy { it }.eachCount().filterValues { it > 1 })
    }

    @Test
    fun `규칙 묶음 삭제는 확인을 묻는다`() {
        val me = user(); val project = project(me); val rules = save(ruleset(project)); val doc = page("${base(project)}/setting/rulesets/${rules.id}", login(me))
        assertTrue(doc.selectFirst("#rulesetDeleteForm")!!.attr("data-confirm").startsWith("Delete the ruleset ${rules.name}?"), doc.selectFirst("#rulesetDeleteForm")!!.outerHtml())
    }

    @Test
    fun `사용자 관리의 동작은 모두 단추이고 로그인 아이디를 화면의 id로 쓰지 않는다`() {
        val admin = user(); save(dev.yona.domain.user.SiteAdmin(admin = admin)); val doc = page("/sites/userList", login(admin))
        val actions = doc.select(".action-buttons > *"); assertTrue(actions.size >= 5); assertEquals(setOf("button:button"), actions.map { "${it.tagName()}:${it.attr("type")}" }.toSet())
        assertTrue(doc.select("[id=${admin.loginId}]").isEmpty()); assertEquals(admin.loginId, doc.select("[data-toggle=reset-password]").first { it.attr("data-login-id") == admin.loginId }.attr("data-login-id"))
        // 인라인 표현 뒤의 자리 표시 식은 문장 끝까지 지워지므로 문구를 따로 받아 잇는다
        val script = doc.select("script:not([src])").joinToString("\n") { it.data() }
        assertTrue("var resetFailed = \"Failed to reset the password.\";" in script && "\$yona.alert(resetFailed + \"<br>\" + \$yona.escapeHtml(reason));" in script, script.substringAfter("resetPasswordUrl = null").take(700))
    }

    @Test
    fun `웹훅 목록과 내 파일의 머리글은 요청한 언어로 나온다`() {
        val me = user(); val project = project(me); val session = login(me); val hook = save(dev.yona.domain.project.Webhook(project = project, payloadUrl = "https://example.com/hook", secret = "", createdAt = java.util.Date()))
        val heads = page("${base(project)}/webhooks", session, "ko-KR").select(".list-head strong").eachText(); assertFalse(heads.any { it in setOf("Type of message", "Include git push events") }, "${hook.id} $heads")
        assertEquals(listOf("미리보기", "파일명", "크기", "날짜", "위치"), page("/user/files", session, "ko-KR").select(".attachment-files-header > div:not(.header-download)").eachText())
    }

    @Test
    fun `응답에 템플릿을 고치는 사람을 위한 메모를 싣지 않는다`() {
        val session = login(user()); val note = Regex("<!--(?!\\[if)[^>]*[가-힣]")
        for (path in listOf("/search?keyword=a&searchType=auto", "/migration", "/projects")) {
            val body = mockMvc.perform(get(path).session(session)).andReturn().response.contentAsString; assertFalse(note.containsMatchIn(body), "$path ${note.find(body)?.value}")
        }
    }
}
