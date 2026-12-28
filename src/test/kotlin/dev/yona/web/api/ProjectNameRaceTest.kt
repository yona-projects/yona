package dev.yona.web.api

import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Organization
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectNameLocks
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.ApiTokenSupport
import dev.yona.support.CommittedRows
import java.io.File
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.DefaultTransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 이름이 비었는지 본 뒤 이름을 잠그기 전에 다른 요청이 같은 이름의 프로젝트를 만든 경우를 검증한다. 늦은 요청은 서버 오류가 아니라 이미 있는 이름으로 답해야 한다. 요청의 트랜잭션이 끝날 때의
 * 오류까지 보아야 하므로 시험에 트랜잭션을 걸지 않는다.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-name-race"])
class ProjectNameRaceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository
    @Autowired private lateinit var tokens: ApiTokenRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var transactions: PlatformTransactionManager
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var entityManagerFactory: jakarta.persistence.EntityManagerFactory
    @MockitoSpyBean private lateinit var nameLocks: ProjectNameLocks

    private lateinit var rows: CommittedRows
    private lateinit var user: User
    private lateinit var token: String

    @AfterEach
    fun clean() { File("build/tmp/it-name-race").deleteRecursively() }

    @Suppress("UNCHECKED_CAST")
    @BeforeEach
    fun prepare() {
        rows = CommittedRows(dataSource, entityManagerFactory)
        val id = "race${System.nanoTime()}"; val salt = LegacyPasswordHasher.generateSalt()
        user = users.save(User(loginId = id, name = id, email = "$id@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        token = "tk-$id"; ApiTokenSupport.grant(tokens, user, token)
        // 이름을 잠그는 순간 다른 요청이 먼저 끝난 것처럼 같은 이름의 프로젝트를 커밋한다
        fun take(owner: String, name: String) = TransactionTemplate(transactions, DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW)).executeWithoutResult {
            projects.save(Project(owner = owner, name = name, vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        }
        Mockito.doAnswer { call -> take(call.getArgument(0), call.getArgument(1)); call.callRealMethod() }.`when`(nameLocks).holdUntilCompletion(anyString(), anyString(), Mockito.nullable(Organization::class.java))
        Mockito.doAnswer { call ->
            call.getArgument<Pair<String, String>?>(1)?.let { (owner, name) -> take(owner, name) }
            call.callRealMethod()
        }.`when`(nameLocks).holdMoving(anyProject(), Mockito.nullable(Pair::class.java) as Pair<String, String>?, Mockito.nullable(Organization::class.java))
    }

    private fun anyProject(): Project = Mockito.any(Project::class.java) ?: Project()

    @AfterEach
    fun cleanUp() = rows.deleteNew()

    private fun send(builder: MockHttpServletRequestBuilder, body: String) = mockMvc.perform(builder.header("Authorization", "token $token").contentType(MediaType.APPLICATION_JSON).content(body))

    private fun countOf(name: String) = projects.findAll().count { it.owner == user.loginId && it.name == name }

    @Test
    fun `사이트 관리자의 만들기는 이미 있는 프로젝트를 담은 400이다`() {
        siteAdmins.save(SiteAdmin(admin = user))
        send(post("/-_-api/v1/owners/${user.loginId}/projects"), """{"projectName":"same"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.status").value(409)).andExpect(jsonPath("$.project.name").value("same"))
        assertEquals(1, countOf("same"))
    }

    @Test
    fun `내 프로젝트 만들기와 포크와 이름 바꾸기는 409이다`() {
        send(post("/-_-api/v1/user/projects"), """{"name":"same"}""").andExpect(status().isConflict).andExpect(jsonPath("$.message").isNotEmpty)
        assertEquals(1, countOf("same"))
        val original = projects.save(Project(owner = user.loginId, name = "original", vcs = "GIT", projectScope = ProjectScope.PUBLIC)); repositories.createRepository(original)
        projectUsers.save(ProjectUser(user = user, project = original, role = roles.findById(RoleType.MANAGER.id).get()))
        val path = "/-_-api/v1/owners/${user.loginId}/projects/original"
        send(post("$path/forks"), """{"name":"forked"}""").andExpect(status().isConflict).andExpect(jsonPath("$.message").isNotEmpty)
        assertEquals(1, countOf("forked"))
        send(patch(path), """{"name":"renamed"}""").andExpect(status().isConflict).andExpect(jsonPath("$.message").isNotEmpty)
        assertEquals(listOf(1, 1), listOf(countOf("renamed"), countOf("original")))
    }

    @Test
    fun `화면의 만들기는 입력한 값을 채운 폼으로 이름이 겹친다고 알린다`() {
        val session = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }
        val html = mockMvc.perform(post("/projects").session(session).param("owner", user.loginId!!).param("name", "same").param("overview", "적어 둔 설명").param("projectScope", "PUBLIC").param("vcs", "GIT"))
            .andExpect(status().isBadRequest).andReturn().response.contentAsString
        assertTrue("적어 둔 설명" in html)
        assertEquals(1, countOf("same"))
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun `읽은 뒤에 다른 요청이 저장소 종류를 바꾼 프로젝트를 고치거나 지우면 API는 409이고 화면은 400이며 그대로 남는다`() {
        val project = projects.save(Project(owner = user.loginId, name = "changed", vcs = "GIT", projectScope = ProjectScope.PUBLIC)); repositories.createRepository(project)
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(RoleType.MANAGER.id).get()))
        var next = "Subversion"
        Mockito.doAnswer { call ->
            TransactionTemplate(transactions, DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW)).executeWithoutResult { projects.findById(project.id!!).get().vcs = next }
            next = if (next == "GIT") "Subversion" else "GIT"
            call.callRealMethod()
        }.`when`(nameLocks).holdMoving(anyProject(), Mockito.nullable(Pair::class.java) as Pair<String, String>?, Mockito.nullable(Organization::class.java))
        val path = "/-_-api/v1/owners/${user.loginId}/projects/changed"
        send(patch(path), """{"name":"renamed"}""").andExpect(status().isConflict).andExpect(jsonPath("$.message").value("the project or its organization is being changed or was changed by another request"))
        val session = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }
        val html = mockMvc.perform(delete("/${user.loginId}/changed/delete").session(session)).andExpect(status().isBadRequest).andReturn().response.contentAsString
        assertTrue("Reload the page and try again" in html, html.take(500))
        assertEquals(listOf(1, 0), listOf(countOf("changed"), countOf("renamed")))
    }

    @Test
    fun `포크하는 사이 받는 조직의 이름이 바뀌었으면 API는 409이다`() {
        val original = projects.save(Project(owner = user.loginId, name = "source", vcs = "GIT", projectScope = ProjectScope.PUBLIC)); repositories.createRepository(original)
        projectUsers.save(ProjectUser(user = user, project = original, role = roles.findById(RoleType.MANAGER.id).get()))
        Mockito.doThrow(dev.yona.domain.project.ProjectChangedException("team", "forked")).`when`(nameLocks).holdUntilCompletion(anyString(), anyString(), Mockito.nullable(Organization::class.java))
        send(post("/-_-api/v1/owners/${user.loginId}/projects/source/forks"), """{"name":"forked"}""").andExpect(status().isConflict).andExpect(jsonPath("$.message").value("the project or its organization is being changed or was changed by another request"))
    }
}
