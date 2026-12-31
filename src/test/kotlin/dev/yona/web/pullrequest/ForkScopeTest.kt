package dev.yona.web.pullrequest

import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ProjectScope.PRIVATE
import dev.yona.domain.enumeration.ProjectScope.PROTECTED
import dev.yona.domain.enumeration.ProjectScope.PUBLIC
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Organization
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.repository.RepositoryService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.ApiTokenSupport
import dev.yona.support.GitTestSupport
import dev.yona.support.TeamTestSupport
import dev.yona.support.GitTestSupport.TestCommit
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
import kotlin.test.assertEquals

/** 포크가 원본보다 넓게 공개되지 않고 코드를 구성원에게만 여는 설정을 물려받는지 검증한다(I-08, `decisions.md` D-169). */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-fork-scope"])
class ForkScopeTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var tokens: ApiTokenRepository

    private lateinit var organization: Organization
    private lateinit var admin: User
    private lateinit var session: MockHttpSession
    private var sequence = 0

    /** 원본의 공개 범위와 받는 곳(조직이면 참)마다 고를 수 있는 것이다. */
    private val allowed = mapOf(
        (PUBLIC to true) to listOf(PUBLIC, PROTECTED, PRIVATE), (PUBLIC to false) to listOf(PUBLIC, PRIVATE),
        (PROTECTED to true) to listOf(PROTECTED, PRIVATE), (PROTECTED to false) to listOf(PRIVATE),
        (PRIVATE to true) to listOf(PRIVATE), (PRIVATE to false) to listOf(PRIVATE)
    )

    @BeforeEach
    fun prepare() {
        organization = given.organization(); admin = given.orgUser(organization, RoleType.ORG_ADMIN)
        session = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", admin.loginId!!).param("password", TeamTestSupport.PASSWORD)) }
        ApiTokenSupport.grant(tokens, admin, "forkscope${admin.id}")
    }

    @AfterEach
    fun clean() { File("build/tmp/it-fork-scope").deleteRecursively() }

    private fun original(scope: ProjectScope, membersOnly: Boolean = false): Project {
        val project = given.project(organization, scope = scope).also { it.isCodeAccessibleMemberOnly = membersOnly; projects.save(it); given.join(admin, it) }
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true)); repositories.createRepository(project)
        GitTestSupport.pushCommits(repositories, project, TestCommit("첫 커밋", mapOf("a.txt" to "a".toByteArray()))); return project
    }

    private fun owner(toOrganization: Boolean) = if (toOrganization) organization.name!! else admin.loginId!!

    @Test
    fun `포크 화면은 원본보다 넓지 않은 공개 범위만 보이고 가장 넓은 것이 골라져 있다`() {
        val shown = allowed.mapValues { (case, _) ->
            val project = original(case.first)
            val inputs = Jsoup.parse(mockMvc.perform(get("/${project.owner}/${project.name}/newFork?forkOwner=${owner(case.second)}").session(session)).andReturn().response.contentAsString).select("input[name=projectScope]")
            inputs.map { it.attr("value") } to inputs.filter { it.hasAttr("checked") }.map { it.attr("value") }
        }
        assertEquals(allowed.mapValues { (_, scopes) -> scopes.map { it.name } to listOf(scopes.first().name) }, shown)
    }

    @Test
    fun `화면을 거치지 않고 넓은 범위를 보내도 만들어지지 않는다`() {
        for ((case, scopes) in allowed) for (scope in ProjectScope.entries) {
            val project = original(case.first); val name = "f${++sequence}"; val path = "/${project.owner}/${project.name}"
            fun send(action: String) = mockMvc.perform(post("$path/$action").session(session).param("owner", owner(case.second)).param("name", name).param("projectScope", scope.name)).andReturn().response
            val expected = scope in scopes
            assertEquals(if (expected) 200 else 400, send("fork").status, "$case $scope")
            assertEquals(expected, "\"success\"" in send("clone").contentAsString, "$case $scope")
            assertEquals(if (expected) scope else null, projects.findByOwnerIgnoreCaseAndNameIgnoreCase(owner(case.second), name)?.projectScope, "$case $scope")
        }
    }

    @Test
    fun `REST도 원본보다 넓은 범위를 거절하고 고를 수 있는 값을 알리며 생략하면 원본을 따른다`() {
        fun fork(project: Project, body: String) = mockMvc.perform(post("/-_-api/v1/owners/${project.owner}/projects/${project.name}/forks").header("Authorization", "token forkscope${admin.id}").contentType("application/json").content(body)).andReturn().response
        val refused = fork(original(PRIVATE), """{"name":"r1","projectScope":"PUBLIC"}""")
        assertEquals(400 to """{"message":"projectScope must be one of PRIVATE, because a fork cannot be more visible than the original"}""", refused.status to refused.contentAsString)
        assertEquals(400, fork(original(PROTECTED), """{"name":"r2","owner":"${organization.name}","projectScope":"PUBLIC"}""").status)
        assertEquals(listOf(201, 201, 201), listOf(PRIVATE, PROTECTED, PUBLIC).map { fork(original(it), """{"name":"same$it"}""").status })
        assertEquals(listOf(PRIVATE, PRIVATE, PUBLIC), listOf(PRIVATE, PROTECTED, PUBLIC).map { projects.findByOwnerIgnoreCaseAndNameIgnoreCase(admin.loginId!!, "same$it")!!.projectScope })
    }

    @Test
    fun `공개 범위가 비어 있는 프로젝트는 비공개로만 포크한다 (I-164)`() {
        val project = original(PRIVATE).also { it.projectScope = null; projects.save(it) }
        val offered = Jsoup.parse(mockMvc.perform(get("/${project.owner}/${project.name}/newFork?forkOwner=${owner(true)}").session(session)).andReturn().response.contentAsString).select("input[name=projectScope]").map { it.attr("value") }
        assertEquals(listOf("PRIVATE"), offered)
        val made = mockMvc.perform(post("/-_-api/v1/owners/${project.owner}/projects/${project.name}/forks").header("Authorization", "token forkscope${admin.id}").contentType("application/json").content("""{"name":"blank"}""")).andReturn().response
        assertEquals(201, made.status); assertEquals(PRIVATE, projects.findByOwnerIgnoreCaseAndNameIgnoreCase(admin.loginId!!, "blank")!!.projectScope)
    }

    @Test
    fun `코드를 구성원에게만 여는 설정을 포크가 물려받아 공개로 포크해도 남에게 코드가 보이지 않는다`() {
        val visitor = given.user(); val visiting = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", visitor.loginId!!).param("password", TeamTestSupport.PASSWORD)) }
        val seen = listOf(true, false).map { closed ->
            val project = original(PUBLIC, closed); val name = "c$closed"
            mockMvc.perform(post("/${project.owner}/${project.name}/clone").session(session).param("owner", admin.loginId!!).param("name", name).param("projectScope", "PUBLIC"))
            fun code(session: MockHttpSession) = mockMvc.perform(get("/${admin.loginId}/$name/code/master").session(session)).andReturn().response.status
            Triple(projects.findByOwnerIgnoreCaseAndNameIgnoreCase(admin.loginId!!, name)!!.isCodeAccessibleMemberOnly == true, code(visiting), code(session))
        }
        assertEquals(listOf(Triple(true, 403, 200), Triple(false, 200, 200)), seen)
    }
}
