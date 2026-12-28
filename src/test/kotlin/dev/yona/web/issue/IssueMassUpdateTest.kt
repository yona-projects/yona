package dev.yona.web.issue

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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.text.SimpleDateFormat
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 일괄 변경(`POST /:user/:project/issues`)을 검증한다. 목록의 일괄 변경 막대와 이슈 보기의 오른쪽 창이 같은 주소를 쓴다.
 *
 * 원본: `app/controllers/IssueApp.java:389-560`, `app/models/IssueMassUpdate.java`.
 */
@AutoConfigureMockMvc
@Transactional
@org.springframework.test.context.event.RecordApplicationEvents
class IssueMassUpdateTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var milestones: MilestoneRepository
    @Autowired private lateinit var labels: IssueLabelRepository
    @Autowired private lateinit var categories: IssueLabelCategoryRepository
    @Autowired private lateinit var assignees: AssigneeRepository
    @Autowired private lateinit var entityManager: EntityManager

    private var sequence = 0

    private fun newUser(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "im$n", name = "im$n", email = "im$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    private fun newProject(): Project {
        val n = ++sequence
        val project = projects.save(Project(owner = "mo$n", name = "mp$n", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 0))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        return project
    }

    private fun join(user: User, project: Project): User {
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(RoleType.MEMBER.id).get()))
        return user
    }

    @Autowired private lateinit var events: org.springframework.test.context.event.ApplicationEvents

    private fun issue(project: Project, number: Long, author: User? = null, draft: Boolean = false, state: State = State.OPEN, assignee: User? = null, milestone: Milestone? = null, issueLabels: Set<IssueLabel> = emptySet()): Issue {
        project.lastIssueNumber = maxOf(project.lastIssueNumber ?: 0, number); projects.save(project)
        return issues.save(
            Issue(
                project = project, number = number, title = "제목 $number", body = "본문", state = if (draft) State.DRAFT else state, isDraft = draft, authorId = author?.id, authorLoginId = author?.loginId,
                authorName = author?.name, assignee = assignee?.let { assignees.save(Assignee(user = it, project = project)) }, milestone = milestone, labels = issueLabels.toMutableSet(),
                numOfComments = 0, weight = 0, createdDate = Date(1_700_000_000_000L), updatedDate = Date(1_700_000_000_000L)
            )
        )
    }

    private fun post(project: Project, session: MockHttpSession?, vararg params: Pair<String, String>, json: Boolean = true) =
        mockMvc.perform(
            post("/${project.owner}/${project.name}/issues").apply { session?.let { session(it) } }
                .header("Accept", if (json) "application/json" else "text/html").header("Referer", "http://localhost/back")
                .apply { params.forEach { (k, v) -> param(k, v) } }
        )

    private fun reload(i: Issue): Issue { entityManager.flush(); entityManager.clear(); return issues.findById(i.id!!).get() }

    @Test
    fun `상태를 한꺼번에 바꾸고 이벤트를 남긴다`() {
        val project = newProject(); val member = join(newUser(), project)
        val a = issue(project, 1); val b = issue(project, 2)
        post(project, login(member), "issues[0].id" to a.id.toString(), "issues[1].id" to b.id.toString(), "state" to "CLOSED").andExpect(status().isOk).andExpect(content().string("{}"))
        assertEquals(State.CLOSED, reload(a).state); assertEquals(State.CLOSED, reload(b).state)
        val types = entityManager.createQuery("select e.eventType from IssueEvent e", EventType::class.java).resultList
        assertEquals(listOf(EventType.ISSUE_STATE_CHANGED, EventType.ISSUE_STATE_CHANGED), types)
    }

    @Test
    fun `담당자를 지정하고 -1이면 비운다`() {
        val project = newProject(); val member = join(newUser(), project); val target = join(newUser(), project)
        val a = issue(project, 1)
        val session = login(member)
        post(project, session, "issues[0].id" to a.id.toString(), "assignee.id" to target.id.toString()).andExpect(status().isOk)
        assertEquals(target.id, reload(a).assignee?.user?.id)
        post(project, session, "issues[0].id" to a.id.toString(), "assignee.id" to "-1").andExpect(status().isOk)
        assertNull(reload(a).assignee)
        val types = entityManager.createQuery("select e.eventType from IssueEvent e", EventType::class.java).resultList
        assertTrue(types.all { it == EventType.ISSUE_ASSIGNEE_CHANGED })
    }

    @Test
    fun `마일스톤을 지정하고 -1이면 비운다`() {
        val project = newProject(); val member = join(newUser(), project)
        val m = milestones.save(Milestone(project = project, title = "v1", state = State.OPEN))
        val a = issue(project, 1)
        val session = login(member)
        post(project, session, "issues[0].id" to a.id.toString(), "milestone.id" to m.id.toString()).andExpect(status().isOk)
        assertEquals(m.id, reload(a).milestone?.id)
        val events = entityManager.createQuery("select e from IssueEvent e order by e.id", IssueEvent::class.java).resultList
        assertEquals(listOf("-1" to m.id.toString()), events.map { it.oldValue to it.newValue })
        post(project, session, "issues[0].id" to a.id.toString(), "milestone.id" to "-1").andExpect(status().isOk)
        assertNull(reload(a).milestone)
        // 곧바로 되돌리면 연달아 바꾼 이벤트는 서로 지워진다.
        assertEquals(0, entityManager.createQuery("select e from IssueEvent e", IssueEvent::class.java).resultList.size)
    }

    @Test
    fun `마일스톤이 없는 이슈에 마일스톤 없음을 지정해도 변경 이벤트를 남긴다`() {
        val project = newProject(); val member = join(newUser(), project)
        val a = issue(project, 1)
        // v1.6 IssueApp.isMilestoneChanged는 새 마일스톤(-1)이 null이 아니고 옛 마일스톤이 null이면 변경으로 본다
        post(project, login(member), "issues[0].id" to a.id.toString(), "milestone.id" to "-1").andExpect(status().isOk)
        assertNull(reload(a).milestone)
        val events = entityManager.createQuery("select e from IssueEvent e order by e.id", IssueEvent::class.java).resultList
        assertEquals(listOf("-1" to "-1"), events.map { it.oldValue to it.newValue })
    }

    @Test
    fun `라벨을 붙이고 뗀다`() {
        val project = newProject(); val member = join(newUser(), project)
        val category = categories.save(IssueLabelCategory(project = project, name = "c", isExclusive = false))
        val x = labels.save(IssueLabel(project = project, category = category, name = "x", color = "#fff"))
        val y = labels.save(IssueLabel(project = project, category = category, name = "y", color = "#000"))
        val a = issue(project, 1, issueLabels = setOf(y))
        post(project, login(member), "issues[0].id" to a.id.toString(), "attachingLabelIds[]" to x.id.toString(), "detachingLabelIds" to y.id.toString()).andExpect(status().isOk)
        assertEquals(setOf(x.id), reload(a).labels.map { it.id }.toSet())
        val event = entityManager.createQuery("select e from IssueEvent e", IssueEvent::class.java).singleResult
        assertEquals(EventType.ISSUE_LABEL_CHANGED, event.eventType)
        assertEquals("c - x #fff", event.newValue); assertEquals("c - y #000", event.oldValue)
    }

    @Test
    fun `마감일을 바꾸면 마감 문구를 JSON으로 돌려준다`() {
        val project = newProject(); val member = join(newUser(), project)
        val a = issue(project, 1)
        post(project, login(member), "issues[0].id" to a.id.toString(), "dueDate" to "2001-02-03", "isDueDateChanged" to "true")
            .andExpect(status().isOk).andExpect(jsonPath("$.isOverDue").value(true)).andExpect(jsonPath("$.dueDateMsg").isString)
        assertEquals("2001-02-03 23:59:59", SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(reload(a).dueDate!!))
        post(project, login(member), "issues[0].id" to a.id.toString(), "dueDate" to "", "isDueDateChanged" to "true").andExpect(status().isOk)
        assertNull(reload(a).dueDate)
    }

    @Test
    fun `닫힌 이슈의 지난 마감일은 부호가 있는 날수로 돌려준다 (v1_6 Issue_until)`() {
        val project = newProject(); val member = join(newUser(), project)
        val closed = issue(project, 1, state = State.CLOSED); val open = issue(project, 2)
        val threeDaysAgo = java.time.LocalDate.now().minusDays(3).toString()
        // 닫힌 이슈는 isOverDueDate가 false라 until()이 오늘에서 마감일까지의 부호 있는 날수를 낸다
        post(project, login(member), "issues[0].id" to closed.id.toString(), "dueDate" to threeDaysAgo, "isDueDateChanged" to "true")
            .andExpect(status().isOk).andExpect(jsonPath("$.isOverDue").value(false)).andExpect(jsonPath("$.dueDateMsg").value("-3 days"))
        // 열린 이슈는 지남(Overdue)이다
        post(project, login(member), "issues[0].id" to open.id.toString(), "dueDate" to threeDaysAgo, "isDueDateChanged" to "true")
            .andExpect(status().isOk).andExpect(jsonPath("$.isOverDue").value(true))
    }

    @Test
    fun `초안은 건너뛴다`() {
        val project = newProject(); val member = join(newUser(), project)
        val d = issue(project, 1, draft = true)
        post(project, login(member), "issues[0].id" to d.id.toString(), "state" to "CLOSED").andExpect(status().isOk)
        assertEquals(State.DRAFT, reload(d).state)
    }

    @Test
    fun `삭제를 함께 보내면 지운다`() {
        val project = newProject(); val member = join(newUser(), project)
        val a = issue(project, 1, author = member)
        post(project, login(member), "issues[0].id" to a.id.toString(), "delete" to "true").andExpect(status().isOk)
        entityManager.flush(); entityManager.clear()
        assertTrue(issues.findById(a.id!!).isEmpty)
    }

    @Test
    fun `일부만 삭제할 권한이 있으면 지운 것은 지우고 403이 아니라 정상 응답이다 (C046)`() {
        val project = newProject(); val member = join(newUser(), project)
        val mine = issue(project, 1, author = member); val others = issue(project, 2, author = newUser())
        post(project, login(member), "issues[0].id" to mine.id.toString(), "issues[1].id" to others.id.toString(), "delete" to "true").andExpect(status().isOk)
        entityManager.flush(); entityManager.clear()
        assertTrue(issues.findById(mine.id!!).isEmpty)
        assertTrue(issues.findById(others.id!!).isPresent)
    }

    @Test
    fun `일괄 삭제는 삭제 알림과 웹훅을 만들지 않는다`() {
        val project = newProject(); val member = join(newUser(), project)
        val a = issue(project, 1, author = member)
        post(project, login(member), "issues[0].id" to a.id.toString(), "delete" to "true").andExpect(status().isOk)
        // v1.6 massUpdate는 issue.delete()만 부르고 NotificationEvent.afterIssueDeleted, 웹훅은 deleteIssue 액션에만 있다.
        assertEquals(0, events.stream(dev.yona.domain.issue.IssueDeletedActivity::class.java).count())
    }

    @Test
    fun `권한이 없으면 403이다`() {
        val project = newProject()
        val a = issue(project, 1)
        post(project, login(newUser()), "issues[0].id" to a.id.toString(), "state" to "CLOSED").andExpect(status().isForbidden)
        post(project, null, "issues[0].id" to a.id.toString(), "state" to "CLOSED").andExpect(status().isForbidden)
        assertEquals(State.OPEN, reload(a).state)
    }

    @Test
    fun `이슈를 보내지 않으면 400이다`() {
        val project = newProject(); val member = join(newUser(), project)
        post(project, login(member), "state" to "CLOSED").andExpect(status().isBadRequest)
    }

    @Test
    fun `이슈 일괄 변경은 열림과 닫힘만 받는다 (v1_6은 DRAFT, MERGED 같은 값도 받아 이슈가 초안이 되었다, 고쳤다, issue-F9)`() {
        val project = newProject(); val member = join(newUser(), project)
        val a = issue(project, 1)
        for (bad in listOf("DRAFT", "MERGED", "REJECTED", "ALL", "CONFLICT", "RESOLVED")) {
            post(project, login(member), "issues[0].id" to a.id.toString(), "state" to bad).andExpect(status().isBadRequest)
                .andExpect(content().string(readable("Input validation check error")))
        }
        assertEquals(State.OPEN, reload(a).state)
        post(project, login(member), "issues[0].id" to a.id.toString(), "state" to "CLOSED").andExpect(status().isOk)
    }

    @Test
    fun `같은 배타 분류의 라벨을 한꺼번에 둘 붙이려 하면 400이다 (v1_6은 서버에서 막지 않아 화면이 막던 규칙을 API로 우회했다, 고쳤다, issue-F9)`() {
        val project = newProject(); val member = join(newUser(), project)
        val a = issue(project, 1)
        val exclusive = categories.save(IssueLabelCategory(project = project, name = "e", isExclusive = true))
        val x = labels.save(IssueLabel(project = project, category = exclusive, name = "x", color = "#fff"))
        val y = labels.save(IssueLabel(project = project, category = exclusive, name = "y", color = "#000"))
        post(project, login(member), "issues[0].id" to a.id.toString(), "attachingLabelIds" to x.id.toString(), "attachingLabelIds" to y.id.toString())
            .andExpect(status().isBadRequest).andExpect(content().string(readable("You selected more than one label from a category that allows only one.")))
        post(project, login(member), "issues[0].id" to a.id.toString(), "attachingLabelIds" to x.id.toString()).andExpect(status().isOk)
    }

    /** 화면 이동으로 보내는 폼의 오류이다. 사람이 읽을 문장이 든 HTML 화면이고 JSON이 아니다. */
    private fun readable(text: String) = org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.containsString("<html"), org.hamcrest.Matchers.containsString(text), org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Invalid value")))

    @Test
    fun `고른 이슈가 없거나 마감일이 틀리면 JSON이 아니라 읽을 수 있는 오류 화면이다`() {
        val project = newProject(); val member = join(newUser(), project); val a = issue(project, 1)
        post(project, login(member), "state" to "CLOSED").andExpect(status().isBadRequest).andExpect(content().string(readable("Select the issues to change.")))
        post(project, login(member), "issues[0].id" to a.id.toString(), "isDueDateChanged" to "true", "dueDate" to "2026-13-40").andExpect(status().isBadRequest).andExpect(content().string(readable("Issue due date is not valid date type.")))
    }

    @Test
    fun `상태가 열거형 이름이 아니면 400 Invalid value이다 (v1_6 폼 바인딩)`() {
        val project = newProject(); val member = join(newUser(), project)
        val a = issue(project, 1)
        for (bad in listOf("closed", "Closed", "1", "nope")) {
            post(project, login(member), "issues[0].id" to a.id.toString(), "state" to bad).andExpect(status().isBadRequest)
                .andExpect(content().string(readable("Input validation check error")))
        }
        post(project, login(member), "issues[0].id" to a.id.toString(), "state" to "").andExpect(status().isOk)
        assertEquals(State.OPEN, reload(a).state)
    }

    @Test
    fun `없는 이슈 번호가 있으면 500이 아니라 404이고 아무것도 바꾸지 않는다 (R-127)`() {
        val project = newProject(); val member = join(newUser(), project)
        post(project, login(member), "issues[0].id" to "999999", "state" to "CLOSED").andExpect(status().isNotFound)
    }

    @Test
    fun `JSON을 원하지 않으면 보낸 곳으로 되돌린다`() {
        val project = newProject(); val member = join(newUser(), project)
        val a = issue(project, 1)
        post(project, login(member), "issues[0].id" to a.id.toString(), "state" to "CLOSED", json = false).andExpect(status().isSeeOther).andExpect(header().string("Location", "http://localhost/back"))
    }

    @Test
    fun `다른 사이트가 Referer이면 따라가지 않고 이슈 목록으로 간다 (v1_6은 그대로 이동하는 열린 리다이렉트였다, 고쳤다, issue-F23)`() {
        val project = newProject(); val member = join(newUser(), project)
        val a = issue(project, 1)
        mockMvc.perform(
            post("/${project.owner}/${project.name}/issues").session(login(member)).header("Accept", "text/html").header("Referer", "http://evil.example/x")
                .param("issues[0].id", a.id.toString()).param("state", "CLOSED")
        ).andExpect(status().isSeeOther).andExpect(header().string("Location", "/${project.owner}/${project.name}/issues"))
    }

    @Test
    fun `경로의 프로젝트에 속하지 않은 이슈는 404이고 바꾸지 않는다 (v1_6은 이슈만 보고 바꿨다, 고쳤다, issue-F9 b)`() {
        val project = newProject(); val other = newProject(); val member = join(join(newUser(), project), other)
        val foreign = issue(other, 1)
        post(project, login(member), "issues[0].id" to foreign.id.toString(), "state" to "CLOSED").andExpect(status().isNotFound)
        assertEquals(State.OPEN, reload(foreign).state)
    }

    @Test
    fun `다른 프로젝트의 라벨은 붙이지 않는다 (v1_6은 붙였다, 고쳤다, issue-F9 c)`() {
        val project = newProject(); val other = newProject(); val member = join(newUser(), project)
        val category = categories.save(IssueLabelCategory(project = other, name = "c", isExclusive = false))
        val foreignLabel = labels.save(IssueLabel(project = other, category = category, name = "x", color = "#fff"))
        val a = issue(project, 1)
        post(project, login(member), "issues[0].id" to a.id.toString(), "attachingLabelIds[]" to foreignLabel.id.toString()).andExpect(status().isOk)
        assertTrue(reload(a).labels.isEmpty())
    }

    @Test
    fun `붙어 있지 않은 라벨을 떼라고 해도 그 라벨의 이름을 이벤트에 남기지 않는다`() {
        val project = newProject(); val secret = newProject().also { it.projectScope = ProjectScope.PRIVATE; projects.save(it) }; val author = newUser()
        val hidden = labels.save(IssueLabel(project = secret, category = categories.save(IssueLabelCategory(project = secret, name = "비밀 분류", isExclusive = false)), name = "비밀 라벨", color = "#fff"))
        val own = labels.save(IssueLabel(project = project, category = categories.save(IssueLabelCategory(project = project, name = "c", isExclusive = false)), name = "x", color = "#fff"))
        val a = issue(project, 1, author = author, issueLabels = setOf(own))
        fun changes() = entityManager.createQuery("select e from IssueEvent e where e.issue.id = :id", dev.yona.domain.issue.IssueEvent::class.java).setParameter("id", a.id).resultList
        post(project, login(author), "issues[0].id" to a.id.toString(), "detachingLabelIds" to hidden.id.toString(), "attachingLabelIds" to own.id.toString()).andExpect(status().isOk)
        assertEquals(emptyList(), changes().map { it.oldValue to it.newValue })
        post(project, login(author), "issues[0].id" to a.id.toString(), "detachingLabelIds" to hidden.id.toString(), "detachingLabelIds[]" to own.id.toString()).andExpect(status().isOk)
        assertEquals(listOf("c - x #fff"), changes().map { it.oldValue })
    }

    @Test
    fun `일괄 삭제도 다른 사람의 댓글이 있는 이슈는 남기고 지우지 못했다고 알린다`() {
        val project = newProject(); val member = join(newUser(), project); val other = newUser()
        val kept = issue(project, 1, author = member); val gone = issue(project, 2, author = member)
        entityManager.persist(dev.yona.domain.comment.IssueComment(contents = "남의 댓글", createdDate = Date(), authorId = other.id, authorLoginId = other.loginId, issue = kept, projectId = project.id!!)); entityManager.flush()
        val both = post(project, login(member), "issues[0].id" to kept.id.toString(), "issues[1].id" to gone.id.toString(), "delete" to "true", json = false).andExpect(status().isSeeOther).andReturn()
        assertEquals("issue.massDelete.skipped", both.flashMap["warning"])
        entityManager.flush(); entityManager.clear()
        assertTrue(issues.findById(kept.id!!).isPresent); assertTrue(issues.findById(gone.id!!).isEmpty)
        // 하나도 지우지 못했으면 이슈 보기의 삭제와 같이 400이다
        post(project, login(member), "issues[0].id" to kept.id.toString(), "delete" to "true").andExpect(status().isBadRequest)
        assertTrue(issues.findById(kept.id!!).isPresent)
    }

    @Test
    fun `배타 분류의 라벨을 붙이면 이미 달린 같은 분류의 라벨을 떼고 한 이벤트로 남긴다`() {
        val project = newProject(); val member = join(newUser(), project)
        val priority = categories.save(IssueLabelCategory(project = project, name = "우선순위", isExclusive = true)); val kind = categories.save(IssueLabelCategory(project = project, name = "종류", isExclusive = false))
        fun label(category: IssueLabelCategory, name: String) = labels.save(IssueLabel(project = project, category = category, name = name, color = "#fff"))
        val low = label(priority, "낮음"); val high = label(priority, "높음"); val bug = label(kind, "버그")
        val a = issue(project, 1, issueLabels = setOf(low, bug))
        post(project, login(member), "issues[0].id" to a.id.toString(), "attachingLabelIds" to high.id.toString()).andExpect(status().isOk)
        assertEquals(setOf("높음", "버그"), reload(a).labels.map { it.name }.toSet())
        val event = entityManager.createQuery("select e from IssueEvent e where e.issue.id = :id", dev.yona.domain.issue.IssueEvent::class.java).setParameter("id", a.id).singleResult
        assertTrue("낮음" in event.oldValue!! && "높음" in event.newValue!!)
    }

    @Test
    fun `그사이 없어진 사용자의 번호는 담당자를 지우지 않는다`() {
        val project = newProject(); val member = join(newUser(), project); val assignee = newUser(); val a = issue(project, 1, assignee = assignee)
        post(project, login(member), "issues[0].id" to a.id.toString(), "assignee.id" to "999999999").andExpect(status().isOk)
        assertEquals(assignee.id, reload(a).assignee?.user?.id)
        post(project, login(member), "issues[0].id" to a.id.toString(), "assignee.id" to "-1").andExpect(status().isOk); assertEquals(null, reload(a).assignee)
    }
}
