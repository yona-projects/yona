package dev.yona.web.code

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
import dev.yona.repository.hg.HgRepositories
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.HgTestSupport
import org.jsoup.Jsoup
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Mercurial 프로젝트의 기본 브랜치는 `default`로 고정이고 바꾸는 화면과 요청이 없음을 확인한다(선생님 지시 2026-12-12).
 */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-hg-default-branch"])
class HgDefaultBranchWebTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var hgRepositories: HgRepositories
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository

    private var sequence = 0
    private lateinit var project: Project
    private lateinit var dir: File
    private lateinit var manager: MockHttpSession

    @BeforeEach
    fun setUp() {
        assumeTrue(HgTestSupport.available, "hg가 설치되어 있어야 한다")
        val n = ++sequence
        project = projects.save(Project(owner = "hdo$n", name = "hdp$n", vcs = "Mercurial", projectScope = ProjectScope.PUBLIC))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(project)
        dir = hgRepositories.directoryOf(project.owner!!, project.name!!)
        HgTestSupport.commit(dir, "첫 커밋", mapOf("README.md" to "# 안녕\n"), "2026-11-01 10:00 +0900", "Alice <alice@example.com>")
        HgTestSupport.bookmark(dir, "main")
        HgTestSupport.bookmark(dir, "release")
        val user = newUser("hdm$n")
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(RoleType.MANAGER.id).get()))
        manager = login(user)
    }

    private fun newUser(loginId: String): User {
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = loginId, name = loginId, email = "$loginId@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    private fun base() = "/${project.owner}/${project.name}"

    private fun page(path: String) = Jsoup.parse(
        mockMvc.perform(get(java.net.URI.create(base() + path)).session(manager)).andExpect(status().isOk).andReturn().response.contentAsString
    )

    @Test
    fun `브랜치 화면은 default를 기본으로 보이고 기본 변경과 default 삭제 단추가 없다`() {
        val html = page("/branches")

        assertTrue(html.select("tr.head").text().startsWith("default"), html.select("tr.head").text())
        assertTrue(html.select("button[data-request-uri$=/setAsDefault]").isEmpty())
        assertTrue(html.select("a[data-request-method=delete], a[href$=/code/default/]").none { "/code/default/" in it.attr("data-request-uri") + it.attr("href") })
        assertTrue(html.text().contains("release"))
    }

    @Test
    fun `기본 브랜치를 바꾸는 요청은 400이다`() {
        mockMvc.perform(post("${base()}/code/release/setAsDefault").session(manager)).andExpect(status().isBadRequest)
        assertEquals("refs/heads/default", hgRepositories.defaultBranch(project.owner!!, project.name!!))
    }

    @Test
    fun `설정 화면에 기본 브랜치 항목이 없다`() {
        assertTrue(page("/settingform").select("select[name=defaultBranch]").isEmpty())
    }

    @Test
    fun `topic 브랜치는 목록에 보이고 삭제 단추가 없으며 편집 링크가 없다`() {
        HgTestSupport.commitTopic(dir, "feature", "topic 작업", mapOf("t.txt" to "1\n"))

        val row = page("/branches").select("tr").single { "topic/default/feature" in it.text() }
        assertTrue(row.select("a[data-request-method=delete]").isEmpty(), row.html())
        val view = page("/code/topic%2Fdefault%2Ffeature/t.txt")
        assertTrue(view.select("a[href*=postform]").isEmpty(), view.select("a[href*=postform]").outerHtml())
    }

    @Test
    fun `풀 리퀘스트 화면에서 topic은 보내는 브랜치로만 고를 수 있다`() {
        HgTestSupport.commitTopic(dir, "feature", "topic 작업", mapOf("t.txt" to "1\n"))

        val form = page("/newPullRequestForm")
        assertTrue(form.select("select[name=fromBranch] option").any { it.attr("value") == "refs/heads/topic/default/feature" }, form.select("select").outerHtml())
        assertTrue(form.select("select[name=toBranch] option").none { "topic/" in it.attr("value") }, form.select("select[name=toBranch]").outerHtml())
    }
}
