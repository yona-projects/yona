package dev.yona.web.api

import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueLabel
import dev.yona.domain.issue.IssueLabelCategory
import dev.yona.domain.issue.IssueLabelCategoryRepository
import dev.yona.domain.issue.IssueLabelRepository
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.IssueSharer
import dev.yona.domain.issue.IssueSharerRepository
import dev.yona.domain.issue.Milestone
import dev.yona.domain.issue.MilestoneRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import java.net.URI
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 외부 REST(`/-_-api/v1`)가 읽을 수 없는 프로젝트의 존재를 알리지 않는지 검증한다. 프로젝트를 가리키는 모든 경로가 없는 프로젝트와 읽을 수 없는 프로젝트에
 * 같은 상태(403)와 본문과 헤더로 답해야 한다. 경로를 손으로 적지 않고 등록된 처리기에서 모아, 나중에 더한 경로도 이 규칙을 지키는지 확인한다.
 */
@AutoConfigureMockMvc
@Transactional
class ExternalApiHiddenProjectTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var apiTokens: dev.yona.domain.apitoken.ApiTokenRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var sharers: IssueSharerRepository
    @Autowired private lateinit var postings: PostingRepository
    @Autowired private lateinit var milestones: MilestoneRepository
    @Autowired private lateinit var labels: IssueLabelRepository
    @Autowired private lateinit var categories: IssueLabelCategoryRepository
    @Autowired @Qualifier("requestMappingHandlerMapping") private lateinit var mappings: RequestMappingHandlerMapping

    private var sequence = 0

    private fun newUser(): Pair<User, String> {
        val n = ++sequence
        val user = users.save(User(loginId = "hid$n", name = "hid$n", email = "hid$n@example.com", state = UserState.ACTIVE))
        dev.yona.support.ApiTokenSupport.grant(apiTokens, user, "hidt$n")
        return user to "hidt$n"
    }

    private fun newProject(scope: ProjectScope = ProjectScope.PRIVATE): Project {
        val n = ++sequence
        val project = projects.save(Project(owner = "hido$n", name = "hidp$n", vcs = "GIT", projectScope = scope, lastIssueNumber = 1, lastPostingNumber = 1))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true))
        return project
    }

    private fun issue(project: Project, author: User): Issue =
        issues.save(Issue(project = project, number = 1, title = "비밀 이슈", body = "본문", state = State.OPEN, authorId = author.id, authorLoginId = author.loginId, authorName = author.name, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))

    /** 세션이 생기면 실제 서버에서는 `Set-Cookie`가 나가므로 응답의 헤더로 옮겨 함께 비교한다. */
    private fun send(method: String, path: String, token: String, body: String = BODY): MockHttpServletResponse =
        mockMvc.perform(request(HttpMethod.valueOf(method), URI.create("/-_-api/v1/$path")).header("Authorization", "token $token").contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).content(body)).andReturn()
            .let { result -> result.response.also { if (result.request.getSession(false) != null) it.addHeader("Session-Created", "true") } }

    /** 응답에서 상태와 헤더와 본문을 모두 모은 글이다. 두 응답을 통째로 비교한다. */
    private fun MockHttpServletResponse.all(): String = "$status ${headerNames.sorted().associateWith { getHeaders(it) }} $contentAsString"

    /** 프로젝트를 가리키는 외부 REST의 모든 (메서드, 경로)이다. */
    private fun projectRoutes(): List<Pair<String, String>> = mappings.handlerMethods.keys.flatMap { info ->
        info.patternValues.filter { it.startsWith(PROJECT) }.flatMap { pattern -> info.methodsCondition.methods.map { it.name to pattern.removePrefix(PROJECT) } }
    }.sortedBy { it.second + it.first }

    @Test
    fun `없는 프로젝트와 읽을 수 없는 프로젝트는 모든 경로에서 같은 403으로 답한다`() {
        val (author, _) = newUser(); val (outsider, token) = newUser(); val secret = newProject()
        issue(secret, author)
        postings.save(Posting(project = secret, number = 1, title = "비밀 글", body = "본문", authorId = author.id, authorLoginId = author.loginId, authorName = author.name, numOfComments = 0, createdDate = Date(), updatedDate = Date()))
        val milestone = milestones.save(Milestone(project = secret, title = "m", state = State.OPEN))
        val label = labels.save(IssueLabel(project = secret, category = categories.save(IssueLabelCategory(project = secret, name = "분류")), name = "라벨", color = "#fff"))
        val routes = projectRoutes()
        assertTrue(routes.size > 80, "경로를 모으지 못했다: ${routes.size}")

        fun fill(pattern: String, number: Long) = pattern
            .replace(Regex("\\{number(:[^}]*])?[^}]*}"), "$number").replace("{labelId}", "${label.id}").replace("{milestoneId}", "${milestone.id}")
            .replace("{loginId}", outsider.loginId!!).replace("{reviewer}", outsider.loginId!!).replace(Regex("\\{\\*?name}"), "x").replace(Regex("\\{[^}]*}"), "1") + QUERY

        val problems = routes.flatMap { (method, pattern) ->
            listOf(1L, 999L).mapNotNull { number ->
                val tail = fill(pattern, number)
                val hidden = send(method, "owners/${secret.owner}/projects/${secret.name}$tail", token)
                val missing = send(method, "owners/${secret.owner}/projects/none-${secret.name}$tail", token)
                val expected = hidden.status == 403 && hidden.contentAsString == """{"message":"forbidden or not found"}"""
                if (expected && hidden.all() == missing.all()) null else "$method $tail\n    읽을 수 없음: ${hidden.all().take(200)}\n    없음: ${missing.all().take(200)}"
            }
        }
        assertEquals(emptyList(), problems, problems.joinToString("\n", "\n"))
    }

    @Test
    fun `공유받은 이슈는 프로젝트를 읽을 수 없어도 그대로 쓰고 다른 번호는 없는 프로젝트와 같다`() {
        val (author, _) = newUser(); val (guest, token) = newUser(); val secret = newProject()
        val shared = issue(secret, author)
        sharers.save(IssueSharer(issue = shared, loginId = guest.loginId, user = guest, created = java.time.LocalDate.now()))
        val base = "owners/${secret.owner}/projects/${secret.name}/issues"
        assertEquals(200, send("GET", "$base/1", token).status)
        assertEquals(200, send("GET", "$base/1/comments", token).status)
        assertEquals(201, send("POST", "$base/1/comments", token, """{"comment":"공유받아 단 댓글"}""").status)
        for (path in listOf("$base/2", "$base/2/comments")) assertEquals(send("GET", "owners/none/projects/none/issues/2", token).all(), send("GET", path, token).all())
    }

    @Test
    fun `읽을 수 있는 프로젝트에서는 없는 이슈와 권한이 없는 요청을 지금처럼 구분한다`() {
        val (author, _) = newUser(); val (_, token) = newUser(); val open = newProject(ProjectScope.PUBLIC)
        issue(open, author)
        val base = "owners/${open.owner}/projects/${open.name}"
        assertEquals(400, send("GET", "$base/issues/9", token).status) // v1.6 계약이다
        assertEquals(404, send("GET", "$base/issues/9/comments", token).status)
        assertEquals(404, send("GET", "$base/posts/9", token).status)
        val denied = send("PATCH", "$base/issues/1", token, """{"title":"x"}""")
        assertEquals("403 Forbidden request", "${denied.status} ${Regex("\"message\":\"([^\"]*)\"").find(denied.contentAsString)?.groupValues?.get(1)}")
    }

    @Test
    fun `풀 리퀘스트의 보내는 프로젝트를 읽을 수 없으면 없는 프로젝트와 같게 답한다`() {
        val (_, token) = newUser(); val open = newProject(ProjectScope.PUBLIC); val secret = newProject()
        val fork = newProject().also { it.originalProject = open; projects.save(it) }
        fun create(owner: String?, name: String?) = send("POST", "owners/${open.owner}/projects/${open.name}/pullrequests", token, """{"title":"t","fromProject":{"owner":"$owner","name":"$name"},"fromBranch":"a","toBranch":"b"}""")
        val missing = create("none", "none")
        assertEquals(403, missing.status)
        assertEquals(missing.all(), create(secret.owner, secret.name).all())
        assertEquals(missing.all(), create(fork.owner, fork.name).all())
    }

    @Test
    fun `구성원은 자기 프로젝트를 그대로 쓴다`() {
        val (member, token) = newUser(); val secret = newProject(); issue(secret, member)
        projectUsers.save(ProjectUser(user = member, project = secret, role = roles.findById(RoleType.MEMBER.id).get()))
        val base = "owners/${secret.owner}/projects/${secret.name}"
        for (path in listOf("issues/1", "issues/1/comments", "posts", "search?keyword=x", "labels")) assertEquals(200, send("GET", "$base/$path", token).status, path)
        // 읽을 수는 있으나 관리자가 아니어서 거절하는 것은 숨길 것이 없다
        assertTrue("Forbidden request" in send("GET", "$base/hooks", token).contentAsString)
    }

    private companion object {
        const val PROJECT = "/-_-api/v1/owners/{owner}/projects/{projectName}"
        const val QUERY = "?type=posts&keyword=x&postNumber=1&since=2026-01-01&actor=x&author=x&commit=x"

        /** 어느 경로에 보내도 프로젝트를 찾기 전의 형식 검사를 지나는 본문이다. */
        const val BODY = """{"issues":[{"title":"t"}],"posts":[{"title":"t"}],"labels":[],"milestones":[],"title":"t","body":"b","state":"OPEN","assignees":[],"comment":"c","loginId":"x","role":"member"}"""
    }
}
