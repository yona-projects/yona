package dev.yona.web.project

import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.project.PushedBranch
import dev.yona.domain.project.PushedBranchRepository
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.ApiTokenSupport
import dev.yona.support.GitTestSupport
import dev.yona.support.GitTestSupport.TestCommit
import java.io.File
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 공개 포크가 비공개 원본의 소유자와 이름, 링크를 원본을 읽을 수 없는 사람에게 알리지 않는지 화면과 REST에서 함께 본다. */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-hidden-original"])
class HiddenOriginalProjectTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var pushedBranches: PushedBranchRepository
    @Autowired private lateinit var tokens: ApiTokenRepository

    private val stamp = System.nanoTime().toString(36)
    private lateinit var original: Project
    private lateinit var fork: Project
    private lateinit var organizationFork: Project
    private lateinit var owner: User
    private lateinit var insider: User

    @AfterEach
    fun clean() { File("build/tmp/it-hidden-original").deleteRecursively() }

    private fun user(name: String): User {
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "$name$stamp", name = "$name$stamp", email = "$name$stamp@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User) = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }

    private fun join(user: User, project: Project, role: RoleType) { projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(role.id).get())) }

    private fun project(owner: String, name: String, scope: ProjectScope, original: Project? = null, organization: Organization? = null): Project {
        val p = projects.save(Project(owner = owner, name = name, vcs = "GIT", projectScope = scope, originalProject = original, organization = organization, createdDate = Date(), lastPushedDate = Date()))
        menuSettings.save(ProjectMenuSetting(project = p, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(p)
        GitTestSupport.pushCommits(repositories, p, TestCommit("기반", mapOf("a.txt" to "a".toByteArray())))
        return p
    }

    @BeforeEach
    fun prepare() {
        owner = user("forker"); insider = user("insider")
        original = project("hushowner$stamp", "hushname$stamp", ProjectScope.PRIVATE)
        fork = project(owner.loginId!!, "openfork$stamp", ProjectScope.PUBLIC, original)
        val organization = organizations.save(Organization(name = "openorg$stamp", created = Date()))
        organizationFork = project(organization.name!!, "orgfork$stamp", ProjectScope.PUBLIC, original, organization)
        join(owner, fork, RoleType.MANAGER); join(insider, fork, RoleType.MANAGER); join(insider, original, RoleType.MEMBER)
        pullRequests.save(PullRequest(title = "hush title", body = "b", toProject = original, fromProject = fork, toBranch = "refs/heads/master", fromBranch = "refs/heads/master", number = 2, state = State.OPEN, created = Date(), updated = Date(), contributor = owner))
        pushedBranches.save(PushedBranch(pushedDate = Date(), name = "refs/heads/master", project = fork))
    }

    private fun assertHidden(where: String, body: String) {
        val leaked = leaks(body)
        assertTrue(leaked.isEmpty(), "$where 에 원본이 드러난다: $leaked")
    }

    /** [body]에서 원본의 소유자나 이름, 원본으로 보낸 요청의 제목이 든 줄이다. */
    private fun leaks(body: String) = body.lines().filter { line -> listOf(original.owner!!, original.name!!, "hush title").any { it in line } }.map { it.trim().take(200) }

    private val screens get() = listOf(
        "/${fork.owner}/${fork.name}", "/projects?query=openfork$stamp", "/organizations/${organizationFork.owner}", "/search?searchType=project&keyword=openfork$stamp",
        "/${owner.loginId}?selected=projects", "/${fork.owner}/${fork.name}/branches", "/${fork.owner}/${fork.name}/pullRequests", "/${fork.owner}/${fork.name}/sentPullRequests", "/${fork.owner}/${fork.name}/issues"
    )

    @Test
    fun `원본을 읽을 수 없으면 어느 화면에도 원본의 이름과 링크가 없고 읽을 수 있으면 지금처럼 보인다`() {
        val stranger = login(user("stranger")); val member = login(insider)
        val leaked = mutableListOf<String>()
        for (path in screens) {
            for ((who, session) in listOf("익명" to null, "다른 사용자" to stranger, "포크의 주인" to login(owner))) {
                val result = mockMvc.perform(get(path).apply { session?.let { session(it) } }).andExpect(status().isOk).andReturn().response.contentAsString
                leaks(result).takeIf { it.isNotEmpty() }?.let { leaked += "$who $path: $it" }
            }
            if ("ullRequests" !in path) assertTrue(original.name!! in mockMvc.perform(get(path).session(member)).andReturn().response.contentAsString, "원본의 구성원 $path")
        }
        assertEquals(emptyList(), leaked, leaked.joinToString("\n"))
    }

    @Test
    fun `풀 리퀘스트 만들기는 읽을 수 없는 원본을 받는 쪽으로 고르거나 보이지 않고 포크 안에서 만들게 한다`() {
        val path = "/${fork.owner}/${fork.name}/newPullRequestForm"
        fun targets(user: User) = Jsoup.parse(mockMvc.perform(get(path).session(login(user))).andExpect(status().isOk).andReturn().response.contentAsString)
        val page = targets(owner)
        assertHidden(path, page.html())
        assertEquals(fork.id.toString(), page.selectFirst("#toProjectId option[selected]")!!.attr("value"))
        assertEquals(original.id.toString(), targets(insider).selectFirst("#toProjectId option[selected]")!!.attr("value"), "읽을 수 있으면 원본이 기본이다")
    }

    @Test
    fun `포크한 프로젝트의 포크 화면은 그 프로젝트의 원본을 보이지 않는다`() {
        val session = login(user("stranger"))
        assertHidden("포크 폼", mockMvc.perform(get("/${fork.owner}/${fork.name}/newFork").session(session)).andExpect(status().isOk).andReturn().response.contentAsString)
    }

    @Test
    fun `REST의 프로젝트 응답은 읽을 수 없는 원본을 null로 준다`() {
        val stranger = "hs$stamp".also { ApiTokenSupport.grant(tokens, user("stranger"), it) }
        val manager = "hm$stamp".also { ApiTokenSupport.grant(tokens, owner, it) }
        val member = "hi$stamp".also { ApiTokenSupport.grant(tokens, insider, it) }
        val limited = "hl$stamp".also { ApiTokenSupport.grant(tokens, insider, it, listOf("public_repo")) }
        val one = "/-_-api/v1/owners/${fork.owner}/projects/${fork.name}"
        val paths = listOf(one, "/-_-api/v1/owners/${fork.owner}/projects", "/-_-api/v1/search?searchType=project&keyword=openfork$stamp")
        fun body(path: String, token: String) = mockMvc.perform(get(path).header("Authorization", "token $token")).andExpect(status().isOk).andReturn().response.contentAsString
        for (path in paths) {
            assertHidden("REST $path", body(path, stranger)); assertHidden("REST $path", body(path, manager))
            assertTrue(original.name!! in body(path, member), path)
        }
        assertHidden("REST 내 프로젝트", body("/-_-api/v1/user/projects", manager))
        for (path in listOf(one, "/-_-api/v1/owners/${fork.owner}/projects", "/-_-api/v1/user/projects")) assertHidden("공개 저장소만 보는 토큰 $path", body(path, limited))
        val patched = mockMvc.perform(patch(one).header("Authorization", "token $manager").contentType("application/json").content("""{"description":"설명"}""")).andExpect(status().isOk).andReturn().response.contentAsString
        assertHidden("REST 바꾸기", patched)
    }
}
