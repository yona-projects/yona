package dev.yona.web.api

import dev.yona.domain.comment.IssueComment
import dev.yona.domain.comment.IssueCommentRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Assignee
import dev.yona.domain.issue.AssigneeRepository
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.IssueSharer
import dev.yona.domain.issue.IssueSharerRepository
import dev.yona.domain.notification.Mention
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.Date
import kotlin.test.assertEquals

/**
 * 사용자 현황 REST(로드맵 X-37e, `decisions.md` D-52)를 검증한다. `GET /user/status`는 토큰 주인의 담당 이슈, 담당 풀 리퀘스트, 리뷰 요청, 멘션된 이슈, 최근 알림을 한 번에 주고
 * (`gh status`), `GET /user/issues`는 `commented`(댓글 단)와 `shared`(공유받은) 필터를 더 받는다. 토큰 주인이 읽을 수 없는 프로젝트의 것은 세지 않는다.
 */
@AutoConfigureMockMvc
@Transactional
class ExternalUserStatusApiTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var given: dev.yona.support.TeamTestSupport
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var apiTokenRepository: dev.yona.domain.apitoken.ApiTokenRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var assignees: AssigneeRepository
    @Autowired private lateinit var comments: IssueCommentRepository
    @Autowired private lateinit var sharers: IssueSharerRepository
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var entityManager: EntityManager
    @Autowired private lateinit var organizations: dev.yona.domain.project.OrganizationRepository
    @Autowired private lateinit var organizationUsers: dev.yona.domain.project.OrganizationUserRepository
    @Autowired private lateinit var siteAdmins: dev.yona.domain.user.SiteAdminRepository

    private var sequence = 0
    private val tokens = mutableMapOf<Long, String>()

    private fun newUser(scopes: Collection<String>? = null): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        val saved = users.save(User(loginId = "us$n", name = "us$n", email = "us$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        tokens[saved.id!!] = "ust$n"
        if (scopes == null) dev.yona.support.ApiTokenSupport.grant(apiTokenRepository, saved, tokens.getValue(saved.id!!)) else dev.yona.support.ApiTokenSupport.grant(apiTokenRepository, saved, tokens.getValue(saved.id!!), scopes)
        return saved
    }

    private fun tokenOf(user: User): String = tokens.getValue(user.id!!)

    private fun newProject(scope: ProjectScope = ProjectScope.PUBLIC): Project {
        val n = ++sequence
        val project = projects.save(Project(owner = "uso$n", name = "usp$n", vcs = "GIT", projectScope = scope, lastIssueNumber = 0, lastPostingNumber = 0))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        return project
    }

    private fun member(project: Project, user: User) { projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(RoleType.MEMBER.id).get())) }

    private fun issue(project: Project, author: User, assignee: User? = null, state: State = State.OPEN, title: String = "이슈"): Issue {
        val number = (project.lastIssueNumber ?: 0) + 1; project.lastIssueNumber = number; projects.save(project)
        val saved = issues.save(Issue(project = project, number = number, title = title, body = "본문", state = state, authorId = author.id, authorLoginId = author.loginId, authorName = author.name, numOfComments = 0, createdDate = Date(), updatedDate = Date()))
        if (assignee != null) { saved.assignee = assignees.save(Assignee(user = assignee, project = project)); issues.save(saved) }
        return saved
    }

    private fun pull(project: Project, from: Project, author: User, state: State = State.OPEN, assignee: User? = null, reviewer: User? = null): PullRequest {
        val number = (project.lastIssueNumber ?: 0) + 1; project.lastIssueNumber = number; projects.save(project)
        return pullRequests.save(PullRequest(title = "요청", body = "본문", toProject = project, fromProject = from, toBranch = "refs/heads/master", fromBranch = "refs/heads/feature", contributor = author, created = Date(), updated = Date(), state = state, number = number)
            .also { pr -> assignee?.let { pr.assignees.add(it) }; reviewer?.let { pr.reviewRequests.add(it) } })
    }

    private fun json(path: String, token: String?) = mockMvc.perform(get(path).apply { token?.let { header("Authorization", "token $it") } }.accept(MediaType.APPLICATION_JSON))

    // --- 현황 ---

    @Test
    fun `현황은 담당 이슈와 담당 풀 리퀘스트와 리뷰 요청과 멘션된 이슈를 열림과 닫힘 수와 함께 준다`() {
        val project = newProject(); val me = newUser(); val other = newUser(); member(project, me); member(project, other)
        issue(project, other, me, title = "담당 열림 1"); issue(project, other, me, title = "담당 열림 2"); issue(project, other, me, State.CLOSED, "담당 닫힘"); issue(project, me, null, title = "내가 쓴 것")
        pull(project, project, other, assignee = me); pull(project, project, other, State.MERGED, assignee = me); pull(project, project, other, reviewer = me)
        val mentioned = issue(project, other, null, title = "멘션됨"); entityManager.persist(Mention(resourceType = ResourceType.ISSUE_POST, resourceId = mentioned.id.toString(), user = me))
        entityManager.flush()
        json("/-_-api/v1/user/status", tokenOf(me)).andExpect(status().isOk)
            .andExpect(jsonPath("$.assignedIssues.openCount").value(2)).andExpect(jsonPath("$.assignedIssues.closedCount").value(1)).andExpect(jsonPath("$.assignedIssues.items.length()").value(2)).andExpect(jsonPath("$.assignedIssues.items[0].title").exists())
            .andExpect(jsonPath("$.assignedPullRequests.openCount").value(1)).andExpect(jsonPath("$.assignedPullRequests.closedCount").value(1)).andExpect(jsonPath("$.assignedPullRequests.items.length()").value(1)).andExpect(jsonPath("$.assignedPullRequests.items[0].toProject.name").value(project.name))
            .andExpect(jsonPath("$.reviewRequests.openCount").value(1)).andExpect(jsonPath("$.reviewRequests.items.length()").value(1))
            .andExpect(jsonPath("$.mentionedIssues.openCount").value(1)).andExpect(jsonPath("$.mentionedIssues.items[0].title").value("멘션됨"))
            .andExpect(jsonPath("$.notifications").isArray)
        json("/-_-api/v1/user/status?limit=1", tokenOf(me)).andExpect(jsonPath("$.assignedIssues.items.length()").value(1)).andExpect(jsonPath("$.assignedIssues.openCount").value(2))
        json("/-_-api/v1/user/status", tokenOf(other)).andExpect(jsonPath("$.assignedIssues.openCount").value(0)).andExpect(jsonPath("$.assignedPullRequests.openCount").value(0)).andExpect(jsonPath("$.reviewRequests.openCount").value(0))
    }

    @Test
    fun `읽을 수 없는 프로젝트의 이슈와 풀 리퀘스트는 담당자여도 세지 않고 limit이 틀리면 거절한다 (07-4, v1_6은 담당한 이슈를 읽을 수 있었다)`() {
        val secret = newProject(ProjectScope.PRIVATE); val me = newUser(); val other = newUser(); member(secret, other)
        issue(secret, other, me); pull(secret, secret, other, assignee = me)
        json("/-_-api/v1/user/status", tokenOf(me)).andExpect(jsonPath("$.assignedIssues.openCount").value(0)).andExpect(jsonPath("$.assignedPullRequests.openCount").value(0))
        json("/-_-api/v1/user/status?limit=0", tokenOf(me)).andExpect(status().isBadRequest)
        json("/-_-api/v1/user/status?limit=x", tokenOf(me)).andExpect(status().isBadRequest)
        json("/-_-api/v1/user/status?limit=101", tokenOf(me)).andExpect(status().isBadRequest)
        json("/-_-api/v1/user/status", null).andExpect(status().isUnauthorized)
        json("/-_-api/v1/user/status", tokenOf(newUser(listOf("public_repo")))).andExpect(status().isForbidden)
    }

    // --- 내 이슈의 새 필터 ---

    @Test
    fun `내 이슈는 댓글 단 이슈와 공유받은 이슈 필터를 더 받는다`() {
        val project = newProject(); val me = newUser(); val other = newUser(); member(project, me); member(project, other)
        val commented = issue(project, other, null, title = "댓글 단 이슈"); issue(project, other, null, title = "무관한 이슈")
        comments.save(IssueComment(contents = "내 댓글", createdDate = Date(), authorId = me.id, authorLoginId = me.loginId, authorName = me.name, issue = commented, projectId = project.id!!))
        val shared = issue(project, other, null, title = "공유받은 이슈"); sharers.save(IssueSharer(created = LocalDate.now(), loginId = me.loginId, user = me, issue = shared))
        json("/-_-api/v1/user/issues?filter=commented", tokenOf(me)).andExpect(status().isOk).andExpect(jsonPath("$.result.length()").value(1)).andExpect(jsonPath("$.result[0].title").value("댓글 단 이슈"))
        json("/-_-api/v1/user/issues?filter=shared", tokenOf(me)).andExpect(status().isOk).andExpect(jsonPath("$.result.length()").value(1)).andExpect(jsonPath("$.result[0].title").value("공유받은 이슈"))
        json("/-_-api/v1/user/issues?filter=nothing", tokenOf(me)).andExpect(status().isBadRequest)
    }

    // --- 읽기 권한과 같은 조건 ---

    private fun titles(filter: String, user: User): List<String> {
        val body = json("/-_-api/v1/user/issues?filter=$filter&pageNum=100", tokenOf(user)).andExpect(status().isOk).andReturn().response.contentAsString
        return mapper.readTree(body).get("result").toList().map { it.get("title").asString() }
    }

    private val mapper = tools.jackson.databind.json.JsonMapper.builder().build()

    @Test
    fun `내 이슈는 구성원이 아니어도 공유받은 비공개 이슈를 담고 담당하기만 한 비공개 이슈는 담지 않는다 (07-4)`() {
        val secret = newProject(ProjectScope.PRIVATE); val me = newUser(); val other = newUser(); member(secret, other)
        issue(secret, other, me, title = "담당")
        val parent = issue(secret, other, title = "공유"); sharers.save(IssueSharer(created = LocalDate.now(), loginId = me.loginId, user = me, issue = parent))
        val child = issue(secret, other, title = "하위").also { it.parent = parent; issues.save(it) }
        entityManager.persist(Mention(resourceType = ResourceType.ISSUE_POST, resourceId = child.id.toString(), user = me)); entityManager.flush()
        kotlin.test.assertEquals(emptyList(), titles("assigned", me)); kotlin.test.assertEquals(listOf("공유"), titles("shared", me)); kotlin.test.assertEquals(listOf("하위"), titles("mentioned", me))
    }

    @Test
    fun `내 이슈는 게스트가 읽을 수 없는 공개 프로젝트를 빼고 조직 관리자와 사이트 관리자가 읽는 비공개 프로젝트를 담는다`() {
        val other = newUser(); val guest = newUser().also { it.isGuest = true; users.save(it) }; val open = newProject()
        val noticed = issue(open, other, title = "공개 이슈"); entityManager.persist(Mention(resourceType = ResourceType.ISSUE_POST, resourceId = noticed.id.toString(), user = guest))
        val orgAdmin = newUser(); val orgMember = newUser(); val org = organizations.save(dev.yona.domain.project.Organization(name = "usorg${++sequence}", descr = "", created = Date()))
        for ((user, role) in listOf(orgAdmin to RoleType.ORG_ADMIN, orgMember to RoleType.ORG_MEMBER)) organizationUsers.save(dev.yona.domain.project.OrganizationUser(user = user, organization = org, role = roles.findById(role.id).get()))
        val secret = newProject(ProjectScope.PRIVATE).also { it.organization = org; projects.save(it) }
        val siteAdmin = newUser().also { siteAdmins.save(dev.yona.domain.user.SiteAdmin(admin = it)) }
        for (user in listOf(orgAdmin, orgMember, siteAdmin)) issue(secret, user, title = "조직 비공개")
        entityManager.flush()
        kotlin.test.assertEquals(emptyList(), titles("mentioned", guest))
        kotlin.test.assertEquals(listOf("조직 비공개"), titles("created", orgAdmin)); kotlin.test.assertEquals(listOf("조직 비공개"), titles("created", siteAdmin))
        kotlin.test.assertEquals(emptyList(), titles("created", orgMember))
    }

    @Test
    fun `현황은 코드 접근을 구성원으로 제한한 프로젝트의 풀 리퀘스트를 비구성원에게 세지 않는다`() {
        val project = newProject().also { it.isCodeAccessibleMemberOnly = true; projects.save(it) }; val me = newUser(); val other = newUser()
        pull(project, project, other, assignee = me); pull(project, project, other, reviewer = me); entityManager.flush()
        json("/-_-api/v1/user/status", tokenOf(me)).andExpect(jsonPath("$.assignedPullRequests.openCount").value(0)).andExpect(jsonPath("$.reviewRequests.openCount").value(0))
        member(project, me); entityManager.flush()
        json("/-_-api/v1/user/status", tokenOf(me)).andExpect(jsonPath("$.assignedPullRequests.openCount").value(1)).andExpect(jsonPath("$.reviewRequests.openCount").value(1))
    }

    // --- 최근 알림 ---

    private fun notify(user: User, type: ResourceType, id: Long?, title: String, at: Long, event: dev.yona.domain.enumeration.EventType = dev.yona.domain.enumeration.EventType.NEW_ISSUE) {
        entityManager.persist(dev.yona.domain.notification.NotificationEvent(title = title, created = Date(1_700_000_000_000L + at * 1000), resourceType = type, resourceId = id.toString(), eventType = event).also { it.receivers.add(user) })
    }

    @Test
    fun `최근 알림은 읽을 수 없는 것을 빼고 열 건을 채운다`() {
        val open = newProject(); val secret = newProject(ProjectScope.PRIVATE); val limited = newProject().also { it.isCodeAccessibleMemberOnly = true; projects.save(it) }
        val me = newUser(); val other = newUser(); val visible = issue(open, other); val hidden = issue(secret, other); val code = pull(limited, limited, other)
        (1L..12L).forEach { notify(me, ResourceType.ISSUE_POST, visible.id, "보이는 $it", it) }
        (13L..80L).forEach { notify(me, ResourceType.ISSUE_POST, hidden.id, "비밀 $it", it) }
        notify(me, ResourceType.PULL_REQUEST, code.id, "비밀 코드", 81)
        notify(me, ResourceType.PROJECT, limited.id, "비밀 커밋", 82, dev.yona.domain.enumeration.EventType.NEW_COMMIT)
        entityManager.flush()
        val body = json("/-_-api/v1/user/status", tokenOf(me)).andExpect(status().isOk).andExpect(jsonPath("$.notifications.length()").value(10)).andExpect(jsonPath("$.notifications[0].title").value("보이는 12")).andReturn().response.contentAsString
        kotlin.test.assertFalse("비밀" in body)
    }

    // --- 질의 수 ---

    @Test
    fun `현황의 질의 수는 담당한 이슈의 수를 따라 늘지 않는다`() {
        val other = newUser(); val project = newProject()
        val few = newUser(); val many = newUser(); listOf(few, many).forEach { member(project, it) }
        fun fill(user: User, count: Int) {
            val assignee = assignees.save(Assignee(user = user, project = project))
            repeat(count) { i -> issue(project, other, title = "이슈 $i", state = if (i % 2 == 0) State.OPEN else State.CLOSED).also { it.assignee = assignee; issues.save(it) }; pull(project, project, other, State.MERGED, assignee = user) }
        }
        fill(few, 4); fill(many, 40)
        fun statements(user: User): Long {
            entityManager.flush(); entityManager.clear()
            return dev.yona.support.QueryCounter.count { json("/-_-api/v1/user/status?limit=2", tokenOf(user)).andExpect(status().isOk) }
        }
        // 토큰의 마지막 사용 시각은 처음 쓸 때 갱신되므로 두 사용자가 한 번씩 먼저 부른다
        statements(few); statements(many)
        val small = statements(few); val large = statements(many)
        kotlin.test.assertEquals(small, large, "담당한 항목마다 나가는 질의가 있다")
        entityManager.clear()
        json("/-_-api/v1/user/status?limit=2", tokenOf(many)).andExpect(jsonPath("$.assignedIssues.openCount").value(20)).andExpect(jsonPath("$.assignedIssues.closedCount").value(20)).andExpect(jsonPath("$.assignedIssues.items.length()").value(2)).andExpect(jsonPath("$.assignedPullRequests.closedCount").value(40))
    }

    @Test
    fun `리뷰 요청의 현황에는 내가 든 팀에 요청된 풀 리퀘스트도 한 번씩 나오고 내가 만든 것은 나오지 않는다`() {
        val organization = given.organization(); val project = given.project(organization, scope = dev.yona.domain.enumeration.ProjectScope.PUBLIC); val member = given.orgUser(organization); val author = given.orgUser(organization)
        val team = given.team(organization).also { given.put(it, member); given.put(it, author) }; val both = given.pullRequest(project, author); val mine = given.pullRequest(project, member)
        both.teamReviewRequests += team; both.reviewRequests += member; mine.teamReviewRequests += team; entityManager.flush()
        fun count(user: User): Int { val token = "teamstatus${user.id}"; dev.yona.support.ApiTokenSupport.grant(apiTokenRepository, user, token); return Regex("\"reviewRequests\":\\{\"openCount\":(\\d+)").find(mockMvc.perform(get("/-_-api/v1/user/status").header("Authorization", "token $token")).andReturn().response.contentAsString)!!.groupValues[1].toInt() }
        assertEquals(listOf(1, 1), listOf(count(member), count(author)))
    }
}
