package dev.yona.web.api

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueChangedActivity
import dev.yona.domain.issue.IssueCommentActivity
import dev.yona.domain.issue.IssueEventRepository
import dev.yona.domain.issue.IssueLabel
import dev.yona.domain.issue.IssueLabelCategory
import dev.yona.domain.issue.IssueLabelCategoryRepository
import dev.yona.domain.issue.IssueLabelRepository
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.Milestone
import dev.yona.domain.issue.MilestoneRepository
import dev.yona.domain.notification.NotificationEvent
import dev.yona.domain.notification.NotificationEventRepository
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
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals

/**
 * 외부 REST로 이슈를 바꿀 때 알림과 웹훅의 바탕이 되는 [IssueChangedActivity]와 타임라인 이벤트가 나가는 규칙을 검증한다. v1.6에 없던 경로(담당자, 라벨, `state` 말고 다른 항목의
 * `PATCH`)는 웹과 같이 바뀐 항목마다 한 번씩 알리고, v1.6에서 온 경로(`state`만 바꾸는 `PATCH`, `PUT`, 라벨 통째로 바꾸기, 토큰 댓글)는 v1.6처럼 알리지 않는다.
 */
@AutoConfigureMockMvc
@Transactional
@RecordApplicationEvents
class ExternalIssueActivityApiTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var apiTokens: dev.yona.domain.apitoken.ApiTokenRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var issueEvents: IssueEventRepository
    @Autowired private lateinit var milestones: MilestoneRepository
    @Autowired private lateinit var labels: IssueLabelRepository
    @Autowired private lateinit var categories: IssueLabelCategoryRepository
    @Autowired private lateinit var notifications: NotificationEventRepository
    @Autowired private lateinit var activities: ApplicationEvents
    @Autowired private lateinit var em: EntityManager

    private var sequence = 0

    /** 작성자(author)의 이슈를 다른 구성원(actor)의 토큰으로 바꾸는 상황이다. */
    private inner class World(draft: Boolean = false) {
        val project: Project = projects.save(Project(owner = "iao${++sequence}", name = "iap$sequence", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 1, lastPostingNumber = 0))
            .also { menuSettings.save(ProjectMenuSetting(project = it, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true)) }
        val author = member(); val actor = member(); val assignee = member()
        val token = "iat${++sequence}".also { dev.yona.support.ApiTokenSupport.grant(apiTokens, actor, it) }
        private val writer = if (draft) actor else author
        val issue: Issue = issues.save(
            Issue(project = project, number = 1, title = "제목", body = "본문", state = if (draft) State.DRAFT else State.OPEN, isDraft = draft, authorId = writer.id, authorLoginId = writer.loginId, authorName = writer.name, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date())
        )
        private val category = categories.save(IssueLabelCategory(project = project, name = "종류", isExclusive = false))
        val bug = label("버그"); val ui = label("화면")
        val milestone: Milestone = milestones.save(Milestone(project = project, title = "v1", state = State.OPEN))

        private fun label(name: String): IssueLabel = labels.save(IssueLabel(project = project, category = category, name = name, color = "#fff"))

        private fun member(): User {
            val n = ++sequence
            return users.save(User(loginId = "iau$n", name = "iau$n", email = "iau$n@example.com", state = UserState.ACTIVE))
                .also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MEMBER.id).get())) }
        }

        fun send(method: String, path: String, body: String? = null, expected: Int = 200) {
            mockMvc.perform(
                request(HttpMethod.valueOf(method), "/-_-api/v1/owners/${project.owner}/projects/${project.name}/$path").header("Authorization", "token $token")
                    .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).apply { body?.let { content(it) } }
            ).andExpect(status().`is`(expected))
            em.flush()
        }

        /** 발행한 활동의 `종류 이전 값 > 새 값`이다. */
        fun published(): List<String> = activities.stream(IssueChangedActivity::class.java).toList().map { "${it.type} ${it.oldValue} > ${it.newValue}" }

        /** 타임라인에 남은 이벤트의 `종류 이전 값 > 새 값`이다. */
        fun timeline(): List<String> = issueEvents.findByIssueIdOrderByCreatedAscIdAsc(issue.id!!).map { "${it.eventType} ${it.oldValue} > ${it.newValue}" }

        fun notified(): List<NotificationEvent> = notifications.findByResourceTypeAndResourceId(ResourceType.ISSUE_POST, issue.id.toString())
    }

    @Test
    fun `담당자를 정하고 빼면 웹처럼 알리고 이전 담당자와 새 담당자가 받는다`() {
        val w = World()
        w.send("POST", "issues/1/assignees", """{"assignees":["${w.assignee.loginId}"]}""")
        assertEquals(listOf("ISSUE_ASSIGNEE_CHANGED null > ${w.assignee.loginId}"), w.published()); assertEquals(w.published(), w.timeline())
        val note = w.notified().single()
        assertEquals(EventType.ISSUE_ASSIGNEE_CHANGED, note.eventType); assertEquals(w.actor.id, note.senderId)
        assertEquals(setOf(w.author.id, w.assignee.id), note.receivers.map { it.id }.toSet())
        w.send("DELETE", "issues/1/assignees")
        assertEquals("ISSUE_ASSIGNEE_CHANGED ${w.assignee.loginId} > null", w.published().last()); assertEquals(2, w.published().size); assertEquals(2, w.timeline().size)
    }

    @Test
    fun `라벨을 더하고 떼면 타임라인에 남기고 알린다`() {
        val w = World()
        w.send("POST", "issues/1/labels", """{"labels":[${w.bug.id}]}""")
        w.send("POST", "issues/1/labels", """{"labels":[${w.ui.id}]}""")
        w.send("DELETE", "issues/1/labels/${w.bug.id}")
        assertEquals(listOf("ISSUE_LABEL_CHANGED  > 종류 - 버그 #fff", "ISSUE_LABEL_CHANGED  > 종류 - 화면 #fff", "ISSUE_LABEL_CHANGED 종류 - 버그 #fff > "), w.published())
        assertEquals(w.published(), w.timeline())
        assertEquals(0, w.notified().size) // 라벨 변경은 웹에서도 받는 사람이 없다
    }

    @Test
    fun `PATCH로 여러 항목을 함께 바꾸면 상태까지 바뀐 항목마다 한 번씩 알린다`() {
        val w = World()
        w.send("PATCH", "issues/1", """{"title":"새 제목","body":"새 본문","state":"closed","milestone":${w.milestone.id},"assignees":["${w.assignee.loginId}"],"labels":[${w.bug.id}]}""")
        assertEquals(
            listOf(
                "ISSUE_ASSIGNEE_CHANGED null > ${w.assignee.loginId}", "ISSUE_STATE_CHANGED open > closed", "ISSUE_MILESTONE_CHANGED -1 > ${w.milestone.id}",
                "ISSUE_LABEL_CHANGED  > 종류 - 버그 #fff", "ISSUE_BODY_CHANGED 본문 > 새 본문"
            ).sorted(), w.published().sorted()
        )
        assertEquals(w.published(), w.timeline())
        assertEquals(
            listOf(EventType.ISSUE_ASSIGNEE_CHANGED, EventType.ISSUE_BODY_CHANGED, EventType.ISSUE_MILESTONE_CHANGED, EventType.ISSUE_STATE_CHANGED).map { it.name },
            w.notified().map { it.eventType!!.name }.sorted()
        )
    }

    @Test
    fun `상태와 다른 항목을 함께 보냈으나 상태만 바뀌어도 상태 변경을 알린다`() {
        val w = World()
        w.send("PATCH", "issues/1", """{"title":"제목","state":"closed"}""")
        assertEquals(listOf("ISSUE_STATE_CHANGED open > closed"), w.published()); assertEquals(w.published(), w.timeline()); assertEquals(1, w.notified().size)
    }

    @Test
    fun `값이 바뀌지 않으면 알리지 않고 타임라인에도 남기지 않는다`() {
        val w = World()
        w.send("PATCH", "issues/1", """{"title":"새 제목","body":"본문","state":"open","milestone":null,"assignees":[],"labels":[]}""")
        w.send("DELETE", "issues/1/assignees"); w.send("DELETE", "issues/1/labels/${w.bug.id}")
        assertEquals(emptyList(), w.published()); assertEquals(emptyList(), w.timeline()); assertEquals(0, w.notified().size)
        w.send("POST", "issues/1/assignees", """{"assignees":["${w.assignee.loginId}"]}"""); w.send("POST", "issues/1/assignees", """{"assignees":["${w.assignee.loginId}"]}""")
        w.send("POST", "issues/1/labels", """{"labels":[${w.bug.id}]}"""); w.send("POST", "issues/1/labels", """{"labels":[${w.bug.id}]}""")
        assertEquals(2, w.published().size); assertEquals(w.published(), w.timeline())
    }

    @Test
    fun `초안은 바꾸어도 알리지 않고 타임라인에 남기지 않는다`() {
        val w = World(draft = true)
        w.send("PATCH", "issues/1", """{"body":"새 본문","milestone":${w.milestone.id},"assignees":["${w.assignee.loginId}"],"labels":[${w.bug.id}]}""")
        assertEquals(emptyList(), w.published()); assertEquals(emptyList(), w.timeline()); assertEquals(0, w.notified().size)
        assertEquals("새 본문", issues.findById(w.issue.id!!).get().body)
    }

    @Test
    fun `v1_6에서 온 상태 변경과 전체 수정과 라벨 바꾸기와 토큰 댓글은 알리지 않는다`() {
        val w = World()
        w.send("PATCH", "issues/1", """{"state":"closed"}""")
        w.send("PUT", "issues/1", """{"title":"t","body":"b","state":"OPEN","assignees":[{"email":"${w.assignee.email}"}]}""")
        w.send("POST", "issuelabel/1", """["${w.bug.id}"]""")
        w.send("POST", "issues/1/comments", """{"comment":"댓글"}""", 201)
        assertEquals(emptyList(), w.published()); assertEquals(0, activities.stream(IssueCommentActivity::class.java).count()); assertEquals(0, w.notified().size)
        assertEquals(listOf("ISSUE_STATE_CHANGED open > closed", "ISSUE_STATE_CHANGED closed > open", "ISSUE_ASSIGNEE_CHANGED null > ${w.assignee.loginId}"), w.timeline())
    }
}
