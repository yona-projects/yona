package dev.yona.web.api

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Assignee
import dev.yona.domain.issue.AssigneeRepository
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueEvent
import dev.yona.domain.issue.IssueLabel
import dev.yona.domain.issue.IssueLabelCategory
import dev.yona.domain.issue.IssueLabelCategoryRepository
import dev.yona.domain.issue.IssueLabelRepository
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.Milestone
import dev.yona.domain.issue.MilestoneRepository
import dev.yona.domain.misc.Attachment
import dev.yona.domain.misc.AttachmentRepository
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
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.RecentProject
import dev.yona.domain.project.RecentProjectRepository
import dev.yona.domain.misc.FavoriteProjectRepository
import dev.yona.domain.misc.FavoriteOrganizationRepository
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 외부용 사용자 API를 검증한다: 사용자 만들기, 토큰 받기, 내 이슈, 통계, 관리자 사용자 목록과 상태 바꾸기.
 *
 * 원본: `app/controllers/api/UserApi.java`.
 */
@AutoConfigureMockMvc
@Transactional
class ExternalUserApiTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var apiTokenRepository: dev.yona.domain.apitoken.ApiTokenRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var assignees: AssigneeRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var entityManager: EntityManager
    @Autowired private lateinit var auditLogs: dev.yona.domain.audit.AuditLogRepository
    @Autowired private lateinit var projectUsers: dev.yona.domain.project.ProjectUserRepository
    @Autowired private lateinit var roles: dev.yona.domain.user.RoleRepository

    private var sequence = 0

    private fun newUser(state: UserState = UserState.ACTIVE, token: String? = null): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        val saved = users.save(User(loginId = "eu$n", name = "eu$n", email = "eu$n@example.com", state = state, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt), token = token))
        token?.let { dev.yona.support.ApiTokenSupport.grant(apiTokenRepository, saved, it) }
        return saved
    }

    private fun admin(): User = newUser(token = "admin-token-${++sequence}").also { siteAdmins.save(SiteAdmin(admin = it)) }

    private fun json(builder: org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder, token: String?, body: String?) =
        mockMvc.perform(builder.apply { token?.let { header("Authorization", "token $it") } }.contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).apply { body?.let { content(it) } })

    // --- 사용자 만들기 ---

    @Test
    fun `사이트 관리자는 사용자 여러 명을 만든다`() {
        val a = admin()
        json(post("/-_-api/v1/users"), a.token, """{"users":[{"loginId":"newbie","name":"새내기","email":"newbie@example.com"},{"loginId":"newbie2","name":"둘째","email":"newbie2@example.com"}]}""")
            .andExpect(status().isCreated).andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].status").value(201)).andExpect(jsonPath("$[0].reason").value("Created"))
            .andExpect(jsonPath("$[0].user.loginId").value("newbie")).andExpect(jsonPath("$[0].user.email").value("newbie@example.com")).andExpect(jsonPath("$[0].user.id").isNumber)
        val created = users.findByLoginId("newbie")!!
        assertEquals(UserState.ACTIVE, created.state); assertTrue(!created.password.isNullOrEmpty())
    }

    @Test
    fun `이미 있는 이메일은 409로 알린다`() {
        val a = admin(); val existing = newUser()
        json(post("/-_-api/v1/users"), a.token, """{"users":[{"loginId":"dup","name":"중복","email":"${existing.email}"}]}""")
            .andExpect(status().isCreated).andExpect(jsonPath("$[0].status").value(409)).andExpect(jsonPath("$[0].reason").value("Conflict")).andExpect(jsonPath("$[0].message").value("Already exists!"))
            .andExpect(jsonPath("$[0].user.loginId").value("dup"))
        assertNull(users.findByLoginId("dup"))
    }

    @Test
    fun `로그인 아이디가 조직 이름과 같아도 사용자를 만든다`() {
        val a = admin()
        organizations.save(Organization(name = "samename", descr = "d", created = Date()))
        // v1.6 UserApi.newUser는 이메일만 중복으로 본다. 조직 이름은 확인하지 않으므로 201이다.
        json(post("/-_-api/v1/users"), a.token, """{"users":[{"loginId":"samename","name":"같은 이름","email":"samename@example.com"}]}""")
            .andExpect(status().isCreated).andExpect(jsonPath("$[0].status").value(201))
        assertNotNull(users.findByLoginId("samename"))
    }

    @Test
    fun `사용자 만들기의 오류`() {
        val a = admin()
        json(post("/-_-api/v1/users"), newUser(token = "plain-token-${++sequence}").token, """{"users":[]}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.message").value("User creation with api is allowed by Site admin only."))
        mockMvc.perform(post("/-_-api/v1/users").header("Authorization", "token ${a.token}").contentType(MediaType.TEXT_PLAIN).content("x")).andExpect(status().isBadRequest).andExpect(jsonPath("$.message").value("Expecting Json data"))
        json(post("/-_-api/v1/users"), a.token, """{"nope":1}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.message").value("No users key exists or value must be array!"))
    }

    // --- 토큰 ---

    @Test
    fun `비밀번호로 토큰을 받는 옛 URL은 삭제되었다 (X-5, D-36 7번)`() {
        val u = newUser()
        val status = json(post("/-_-api/v1/users/token"), null, """{"id":"${u.loginId}","password":"1234"}""").andReturn().response.status
        assertTrue(status == 404 || status == 405 || status == 401 || status == 403, "삭제한 주소는 토큰을 발급하지 않는다: $status")
    }

    // --- 내 이슈 ---

    @Test
    fun `읽을 수 없게 된 비공개 프로젝트와 초안의 이슈는 내 이슈 목록에 나오지 않는다 (보안 점검 M-14, 웹은 C135로 고쳤고 v1_6은 따지지 않았다)`() {
        val me = newUser(token = "metk-m14")
        val hidden = projects.save(Project(owner = "euh", name = "euhp", vcs = "GIT", projectScope = ProjectScope.PRIVATE, lastIssueNumber = 2))
        // 내가 쓴 이슈이지만 지금은 구성원이 아니다 / 초안이다
        issues.save(Issue(project = hidden, number = 1, title = "빠진 뒤의 이슈", body = "b", state = State.OPEN, authorId = me.id, authorLoginId = me.loginId, authorName = me.name, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
        val open = projects.save(Project(owner = "euo2", name = "eup2", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 2))
        issues.save(Issue(project = open, number = 1, title = "내 초안", body = "b", state = State.DRAFT, isDraft = true, authorId = me.id, authorLoginId = me.loginId, authorName = me.name, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
        issues.save(Issue(project = open, number = 2, title = "보이는 이슈", body = "b", state = State.OPEN, authorId = me.id, authorLoginId = me.loginId, authorName = me.name, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
        json(get("/-_-api/v1/user/issues?filter=created"), me.token, null).andExpect(status().isOk)
            .andExpect(jsonPath("$.result.length()").value(1)).andExpect(jsonPath("$.result[0].title").value("보이는 이슈"))
    }

    @Test
    fun `한 쪽의 개수는 100개를 넘지 못한다 (보안 점검 M-14)`() {
        val me = newUser(token = "metk-m14b")
        val project = projects.save(Project(owner = "euo3", name = "eup3", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 120))
        (1..120).forEach { n -> issues.save(Issue(project = project, number = n.toLong(), title = "t$n", body = "b", state = State.OPEN, authorId = me.id, authorLoginId = me.loginId, authorName = me.name, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date())) }
        json(get("/-_-api/v1/user/issues?filter=created&pageNum=100000"), me.token, null).andExpect(status().isOk).andExpect(jsonPath("$.result.length()").value(100))
    }

    @Test
    fun `토큰으로 내 이슈를 필터별로 본다`() {
        val me = newUser(token = "metk-1"); val other = newUser()
        val project = projects.save(Project(owner = "euo", name = "eup", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 2))
        issues.save(Issue(project = project, number = 1, title = "내게 할당", body = "b", state = State.OPEN, authorId = other.id, authorLoginId = other.loginId, authorName = other.name, assignee = assignees.save(Assignee(user = me, project = project)), numOfComments = 0, weight = 0, createdDate = Date(1_700_000_000_000L), updatedDate = Date(1_700_000_001_000L)))
        issues.save(Issue(project = project, number = 2, title = "내가 작성", body = "b", state = State.OPEN, authorId = me.id, authorLoginId = me.loginId, authorName = me.name, numOfComments = 0, weight = 0, createdDate = Date(1_700_000_000_000L), updatedDate = Date(1_700_000_002_000L)))
        json(get("/-_-api/v1/user/issues"), me.token, null).andExpect(status().isOk).andExpect(jsonPath("$.result.length()").value(1))
            .andExpect(jsonPath("$.result[0].title").value("내게 할당")).andExpect(jsonPath("$.result[0].number").value(1)).andExpect(jsonPath("$.result[0].state").value("OPEN"))
            .andExpect(jsonPath("$.result[0].author.loginId").value(other.loginId)).andExpect(jsonPath("$.result[0].assignee.loginId").value(me.loginId))
            .andExpect(jsonPath("$.result[0].project.name").value("eup")).andExpect(jsonPath("$.result[0].owner").value("euo"))
            .andExpect(jsonPath("$.result[0].refUrl").value("http://localhost/euo/eup/issue/1")).andExpect(jsonPath("$.result[0].createdDate").isString)
        json(get("/-_-api/v1/user/issues?filter=created"), me.token, null).andExpect(jsonPath("$.result[0].title").value("내가 작성")).andExpect(jsonPath("$.result[0].assignee").isMap)
        json(get("/-_-api/v1/user/issues?filter=all"), me.token, null).andExpect(jsonPath("$.result.length()").value(2)).andExpect(jsonPath("$.result[0].title").value("내가 작성"))
    }

    @Test
    fun `멘션된 이슈에는 본문 멘션뿐 아니라 멘션된 댓글이 달린 이슈도 있다 (v1_6 getMentioningIssueIds)`() {
        val me = newUser(token = "metk-m"); val other = newUser()
        val project = projects.save(Project(owner = "euo2", name = "eup2", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 2))
        val bodyMention = issues.save(Issue(project = project, number = 1, title = "본문 멘션", body = "b", state = State.OPEN, authorId = other.id, authorLoginId = other.loginId, authorName = other.name, numOfComments = 0, weight = 0, createdDate = Date(1_700_000_000_000), updatedDate = Date(1_700_000_000_000)))
        val commentMention = issues.save(Issue(project = project, number = 2, title = "댓글 멘션", body = "b", state = State.OPEN, authorId = other.id, authorLoginId = other.loginId, authorName = other.name, numOfComments = 1, weight = 0, createdDate = Date(1_700_000_100_000), updatedDate = Date(1_700_000_100_000)))
        val comment = dev.yona.domain.comment.IssueComment(contents = "@${me.loginId}", createdDate = Date(), authorLoginId = other.loginId, issue = commentMention, projectId = project.id!!)
        entityManager.persist(comment); entityManager.flush()
        entityManager.persist(dev.yona.domain.notification.Mention(resourceType = dev.yona.domain.enumeration.ResourceType.ISSUE_POST, resourceId = bodyMention.id.toString(), user = me))
        entityManager.persist(dev.yona.domain.notification.Mention(resourceType = dev.yona.domain.enumeration.ResourceType.ISSUE_COMMENT, resourceId = comment.id.toString(), user = me))
        entityManager.flush()
        json(get("/-_-api/v1/user/issues?filter=mentioned"), me.token, null).andExpect(jsonPath("$.result.length()").value(2))
        json(get("/-_-api/v1/user/issues?filter=all"), me.token, null).andExpect(jsonPath("$.result.length()").value(2))
    }

    @Test
    fun `내 이슈는 토큰이 있어야 하고 쪽 나누기를 따른다`() {
        val me = newUser(token = "metk-2")
        json(get("/-_-api/v1/user/issues"), null, null).andExpect(status().isUnauthorized).andExpect(jsonPath("$.message").value("unauthorized request"))
        json(get("/-_-api/v1/user/issues?filter=bogus"), me.token, null).andExpect(status().isBadRequest)
        json(get("/-_-api/v1/user/issues?page=2&pageNum=1"), me.token, null).andExpect(status().isOk).andExpect(jsonPath("$.result.length()").value(0))
    }

    // --- 프로필 (X-23, Magpie `contract:people`의 `get_profile`) ---

    @Test
    fun `사용자 프로필은 로그인 ID와 이름만 돌려주고 없거나 쓸 수 없는 계정은 404이다`() {
        val me = newUser(); val other = newUser()
        val tk = newUser(token = "prof-token-${++sequence}").token
        mockMvc.perform(get("/-_-api/v1/users/${other.loginId!!.uppercase()}").header("Authorization", "token $tk")).andExpect(status().isOk)
            .andExpect(jsonPath("$.loginId").value(other.loginId)).andExpect(jsonPath("$.name").value(other.name))
            .andExpect(jsonPath("$.email").doesNotExist()).andExpect(jsonPath("$.password").doesNotExist()).andExpect(jsonPath("$.token").doesNotExist()).andExpect(jsonPath("$.state").doesNotExist())
        mockMvc.perform(get("/-_-api/v1/users/nobody-here").header("Authorization", "token $tk")).andExpect(status().isNotFound)
        other.state = dev.yona.domain.enumeration.UserState.LOCKED; entityManager.flush()
        mockMvc.perform(get("/-_-api/v1/users/${other.loginId}").header("Authorization", "token $tk")).andExpect(status().isNotFound)
        other.state = dev.yona.domain.enumeration.UserState.DELETED; entityManager.flush()
        mockMvc.perform(get("/-_-api/v1/users/${other.loginId}").header("Authorization", "token $tk")).andExpect(status().isNotFound)
        mockMvc.perform(get("/-_-api/v1/users/${me.loginId}")).andExpect(status().isUnauthorized)
    }

    // --- 통계 ---

    @Test
    fun `사용자의 활동 통계`() {
        val me = newUser(); val s = newUser()
        val project = projects.save(Project(owner = "eso", name = "esp", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 1))
        issues.save(Issue(project = project, number = 1, title = "t", body = "b", state = State.OPEN, authorId = me.id, authorLoginId = me.loginId, authorName = me.name, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
        val statsToken = newUser(token = "stats-token-${++sequence}").token
        mockMvc.perform(get("/-_-api/v1/users/${me.loginId}/statistics").header("Authorization", "token $statsToken")).andExpect(status().isOk)
            .andExpect(jsonPath("$.issue").value(1)).andExpect(jsonPath("$.posting").value(0)).andExpect(jsonPath("$.assignedIssue").value(0))
            .andExpect(jsonPath("$.issueComment").value(0)).andExpect(jsonPath("$.postingComment").value(0)).andExpect(jsonPath("$.issueVoter").value(0)).andExpect(jsonPath("$.issueCommentVoter").value(0))
        mockMvc.perform(get("/-_-api/v1/users/nobody/statistics").header("Authorization", "token $statsToken")).andExpect(status().isOk).andExpect(jsonPath("$.issue").value(0))
        mockMvc.perform(get("/-_-api/v1/users/${me.loginId}/statistics")).andExpect(status().isUnauthorized)
    }

    // --- 관리자 ---

    @Test
    fun `관리자는 활성 사용자 목록을 본다`() {
        val a = admin(); val locked = newUser(UserState.LOCKED); val active = newUser()
        val body = json(get("/-_-api/v1/admin/users"), a.token, null).andExpect(status().isOk).andReturn().response.contentAsString
        assertTrue(body.contains("\"login_id\":\"${active.loginId}\"") && body.contains("\"is_guest\"") && !body.contains(locked.loginId!!), body)
        json(get("/-_-api/v1/admin/users"), newUser(token = "x-${++sequence}").token, null).andExpect(status().isForbidden)
    }

    @Test
    fun `관리자는 사용자 상태를 바꾼다`() {
        val a = admin(); val u = newUser()
        json(patch("/-_-api/v1/admin/users/${u.loginId}"), a.token, """{"state":"locked"}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(u.id)).andExpect(jsonPath("$.login_id").value(u.loginId)).andExpect(jsonPath("$.state").value("LOCKED"))
        entityManager.flush(); entityManager.clear()
        assertEquals(UserState.LOCKED, users.findById(u.id!!).get().state)
    }

    @Test
    fun `상태 바꾸기의 오류`() {
        val a = admin(); val u = newUser()
        json(patch("/-_-api/v1/admin/users/nobody"), a.token, """{"state":"locked"}""").andExpect(status().isUnauthorized)
        mockMvc.perform(patch("/-_-api/v1/admin/users/${u.loginId}").header("Authorization", "token ${a.token}").contentType(MediaType.TEXT_PLAIN).content("x")).andExpect(status().isBadRequest)
        json(patch("/-_-api/v1/admin/users/${u.loginId}"), a.token, """{"state":"nonsense"}""").andExpect(status().isBadRequest)
        json(patch("/-_-api/v1/admin/users/${u.loginId}"), a.token, """{"state":"SITE_ADMIN"}""").andExpect(status().isForbidden)
        json(patch("/-_-api/v1/admin/users/${u.loginId}"), newUser(token = "y-${++sequence}").token, """{"state":"locked"}""").andExpect(status().isForbidden)
    }

    @Test
    fun `자기 자신과 기본 관리자는 잠그거나 삭제하지 못하고 삭제된 사용자는 되살리지 못한다`() {
        val a = admin(); val first = users.findById(1L).orElse(null)
        json(patch("/-_-api/v1/admin/users/${a.loginId}"), a.token, """{"state":"locked"}""").andExpect(status().isForbidden)
        json(patch("/-_-api/v1/admin/users/${a.loginId}"), a.token, """{"state":"deleted"}""").andExpect(status().isForbidden)
        if (first != null) json(patch("/-_-api/v1/admin/users/${first.loginId}"), a.token, """{"state":"locked"}""").andExpect(status().isForbidden)
        assertEquals(UserState.ACTIVE, users.findByLoginId(a.loginId!!)!!.state)
        val gone = newUser(UserState.DELETED)
        json(patch("/-_-api/v1/admin/users/${gone.loginId}"), a.token, """{"state":"active"}""").andExpect(status().isConflict)
        assertEquals(UserState.DELETED, users.findByLoginId(gone.loginId!!)!!.state)
        json(patch("/-_-api/v1/admin/users/${newUser().loginId}"), a.token, """{"state":"guest"}""").andExpect(status().isBadRequest)
    }

    @Test
    fun `상태를 바꾸면 바꾼 시각과 감사 기록이 남고 삭제하면 웹에서 지운 것처럼 개인정보와 담당을 정리한다`() {
        val a = admin(); val u = newUser(token = "bye-${++sequence}"); val id = u.id!!; val email = u.email!!
        json(patch("/-_-api/v1/admin/users/${u.loginId}"), a.token, """{"state":"locked"}""").andExpect(status().isOk)
        entityManager.flush(); entityManager.clear()
        assertNotNull(users.findById(id).get().lastStateModifiedDate)
        val project = projects.save(Project(owner = "eudel", name = "eudelp", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        val issue = issues.save(Issue(project = project, number = 1, title = "담당", state = State.OPEN, assignee = assignees.save(Assignee(user = users.findById(id).get(), project = project))))
        entityManager.flush(); entityManager.clear()
        json(patch("/-_-api/v1/admin/users/${u.loginId}"), a.token, """{"state":"deleted"}""").andExpect(status().isOk).andExpect(jsonPath("$.state").value("DELETED"))
        entityManager.flush(); entityManager.clear()
        val deleted = users.findById(id).get()
        assertTrue(deleted.name!!.startsWith("[DELETED]")); assertTrue(deleted.email != email); assertEquals("", deleted.password)
        assertNull(issues.findById(issue.id!!).get().assignee)
        val actions = auditLogs.findAll().filter { it.targetId == id.toString() }.map { it.action }
        assertTrue("site.user_state_changed" in actions && "site.user_deleted" in actions, actions.toString())
    }

    @Test
    fun `프로젝트의 유일한 관리자는 삭제하지 못한다 (웹과 같다)`() {
        val a = admin(); val u = newUser()
        val project = projects.save(Project(owner = "eusole", name = "eusolep", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        projectUsers.save(dev.yona.domain.project.ProjectUser(user = u, project = project, role = roles.findById(dev.yona.domain.enumeration.RoleType.MANAGER.id).get()))
        json(patch("/-_-api/v1/admin/users/${u.loginId}"), a.token, """{"state":"deleted"}""").andExpect(status().isConflict)
        assertEquals(UserState.ACTIVE, users.findByLoginId(u.loginId!!)!!.state)
    }

    @Test
    fun `조직의 유일한 관리자는 삭제하지 못한다 (웹과 같다)`() {
        val a = admin(); val u = newUser()
        val org = dev.yona.domain.project.Organization(name = "eusoleorg", created = java.util.Date()).also { entityManager.persist(it) }
        entityManager.persist(dev.yona.domain.project.OrganizationUser(user = u, organization = org, role = roles.findById(dev.yona.domain.enumeration.RoleType.ORG_ADMIN.id).get()))
        json(patch("/-_-api/v1/admin/users/${u.loginId}"), a.token, """{"state":"deleted"}""").andExpect(status().isConflict)
        assertEquals(UserState.ACTIVE, users.findByLoginId(u.loginId!!)!!.state)
    }
}
