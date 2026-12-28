package dev.yona.web.issue

import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueLabel
import dev.yona.domain.issue.IssueLabelCategory
import dev.yona.domain.issue.IssueLabelCategoryRepository
import dev.yona.domain.issue.IssueLabelRepository
import dev.yona.domain.issue.IssueMassUpdateService
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.IssueService
import dev.yona.domain.issue.IssueSharer
import dev.yona.domain.issue.MassEdit
import dev.yona.domain.issue.Milestone
import dev.yona.domain.issue.MilestoneRepository
import dev.yona.domain.issue.NewIssue
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.ApiTokenSupport
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 프로젝트를 읽을 수 없고 자기가 쓴 이슈만 공유받은 사람이 라벨과 마일스톤의 번호나 제목을 보내 그 이름을 알아낼 수 없는지 검증한다. 이미 이슈에 정해진 것은 그대로 남길 수 있어야 한다.
 */
@AutoConfigureMockMvc
@Transactional
class HiddenChoiceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var service: IssueService
    @Autowired private lateinit var mass: IssueMassUpdateService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var milestones: MilestoneRepository
    @Autowired private lateinit var labels: IssueLabelRepository
    @Autowired private lateinit var categories: IssueLabelCategoryRepository
    @Autowired private lateinit var tokens: ApiTokenRepository
    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var project: Project
    private lateinit var author: User
    private lateinit var issue: Issue
    private lateinit var known: IssueLabel
    private lateinit var secret: IssueLabel
    private lateinit var knownMilestone: Milestone
    private lateinit var secretMilestone: Milestone
    private lateinit var session: MockHttpSession

    @BeforeEach
    fun prepare() {
        val salt = LegacyPasswordHasher.generateSalt()
        author = users.save(User(loginId = "hc1", name = "hc1", email = "hc1@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        ApiTokenSupport.grant(tokens, author, "token-hc")
        project = projects.save(Project(owner = "hco", name = "hcp", vcs = "GIT", projectScope = ProjectScope.PRIVATE, lastIssueNumber = 1))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        val category = categories.save(IssueLabelCategory(project = project, name = "종류", isExclusive = false))
        known = labels.save(IssueLabel(project = project, category = category, name = "아는 라벨", color = "#f00")); secret = labels.save(IssueLabel(project = project, category = category, name = "비밀 라벨", color = "#0f0"))
        knownMilestone = milestones.save(Milestone(project = project, title = "아는 마일스톤", state = State.OPEN)); secretMilestone = milestones.save(Milestone(project = project, title = "비밀 마일스톤", state = State.OPEN))
        issue = issues.save(Issue(project = project, number = 1, title = "내 이슈", body = "본문", state = State.OPEN, authorId = author.id, authorLoginId = author.loginId, authorName = author.name, numOfComments = 0, weight = 0, labels = mutableSetOf(known), milestone = knownMilestone))
        entityManager.persist(IssueSharer(created = java.time.LocalDate.now(), loginId = author.loginId, user = author, issue = issue))
        session = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", author.loginId!!).param("password", "1234")) }
        entityManager.flush(); entityManager.clear()
    }

    private fun send(request: MockHttpServletRequestBuilder): Int = mockMvc.perform(request).andReturn().response.status.also { entityManager.flush(); entityManager.clear() }

    private fun api(request: MockHttpServletRequestBuilder, json: String): Int = send(request.header("Authorization", "token token-hc").contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).content(json))

    private fun assertUnchanged(label: String) {
        val now = issues.findById(issue.id!!).get()
        assertEquals(setOf("아는 라벨"), now.labels.map { it.name }.toSet(), label); assertEquals("아는 마일스톤", now.milestone?.title, label)
    }

    @Test
    fun `수정 폼은 볼 수 없는 라벨과 마일스톤의 번호를 없는 번호로 본다`() {
        val edit = "/hco/hcp/issue/1/edit"
        fun form(milestone: Long?, vararg labelIds: Long?) = post(edit).session(session).param("title", "내 이슈").param("body", "본문").param("milestoneId", milestone.toString()).param("labelIds", *labelIds.map { it.toString() }.toTypedArray())
        assertEquals(303, send(form(knownMilestone.id, known.id, secret.id))); assertUnchanged("이미 정해진 것은 남는다")
        for (number in listOf(secretMilestone.id, 999_999_999L)) {
            assertEquals(303, send(form(number, known.id))); assertNull(issues.findById(issue.id!!).get().milestone, "없는 번호와 결과가 같다")
            issues.findById(issue.id!!).get().milestone = milestones.findById(knownMilestone.id!!).get()
        }
    }

    @Test
    fun `일괄 변경은 프로젝트를 읽을 수 없으면 거절하고 다른 길로 불러도 볼 수 없는 라벨과 마일스톤을 정하지 않는다`() {
        assertEquals(403, send(post("/hco/hcp/issues").session(session).param("issues[0].id", issue.id.toString()).param("milestone.id", secretMilestone.id.toString()).param("attachingLabelIds", secret.id.toString())))
        assertUnchanged("거절")
        mass.apply(issues.findById(issue.id!!).get(), users.findById(author.id!!).get(), MassEdit(milestoneId = secretMilestone.id, attachingLabelIds = listOf(secret.id!!))); entityManager.flush(); entityManager.clear()
        assertUnchanged("일괄 변경")
    }

    @Test
    fun `볼 수 없는 라벨 둘이 한 분류에 속하는지를 거절 여부로 알 수 없다`() {
        val only = categories.save(IssueLabelCategory(project = projects.findById(project.id!!).get(), name = "하나만", isExclusive = true))
        val pair = listOf("비밀 하나", "비밀 둘").map { labels.save(IssueLabel(project = only.project, category = only, name = it, color = "#00f")).id.toString() }; entityManager.flush(); entityManager.clear()
        assertEquals(303, send(post("/hco/hcp/issue/1/edit").session(session).param("title", "내 이슈").param("body", "본문").param("milestoneId", knownMilestone.id.toString()).param("labelIds", known.id.toString(), pair[0], pair[1]))); assertUnchanged("수정")
        // 일괄 변경은 프로젝트를 읽을 수 있어야 하므로 읽을 수 있는 다른 프로젝트의 주소로 번호를 보낸다
        val mine = projects.save(Project(owner = "hc1", name = "mine", vcs = "GIT", projectScope = ProjectScope.PUBLIC)); menuSettings.save(ProjectMenuSetting(project = mine, issue = true))
        val own = issues.save(Issue(project = mine, number = 1, title = "내 것", state = State.OPEN, authorId = author.id, authorLoginId = author.loginId, numOfComments = 0))
        assertEquals(303, send(post("/hc1/mine/issues").session(session).param("issues[0].id", own.id.toString()).param("attachingLabelIds", pair[0], pair[1]))); assertTrue(issues.findById(own.id!!).get().labels.isEmpty())
        assertEquals(303, send(post("/hc1/mine/issues/latest").session(session).param("title", "새 이슈").param("body", "본문").param("labelIds", pair[0], pair[1])), "만들기")
    }

    @Test
    fun `REST의 수정은 볼 수 없는 라벨과 마일스톤을 없는 것으로 답한다`() {
        val base = "/-_-api/v1/owners/hco/projects/hcp"
        for (number in listOf(secret.id, 999_999_999L)) {
            assertEquals(400, api(patch("$base/issues/1"), """{"labels":[${known.id},$number]}""")); assertEquals(400, api(post("$base/issues/1/labels"), """{"labels":[$number]}"""))
            assertEquals(200, api(post("$base/issuelabel/1"), """[${known.id},$number]"""))
        }
        for (number in listOf(secretMilestone.id, 999_999_999L)) assertEquals(400, api(patch("$base/issues/1"), """{"milestone":$number}"""))
        assertUnchanged("거절")
        assertEquals(200, api(patch("$base/issues/1"), """{"labels":[${known.id}],"milestone":${knownMilestone.id}}""")); assertUnchanged("이미 정해진 것")
        fun replace(title: String): Int = api(put("$base/issues/1"), """{"title":"내 이슈","body":"본문","state":"OPEN","assignees":[],"milestoneTitle":"$title"}""")
        assertEquals(200, replace("아는 마일스톤")); assertUnchanged("이미 정해진 제목")
        assertEquals(200, replace("비밀 마일스톤")); assertNull(issues.findById(issue.id!!).get().milestone, "제목으로도 알아낼 수 없다")
    }

    @Test
    fun `읽을 수 없는 프로젝트에 이슈를 만들 때도 라벨과 마일스톤과 부모를 정할 수 없다`() {
        val other = issues.save(Issue(project = projects.findById(project.id!!).get(), number = 2, title = "비밀 부모", state = State.OPEN, authorLoginId = "someone", numOfComments = 0))
        val made = service.create(projects.findById(project.id!!).get(), users.findById(author.id!!).get(), NewIssue("새 이슈", "본문", null, false, other.id, null, secretMilestone.id, setOf(secret.id!!)))
        assertTrue(made.labels.isEmpty()); assertNull(made.milestone); assertNull(made.parent)
    }
}
