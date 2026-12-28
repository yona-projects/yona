package dev.yona.web.api

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.OrganizationUser
import dev.yona.domain.project.OrganizationUserRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/** 사이트가 프로젝트 목록을 숨기면(`yona.hide-project-listing`) 외부 REST의 목록과 검색도 공개 프로젝트를 구성원에게만 보인다. 웹의 목록과 검색(R-50-4)과 같은 규칙이다. */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.hide-project-listing=true"])
class ExternalApiHiddenListingTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var apiTokens: dev.yona.domain.apitoken.ApiTokenRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var organizationUsers: OrganizationUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var pullRequests: PullRequestRepository

    private var sequence = 0

    private fun newUser(): Pair<User, String> {
        val n = ++sequence
        val user = users.save(User(loginId = "ahl$n", name = "ahl$n", email = "ahl$n@example.com", state = UserState.ACTIVE))
        dev.yona.support.ApiTokenSupport.grant(apiTokens, user, "ahlt$n")
        return user to "ahlt$n"
    }

    private fun call(path: String, token: String) = mockMvc.perform(get(path).header("Authorization", "token $token")).andExpect(status().isOk)

    @Test
    fun `소유자의 프로젝트 목록과 풀 리퀘스트 검색은 공개 프로젝트를 구성원과 조직 구성원에게만 보인다`() {
        val organization = organizations.save(Organization(name = "ahlorg", descr = "", created = Date()))
        val (member, memberToken) = newUser(); val (colleague, colleagueToken) = newUser(); val (_, outsiderToken) = newUser(); val (admin, adminToken) = newUser()
        val project = projects.save(Project(owner = "ahlorg", name = "ahlp", vcs = "GIT", projectScope = ProjectScope.PUBLIC, organization = organization, createdDate = Date()))
        projectUsers.save(ProjectUser(user = member, project = project, role = roles.findById(RoleType.MEMBER.id).get()))
        organizationUsers.save(OrganizationUser(user = colleague, organization = organization, role = roles.findById(RoleType.ORG_MEMBER.id).get()))
        organizationUsers.save(OrganizationUser(user = admin, organization = organization, role = roles.findById(RoleType.ORG_ADMIN.id).get()))
        pullRequests.save(PullRequest(title = "ahlneedle", body = "본문", toProject = project, fromProject = project, toBranch = "refs/heads/master", fromBranch = "refs/heads/f", contributor = member, created = Date(), updated = Date(), state = State.OPEN, number = 1))
        for ((token, count) in listOf(memberToken to 1, colleagueToken to 1, adminToken to 1, outsiderToken to 0)) {
            call("/-_-api/v1/owners/ahlorg/projects", token).andExpect(jsonPath("$.projects.length()").value(count))
            call("/-_-api/v1/search/pullrequests?keyword=ahlneedle", token).andExpect(jsonPath("$.totalCount").value(count))
        }
        // 이름을 아는 프로젝트는 그대로 읽을 수 있다
        call("/-_-api/v1/owners/ahlorg/projects/ahlp", outsiderToken).andExpect(jsonPath("$.name").value("ahlp"))
    }
}
