package dev.yona.web.project

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.YonaAuthentication
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 비공개 프로젝트를 공개로 포크했을 때 원본의 이름이 원본을 읽을 수 있는 사람에게만 보이는지 검증한다. */
@AutoConfigureMockMvc
@Transactional
class ForkOriginVisibilityTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var apiTokens: dev.yona.domain.apitoken.ApiTokenService

    private fun user(id: String) = users.save(User(loginId = id, name = id, email = "$id@example.com", state = UserState.ACTIVE, createdDate = Date()))

    private fun session(user: User) = MockHttpSession().also { it.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, SecurityContextImpl(YonaAuthentication.of(user))) }

    private fun project(owner: String, name: String, scope: ProjectScope, original: Project? = null, organization: Organization? = null) =
        projects.save(Project(owner = owner, name = name, vcs = "GIT", projectScope = scope, originalProject = original, organization = organization, createdDate = Date())).also {
            menuSettings.save(ProjectMenuSetting(project = it, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        }

    @Test
    fun `읽을 수 없는 원본의 이름은 검색과 머리말과 목록과 조직과 사용자 화면과 REST에 나오지 않는다`() {
        val member = user("fovmember"); val stranger = user("fovstranger"); val owner = user("fovowner")
        val organization = organizations.save(Organization(name = "fovorg", descr = "d", created = Date()))
        val original = project("fovcorp", "secret-plan", ProjectScope.PRIVATE)
        projectUsers.save(ProjectUser(user = member, project = original, role = roles.findById(RoleType.MEMBER.id).get()))
        val fork = project("fovowner", "fovfork", ProjectScope.PUBLIC, original)
        projectUsers.save(ProjectUser(user = owner, project = fork, role = roles.findById(RoleType.MANAGER.id).get()))
        val inOrganization = project("fovorg", "fovforkorg", ProjectScope.PUBLIC, original, organization)

        fun body(path: String, viewer: User?) = mockMvc.perform(get(path).apply { viewer?.let { session(session(it)) } }).andExpect(status().isOk).andReturn().response.contentAsString
        for (path in listOf("/search?keyword=fovfork&searchType=project", "/${fork.owner}/${fork.name}/issues", "/projects?query=fovfork", "/organizations/fovorg", "/fovowner?daysAgo=1&selected=projects")) {
            assertTrue("secret-plan" in body(path, member), "$path: 읽을 수 있는 사람에게는 보인다")
            assertFalse("secret-plan" in body(path, stranger), "$path: 읽을 수 없는 사람에게 원본의 이름이 보인다")
        }

        fun api(path: String, viewer: User): String {
            val token = (apiTokens.create(viewer, "t", setOf("repo"), null) as dev.yona.domain.apitoken.TokenCreation.Created).value
            return mockMvc.perform(get(path).header("Authorization", "Bearer $token")).andExpect(status().isOk).andReturn().response.contentAsString
        }
        for (path in listOf("/-_-api/v1/owners/fovowner/projects/fovfork", "/-_-api/v1/owners/fovowner/projects", "/-_-api/v1/search?keyword=fovfork&searchType=project")) {
            assertTrue("secret-plan" in api(path, member), "$path: 읽을 수 있는 사람에게는 보인다")
            assertFalse("secret-plan" in api(path, stranger), "$path: 읽을 수 없는 사람에게 원본의 이름이 보인다")
        }
        assertTrue(inOrganization.id != null)
    }
}
