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
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpSession
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * 프로젝트 설정의 위키 켜기와 끄기(로드맵 X-17, `decisions.md` D-61)를 검증한다. 끄면 메뉴, 화면, REST를 모두 막고 내용은 보존한다. 다시 켜면 그대로 돌아온다.
 * 새 프로젝트는 켜짐, 기존 프로젝트(컬럼 기본값)는 꺼짐이다.
 */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-wiki-toggle"])
class WikiToggleTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var apiTokenRepository: dev.yona.domain.apitoken.ApiTokenRepository

    @Autowired private lateinit var wikiService: dev.yona.domain.wiki.WikiService

    @AfterEach
    fun removeRepositories() { java.io.File("build/tmp/it-wiki-toggle").deleteRecursively() }

    private var sequence = 0
    private val stamp = System.nanoTime()

    private fun newProject(wiki: Boolean?): Project {
        val n = ++sequence
        val p = projects.save(Project(owner = "wto$n-$stamp", name = "wtp$n", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 0, lastPostingNumber = 0))
        menuSettings.save(ProjectMenuSetting(project = p, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true).also { if (wiki != null) it.wiki = wiki })
        return p
    }

    private fun setWiki(p: Project, on: Boolean) { menuSettings.save(menuSettings.findFirstByProjectId(p.id!!)!!.also { it.wiki = on }) }

    private fun member(p: Project): Pair<MockHttpSession, String> {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        val u = users.save(User(loginId = "wt$n-$stamp", name = "토글$n", email = "wt$n-$stamp@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        projectUsers.save(ProjectUser(user = u, project = p, role = roles.findById(RoleType.MEMBER.id).get()))
        dev.yona.support.ApiTokenSupport.grant(apiTokenRepository, u, "tk$n$stamp")
        val session = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", u.loginId!!).param("password", "1234")) }
        return session to "tk$n$stamp"
    }

    private fun base(p: Project) = "/${p.owner}/${p.name}/wiki"

    private fun api(p: Project, path: String = "pages") = "/-_-api/v1/owners/${p.owner}/projects/${p.name}/wiki/$path"

    private fun hasWikiTab(p: Project, session: MockHttpSession): Boolean =
        Jsoup.parse(mockMvc.perform(get("/${p.owner}/${p.name}").session(session)).andExpect(status().isOk).andReturn().response.contentAsString)
            .selectFirst("nav.shell-sidebar a.nav-link[href=${base(p)}]") != null

    @Test
    fun `위키가 켜진 프로젝트만 메뉴에 위키 탭이 있다`() {
        val on = newProject(true); val off = newProject(false)
        assertEquals(true, hasWikiTab(on, member(on).first))
        assertEquals(false, hasWikiTab(off, member(off).first))
    }

    @Test
    fun `기존 프로젝트처럼 값이 없으면 꺼짐이다`() {
        val p = newProject(null)
        assertEquals(false, menuSettings.findFirstByProjectId(p.id!!)!!.wiki)
        assertEquals(false, hasWikiTab(p, member(p).first))
    }

    /** 켜진 위키에 Home 페이지를 만들고 그 커밋 번호를 돌려준다. 꺼짐 검사가 빠지면 드러나도록 내용이 있는 위키로 확인한다. */
    private fun createHome(p: Project, session: MockHttpSession): String {
        mockMvc.perform(post(base(p)).session(session).param("title", "Home").param("content", "보존할 내용")).andExpect(status().isSeeOther)
        return wikiService.history(p, "Home", 0, 1).single().id
    }

    /** 다시 켠 위키에 Home이 그대로 있고 그 밖의 페이지는 만들어지지 않았는지 확인한다. */
    private fun assertHomeKept(p: Project) {
        setWiki(p, true)
        assertEquals("보존할 내용", wikiService.page(p, "Home")?.content?.trim())
        assertEquals(listOf("Home"), wikiService.pages(p).map { it.name })
        assertEquals(1, wikiService.history(p, "Home", 0, 10).size, "꺼져 있는 동안 커밋이 생겼다")
    }

    @Test
    fun `꺼진 위키는 화면을 모두 404로 막는다`() {
        val p = newProject(true); val (session, _) = member(p)
        val commit = createHome(p, session)
        val pages = listOf(base(p), "${base(p)}/Home", "${base(p)}/_new", "${base(p)}/Home/_edit", "${base(p)}/Home/_history", "${base(p)}/Home/_compare?commit=$commit")
        pages.forEach { mockMvc.perform(get(it).session(session)).andExpect(status().isOk) } // 켜져 있으면 모두 열린다

        setWiki(p, false)
        pages.forEach { mockMvc.perform(get(it).session(session)).andExpect(status().isNotFound) }
        mockMvc.perform(post(base(p)).session(session).param("title", "Other").param("content", "x")).andExpect(status().isNotFound)
        mockMvc.perform(post("${base(p)}/Home/_edit").session(session).param("title", "Home").param("content", "바뀐 내용")).andExpect(status().isNotFound)
        mockMvc.perform(multipart("${base(p)}/_upload").file(MockMultipartFile("file", "a.txt", "text/plain", "a".toByteArray())).session(session)).andExpect(status().isNotFound)
        mockMvc.perform(post("${base(p)}/Home/_delete").session(session)).andExpect(status().isNotFound)
        assertHomeKept(p)
    }

    @Test
    fun `꺼진 위키는 REST도 404로 막는다`() {
        val p = newProject(true); val (session, token) = member(p)
        val commit = createHome(p, session)
        fun call(builder: org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder) =
            mockMvc.perform(builder.header("Authorization", "token $token").contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON))
        val reads = listOf(api(p), api(p, "pages/Home"), api(p, "pages/Home/history"), api(p, "pages/Home/diff?commit=$commit"))
        reads.forEach { call(get(it)).andExpect(status().isOk) } // 켜져 있으면 모두 읽힌다

        setWiki(p, false)
        fun assertDisabled(result: ResultActions) = result.andExpect(status().isNotFound).andExpect(jsonPath("$.message").value("wiki is disabled"))
        reads.forEach { assertDisabled(call(get(it))) }
        assertDisabled(call(get(api(p, "files/a.txt"))))
        assertDisabled(call(post(api(p)).content("""{"title":"Other","content":"x"}""")))
        assertDisabled(call(patch(api(p, "pages/Home")).content("""{"content":"바뀐 내용"}""")))
        assertDisabled(call(delete(api(p, "pages/Home"))))
        assertDisabled(mockMvc.perform(multipart(api(p, "files")).file(MockMultipartFile("file", "a.txt", "text/plain", "a".toByteArray())).header("Authorization", "token $token").accept(MediaType.APPLICATION_JSON)))
        assertHomeKept(p)
    }

    @Test
    fun `끄면 내용은 보존하고 다시 켜면 그대로 돌아온다`() {
        val p = newProject(true); val (session, _) = member(p)
        mockMvc.perform(post(base(p)).session(session).param("title", "Home").param("content", "보존할 내용")).andExpect(status().isSeeOther)
        setWiki(p, false)
        mockMvc.perform(get("${base(p)}/Home").session(session)).andExpect(status().isNotFound)
        setWiki(p, true)
        val page = Jsoup.parse(mockMvc.perform(get("${base(p)}/Home").session(session)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertNotNull(page.selectFirst(".wiki-body"))
        assertEquals(true, page.selectFirst(".wiki-body")!!.text().contains("보존할 내용"))
    }
}
