package dev.yona.web.issue

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Assignee
import dev.yona.domain.issue.AssigneeRepository
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueEvent
import dev.yona.domain.issue.IssueRepository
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
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.http.MediaType
import dev.yona.domain.comment.IssueComment
import dev.yona.domain.comment.IssueCommentRepository
import dev.yona.domain.issue.IssueSharer
import java.time.LocalDate
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 이슈 화면이 쓰는 JSON API를 검증한다: 담당자 후보와 변경, 공유자 후보와 변경, 가중치, 변경 감지, 본문 갱신(체크리스트), 댓글 갱신.
 *
 * 원본: `app/controllers/api/IssueApi.java`.
 */
@AutoConfigureMockMvc
@Transactional
class IssueApiTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var given: dev.yona.support.TeamTestSupport
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var comments: IssueCommentRepository
    @Autowired private lateinit var assignees: AssigneeRepository
    @Autowired private lateinit var entityManager: EntityManager

    private var sequence = 0

    private fun newUser(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "ia$n", name = "ia$n", email = "ia$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    private fun newProject(scope: ProjectScope = ProjectScope.PUBLIC): Project {
        val n = ++sequence
        val project = projects.save(Project(owner = "ao$n", name = "ap$n", vcs = "GIT", projectScope = scope, lastIssueNumber = 1))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        return project
    }

    private fun join(user: User, project: Project): User {
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(RoleType.MEMBER.id).get()))
        return user
    }

    private fun issue(project: Project, author: User? = null, assignee: User? = null, body: String = "본문"): Issue = issues.save(
        Issue(
            project = project, number = 1, title = "제목", body = body, state = State.OPEN, authorId = author?.id, authorLoginId = author?.loginId, authorName = author?.name,
            assignee = assignee?.let { assignees.save(Assignee(user = it, project = project)) }, numOfComments = 0, weight = 0,
            createdDate = Date(1_700_000_000_000L), updatedDate = Date(1_700_000_000_000L)
        )
    )

    /** 일반 웹 경로 이름으로 옮긴 AJAX 주소이다(X-5, D-36). 시험이 쓰던 옛 `owners/.../projects/...` 꼬리(`issues/1/...`, `postlabel/1`, `posts/1/content`)를 새 주소로 바꾼다. */
    private fun api(project: Project, path: String) = "/${project.owner}/${project.name}/" +
        path.replaceFirst(Regex("^issues/"), "issue/").replace(Regex("^postlabel/(\\d+)"), "post/$1/label").replace(Regex("^posts/(\\d+)/content"), "post/$1/content")

    private fun json(builder: org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder, session: MockHttpSession?, body: String?) =
        mockMvc.perform(builder.apply { session?.let { session(it) } }.contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).apply { body?.let { content(it) } })

    private fun sha1(text: String) = java.security.MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    // --- 담당자 후보 ---

    @Test
    fun `담당자가 있는 이슈의 후보는 나, 작성자, 없음, 담당자 순이다`() {
        val project = newProject()
        val me = join(newUser(), project); val author = join(newUser(), project); val assignee = join(newUser(), project)
        issue(project, author = author, assignee = assignee)
        mockMvc.perform(get(api(project, "issues/1/assignableUsers")).session(login(me)).accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk)
            .andExpect(jsonPath("$[0].loginId").value(me.loginId)).andExpect(jsonPath("$[0].name").value("Assign to me"))
            .andExpect(jsonPath("$[1].loginId").value(author.loginId)).andExpect(jsonPath("$[1].name").value("Assign to author"))
            .andExpect(jsonPath("$[2].loginId").value("")).andExpect(jsonPath("$[2].name").value("No assignee"))
            .andExpect(jsonPath("$[3].loginId").value(assignee.loginId)).andExpect(jsonPath("$[3].type").value("user"))
    }

    @Test
    fun `로그인하지 않아도 나에게 할당 항목이 로그인 아이디 빈 문자열로 들어간다`() {
        val project = newProject()
        val author = join(newUser(), project)
        issue(project, author = author)
        // v1.6 addUserToUsersWithCustomName(UserApp.currentUser(), ...)는 익명 사용자(loginId "")도 넣는다.
        mockMvc.perform(get(api(project, "issues/1/assignableUsers")).accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk)
            .andExpect(jsonPath("$[0].name").value("Assign to me")).andExpect(jsonPath("$[0].loginId").value(""))
    }

    @Test
    fun `담당자가 없으면 나와 작성자가 먼저이다`() {
        val project = newProject()
        val me = join(newUser(), project); val author = join(newUser(), project)
        issue(project, author = author)
        mockMvc.perform(get(api(project, "issues/1/assignableUsers")).session(login(me)).accept(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$[0].name").value("Assign to me")).andExpect(jsonPath("$[1].name").value("Assign to author")).andExpect(jsonPath("$[2].type").value("user"))
        // 내가 작성자이면 작성자 항목이 없다.
        mockMvc.perform(get(api(project, "issues/1/assignableUsers")).session(login(author)).accept(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$[0].name").value("Assign to me")).andExpect(jsonPath("$[1].type").value("user"))
    }

    @Test
    fun `검색어가 있으면 활성 사용자를 찾고 JSON이 아니면 406이다`() {
        val project = newProject()
        val me = join(newUser(), project)
        issue(project, author = me)
        mockMvc.perform(get(api(project, "issues/1/assignableUsers")).param("query", me.loginId!!).session(login(me)).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk).andExpect(jsonPath("$[0].loginId").value(me.loginId))
        mockMvc.perform(get(api(project, "issues/1/assignableUsers")).session(login(me)).accept(MediaType.TEXT_HTML)).andExpect(status().isNotAcceptable)
    }

    @Test
    fun `비공개 프로젝트의 담당자 검색은 뒤에 가입한 구성원도 찾는다`() {
        val project = newProject(ProjectScope.PRIVATE)
        repeat(11) { newUser() }
        val member = join(newUser(), project)
        issue(project, author = member)
        val everyone = "ia"
        mockMvc.perform(get(api(project, "issues/1/assignableUsers")).param("query", everyone).session(login(member)).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].loginId").value(member.loginId)).andExpect(header().doesNotExist("Content-Range"))
    }

    // --- 담당자 변경 ---

    @Test
    fun `담당자 변경 응답의 이슈 경로는 요청 경로 변수를 구간마다 인코딩한다 (v1_6 역방향 라우트)`() {
        val project = newProject()
        project.name = "한글 프로젝트"; projects.save(project)
        val member = join(newUser(), project)
        issue(project, author = member)
        json(post("/{o}/{p}/issue/1/assignees", project.owner, project.name), login(member), """{"assignees":[""]}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.issue").value("/${project.owner}/%ED%95%9C%EA%B8%80%20%ED%94%84%EB%A1%9C%EC%A0%9D%ED%8A%B8/issue/1"))
    }

    @Test
    fun `담당자를 바꾸고 이벤트를 남긴다`() {
        val project = newProject()
        val member = join(newUser(), project); val target = join(newUser(), project)
        val i = issue(project, author = member)
        json(post(api(project, "issues/1/assignees")), login(member), """{"assignees":["${target.loginId}"]}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.assignee.loginId").value(target.loginId)).andExpect(jsonPath("$.assignee.name").value("${target.name}"))
            .andExpect(jsonPath("$.issue").value("/${project.owner}/${project.name}/issue/1"))
        entityManager.flush(); entityManager.clear()
        assertEquals(target.id, issues.findById(i.id!!).get().assignee?.user?.id)
        val events = entityManager.createQuery("select e from IssueEvent e", IssueEvent::class.java).resultList
        assertEquals(listOf(EventType.ISSUE_ASSIGNEE_CHANGED), events.map { it.eventType }); assertEquals(target.loginId, events.single().newValue)
    }

    @Test
    fun `빈 로그인 아이디는 담당자를 비우고 이름은 없음이다`() {
        val project = newProject()
        val member = join(newUser(), project)
        val i = issue(project, author = member, assignee = member)
        json(post(api(project, "issues/1/assignees")), login(member), """{"assignees":[""]}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.assignee.loginId").value("")).andExpect(jsonPath("$.assignee.name").value("None"))
        entityManager.flush(); entityManager.clear()
        assertNull(issues.findById(i.id!!).get().assignee)
    }

    @Test
    fun `담당자 변경의 잘못된 요청`() {
        val project = newProject()
        val member = join(newUser(), project)
        issue(project, author = member)
        val session = login(member)
        json(post(api(project, "issues/1/assignees")), session, """{"assignees":[]}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.message").value("No assignee"))
        mockMvc.perform(post(api(project, "issues/1/assignees")).session(session).contentType(MediaType.TEXT_PLAIN).content("x")).andExpect(status().isBadRequest)
    }

    @Test
    fun `권한이 없으면 담당자를 바꾸지 않고 403이다 (v1_6은 200으로 이슈 주소만 돌려줬다, A-459)`() {
        val project = newProject()
        val outsider = newUser()
        val i = issue(project)
        json(post(api(project, "issues/1/assignees")), login(outsider), """{"assignees":["${outsider.loginId}"]}""").andExpect(status().isForbidden)
        entityManager.flush(); entityManager.clear()
        assertNull(issues.findById(i.id!!).get().assignee)
    }

    @Test
    fun `비공개 프로젝트의 이슈 보조 API는 읽을 수 없는 사용자에게 403이다 (A-459)`() {
        val secret = newProject(ProjectScope.PRIVATE)
        val member = join(newUser(), secret); val outsider = newUser()
        issue(secret, author = member, body = "극비")
        val s = login(outsider)
        json(post(api(secret, "issues/1/detectChange")), s, """{"issueBodyChecksum":"x","numOfComments":0}""").andExpect(status().isForbidden)
        json(post(api(secret, "issues/1/commentNotiReceivers")), s, """{"comment":"@${member.loginId}"}""").andExpect(status().isForbidden)
        mockMvc.perform(get(api(secret, "issues/1/findSharer")).param("query", member.loginId!!).session(s).accept(MediaType.APPLICATION_JSON)).andExpect(status().isForbidden)
        // 구성원은 그대로 쓴다
        val ms = login(member)
        json(post(api(secret, "issues/1/detectChange")), ms, """{"issueBodyChecksum":"x","numOfComments":0}""").andExpect(status().isOk)
        json(post(api(secret, "issues/1/commentNotiReceivers")), ms, """{"comment":"hi"}""").andExpect(status().isOk)
    }

    @Test
    fun `댓글 추천은 그 이슈의 댓글에만 된다 (다른 프로젝트 경로로 비공개 댓글에 추천할 수 없다, A-459)`() {
        val open = newProject(); val secret = newProject(ProjectScope.PRIVATE)
        val member = join(newUser(), secret); val outsider = newUser()
        issue(open)
        val si = issue(secret, author = member)
        val c = comments.save(IssueComment(contents = "극비 댓글", createdDate = Date(), authorId = member.id, authorLoginId = member.loginId, authorName = member.name, issue = si, projectId = secret.id!!))
        entityManager.flush(); entityManager.clear()
        val s = login(outsider)
        mockMvc.perform(post("/${open.owner}/${open.name}/issue/1/comment/${c.id}/vote").session(s)).andExpect(status().isNotFound)
        entityManager.flush(); entityManager.clear()
        assertEquals(0, comments.findById(c.id!!).get().voters.size)
        // 같은 이슈의 댓글은 그대로 추천된다
        val ms = login(member)
        mockMvc.perform(post("/${secret.owner}/${secret.name}/issue/1/comment/${c.id}/vote").session(ms)).andExpect(status().is3xxRedirection)
    }

    // --- 공유자 ---

    @Test
    fun `사용자를 공유자로 추가하고 삭제한다`() {
        val project = newProject()
        val member = join(newUser(), project); val target = newUser()
        val i = issue(project, author = member)
        val session = login(member)
        json(post(api(project, "issues/1/share")), session, """{"sharer":{"loginId":"${target.loginId}","type":"user"},"action":"add"}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.action").value("added")).andExpect(jsonPath("$.sharer").value(target.name))
        entityManager.flush(); entityManager.clear()
        assertEquals(listOf(target.loginId), entityManager.createQuery("select s from IssueSharer s where s.issue.id = :id", IssueSharer::class.java).setParameter("id", i.id).resultList.map { it.loginId })
        json(post(api(project, "issues/1/share")), session, """{"sharer":{"loginId":"${target.loginId}","type":"user"},"action":"delete"}""").andExpect(jsonPath("$.action").value("deleted"))
        entityManager.flush(); entityManager.clear()
        assertEquals(0, entityManager.createQuery("select s from IssueSharer s where s.issue.id = :id", IssueSharer::class.java).setParameter("id", i.id).resultList.size)
    }

    @Test
    fun `공유자 변경은 알림 이벤트를 남기고 같은 사용자를 두 번 추가해도 한 번만 기록한다`() {
        val project = newProject()
        val member = join(newUser(), project); val target = newUser()
        val i = issue(project, author = member)
        val session = login(member)
        repeat(2) { json(post(api(project, "issues/1/share")), session, """{"sharer":{"loginId":"${target.loginId}","type":"user"},"action":"add"}""").andExpect(status().isOk) }
        entityManager.flush(); entityManager.clear()
        assertEquals(1, entityManager.createQuery("select s from IssueSharer s where s.issue.id = :id", IssueSharer::class.java).setParameter("id", i.id).resultList.size)
        val events = entityManager.createQuery("select e from IssueEvent e order by e.id", IssueEvent::class.java).resultList
        assertEquals(listOf(EventType.ISSUE_SHARER_CHANGED, EventType.ISSUE_SHARER_CHANGED), events.map { it.eventType })
        assertEquals("" to target.loginId, events[0].oldValue.orEmpty() to events[0].newValue)
    }

    @Test
    fun `프로젝트를 공유자로 추가하면 구성원이 모두 추가된다`() {
        val project = newProject(); val other = newProject()
        val member = join(newUser(), project); val a = join(newUser(), other); val b = join(newUser(), other)
        val i = issue(project, author = member)
        json(post(api(project, "issues/1/share")), login(member), """{"sharer":{"loginId":"${other.id}","type":"project"},"action":"add"}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.sharer").value(other.name))
        entityManager.flush(); entityManager.clear()
        assertEquals(setOf(a.loginId, b.loginId), entityManager.createQuery("select s from IssueSharer s where s.issue.id = :id", IssueSharer::class.java).setParameter("id", i.id).resultList.map { it.loginId }.toSet())
    }

    @Test
    fun `프로젝트를 공유자로 추가해도 사이트 관리자 역할 행은 빠진다 (v1_6 findMemberListByProject)`() {
        val project = newProject(); val other = newProject()
        val member = join(newUser(), project); val a = join(newUser(), other); val siteManager = newUser()
        projectUsers.save(ProjectUser(user = siteManager, project = other, role = roles.findById(RoleType.SITEMANAGER.id).get()))
        val i = issue(project, author = member)
        json(post(api(project, "issues/1/share")), login(member), """{"sharer":{"loginId":"${other.id}","type":"project"},"action":"add"}""").andExpect(status().isOk)
        entityManager.flush(); entityManager.clear()
        assertEquals(setOf(a.loginId), entityManager.createQuery("select s from IssueSharer s where s.issue.id = :id", IssueSharer::class.java).setParameter("id", i.id).resultList.map { it.loginId }.toSet())
    }

    @Test
    fun `읽을 수 없는 프로젝트를 공유자로 넣으면 없는 번호와 같게 거절하고 이름과 구성원을 알리지 않는다 (A-673)`() {
        val project = newProject(); val secret = newProject(ProjectScope.PRIVATE)
        val member = join(newUser(), project); join(newUser(), secret)
        val i = issue(project, author = member)
        json(post(api(project, "issues/1/share")), login(member), """{"sharer":{"loginId":"${secret.id}","type":"project"},"action":"add"}""").andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.message").value("Wrong sharer: ${secret.id}"))
        entityManager.flush(); entityManager.clear()
        assertEquals(0, entityManager.createQuery("select s from IssueSharer s where s.issue.id = :id", IssueSharer::class.java).setParameter("id", i.id).resultList.size)
    }

    @Test
    fun `공유자 변경의 오류`() {
        val project = newProject()
        val member = join(newUser(), project)
        issue(project, author = member)
        json(post(api(project, "issues/1/share")), login(newUser()), """{"sharer":{"loginId":"x","type":"user"},"action":"add"}""").andExpect(status().isForbidden).andExpect(jsonPath("$.message").value("Permission denied"))
        json(post(api(project, "issues/1/share")), login(member), """{"action":"add"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.message").value("No sharer"))
        json(post(api(project, "issues/1/share")), login(member), """{"sharer":{"loginId":"nobody-here","type":"user"},"action":"add"}""").andExpect(status().isBadRequest)
    }

    @Test
    fun `공유자를 로그인 아이디로 찾는다`() {
        val project = newProject()
        val member = join(newUser(), project); val a = newUser(); val b = newUser()
        val i = issue(project, author = member)
        entityManager.persist(IssueSharer(created = LocalDate.of(2020, 1, 2), loginId = a.loginId, user = a, issue = i))
        entityManager.persist(IssueSharer(created = LocalDate.of(2020, 1, 1), loginId = b.loginId, user = b, issue = i))
        entityManager.flush()
        mockMvc.perform(get(api(project, "issues/1/findSharer")).param("query", "${a.loginId},${b.loginId}").session(login(member)).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk).andExpect(jsonPath("$[0].loginId").value(b.loginId)).andExpect(jsonPath("$[1].loginId").value(a.loginId))
    }

    @Test
    fun `공유 가능한 사용자와 공개 프로젝트를 찾는다`() {
        val project = newProject(); val shared = newProject()
        val member = join(newUser(), project)
        issue(project, author = member)
        mockMvc.perform(get(api(project, "issues/1/sharableUsers")).param("query", member.loginId!!).session(login(member)).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk).andExpect(jsonPath("$[0].loginId").value(member.loginId)).andExpect(jsonPath("$[0].type").value("user"))
        mockMvc.perform(get(api(project, "issues/1/sharableUsers")).param("query", shared.name!!).session(login(member)).accept(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$[0].type").value("project")).andExpect(jsonPath("$[0].name").value("${shared.owner}/${shared.name}")).andExpect(jsonPath("$[0].loginId").value(shared.id))
    }

    // --- 댓글 알림 수신자 미리 보기 ---

    @Test
    fun `댓글 알림을 받을 사용자를 미리 보여 준다`() {
        val project = newProject()
        val author = join(newUser(), project); val commenter = join(newUser(), project); val mentioned = newUser()
        issue(project, author = author)
        json(post(api(project, "issues/1/commentNotiReceivers")), login(commenter), """{"comment":"확인 @${mentioned.loginId}","parentCommentId":""}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.receivers.length()").value(2)).andExpect(jsonPath("$.receivers[0].loginId").value(author.loginId)).andExpect(jsonPath("$.receivers[0].type").value("user"))
            .andExpect(jsonPath("$.receivers[1].loginId").value(mentioned.loginId)).andExpect(jsonPath("$.receivers[0].pureNameOnly").isString)
    }

    @Test
    fun `한 줄 댓글이면 부모 댓글 작성자가 수신자이다`() {
        val project = newProject()
        val author = join(newUser(), project); val parentAuthor = join(newUser(), project); val commenter = join(newUser(), project)
        val i = issue(project, author = author)
        val parent = comments.save(IssueComment(contents = "부모", createdDate = Date(), authorId = parentAuthor.id, authorLoginId = parentAuthor.loginId, authorName = parentAuthor.name, issue = i, projectId = project.id!!))
        json(post(api(project, "issues/1/commentNotiReceivers")), login(commenter), """{"comment":"답","parentCommentId":"${parent.id}"}""")
            .andExpect(jsonPath("$.receivers.length()").value(1)).andExpect(jsonPath("$.receivers[0].loginId").value(parentAuthor.loginId))
    }

    @Test
    fun `수신자 미리 보기는 볼 수 없는 조직과 팀과 프로젝트의 구성원을 알리지 않고 이슈를 읽을 수 없는 사람도 뺀다`() {
        val organization = given.organization(); val secret = given.project(organization); val teammate = given.orgUser(organization); given.put(given.team(organization, "crew"), teammate)
        val secretMember = given.user().also { given.join(it, secret) }; val stranger = newUser(); val open = newProject(); val i = issue(open)
        val parent = comments.save(IssueComment(contents = "@${secret.owner}/${secret.name}", createdDate = Date(), authorId = i.authorId, authorLoginId = i.authorLoginId, issue = i, projectId = open.id!!))
        fun preview(viewer: User, comment: String, parentId: Any = "", project: Project = open): Set<String> {
            val body = json(post(api(project, "issues/1/commentNotiReceivers")), login(viewer), """{"comment":"$comment","parentCommentId":"$parentId"}""").andExpect(status().isOk).andReturn().response.contentAsString
            return Regex("\"loginId\":\"([^\"]+)\"").findAll(body).map { it.groupValues[1] }.toSet() - setOf(i.authorLoginId.orEmpty())
        }
        val insider = given.orgUser(organization).also { given.join(it, secret) }
        for ((text, member) in listOf("@${organization.name}" to teammate, "@${organization.name}/crew" to teammate, "@${secret.owner}/${secret.name}" to secretMember)) {
            assertEquals(emptySet(), preview(stranger, text), "밖의 사람: $text"); assertTrue(member.loginId in preview(insider, text), "안의 사람: $text")
        }
        assertEquals(emptySet(), preview(stranger, "답", parent.id!!), "부모 댓글의 멘션"); assertTrue(secretMember.loginId in preview(insider, "답", parent.id!!))
        val closed = newProject(ProjectScope.PRIVATE); issue(closed); val writer = join(newUser(), closed)
        assertEquals(emptySet(), preview(writer, "@${stranger.loginId}", project = closed), "읽을 수 없는 사람은 알림을 받지 않는다")
    }

    @Test
    fun `수신자 미리 보기의 오류`() {
        val project = newProject()
        issue(project)
        mockMvc.perform(post(api(project, "issues/1/commentNotiReceivers")).session(login(newUser())).contentType(MediaType.TEXT_PLAIN).content("x")).andExpect(status().isBadRequest)
        json(post(api(project, "issues/9/commentNotiReceivers")), login(newUser()), """{"comment":"x"}""").andExpect(status().isNotFound)
    }

    // --- 번역 ---

    @Test
    fun `번역 API를 설정하지 않았으면 412이다`() {
        mockMvc.perform(post("/translation").session(login(newUser())).contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).content("""{"owner":"a","projectName":"b","type":"issue","number":1}"""))
            .andExpect(status().isPreconditionFailed).andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN)).andExpect(content().string("Precondition Failed"))
    }

    // --- 가중치 ---

    @Test
    fun `가중치를 올리고 내린다`() {
        val project = newProject()
        val member = join(newUser(), project)
        val i = issue(project, author = member)
        val session = login(member)
        mockMvc.perform(post(api(project, "issues/1/upvoteWeight")).session(session)).andExpect(status().isOk).andExpect(jsonPath("$.weight").value(1))
        mockMvc.perform(post(api(project, "issues/1/upvoteWeight")).session(session)).andExpect(jsonPath("$.weight").value(2))
        mockMvc.perform(post(api(project, "issues/1/downvoteWeight")).session(session)).andExpect(jsonPath("$.weight").value(1))
        entityManager.flush(); entityManager.clear()
        assertEquals(1, issues.findById(i.id!!).get().weight)
        mockMvc.perform(post(api(project, "issues/1/upvoteWeight")).session(login(newUser()))).andExpect(status().isForbidden).andExpect(jsonPath("$.message").value("Permission denied"))
    }

    // --- 변경 감지 ---

    @Test
    fun `변경 감지는 본문과 댓글 수의 변화를 알린다`() {
        val project = newProject()
        val member = join(newUser(), project); val writer = join(newUser(), project)
        val i = issue(project, author = member, body = "원문")
        val c = comments.save(IssueComment(contents = "새 댓글", createdDate = Date(), authorId = writer.id, authorLoginId = writer.loginId, authorName = writer.name, issue = i, projectId = project.id!!))
        entityManager.flush(); entityManager.clear()
        json(post(api(project, "issues/1/detectChange")), login(member), """{"issueBodyChecksum":"${sha1("원문")}","numOfComments":0,"lastUpdateDate":0}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.issueBodyChanged").value(false)).andExpect(jsonPath("$.numOfComments").value(1)).andExpect(jsonPath("$.commentAuthorName").value(writer.name))
            .andExpect(jsonPath("$.issueBodyChecksum").value(sha1("원문"))).andExpect(jsonPath("$.issueUpdateDate").value(1_700_000_000_000L)).andExpect(jsonPath("$.result").value("ok"))
        json(post(api(project, "issues/1/detectChange")), login(member), """{"issueBodyChecksum":"x","numOfComments":1}""")
            .andExpect(jsonPath("$.issueBodyChanged").value(true)).andExpect(jsonPath("$.commentAuthorName").doesNotExist())
        assertNotNull(c.id)
    }

    @Test
    fun `변경 감지의 오류`() {
        val project = newProject()
        issue(project)
        json(post(api(project, "issues/1/detectChange")), null, """{}""").andExpect(status().isUnauthorized).andExpect(jsonPath("$.message").value("unauthorized request"))
        mockMvc.perform(post(api(project, "issues/1/detectChange")).session(login(newUser())).contentType(MediaType.TEXT_PLAIN).content("x")).andExpect(status().isBadRequest)
    }

    // --- 본문 갱신 (체크리스트) ---

    @Test
    fun `본문을 갱신한다`() {
        val project = newProject()
        val member = join(newUser(), project)
        val i = issue(project, author = member, body = "- [ ] 할 일")
        json(patch(api(project, "issues/1/content")), login(member), """{"content":"- [x] 할 일","original":"- [ ] 할 일"}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.body").value("- [x] 할 일")).andExpect(jsonPath("$.number").value(1)).andExpect(jsonPath("$.owner").value(project.owner)).andExpect(jsonPath("$.type").value("ISSUE_POST"))
        entityManager.flush(); entityManager.clear()
        assertEquals("- [x] 할 일", issues.findById(i.id!!).get().body)
    }

    @Test
    fun `다른 사람이 먼저 고쳤으면 409와 저장된 내용을 돌려준다`() {
        val project = newProject()
        val member = join(newUser(), project)
        issue(project, author = member, body = "현재")
        json(patch(api(project, "issues/1/content")), login(member), """{"content":"내 것","original":"옛날"}""").andExpect(status().isConflict)
            .andExpect(jsonPath("$.message").value("Already modified by someone.")).andExpect(jsonPath("$.storedContent").value("현재"))
    }

    @Test
    fun `줄 끝 문자와 앞뒤 공백은 같은 본문으로 본다`() {
        val project = newProject()
        val member = join(newUser(), project)
        issue(project, author = member, body = "가\n나")
        json(patch(api(project, "issues/1/content")), login(member), """{"content":"다","original":" 가\r\n나 "}""").andExpect(status().isOk)
    }

    @Test
    fun `본문 갱신의 오류`() {
        val project = newProject()
        val member = join(newUser(), project)
        issue(project, author = member)
        json(patch(api(project, "issues/1/content")), null, """{"content":"a","original":"b"}""").andExpect(status().isUnauthorized)
        json(patch(api(project, "issues/1/content")), login(newUser()), """{"content":"a","original":"본문"}""").andExpect(status().isForbidden).andExpect(jsonPath("$.message").value("Forbidden request"))
        mockMvc.perform(patch(api(project, "issues/1/content")).session(login(member)).contentType(MediaType.TEXT_PLAIN).content("x")).andExpect(status().isBadRequest)
    }

    // --- 댓글 갱신 ---

    @Test
    fun `댓글을 갱신한다`() {
        val project = newProject()
        val member = join(newUser(), project)
        val i = issue(project, author = member)
        val c = comments.save(IssueComment(contents = "처음", createdDate = Date(), authorId = member.id, authorLoginId = member.loginId, authorName = member.name, issue = i, projectId = project.id!!))
        val session = login(member)
        json(patch("/${project.owner}/${project.name}/issue/1/comments/${c.id}"), session, """{"content":"고침","original":"처음"}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.result.id").value(c.id)).andExpect(jsonPath("$.result.contents").value("고침")).andExpect(jsonPath("$.result.author.loginId").value(member.loginId)).andExpect(jsonPath("$.result.author.id").value(member.id))
        json(put(api(project, "issues/1/comments/${c.id}")), session, """{"content":"또","original":"고침"}""").andExpect(status().isOk).andExpect(jsonPath("$.result.contents").value("또"))
        entityManager.flush(); entityManager.clear()
        assertEquals("또", comments.findById(c.id!!).get().contents)
    }

    @Test
    fun `권한이 없으면 충돌 응답으로 댓글 원문을 알려 주지 않고 403이다 (C093, C056)`() {
        val project = newProject(ProjectScope.PRIVATE)
        val member = join(newUser(), project)
        val i = issue(project, author = member)
        val c = comments.save(IssueComment(contents = "비밀 댓글", createdDate = Date(), authorId = member.id, authorLoginId = member.loginId, authorName = member.name, issue = i, projectId = project.id!!))
        val url = "/${project.owner}/${project.name}/issue/1/comments/${c.id}"
        // v1.6은 충돌 검사를 권한 검사보다 먼저 해서, 틀린 original을 보내면 구성원이 아니어도 409와 함께 원문(storedContent)을 돌려받았다
        val response = json(patch(url), login(newUser()), """{"content":"x","original":"틀림"}""").andReturn().response
        assertEquals(403, response.status, response.contentAsString)
        assertTrue(!response.contentAsString.contains("비밀 댓글"), response.contentAsString)
    }

    @Test
    fun `댓글 갱신의 충돌과 권한`() {
        val project = newProject()
        val member = join(newUser(), project); val other = join(newUser(), project)
        val i = issue(project, author = member)
        val c = comments.save(IssueComment(contents = "현재", createdDate = Date(), authorId = member.id, authorLoginId = member.loginId, authorName = member.name, issue = i, projectId = project.id!!))
        val url = "/${project.owner}/${project.name}/issue/1/comments/${c.id}"
        json(patch(url), login(member), """{"content":"x","original":"옛날"}""").andExpect(status().isConflict).andExpect(jsonPath("$.storedContent").value("현재"))
        json(patch(url), login(newUser()), """{"content":"x","original":"현재"}""").andExpect(status().isForbidden).andExpect(jsonPath("$.message").value("Forbidden request"))
        json(patch(url), null, """{"content":"x","original":"현재"}""").andExpect(status().isUnauthorized)
        assertNotNull(other.id)
    }

    @Test
    fun `남의 초안은 댓글 수와 참여자 같은 주변 정보도 없는 이슈처럼 404이다 (A-711)`() {
        val project = newProject(); val author = join(newUser(), project); val other = join(newUser(), project)
        issue(project, author = author, body = "비밀").also { it.isDraft = true; issues.save(it) }
        fun check(user: User, expected: Int) {
            val s = login(user)
            json(post(api(project, "issues/1/detectChange")), s, """{"issueBodyChecksum":"x","numOfComments":0}""").andExpect(status().`is`(expected))
            json(post(api(project, "issues/1/commentNotiReceivers")), s, """{"comment":"hi"}""").andExpect(status().`is`(expected))
            mockMvc.perform(get(api(project, "issues/1/findSharer")).param("query", author.loginId!!).session(s).accept(MediaType.APPLICATION_JSON)).andExpect(status().`is`(expected))
            mockMvc.perform(get(api(project, "issues/1/assignableUsers")).session(s).accept(MediaType.APPLICATION_JSON)).andExpect(status().`is`(expected))
        }
        check(other, 404); check(author, 200)
    }

    @Test
    fun `남의 초안과 그 댓글에는 추천할 수 없다 (A-711)`() {
        val project = newProject(); val author = join(newUser(), project); val other = join(newUser(), project)
        val i = issue(project, author = author, body = "비밀").also { it.isDraft = true; issues.save(it) }
        val comment = comments.save(IssueComment(contents = "댓글", createdDate = java.util.Date(), authorId = author.id, authorLoginId = author.loginId, authorName = author.name, issue = i, projectId = project.id!!))
        fun vote(user: User, path: String) = mockMvc.perform(post("/${project.owner}/${project.name}/issue/1/$path").session(login(user))).andReturn().response.status
        assertEquals(listOf(404, 404), listOf("vote", "unvote").map { vote(other, it) })
        assertEquals(listOf(303, 303), listOf("vote", "unvote").map { vote(author, it) })
        vote(other, "comment/${comment.id}/vote"); entityManager.flush(); entityManager.clear()
        assertTrue(comments.findById(comment.id!!).get().voters.isEmpty())
    }

    @Test
    fun `비공개 프로젝트의 이슈만 공유받은 사람도 댓글을 쓰는 동안 받을 사람과 변경을 볼 수 있다`() {
        val secret = newProject(ProjectScope.PRIVATE); val member = join(newUser(), secret); val guest = newUser()
        val shared = issue(secret, author = member)
        entityManager.persist(IssueSharer(created = java.time.LocalDate.now(), loginId = guest.loginId, user = guest, issue = shared)); entityManager.flush(); entityManager.clear()
        val s = login(guest)
        json(post(api(secret, "issues/${shared.number}/commentNotiReceivers")), s, """{"comment":"hi"}""").andExpect(status().isOk)
        json(post(api(secret, "issues/${shared.number}/detectChange")), s, """{"issueBodyChecksum":"x","numOfComments":0}""").andExpect(status().isOk)
    }
}
