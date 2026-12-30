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
import dev.yona.domain.comment.IssueCommentRepository
import dev.yona.domain.team.TeamPermission.READ

/** 읽기 팀에게 비공개 프로젝트의 화면과 외부 REST가 어디까지 열리는지 검증한다(`architecture/team-stage-3.md` 2절). */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-team-read-screen"])
class TeamReadScreenTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var comments: IssueCommentRepository
    @Autowired private lateinit var tokens: ApiTokenRepository

    private lateinit var project: Project
    private lateinit var issue: Issue
    private lateinit var reader: User
    private lateinit var writer: User
    private lateinit var teamless: User

    @BeforeEach
    fun prepare() {
        val organization = given.organization(); project = given.project(organization)
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true)); repositories.createRepository(project)
        reader = given.teammate(organization, project, READ); writer = given.teammate(organization, project, WRITE); teamless = given.orgUser(organization)
        issue = given.issue(project, title = "남의이슈제목")
    }

    @AfterEach
    fun clean() { File("build/tmp/it-team-read-screen").deleteRecursively() }

    private val base get() = "/${project.owner}/${project.name}"
    private fun login(user: User) = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", TeamTestSupport.PASSWORD)) }
    private fun open(user: User, path: String) = mockMvc.perform(get(path).session(login(user))).andReturn().response
    private fun statuses(path: String) = listOf(reader, writer, teamless).map { open(it, base + path).status }

    @Test
    fun `읽기 팀에게 보는 화면은 열리고 고치는 화면은 열리지 않는다`() {
        for (path in listOf("", "/issues", "/issue/${issue.number}", "/issueform", "/posts", "/code", "/pullRequests", "/newFork")) assertEquals(listOf(200, 200, 403), statuses(path), path)
        for (path in listOf("/wiki/_new", "/newMilestoneForm")) assertEquals(listOf(403, 200, 403), statuses(path), path)
        assertEquals(listOf(403, 403, 403), statuses("/settingform"))
    }

    @Test
    fun `읽기 팀은 댓글을 쓰고 남의 이슈를 닫지 못하며 일괄 변경이 없고 가입 신청 단추가 있다`() {
        fun send(user: User, path: String) = mockMvc.perform(post("$base/issue/${issue.number}$path").session(login(user)).param("contents", "댓글 ${user.loginId}")).andReturn().response.status < 400
        assertEquals(listOf(true, true, false), listOf(reader, writer, teamless).map { send(it, "/comments") })
        assertEquals(setOf(reader.loginId, writer.loginId), comments.findAll().filter { it.issue?.id == issue.id }.map { it.authorLoginId }.toSet())
        fun has(user: User, path: String, selector: String) = Jsoup.parse(open(user, base + path).contentAsString).select(selector).isNotEmpty()
        assertEquals(listOf(false to true, true to false), listOf(reader, writer).map { has(it, "/issues", "#mass-update-form") to has(it, "", ".enrollBtn") })
        // 닫으면 열린 이슈의 목록이 비므로 마지막에 닫는다
        assertEquals(listOf(false, true, false), listOf(reader, writer, teamless).map { send(it, "/nextstate") })
    }

    @Test
    fun `읽기 팀은 비공개 프로젝트의 이슈를 검색하고 담당자 후보에 나온다`() {
        assertEquals(listOf(true, true, false), listOf(reader, writer, teamless).map { "$base/issue/${issue.number}" in open(it, "/search?keyword=남의이슈제목&searchType=issue").contentAsString })
        val token = "teamread${reader.id}"; ApiTokenSupport.grant(tokens, reader, token)
        val body = mockMvc.perform(get("/-_-api/v1/owners/${project.owner}/projects/${project.name}/assignableusers").header("Authorization", "token $token")).andReturn().response.contentAsString
        assertEquals(listOf(true, true, false), listOf(reader, writer, teamless).map { "\"${it.loginId}\"" in body })
    }
}
