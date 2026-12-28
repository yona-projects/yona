package dev.yona.web.issue

import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueEdit
import dev.yona.domain.issue.IssueEvent
import dev.yona.domain.issue.IssueEventRepository
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.IssueService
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
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.ApiTokenSupport
import jakarta.persistence.EntityManager
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 이슈를 옮긴 뒤에 그 전의 이벤트가 옛 프로젝트의 정보를 드러내지 않는지 화면의 타임라인과 REST의 `events`로 검증한다. 실제로 옮긴 결과를 외부인과 구성원으로 읽는다.
 */
@AutoConfigureMockMvc
@Transactional
class MovedIssueHistoryTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var service: IssueService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var events: IssueEventRepository
    @Autowired private lateinit var milestones: MilestoneRepository
    @Autowired private lateinit var notifications: NotificationEventRepository
    @Autowired private lateinit var tokens: ApiTokenRepository
    @Autowired private lateinit var entityManager: EntityManager

    private var sequence = 0
    private val hourAgo = Date(System.currentTimeMillis() - 3_600_000L)
    private val commit = "c".repeat(40)

    private fun user(): User {
        val n = ++sequence; val salt = LegacyPasswordHasher.generateSalt()
        val saved = users.save(User(loginId = "mh$n", name = "mh$n", email = "mh$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        ApiTokenSupport.grant(tokens, saved, "token-mh$n"); return saved
    }

    private fun project(scope: ProjectScope, owner: String = "mho${++sequence}", name: String = "mhp${++sequence}"): Project {
        val project = projects.save(Project(owner = owner, name = name, vcs = "GIT", projectScope = scope, lastIssueNumber = 0, createdDate = Date(hourAgo.time - 3_600_000L)))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        return project
    }

    private fun join(user: User, project: Project): User { projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(RoleType.MEMBER.id).get())); return user }

    private fun issue(project: Project, author: User, title: String = "이슈", parent: Issue? = null, history: String? = null, draft: Boolean = false) = issues.save(
        Issue(project = project, number = service.nextIssueNumber(project), title = title, body = "본문", state = if (draft) State.DRAFT else State.OPEN, isDraft = draft, authorId = author.id, authorLoginId = author.loginId, authorName = author.name,
            numOfComments = 0, weight = 0, createdDate = hourAgo, updatedDate = hourAgo, parent = parent, history = history)
    )

    private fun event(issue: Issue, by: User, type: EventType, old: String?, new: String?, at: Date = hourAgo) =
        events.save(IssueEvent(created = at, senderLoginId = by.loginId, issue = issue, eventType = type, oldValue = old, newValue = new))

    /** 옛 프로젝트의 내용을 담은 이벤트이다. */
    private fun secrets(issue: Issue, by: User) {
        event(issue, by, EventType.ISSUE_LABEL_CHANGED, "", "비밀종류 - 비밀라벨 #f00"); event(issue, by, EventType.ISSUE_REFERRED_FROM_COMMIT, null, commit)
    }

    private fun move(issue: Issue, actor: User, target: Project, body: String = "본문", draft: Boolean = false, publish: Boolean = false, notify: Boolean = false) {
        entityManager.flush(); entityManager.clear()
        val edit = IssueEdit(issue.title.orEmpty(), body, null, null, draft, publish, notify, null, false, null, null, emptySet())
        service.update(issues.findById(issue.id!!).get(), users.findById(actor.id!!).get(), edit, target.takeIf { it.id != issues.findById(issue.id!!).get().project?.id }?.let { projects.findById(it.id!!).get() })
        entityManager.flush(); entityManager.clear()
    }

    private fun current(issue: Issue) = issues.findById(issue.id!!).get()

    private fun eventsOf(issue: Issue) = events.findByIssueIdOrderByCreatedAscIdAsc(issue.id!!)

    private fun timeline(issue: Issue, viewer: User?): org.jsoup.select.Elements {
        entityManager.flush(); entityManager.clear()
        val now = current(issue); val place = now.project!!
        val session = viewer?.let { MockHttpSession().also { s -> mockMvc.perform(post("/users/login").session(s).param("loginIdOrEmail", viewer.loginId!!).param("password", "1234")) } }
        val html = mockMvc.perform(get("/${place.owner}/${place.name}/issue/${now.number}").apply { session?.let { session(it) } }).andExpect(status().isOk).andReturn().response.contentAsString
        return Jsoup.parse(html).select("#timeline li.event")
    }

    private fun rest(issue: Issue, viewer: User, token: String = "token-${viewer.loginId}"): List<JsonNode> {
        entityManager.flush(); entityManager.clear()
        val now = current(issue); val place = now.project!!
        val text = mockMvc.perform(get("/-_-api/v1/owners/${place.owner}/projects/${place.name}/issues/${now.number}").header("Authorization", "token $token")).andExpect(status().isOk).andReturn().response.contentAsString
        return JsonMapper.builder().build().readTree(text).get("result").get("events")?.toList().orEmpty()
    }

    private fun assertHidden(issue: Issue, vararg secrets: String) {
        val shown = listOf(timeline(issue, null).outerHtml(), timeline(issue, user()).outerHtml(), rest(issue, user()).toString())
        for (secret in secrets) for (text in shown) assertTrue(secret !in text, "$secret: $text")
    }

    @Test
    fun `부모와 함께 옮긴 하위 이슈에도 이동 이벤트가 남아 옛 프로젝트의 라벨과 커밋을 가리고 알리지는 않는다`() {
        val old = project(ProjectScope.PRIVATE); val now = project(ProjectScope.PUBLIC); val member = join(user(), old); val watcher = join(user(), old)
        val parent = issue(old, member, "부모"); val child = issue(old, watcher, "자식", parent); secrets(child, member)
        move(parent, member, now)
        val moved = eventsOf(child).single { it.eventType == EventType.ISSUE_MOVED }
        assertEquals(listOf("${old.owner}/${old.name}", "${now.owner}/${now.name}", member.loginId), listOf(moved.oldValue, moved.newValue, moved.senderLoginId))
        assertEquals(1, eventsOf(parent).count { it.eventType == EventType.ISSUE_MOVED })
        assertEquals(0, notifications.findByResourceTypeAndResourceId(ResourceType.ISSUE_POST, child.id.toString()).size, "하위 이슈의 이동은 알리지 않는다")
        assertHidden(child, "비밀라벨", "비밀종류", commit, old.owner!!, old.name!!)
        val inside = timeline(child, member); assertTrue("비밀라벨" in inside.text())
        assertEquals("/${old.owner}/${old.name}/commit/$commit", inside.select("a[href*=/commit/]").single().attr("href"))
        assertTrue(rest(child, member).any { it.get("newValue").asString("") == commit })
    }

    @Test
    fun `내 비공개 프로젝트에서 옮기면 이슈와 하위 이슈에서 옛 프로젝트의 내용을 담은 이벤트와 이력이 없어진다`() {
        val me = user(); val old = project(ProjectScope.PRIVATE, owner = me.loginId!!); join(me, old); val now = project(ProjectScope.PUBLIC); val watcher = join(user(), now)
        projectUsers.save(ProjectUser(user = me, project = now, role = roles.findById(RoleType.MEMBER.id).get()))
        val parent = issue(old, me, "부모", history = "옛날 비밀"); val child = issue(old, me, "자식", parent, history = "옛날 비밀"); val both = listOf(parent, child)
        entityManager.persist(dev.yona.domain.issue.IssueSharer(created = java.time.LocalDate.now(), loginId = watcher.loginId, user = watcher, issue = parent))
        for (i in both) { secrets(i, me); event(i, me, EventType.ISSUE_BODY_CHANGED, "옛날 비밀", "본문"); event(i, me, EventType.ISSUE_ASSIGNEE_CHANGED, null, me.loginId) }
        // 방금 고친 본문의 알림이 남아 있으면 옮긴 뒤에 다시 고친 알림과 합쳐진다
        notifications.save(NotificationEvent(title = "알림", senderId = me.id, created = Date(), resourceType = ResourceType.ISSUE_POST, resourceId = parent.id.toString(), eventType = EventType.ISSUE_BODY_CHANGED, oldValue = "옛날 비밀", newValue = "본문", receivers = linkedSetOf(watcher)))
        fun notices() = notifications.findByResourceTypeAndResourceId(ResourceType.ISSUE_POST, parent.id.toString()).filter { it.eventType == EventType.ISSUE_BODY_CHANGED }.map { it.oldValue }
        move(parent, me, now, body = "옮기며 고친 본문", notify = true)
        for (i in both) {
            assertEquals("", current(i).history.orEmpty())
            assertEquals(1, eventsOf(i).count { it.eventType == EventType.ISSUE_ASSIGNEE_CHANGED && it.newValue == me.loginId }, "프로젝트의 내용이 아닌 이벤트는 남는다")
            assertTrue(eventsOf(i).none { it.eventType in setOf(EventType.ISSUE_LABEL_CHANGED, EventType.ISSUE_REFERRED_FROM_COMMIT, EventType.ISSUE_BODY_CHANGED, EventType.ISSUE_MOVED) }, "${eventsOf(i).map { it.eventType }}")
            assertHidden(i, "비밀라벨", commit, old.name!!, "옛날 비밀")
        }
        assertEquals(emptyList(), notices())
        move(parent, me, now, body = "옮긴 뒤에 고친 본문", notify = true)
        assertEquals(listOf<String?>("옮기며 고친 본문"), eventsOf(parent).filter { it.eventType == EventType.ISSUE_BODY_CHANGED }.map { it.oldValue }); assertEquals(listOf<String?>("옮기며 고친 본문"), notices())
    }

    @Test
    fun `초안을 옮겨도 그 전의 라벨과 커밋이 드러나지 않고 가릴 것이 없는 초안에는 이동 이벤트를 남기지 않는다`() {
        val old = project(ProjectScope.PRIVATE); val now = project(ProjectScope.PUBLIC); val author = join(user(), old)
        val draft = issue(old, author, "초안", draft = true); secrets(draft, author); val plain = issue(old, author, "빈 초안", draft = true)
        for (i in listOf(draft, plain)) { move(i, author, now, draft = true); move(i, author, now, publish = true) }
        assertHidden(draft, "비밀라벨", commit, old.name!!); assertTrue(eventsOf(plain).isEmpty(), "${eventsOf(plain).map { it.eventType }}")
    }

    @Test
    fun `옛 이름을 다른 프로젝트가 쓰게 되어도 옛 프로젝트의 권한으로 가리고 볼 수 있는 사람은 바뀐 이름으로 간다`() {
        val old = project(ProjectScope.PRIVATE); val path = old.owner!! to old.name!!; val now = project(ProjectScope.PUBLIC); val member = join(user(), old); val i = issue(old, member); secrets(i, member)
        move(i, member, now)
        val renamed = projects.findById(old.id!!).get(); renamed.recordPreviousPlaceIfLastChangePassed24Hours(System.currentTimeMillis() + 60_000L); renamed.name = "${path.second}-old"; projects.save(renamed)
        val other = project(ProjectScope.PUBLIC, path.first, path.second); other.createdDate = Date(System.currentTimeMillis() + 120_000L); projects.save(other)
        assertHidden(i, "비밀라벨", commit)
        val inside = timeline(i, member); assertTrue("비밀라벨" in inside.text())
        assertEquals("/${path.first}/${path.second}-old/commit/$commit", inside.select("a[href*=/commit/]").single().attr("href"))
        assertTrue(inside.select("a.link").any { it.attr("href") == "/${path.first}/${path.second}-old" })
        // 옛 프로젝트가 없어지고, 전부터 있던 다른 프로젝트가 나중에 그 이름으로 바꾼 때에도 다른 프로젝트로 본다
        renamed.previousName = null; renamed.previousOwnerLoginId = null; projects.save(renamed)
        other.createdDate = Date(hourAgo.time - 7_200_000L); other.previousName = "딴이름"; other.previousOwnerLoginId = path.first; other.previousNameChangedTime = System.currentTimeMillis() + 120_000L; projects.save(other)
        assertHidden(i, "비밀라벨", commit); assertTrue("비밀라벨" !in timeline(i, member).text())
        // 25시간 안에 다시 바꾼 이름은 기록이 없다. 옮긴 시각이 기록된 변경에서 25시간 안이면 그 이름이었는지 알 수 없어 가린다
        other.previousNameChangedTime = System.currentTimeMillis() - 24 * 3_600_000L; projects.save(other)
        assertHidden(i, "비밀라벨", commit)
        other.previousNameChangedTime = System.currentTimeMillis() - 26 * 3_600_000L; projects.save(other)
        assertTrue("비밀라벨" in timeline(i, null).text(), "변경이 충분히 앞서면 그때도 그 이름이었다")
    }

    @Test
    fun `REST의 이벤트는 마일스톤과 풀 리퀘스트를 이벤트마다 조회하지 않는다`() {
        val here = project(ProjectScope.PUBLIC); val member = join(user(), here)
        fun statements(count: Int): Long {
            val i = issue(here, member)
            repeat(count) {
                val milestone = milestones.save(Milestone(project = here, title = "m${i.number}-$it", state = State.OPEN)); val pull = PullRequest(title = "p$it", number = (i.number ?: 0) * 100 + it, state = State.OPEN, toProject = here, fromProject = here); entityManager.persist(pull)
                event(i, member, EventType.ISSUE_MILESTONE_CHANGED, "-1", milestone.id.toString()); event(i, member, EventType.ISSUE_REFERRED_FROM_PULL_REQUEST, null, pull.id.toString())
            }
            entityManager.flush(); entityManager.clear(); rest(i, member)
            return dev.yona.support.QueryCounter.count { rest(i, member) }
        }
        assertEquals(statements(2), statements(6))
    }

    @Test
    fun `REST의 이벤트는 볼 수 없는 프로젝트의 커밋과 마일스톤과 풀 리퀘스트의 번호를 주지 않는다`() {
        val old = project(ProjectScope.PRIVATE); val now = project(ProjectScope.PUBLIC); val member = join(user(), old); val i = issue(old, member); secrets(i, member)
        val milestone = milestones.save(Milestone(project = old, title = "비밀 마일스톤", state = State.OPEN)); val pull = PullRequest(title = "비밀", number = 7, state = State.OPEN, toProject = old, fromProject = old); entityManager.persist(pull)
        event(i, member, EventType.ISSUE_MILESTONE_CHANGED, "-1", milestone.id.toString()); event(i, member, EventType.ISSUE_REFERRED_FROM_PULL_REQUEST, null, pull.id.toString())
        move(i, member, now)
        fun values(viewer: User) = rest(i, viewer).filter { it.get("eventType").asString() != "ISSUE_MOVED" }.associate { it.get("eventType").asString() to it.get("newValue").takeUnless { v -> v.isNull }?.asString() }
        for ((type, value) in values(user())) assertNull(value, type)
        assertEquals(setOf("비밀종류 - 비밀라벨 #f00", commit, milestone.id.toString(), pull.id.toString()), values(member).values.toSet())
        assertEquals("-1", rest(i, user()).single { it.get("eventType").asString() == "ISSUE_MILESTONE_CHANGED" }.get("oldValue").asString())
        // 코드를 구성원에게만 연 프로젝트의 커밋도 같다
        val closed = project(ProjectScope.PUBLIC).also { it.isCodeAccessibleMemberOnly = true; projects.save(it) }; val here = issue(closed, member); event(here, member, EventType.ISSUE_REFERRED_FROM_COMMIT, null, commit)
        assertTrue(rest(here, user()).single().get("newValue").isNull)
    }

    @Test
    fun `공개 저장소 범위만 가진 토큰에는 비공개 프로젝트의 이벤트를 주지 않는다`() {
        val old = project(ProjectScope.PRIVATE); val now = project(ProjectScope.PUBLIC); val member = join(user(), old); val i = issue(old, member); secrets(i, member); move(i, member, now)
        ApiTokenSupport.grant(tokens, users.findById(member.id!!).get(), "limited", listOf("public_repo"))
        val limited = rest(i, member, "limited").toString(); for (secret in listOf("비밀라벨", commit, old.name!!)) assertTrue(secret !in limited, limited)
        assertTrue("비밀라벨" in rest(i, member).toString())
    }
}
