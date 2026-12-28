package dev.yona.web.api

import dev.yona.domain.comment.IssueComment
import dev.yona.domain.comment.IssueCommentRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.misc.Attachment
import dev.yona.domain.misc.AttachmentRepository
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.OrganizationUser
import dev.yona.domain.project.OrganizationUserRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import jakarta.persistence.EntityManager
import org.hibernate.SessionFactory
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** API가 결과의 개수만큼 질의를 되풀이하거나 쓰지 않는 엔티티를 모두 읽지 않는지 검증한다. 요청마다 영속성 컨텍스트를 비우고 센다. */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["spring.jpa.properties.hibernate.generate_statistics=true"])
class ApiQueryCountTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var em: EntityManager
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var apiTokens: dev.yona.domain.apitoken.ApiTokenRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var organizationUsers: OrganizationUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var comments: IssueCommentRepository
    @Autowired private lateinit var attachments: AttachmentRepository

    private var sequence = 0
    private val statistics get() = em.entityManagerFactory.unwrap(SessionFactory::class.java).statistics

    private fun newUser(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "aqc$n", name = "질의aqc$n", email = "aqc$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun token(user: User) = "aqct${user.id}".also { dev.yona.support.ApiTokenSupport.grant(apiTokens, user, it) }

    private fun newProject(owner: String = "aqco", scope: ProjectScope = ProjectScope.PUBLIC, organization: Organization? = null, manager: User? = null): Project {
        val n = ++sequence
        val project = projects.save(Project(owner = owner, name = "aqcp$n", vcs = "GIT", projectScope = scope, organization = organization, createdDate = Date()))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        manager?.let { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MANAGER.id).get())) }
        return project
    }

    private fun issue(project: Project, number: Long, author: User) = issues.save(
        Issue(project = project, number = number, title = "제목", body = "본문", state = State.OPEN, authorId = author.id, authorLoginId = author.loginId, authorName = author.name, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date())
    )

    /** 댓글 하나와 그 첨부 하나를 단다. 작성자는 매번 다른 사람이다. */
    private fun comment(issue: Issue) {
        val author = newUser()
        val comment = comments.save(IssueComment(contents = "댓글", createdDate = Date(), authorId = author.id, authorLoginId = author.loginId, authorName = author.name, issue = issue, projectId = issue.project!!.id!!))
        attachments.save(Attachment(name = "f${comment.id}.txt", hash = "h${comment.id}", containerType = ResourceType.ISSUE_COMMENT, containerId = comment.id!!, mimeType = "text/plain", size = 1, createdDate = Date(), ownerLoginId = author.loginId))
    }

    /** 요청 하나가 보낸 질의 수와 읽은 엔티티 수이다. */
    private class Cost(val statements: Long, val entities: Long, val body: String)

    private fun cost(session: MockHttpSession? = null, token: String? = null, request: () -> MockHttpServletRequestBuilder): Cost {
        fun call() = mockMvc.perform(request().accept(MediaType.APPLICATION_JSON).apply { session?.let { session(it) }; token?.let { header("Authorization", "token $it") } }).andExpect(status().isOk).andReturn().response.contentAsString
        call() // 캐시를 채우는 첫 요청의 질의는 세지 않는다
        em.flush(); em.clear()
        val statements = statistics.prepareStatementCount; val entities = statistics.entityLoadCount
        val body = call()
        return Cost(statistics.prepareStatementCount - statements, statistics.entityLoadCount - entities, body)
    }

    private fun login(user: User) = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }

    @Test
    fun `댓글과 첨부와 작성자의 수가 늘어도 이슈 조회와 내보내기의 질의 수가 같다`() {
        val manager = newUser(); val project = newProject(manager = manager); val issue = issue(project, 1, manager); val token = token(manager)
        val base = "/-_-api/v1/owners/${project.owner}/projects/${project.name}"
        comment(issue)
        val one = cost(token = token) { get("$base/issues/1") }; val exportOne = cost(token = token) { get("$base/exports") }
        repeat(6) { comment(issue) }
        val many = cost(token = token) { get("$base/issues/1") }
        assertEquals(one.statements, many.statements)
        assertEquals(7, Regex("ISSUE_COMMENT\",\"mimeType").findAll(many.body).count(), many.body)
        repeat(6) { n -> issue(project, 2L + n, newUser()).also { comment(it) } }
        val exportMany = cost(token = token) { get("$base/exports") }
        assertEquals(exportOne.statements, exportMany.statements)
        assertEquals(13, Regex("ISSUE_COMMENT\",\"mimeType").findAll(exportMany.body).count())
    }

    @Test
    fun `변경 감지는 댓글을 모두 읽지 않는다`() {
        val viewer = newUser(); val project = newProject(); val issue = issue(project, 1, viewer); val session = login(viewer)
        repeat(8) { comment(issue) }
        val cost = cost(session) { post("/${project.owner}/${project.name}/issue/1/detectChange").contentType(MediaType.APPLICATION_JSON).content("""{"issueBodyChecksum":"","numOfComments":1}""") }
        val last = comments.findByIssueIdOrderByCreatedDateAscIdAsc(issue.id!!).last()
        assertTrue("\"numOfComments\":8" in cost.body && "\"commentAuthorName\":\"${last.authorName}\"" in cost.body, cost.body)
        assertTrue(cost.entities < 8, "읽은 엔티티 ${cost.entities}개")
    }

    @Test
    fun `자동 완성은 보여 줄 만큼만 읽고 전체 수는 따로 센다`() {
        val viewer = newUser(); val project = newProject(); issue(project, 1, viewer); val session = login(viewer)
        repeat(30) { newUser() }; repeat(20) { newProject() }
        fun entities(path: String, range: String) {
            em.flush(); em.clear(); val before = statistics.entityLoadCount
            mockMvc.perform(get("/${project.owner}/${project.name}/$path").session(session).accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Content-Range", range)).andExpect(jsonPath("$.length()").value(10))
            val read = statistics.entityLoadCount - before
            assertTrue(read < 25, "$path: 읽은 엔티티 ${read}개")
        }
        entities("issue/1/sharableUsers?query=aqc", "items 10/52")
        entities("issue/1/assignableUsers?query=aqc", "items 10/31")
        entities("assignableUsers?query=aqc", "items 10/31")
    }

    @Test
    fun `조직의 프로젝트 수와 소유자의 프로젝트 목록은 프로젝트마다 질의하지 않는다`() {
        val organization = organizations.save(Organization(name = "aqcorg", descr = "", created = Date()))
        val member = newUser(); organizationUsers.save(OrganizationUser(user = member, organization = organization, role = roles.findById(RoleType.ORG_MEMBER.id).get()))
        val token = token(member)
        fun add(count: Int) = repeat(count) { newProject("aqcorg", ProjectScope.PRIVATE, organization); newProject("aqcorg", ProjectScope.PRIVATE, organization, member); newProject("aqcorg", ProjectScope.PUBLIC, organization) }
        add(1)
        val paths = listOf("/-_-api/v1/orgs/aqcorg", "/-_-api/v1/owners/aqcorg/projects", "/-_-api/v1/user/projects")
        val few = paths.map { p -> cost(token = token) { get(p) } }
        add(5)
        val many = paths.map { p -> cost(token = token) { get(p) } }
        paths.indices.forEach { assertEquals(few[it].statements, many[it].statements, paths[it]) }
        assertTrue("\"projectCount\":12" in many[0].body, many[0].body)
        assertEquals(12, Regex("\"overview\"").findAll(many[1].body).count())
        assertEquals(6, Regex("\"overview\"").findAll(many[2].body).count())
    }
}
