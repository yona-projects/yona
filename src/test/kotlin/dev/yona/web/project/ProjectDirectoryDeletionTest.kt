package dev.yona.web.project

import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.DataDirectory
import dev.yona.repository.RepositoryService
import dev.yona.repository.WikiRepositories
import dev.yona.security.UserPasswordService
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.support.TransactionTemplate
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 프로젝트를 지우는 세 입구(프로젝트 화면, 사이트 관리, 외부 API)가 저장소, 위키, LFS 디렉터리를 커밋한 뒤에만 지우는지 검증한다. 먼저 지우면 커밋이 실패했을 때 프로젝트는 살아나고 저장소는
 * 되살릴 수 없다. 커밋의 성패를 보아야 하므로 시험을 트랜잭션으로 감싸지 않는다.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-project-dir-delete"])
class ProjectDirectoryDeletionTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var wikis: WikiRepositories
    @Autowired private lateinit var data: DataDirectory
    @Autowired private lateinit var tokens: ApiTokenRepository
    @Autowired private lateinit var transactions: TransactionTemplate

    private lateinit var owner: User
    private lateinit var siteAdmin: SiteAdmin
    private lateinit var session: MockHttpSession
    private var sequence = 0

    @BeforeEach
    fun setUp() {
        val credentials = UserPasswordService().newCredentials("1234")
        owner = users.save(User(loginId = "pdd", name = "pdd", email = "pdd@example.com", state = UserState.ACTIVE, passwordSalt = credentials.salt, password = credentials.hash))
        siteAdmin = siteAdmins.save(SiteAdmin(admin = owner))
        dev.yona.support.ApiTokenSupport.grant(tokens, owner, "project-dir-token")
        session = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", "pdd").param("password", "1234")) }
    }

    @AfterEach
    fun clear() {
        projects.findAll().filter { it.owner == "pdd" }.forEach { p -> projectUsers.deleteAll(projectUsers.findAll().filter { it.project?.id == p.id }); projects.delete(p) }
        siteAdmins.delete(siteAdmin)
        tokens.deleteAll(tokens.findAll().filter { it.user?.id == owner.id })
        users.delete(owner)
        File("build/tmp/it-project-dir-delete").deleteRecursively()
    }

    private fun project(): Project {
        val p = projects.save(Project(owner = "pdd", name = "p${++sequence}", vcs = "GIT", projectScope = ProjectScope.PRIVATE))
        projectUsers.save(ProjectUser(user = owner, project = p, role = roles.findById(RoleType.MANAGER.id).get()))
        repositories.createRepository(p); repositories.createWiki(p)
        assertTrue(directories(p).all { it.isDirectory }, "시험 준비")
        return p
    }

    private fun directories(p: Project) = listOf(File(data.root(), "repo/git/${p.owner}/${p.name}.git"), wikis.directoryOf(p.owner!!, p.name!!))

    /** 세 입구에서 [project]를 지우는 요청이다. */
    private val entrances: Map<String, (Project) -> Int> = mapOf(
        "프로젝트 화면" to { p -> mockMvc.perform(delete("/${p.owner}/${p.name}/delete").session(session)).andReturn().response.status },
        "사이트 관리" to { p -> mockMvc.perform(delete("/sites/project/delete/${p.id}").session(session)).andReturn().response.status },
        "외부 API" to { p -> mockMvc.perform(delete("/-_-api/v1/owners/${p.owner}/projects/${p.name}").header("Authorization", "token project-dir-token")).andReturn().response.status }
    )

    @Test
    fun `커밋하지 못하면 저장소와 위키가 그대로 남는다`() {
        for ((name, request) in entrances) {
            val p = project()
            transactions.executeWithoutResult { status -> assertTrue(request(p) in 200..303, name); status.setRollbackOnly() }
            assertNotNull(projects.findById(p.id!!).orElse(null), name)
            assertTrue(directories(p).all { it.isDirectory }, "$name: 프로젝트는 남았는데 저장소가 사라졌다")
        }
    }

    @Test
    fun `커밋하면 저장소와 위키를 지운다`() {
        for ((name, request) in entrances) {
            val p = project()
            assertTrue(request(p) in 200..303, name)
            assertNull(projects.findById(p.id!!).orElse(null), name)
            assertEquals(emptyList(), directories(p).filter { it.exists() }, name)
        }
    }
}
