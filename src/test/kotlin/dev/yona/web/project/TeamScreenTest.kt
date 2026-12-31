package dev.yona.web.project

import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.enumeration.State
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.team.TeamPermission.ADMIN
import dev.yona.domain.team.TeamPermission.WRITE
import dev.yona.domain.user.User
import dev.yona.repository.RepositoryService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.ApiTokenSupport
import dev.yona.support.TeamTestSupport
import org.jsoup.Jsoup
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.annotation.Transactional
import java.io.File
import java.util.Date
import kotlin.test.assertEquals

/** 팀으로 들어온 사람에게 프로젝트의 화면과 외부 REST가 구성원에게처럼 보이는지 검증한다(`architecture/team-stage-2.md` 3절). */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-team-screen"])
class TeamScreenTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var tokens: ApiTokenRepository

    private lateinit var project: Project
    private lateinit var teamless: User
    private lateinit var registered: User
    private lateinit var writer: User
    private lateinit var admin: User
    private lateinit var everywhere: User

    @BeforeEach
    fun prepare() {
        val organization = given.organization(); project = given.project(organization)
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true)); repositories.createRepository(project)
        teamless = given.orgUser(organization); registered = given.orgUser(organization).also { given.join(it, project) }
        writer = given.teammate(organization, project, WRITE); admin = given.teammate(organization, project, ADMIN); everywhere = given.teammate(organization, all = WRITE)
        issues.save(Issue(project = project, number = 1, title = "남의 이슈", state = State.OPEN, authorId = registered.id, authorLoginId = registered.loginId, createdDate = Date(), updatedDate = Date()))
    }

    @AfterEach
    fun clean() { File("build/tmp/it-team-screen").deleteRecursively() }

    private fun login(user: User) = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", TeamTestSupport.PASSWORD)) }
    private fun open(user: User, path: String = "") = mockMvc.perform(get("/${project.owner}/${project.name}$path").session(login(user))).andReturn().response
    private fun has(user: User, path: String, selector: String) = Jsoup.parse(open(user, path).contentAsString).select(selector).isNotEmpty()
    private fun people() = listOf(teamless, registered, writer, admin, everywhere)

    @Test
    fun `비공개 프로젝트의 화면은 팀으로 들어온 사람에게 열리고 설정은 관리 팀에게만 열린다`() {
        assertEquals(listOf(403, 200, 200, 200, 200), people().map { open(it).status })
        assertEquals(listOf(403, 200, 200, 200, 200), people().map { open(it, "/issue/1").status })
        assertEquals(listOf(403, 403, 403, 200, 403), people().map { open(it, "/settingform").status })
    }

    @Test
    fun `팀으로 들어온 사람에게는 가입 신청과 탈퇴 단추가 없고 이슈를 한꺼번에 고칠 수 있다`() {
        assertEquals(listOf(true to false, false to false, false to false), listOf(registered, writer, everywhere).map { has(it, "", "#projectLeaveBtn") to has(it, "", ".enrollBtn") })
        assertEquals(listOf(true, true, true), listOf(registered, writer, everywhere).map { has(it, "/issues", "#mass-update-form") })
    }

    @Test
    fun `담당자 후보에 팀으로 들어온 사람이 나오고 구성원 목록에는 나오지 않는다`() {
        val token = "teamscreen${registered.id}"; ApiTokenSupport.grant(tokens, registered, token)
        fun loginIds(path: String) = mockMvc.perform(get("/-_-api/v1/owners/${project.owner}/projects/${project.name}/$path").header("Authorization", "token $token")).andReturn().response.contentAsString
            .let { body -> people().filter { "\"${it.loginId}\"" in body }.map { it.loginId }.toSet() }
        assertEquals(setOf(registered, writer, admin, everywhere).map { it.loginId }.toSet() to setOf(registered.loginId), loginIds("assignableusers") to loginIds("members"))
    }

    @Test
    fun `외부 REST로 비공개 프로젝트의 이슈를 읽고 남의 이슈를 닫는다`() {
        fun call(user: User): Pair<Int, Int> {
            val token = "teamrest${user.id}"; ApiTokenSupport.grant(tokens, user, token); val path = "/-_-api/v1/owners/${project.owner}/projects/${project.name}/issues/1"
            fun send(request: org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder) = mockMvc.perform(request.header("Authorization", "token $token")).andReturn().response.status
            return send(get(path)) to send(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(path).contentType("application/json").content("""{"state":"closed"}"""))
        }
        val expected = call(registered); assertEquals(200, expected.first)
        assertEquals(listOf(expected, expected), listOf(writer, everywhere).map(::call)); assertEquals(true, call(teamless).let { it.first >= 403 && it.second >= 403 })
    }

    @Autowired private lateinit var users: dev.yona.domain.user.UserRepository

    @Test
    fun `가입을 신청한 사람이 팀으로 들어오면 신청을 취소할 수 있고 새로 신청하는 단추는 없다 (I-210)`() {
        for (person in listOf(writer, registered)) { person.enrolledProjects.add(project); users.save(person) }
        assertEquals(listOf(true, false, false), listOf(writer, everywhere, registered).map { has(it, "", ".enrollBtn[href$=/cancel/enroll]") })
        assertEquals(listOf(false, false, false), listOf(writer, everywhere, registered).map { has(it, "", ".enrollBtn[href$=${project.name}/enroll]") })
    }
}
