package dev.yona.web.project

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
import org.junit.jupiter.api.AfterEach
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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Mercurial 저장소의 복구(`recover`)와 "지우고 다시 만들기"를 위험 구역 화면에서 확인한다(선생님 지시 2026-12-12, D-147). 중단된 쓰기는 남은 `journal`
 * 파일로, 만들다 만 저장소는 빈 `.hg` 폴더로 흉내 낸다.
 */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-hg-maintenance"])
class HgRepositoryMaintenanceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var hgRepositories: HgRepositories
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository

    private lateinit var project: Project
    private lateinit var dir: File
    private lateinit var manager: MockHttpSession

    @AfterEach
    fun clean() { File("build/tmp/it-hg-maintenance").deleteRecursively() }

    @BeforeEach
    fun setUp() {
        assumeTrue(HgTestSupport.available, "hg가 설치되어 있어야 한다")
        val n = "${System.nanoTime()}"
        project = newProject("Mercurial", n)
        dir = hgRepositories.directoryOf(project.owner!!, project.name!!)
        HgTestSupport.commit(dir, "첫 커밋", mapOf("a.txt" to "a\n"))
        manager = member(project, RoleType.MANAGER, "mgr$n")
    }

    private fun newProject(vcs: String, n: String): Project {
        val created = projects.save(Project(owner = "hgm$n", name = "p$n", vcs = vcs, projectScope = ProjectScope.PUBLIC))
        menuSettings.save(ProjectMenuSetting(project = created, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(created)
        return created
    }

    private fun member(target: Project, role: RoleType, loginId: String): MockHttpSession {
        val salt = LegacyPasswordHasher.generateSalt()
        val user = users.save(User(loginId = loginId, name = loginId, email = "$loginId@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        projectUsers.save(ProjectUser(user = user, project = target, role = roles.findById(role.id).get()))
        return MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", loginId).param("password", "1234")) }
    }

    private fun base(target: Project = project) = "/${target.owner}/${target.name}"

    private fun danger(target: Project = project) = Jsoup.parse(
        mockMvc.perform(get("${base(target)}/setting/danger").session(manager)).andExpect(status().isOk).andReturn().response.contentAsString
    )

    /** 요청을 마친 뒤 돌아가는 화면이 열리고 결과 안내가 하나 보이는지 확인한다. */
    private fun assertResult(outcome: String) {
        val page = Jsoup.parse(mockMvc.perform(get("${base()}/setting/danger?repository=$outcome").session(manager)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals(1, page.select("p[role=status]").size, outcome)
        assertFalse(page.select("p[role=status]").text().contains("??"), page.select("p[role=status]").text())
    }

    @Test
    fun `결과 화면은 복구, 실패, 다시 만들기마다 안내를 보인다`() {
        listOf("recovered", "notrecovered", "recreated").forEach(::assertResult)
    }

    private fun interrupt() = File(dir, ".hg/store/journal").writeText("")

    private fun recover(session: MockHttpSession = manager) = mockMvc.perform(post("${base()}/setting/repository/recover").session(session))

    private fun recreate(confirm: String, session: MockHttpSession = manager) =
        mockMvc.perform(post("${base()}/setting/repository/recreate").session(session).param("confirmName", confirm))

    private fun commitCount() = HgTestSupport.hg(dir, "log", "--template", "x").length

    @Test
    fun `정상인 저장소는 복구 단추가 꺼져 있고 다시 만들기 구역이 있다`() {
        val page = danger()

        assertTrue(page.select("#btnRecover").first()!!.hasAttr("disabled"))
        assertEquals("ok", page.select("#danger-recover").attr("data-state"))
        assertTrue(page.select("#danger-recreate").isNotEmpty())
    }

    @Test
    fun `중단된 쓰기가 남으면 화면이 알리고 복구하면 다시 쓸 수 있다`() {
        interrupt()
        assertEquals("interrupted", danger().select("#danger-recover").attr("data-state"))
        assertFalse(danger().select("#btnRecover").first()!!.hasAttr("disabled"))

        recover().andExpect(status().isSeeOther).andExpect(redirectedUrl("${base()}/setting/danger?repository=recovered"))

        assertFalse(File(dir, ".hg/store/journal").exists())
        HgTestSupport.commit(dir, "복구 뒤", mapOf("b.txt" to "b\n"))
        assertEquals(2, commitCount())
    }

    @Test
    fun `만들다 만 저장소는 열 수 없다고 알리고 다시 만들면 빈 저장소가 된다`() {
        File(dir, ".hg").deleteRecursively()
        File(dir, ".hg").mkdirs()
        assertEquals("broken", danger().select("#danger-recover").attr("data-state"))

        recreate("${project.owner}/${project.name}").andExpect(status().isSeeOther).andExpect(redirectedUrl("${base()}/setting/danger?repository=recreated"))

        assertEquals("ok", danger().select("#danger-recover").attr("data-state"))
        assertEquals(0, commitCount())
    }

    @Test
    fun `이름을 잘못 입력하면 저장소를 지우지 않는다`() {
        recreate("wrong/name").andExpect(status().isBadRequest)

        assertEquals(1, commitCount())
    }

    @Test
    fun `프로젝트 관리자가 아니면 복구도 다시 만들기도 할 수 없다`() {
        val other = member(project, RoleType.MEMBER, "mem${System.nanoTime()}")
        interrupt()

        recover(other).andExpect(status().isForbidden)
        recreate("${project.owner}/${project.name}", other).andExpect(status().isForbidden)

        assertTrue(File(dir, ".hg/store/journal").exists())
        assertTrue(File(dir, ".hg/store/00changelog.i").exists())
    }

    @Test
    fun `Git 프로젝트에는 두 구역이 없고 요청은 400이다`() {
        val git = newProject("GIT", "g${System.nanoTime()}")
        val session = member(git, RoleType.MANAGER, "gitmgr${System.nanoTime()}")

        val page = Jsoup.parse(mockMvc.perform(get("${base(git)}/setting/danger").session(session)).andReturn().response.contentAsString)
        assertTrue(page.select("#danger-recover, #danger-recreate").isEmpty())
        mockMvc.perform(post("${base(git)}/setting/repository/recover").session(session)).andExpect(status().isBadRequest)
        mockMvc.perform(post("${base(git)}/setting/repository/recreate").session(session).param("confirmName", "${git.owner}/${git.name}"))
            .andExpect(status().isBadRequest)
    }

    @Autowired private lateinit var postings: dev.yona.domain.board.PostingRepository

    @Test
    fun `저장소를 다시 만들면 README 글의 표시가 풀리고 본문은 남는다 (I-743)`() {
        val posting = postings.save(dev.yona.domain.board.Posting(project = project, number = 1, title = "README", body = "소개", numOfComments = 0, readme = true, createdDate = java.util.Date()))
        recreate("${project.owner}/${project.name}").andExpect(status().isSeeOther)
        assertEquals("소개" to false, postings.findById(posting.id!!).get().let { it.body to (it.readme == true) })
    }
}
