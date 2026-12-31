package dev.yona.web.pullrequest

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Organization
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.team.Team
import dev.yona.domain.user.User
import dev.yona.repository.RepositoryService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.GitTestSupport
import dev.yona.support.TeamTestSupport
import jakarta.persistence.EntityManager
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
import kotlin.test.assertTrue

/** 풀 리퀘스트 화면에서 팀을 찾아 요청하고 취소하는 것과 팀을 볼 수 없는 사람의 화면을 검증한다(X-44 T6, `architecture/team-stage-6.md` 4절). */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-team-review"])
class TeamReviewScreenTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var em: EntityManager

    private lateinit var organization: Organization
    private lateinit var project: Project
    private lateinit var team: Team
    private lateinit var manager: User
    private lateinit var member: User
    private lateinit var outsider: User
    private lateinit var pr: PullRequest
    private val sessions = HashMap<Long, MockHttpSession>()

    /** 조직 밖의 [outsider]가 공개 프로젝트에 보낸 풀 리퀘스트이다. */
    @BeforeEach
    fun prepare() {
        organization = given.organization(); project = given.project(organization, scope = ProjectScope.PUBLIC); manager = given.orgUser(organization).also { given.join(it, project, RoleType.MANAGER) }; member = given.orgUser(organization); outsider = given.user()
        team = given.team(organization, "디자인").also { given.put(it, member) }
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true)); repositories.createRepository(project)
        GitTestSupport.pushCommits(repositories, project, GitTestSupport.TestCommit("기반", mapOf("a.txt" to "1\n".toByteArray()))); val head = repositories.openGitRepository(project).use { it.resolve("refs/heads/master").name }
        pr = given.pullRequest(project, outsider, head); em.flush()
    }

    @AfterEach
    fun clean() { File("build/tmp/it-team-review").deleteRecursively() }

    private val url get() = "/${project.owner}/${project.name}/pullRequest/${pr.number}"
    private val path get() = "${organization.name}/디자인"
    private fun session(user: User) = sessions.getOrPut(user.id!!) { MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", TeamTestSupport.PASSWORD)) } }
    private fun candidates(user: User) = mockMvc.perform(get("$url/reviewRequestCandidates").param("query", "디자").session(session(user))).andReturn().response.let { it.characterEncoding = "UTF-8"; it.contentAsString }
    private fun request(user: User, reviewer: String = path) = mockMvc.perform(post("$url/reviewRequests").session(session(user)).contentType("application/json").content("""{"reviewer":"$reviewer"}""")).andReturn().response
    private fun cancel(user: User, id: Long = team.id!!) = mockMvc.perform(post("$url/teamReviewRequests/$id/delete").session(session(user))).andReturn().response.status
    private fun pending(): Set<Long?> { em.flush(); em.clear(); return pullRequests.findById(pr.id!!).get().teamReviewRequests.map { it.id }.toSet() }
    private fun page(user: User?) = Jsoup.parse(mockMvc.perform(get(url).also { if (user != null) it.session(session(user)) }).andReturn().response.contentAsString)

    @Test
    fun `조직 사람은 후보에서 팀을 찾아 요청하고 취소하며 조직 밖의 프로젝트 구성원은 찾지도 요청하지도 못한다`() {
        val outsideMember = given.user().also { given.join(it, project) }
        assertEquals(listOf(true, false), listOf(manager, outsideMember).map { "\"loginId\":\"$path\"" in candidates(it) })
        assertEquals(listOf(400, 403, 400, 400), listOf(request(outsideMember), request(outsider), request(manager, "${organization.name}/없는팀"), request(manager, "nobody/디자인")).map { it.status }); assertEquals(emptySet(), pending())
        val made = request(manager); assertEquals(200, made.status); assertTrue("$path" in made.contentAsString, made.contentAsString); assertEquals(setOf(team.id), pending())
        assertEquals(listOf(403, 404), listOf(cancel(given.user()), cancel(manager, 999999999))); assertEquals(setOf(team.id), pending())
        assertEquals(200, cancel(manager)); assertEquals(emptySet(), pending())
    }

    @Test
    fun `대기 중인 팀은 누구에게나 이름이 보이고 링크는 팀을 볼 수 있는 사람에게, 취소 단추는 고칠 수 있는 사람에게만 있다`() {
        request(manager); em.flush(); em.clear()
        fun row(user: User?) = page(user).select("#review-area .reviewer-row.pending[data-login-id='$path']").single()
        assertEquals(listOf(true, true, true, true), listOf(manager, member, outsider, null).map { path in row(it).text() })
        assertEquals(listOf(true, true, false, false), listOf(manager, member, outsider, null).map { row(it).select("a[href*=/teams/]").isNotEmpty() })
        assertEquals(listOf(true, false), listOf(manager, null).map { row(it).select(".review-cancel").isNotEmpty() })
        assertTrue(page(manager).select("#comments").text().contains(path))
    }

    @Test
    fun `목록의 나에게 리뷰 요청됨에 내가 든 팀의 요청이 나온다`() {
        request(manager); em.flush(); em.clear()
        fun found(user: User) = mockMvc.perform(get("/${project.owner}/${project.name}/pullRequests").param("reviewRequestedId", "${user.id}").session(session(user))).andReturn().response.contentAsString.contains("/pullRequest/${pr.number}")
        assertEquals(listOf(true, false), listOf(member, manager).map { found(it) })
    }
}
