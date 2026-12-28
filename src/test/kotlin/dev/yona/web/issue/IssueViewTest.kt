package dev.yona.web.issue

import dev.yona.support.selectFirst
import dev.yona.support.wholeText
import dev.yona.domain.comment.IssueComment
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
import dev.yona.domain.issue.IssueSharer
import dev.yona.domain.issue.Milestone
import dev.yona.domain.issue.MilestoneRepository
import dev.yona.domain.misc.FavoriteIssue
import dev.yona.domain.misc.Watch
import dev.yona.domain.misc.WatchRepository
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
import org.springframework.http.HttpHeaders
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 이슈 보기 화면(`GET /:user/:project/issue/:number`)을 검증한다.
 *
 * 원본: `app/controllers/IssueApp.java:248-309`, `app/views/issue/{view,partial_comments,partial_comment,partial_event_timeline,
 * partial_voters,partial_voter_list,partial_show_selected_label,partial_index_comments,partial_index_comment,partial_view_childIssueList}.scala.html`,
 * `app/views/common/{commentForm,commentUpdateForm,childComments,child_commentForm,commentDeleteModal,partial_history}.scala.html`.
 */
@AutoConfigureMockMvc
@Transactional
class IssueViewTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var messageSource: org.springframework.context.MessageSource
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var milestones: MilestoneRepository
    @Autowired private lateinit var labels: IssueLabelRepository
    @Autowired private lateinit var categories: IssueLabelCategoryRepository
    @Autowired private lateinit var assignees: AssigneeRepository
    @Autowired private lateinit var watches: WatchRepository
    @Autowired private lateinit var entityManager: EntityManager

    private var sequence = 0

    private fun newUser(name: String? = null): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "iv$n", name = name ?: "iv$n", email = "iv$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    private fun newProject(scope: ProjectScope = ProjectScope.PUBLIC, milestone: Boolean = true): Project {
        val n = ++sequence
        val project = projects.save(Project(owner = "io$n", name = "ip$n", vcs = "GIT", projectScope = scope, lastIssueNumber = 0))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = milestone, board = true))
        return project
    }

    private fun join(user: User, project: Project, role: RoleType = RoleType.MEMBER): User {
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(role.id).get()))
        return user
    }

    private fun issue(project: Project, number: Long = 1, author: User? = null, title: String = "이슈 제목", body: String? = "본문 **굵게**", state: State = State.OPEN, draft: Boolean = false,
                      assignee: User? = null, milestone: Milestone? = null, parent: Issue? = null, history: String? = null, dueDate: Date? = null, issueLabels: Set<IssueLabel> = emptySet()): Issue =
        issues.save(
            Issue(
                project = project, number = number, title = title, body = body, state = state, isDraft = draft, authorId = author?.id, authorLoginId = author?.loginId, authorName = author?.name,
                assignee = assignee?.let { assignees.save(Assignee(user = it, project = project)) }, milestone = milestone, parent = parent, history = history, dueDate = dueDate,
                labels = issueLabels.toMutableSet(), numOfComments = 0, weight = 0, createdDate = Date(1_700_000_000_000L + number), updatedDate = Date(1_700_000_100_000L)
            )
        )

    private fun comment(issue: Issue, author: User, contents: String = "댓글", parent: IssueComment? = null, at: Long = 1_700_000_200_000L): IssueComment {
        val c = IssueComment(contents = contents, createdDate = Date(at), authorId = author.id, authorLoginId = author.loginId, authorName = author.name, issue = issue, projectId = issue.project!!.id!!, parentComment = parent)
        entityManager.persist(c); entityManager.flush()
        return c
    }

    private fun base(project: Project) = "/${project.owner}/${project.name}"

    private fun view(project: Project, number: Long = 1, session: MockHttpSession? = null): Document =
        Jsoup.parse(mockMvc.perform(get("${base(project)}/issue/$number").apply { session?.let { session(it) } }).andExpect(status().isOk).andReturn().response.contentAsString)

    private fun listShortcut(project: Project, number: Long, referer: String?): String {
        val html = mockMvc.perform(get("${base(project)}/issue/$number").apply { referer?.let { header("Referer", it) } }).andExpect(status().isOk).andReturn().response.contentAsString
        return Regex("\"L\":\\s*\"([^\"]*)\"").find(html.replace("\\/", "/").replace("\\u0026", "&"))!!.groupValues[1]
    }

    @Test
    fun `이슈 보기의 라벨은 분류 이름순이 아니라 번호순이다 (v1_6 partial_show_selected_label은 issue_labels 그대로)`() {
        val project = newProject()
        val type = categories.save(IssueLabelCategory(project = project, name = "Type", isExclusive = false))
        val area = categories.save(IssueLabelCategory(project = project, name = "Area", isExclusive = false))
        val bug = labels.save(IssueLabel(project = project, category = type, name = "bug", color = "#f00"))
        val ui = labels.save(IssueLabel(project = project, category = area, name = "ui", color = "#00f"))
        issue(project, issueLabels = setOf(ui, bug))
        val chips = view(project).select("a.issue-label.static").map { it.text() }
        assertEquals(listOf("bug", "ui"), chips)
    }

    @Test
    fun `목록으로 가는 단축키는 Referer가 없으면 열린 이슈 목록이다`() {
        val project = newProject()
        issue(project, 1, state = State.CLOSED)
        // v1.6 view.scala.html urlToIssues: Referer가 없으면 이슈 상태와 관계없이 state=open
        assertEquals("${base(project)}/issues?state=open", listShortcut(project, 1, null))
    }

    @Test
    fun `목록으로 가는 단축키는 같은 목록에서 왔을 때만 Referer를 쓴다`() {
        val project = newProject()
        issue(project, 1, state = State.CLOSED)
        val list = "${base(project)}/issues?state=open&filter=abc"
        assertEquals(list, listShortcut(project, 1, list))
        // 경로만 같고 호스트가 다른 곳에서 오면 v1.6 resourceEquals가 아니라고 보고 기본 주소를 쓴다
        assertEquals("${base(project)}/issues?state=closed", listShortcut(project, 1, "http://other.example.org${base(project)}/issues?state=open"))
        assertEquals("${base(project)}/issues?state=closed", listShortcut(project, 1, "${base(project)}/boards"))
    }

    // --- 머리와 본문 ---

    @Test
    fun `제목과 머리 영역`() {
        val project = newProject()
        val author = newUser("글쓴이")
        issue(project, author = author)
        val doc = view(project)
        assertEquals("이슈 제목", doc.title())
        val header = doc.selectFirst(".board-header.issue")!!
        assertEquals("Open", header.selectFirst(".badge.badge-issue-open")!!.text())
        assertEquals("1", header.selectFirst(".board-id")!!.text())
        assertTrue(header.selectFirst(".title")!!.text().contains("이슈 제목"))
        assertTrue(header.select(".subtask-mark, .draft").isEmpty())
        assertTrue(header.select(".favorite-issue i.star").isNotEmpty())
        assertFalse(header.select(".favorite-issue i").first()!!.hasClass("starred"))
    }

    @Test
    fun `내 이름을 찾는 스크립트가 올바른 자바스크립트로 그려진다`() {
        val project = newProject()
        val author = newUser("글쓴이")
        issue(project, author = author)
        val script = view(project).select("script").map { it.data() }.first { "mentionsMe" in it }
        // v1.6은 이름을 선택자(`:contains('이름')`)에 이어 붙였다. 따옴표가 든 이름에서 깨지므로 변수로 넘겨 글자를 비교한다
        // 익명 방문자의 이름은 요청 언어가 아니라 서버 기본 언어의 `user.notExists.name`이다(v1.6 `User.anonymous`)
        val anonymousName = messageSource.getMessage("user.notExists.name", null, java.util.Locale.getDefault())
        // 타임라인을 바꾼 뒤에도 같은 표시를 하려고 바뀐 영역(`$root`) 안에서 찾는다
        // Thymeleaf의 스크립트 표현은 ASCII가 아닌 글자를 `\uXXXX`로 쓴다
        val literal = anonymousName.map { if (it.code < 128) it.toString() else "\\u%04X".format(it.code) }.joinToString("")
        assertTrue(script.contains("var me = \"$literal\";"), script.lines().first { "var me" in it })
        assertTrue(script.contains("\$root.find(\".comment-body\").filter(mentionsMe)"))
        assertTrue(!script.contains("viewerName"))
    }

    @Test
    fun `하위 이슈와 초안 표시`() {
        val project = newProject()
        val author = newUser()
        val parent = issue(project, 1, author)
        issue(project, 2, author, parent = parent)
        issue(project, 3, author, draft = true, state = State.DRAFT)
        assertEquals("subtask", view(project, 2).selectFirst(".board-header .subtask-mark")!!.text())
        val draft = view(project, 3, login(author))
        assertEquals("#Draft", draft.selectFirst(".board-header .board-id")!!.text())
        assertEquals("Draft", draft.selectFirst(".board-header .badge")!!.text().ifEmpty { "Draft" })
        assertTrue(draft.select(".board-header .draft").isNotEmpty())
    }

    @Test
    fun `즐겨찾기한 이슈는 별이 채워진다`() {
        val project = newProject()
        val me = newUser(); val i = issue(project, author = me)
        entityManager.persist(FavoriteIssue(user = me, issue = i)); entityManager.flush()
        assertTrue(view(project, session = login(me)).selectFirst(".favorite-issue i")!!.hasClass("starred"))
    }

    @Test
    fun `작성자와 본문`() {
        val project = newProject()
        val author = newUser("글쓴이")
        val i = issue(project, author = author)
        val doc = view(project)
        val info = doc.selectFirst(".author-info a.usf-group")!!
        assertEquals("/${author.loginId}", info.attr("href"))
        assertEquals("글쓴이", info.selectFirst(".name")!!.text())
        assertEquals("@${author.loginId}", info.selectFirst(".loginid")!!.text())
        assertEquals("<strong>굵게</strong>", doc.selectFirst("#issue-body-1 .content.markdown-wrap p strong")!!.outerHtml())
        assertEquals("false", doc.selectFirst("#issue-body-1 .content")!!.attr("data-allowed-update"))
        assertTrue(doc.select("#issue-body-1 .tasklist").isNotEmpty())
        assertEquals("본문 **굵게**", doc.selectFirst("#issue-1 textarea")!!.wholeText())
        assertEquals("/${project.owner}/${project.name}/issue/1/content", doc.selectFirst("#issue-1 form")!!.attr("action"))
        assertTrue(doc.select("#attachments[data-attachments]").isNotEmpty())
        assertEquals(i.id.toString(), doc.selectFirst(".favorite-issue")!!.attr("data-issue-id"))
    }

    @Test
    fun `본문이 비어 있으면 빈 칸이다`() {
        val project = newProject()
        issue(project, body = "")
        assertTrue(view(project).select(".content.empty-content").isNotEmpty())
    }

    @Test
    fun `수정 권한이 있으면 본문의 갱신 허용 표시가 true이다`() {
        val project = newProject()
        val member = join(newUser(), project)
        issue(project)
        assertEquals("true", view(project, session = login(member)).selectFirst("#issue-body-1 .content")!!.attr("data-allowed-update"))
    }

    @Test
    fun `변경 이력은 로그인하면 대화상자로, 익명이면 로그인 링크로 보인다`() {
        val project = newProject()
        val member = join(newUser(), project)
        issue(project, history = "<b>이력</b>")
        val anonymous = view(project)
        // 대상 모달이 없는 링크에 모달 토글이 있으면 Bootstrap이 이동을 막는다
        val link = anonymous.selectFirst(".posting-history a")!!
        assertEquals("/users/loginform?redirectUrl=${base(project)}/issue/1", link.attr("href")); assertFalse(link.hasAttr("data-bs-toggle"))
        assertTrue(anonymous.select("#-yona-posting-history").isEmpty())
        val logged = view(project, session = login(member))
        assertTrue(logged.select(".posting-history a[href=#-yona-posting-history]").isNotEmpty())
        assertTrue(logged.select("#-yona-posting-history .modal-body b").isNotEmpty())
        assertTrue(view(newProject().also { issue(it) }.let { it }).select(".posting-history").isEmpty())
    }

    // --- 동작 단추 ---

    @Test
    fun `구독 단추는 구독 권한이 있을 때 보이고 구독 상태를 나타낸다`() {
        val project = newProject()
        val member = join(newUser(), project)
        val i = issue(project)
        assertTrue(view(project).select("#watch-button").isEmpty())
        val before = view(project, session = login(member)).selectFirst("#watch-button")!!
        assertEquals("false", before.attr("data-watching")); assertEquals("Subscribe", before.text())
        watches.save(Watch(user = member, resourceType = ResourceType.ISSUE_POST, resourceId = i.id.toString()))
        val after = view(project, session = login(member)).selectFirst("#watch-button")!!
        assertEquals("true", after.attr("data-watching")); assertTrue(after.hasClass("ybtn-watching")); assertEquals("Unsubscribe from this issue", after.text())
    }

    @Test
    fun `편집과 삭제 아이콘은 본문 아래 행동 줄에만 하나씩 있고 오른쪽 열에는 없다(A-592)`() {
        val project = newProject()
        val member = join(newUser(), project)
        issue(project, author = member)
        val doc = view(project, session = login(member))
        assertEquals(1, doc.select("i.yobicon-edit-2").size, "편집 아이콘은 하나이다")
        assertEquals(1, doc.select("i.yobicon-trash").size, "삭제 아이콘은 하나이다")
        assertTrue(doc.select(".right-menu-icons").isEmpty(), "오른쪽 열의 아이콘 묶음은 없다")
        val anonymous = view(project)
        assertEquals(1, anonymous.select("a[href$=editform] button i.yobicon-edit-2").size, "수정 권한이 없는 사용자도 원본 보기 아이콘은 하나이다")
    }

    @Test
    fun `수정 권한이 있으면 공유와 가중치 단추와 수정 삭제 아이콘이 보인다`() {
        val project = newProject()
        val member = join(newUser(), project)
        issue(project, author = member)
        val doc = view(project, session = login(member))
        assertTrue(doc.select("#issue-share-button").isNotEmpty())
        assertTrue(doc.select("#upvote-issue-weight, #down-vote-issue-weight, .weight-number").size == 3)
        assertEquals("0", doc.selectFirst(".weight-number")!!.text())
        // 수정 이동은 이벤트 핸들러에 식을 넣지 않고 data-href를 읽는다(Thymeleaf 3.1.7은 onclick에 변수 식의 문자열을 거부한다)
        assertEquals("${base(project)}/issue/1/editform", doc.selectFirst(".act-row button[data-href\$=editform]")!!.attr("data-href"))
        assertTrue(doc.select(".act-row a[href=#deleteConfirm]").isNotEmpty())
        val anonymous = view(project)
        assertTrue(anonymous.select("#issue-share-button, a[href=#deleteConfirm]").isEmpty())
        assertTrue(anonymous.select(".act-row a[href\$=editform] button").isNotEmpty())
        // 가중치 단추는 수정 권한이 있을 때만 보이고 숫자는 모두에게 보인다 (v1_6은 단추를 모두에게 보여 눌러도 403이었다, 고쳤다, issue-F3)
        assertTrue(anonymous.select("#upvote-issue-weight, #down-vote-issue-weight").isEmpty())
        assertEquals("0", anonymous.selectFirst(".weight-number")!!.text())
    }

    @Test
    fun `익명에게는 새 이슈 링크와 변경 감지 요청을 내지 않고 로그인하면 둘 다 있다 (v1_6은 익명에게도 보이고 3초마다 401이었다, 고쳤다, issue-F16, F22)`() {
        val project = newProject()
        val member = join(newUser(), project)
        val i = issue(project)
        comment(i, member)
        val anonymous = view(project)
        assertTrue(anonymous.select(".new-issue-by").isEmpty())
        assertFalse(anonymous.html().contains("detectPageChange("), "익명 화면이 변경 감지를 시작한다")
        val logged = view(project, session = login(member))
        assertTrue(logged.select(".new-issue-by").isNotEmpty())
        assertTrue(logged.html().contains("detectPageChange("))
    }

    @Test
    fun `다른 사람의 댓글이 있으면 지울 수 없다고 알린다`() {
        val project = newProject()
        val author = join(newUser(), project); val other = newUser()
        val i = issue(project, author = author)
        comment(i, other)
        val doc = view(project, session = login(author))
        assertTrue(doc.select(".act-row a[href=#deleteConfirm]").isEmpty())
        assertTrue(doc.select(".act-row button.disabled[data-bs-content]").isNotEmpty())
    }

    @Test
    fun `삭제 확인 대화상자`() {
        val project = newProject()
        issue(project)
        val button = view(project).selectFirst("#deleteConfirm button[data-request-method=delete]")!!
        assertEquals("${base(project)}/issue/1/delete", button.attr("data-request-uri"))
    }

    // --- 추천 ---

    @Test
    fun `추천 단추는 댓글을 쓸 수 있으면 링크이고 아니면 로그인 안내이다`() {
        val project = newProject()
        val me = join(newUser(), project)
        issue(project)
        val link = view(project, session = login(me)).selectFirst("#vote a")!!
        assertEquals("${base(project)}/issue/1/vote", link.attr("href"))
        assertEquals("post", link.attr("data-request-method"))
        assertTrue(view(project).select("#vote span.ybtn-disabled[data-login=required]").isNotEmpty())
    }

    @Test
    fun `추천한 사람이 있으면 아바타 목록과 더 보기 대화상자를 보인다`() {
        val project = newProject()
        val me = join(newUser(), project)
        val i = issue(project)
        val voters = (1..5).map { newUser("추천$it") }
        i.voters.addAll(voters); issues.save(i); entityManager.flush()
        val doc = view(project, session = login(me))
        assertTrue(doc.select("#vote.voter-exists").isNotEmpty())
        assertEquals(3, doc.select(".voter-list li").size - doc.select(".voter-list li[data-bs-toggle=tooltip]").size)
        assertEquals("and 2 others", doc.selectFirst(".voter-list li[data-bs-toggle=tooltip] a")!!.text().trim())
        assertEquals(5, doc.select("#voters .modal-body li").size)
    }

    @Test
    fun `이메일 복사 단추의 문구는 추천한 사람마다 이름 꺾쇠 이메일 세미콜론을 공백 없이 이어 붙인다 (v1_6 Twirl 반복은 구분자가 없다)`() {
        val project = newProject()
        val me = join(newUser(), project)
        val i = issue(project)
        val voters = (1..2).map { newUser("추천$it") }
        i.voters.addAll(voters); issues.save(i); entityManager.flush()
        val doc = view(project, session = login(me))
        val text = doc.selectFirst(".copy-email-btn")!!.attr("data-copy-text")
        // 항목 사이에 공백이나 구분자가 없다. 항목의 순서는 목록이 정하므로 항목을 세미콜론 뒤에서 잘라 비교한다
        assertEquals(voters.map { "${it.name} <${it.email}>;" }.toSet(), text.split(Regex("(?<=;)")).filter { it.isNotEmpty() }.toSet())
        assertEquals(voters.sumOf { "${it.name} <${it.email}>;".length }, text.length)
    }

    // --- 공유자, 하위 이슈 ---

    @Test
    fun `공유자는 수정 권한이 있으면 입력 상자, 없으면 이름 목록이다`() {
        val project = newProject()
        val member = join(newUser(), project)
        val shared = newUser("공유받음")
        val i = issue(project)
        entityManager.persist(IssueSharer(loginId = shared.loginId, user = shared, issue = i)); entityManager.flush()
        val editable = view(project, session = login(member))
        assertEquals(listOf(shared.loginId), editable.select("select#issueSharer[multiple] option[selected]").map { it.attr("value") })
        assertEquals("1", editable.selectFirst(".issue-sharer-count")!!.text())
        val readonly = view(project)
        assertEquals(listOf("공유받음"), readonly.select("#sharer-list .sharer-item .name").map { it.text() })
        assertTrue(view(newProject().also { issue(it) }.let { it }).select(".sharer-list.hideFromDisplayOnly").isNotEmpty())
    }

    @Test
    fun `부모 이슈는 하위 이슈 목록을 보인다`() {
        val project = newProject()
        val parent = issue(project, 1, title = "부모")
        issue(project, 2, title = "열린 자식", parent = parent)
        issue(project, 3, title = "닫힌 자식", parent = parent, state = State.CLOSED)
        val doc = view(project, 1)
        assertEquals("#1 부모", doc.selectFirst(".subtasks .parent-issue a")!!.text().trim())
        assertEquals(listOf("#2", "#3"), doc.select(".subtasks .child-issue .subtask-number").map { it.text() })
        assertTrue(doc.select(".subtasks .parent-issue .upload-progress.red-outline").isNotEmpty())
        assertEquals(listOf("#2", "#3"), view(project, 2).select(".subtasks .child-issue .subtask-number").map { it.text() })
    }

    @Test
    fun `다른 프로젝트에 있는 하위 이슈의 댓글 수 링크는 그 하위 이슈의 프로젝트를 가리킨다 (R-102)`() {
        val parentProject = newProject(); val childProject = newProject()
        val parent = issue(parentProject, 1, title = "부모")
        val child = issue(childProject, 7, title = "다른 프로젝트의 자식", parent = parent)
        val writer = newUser(); comment(child, writer); comment(child, writer)
        val doc = view(parentProject, 1)
        val href = doc.selectFirst(".subtasks .child-issue a.comments-count")!!.attr("href")
        // v1.6는 부모 프로젝트의 같은 번호 이슈를 가리켰다
        assertEquals("/${childProject.owner}/${childProject.name}/issue/7#comments", href)
    }

    // --- 댓글과 타임라인 ---

    @Test
    fun `댓글이 시간 순서로 보이고 개수가 나온다`() {
        val project = newProject()
        val author = newUser(); val other = newUser("댓글쓴이")
        val i = issue(project, author = author)
        comment(i, other, "첫 댓글", at = 1_700_000_200_000L)
        comment(i, author, "둘째 댓글", at = 1_700_000_300_000L)
        val doc = view(project)
        assertEquals("2", doc.selectFirst("#timeline .comment-header .num")!!.text())
        assertEquals(listOf("첫 댓글", "둘째 댓글"), doc.select("#timeline .timeline-list li.comment .comment-body p").map { it.text() })
        val first = doc.selectFirst("#timeline li.comment")!!
        assertEquals("comment-${first.id().removePrefix("comment-")}", first.id())
        assertEquals("댓글쓴이", first.selectFirst(".comment_author strong")!!.text())
    }

    @Test
    fun `내 댓글은 author 표시가 붙는다`() {
        val project = newProject()
        val me = join(newUser(), project)
        val i = issue(project)
        comment(i, me)
        assertTrue(view(project, session = login(me)).select("#timeline li.comment.author").isNotEmpty())
    }

    @Test
    fun `댓글의 수정과 삭제 단추는 권한에 따라 보인다`() {
        val project = newProject()
        val me = join(newUser(), project)
        val other = newUser()
        val i = issue(project)
        val mine = comment(i, me, "내 것"); val theirs = comment(i, other, "남의 것")
        val doc = view(project, session = login(me))
        assertTrue(doc.select("#comment-${mine.id} button[data-toggle=comment-delete]").isNotEmpty())
        assertEquals("${base(project)}/issue/1/comment/${mine.id}/delete", doc.selectFirst("#comment-${mine.id} button[data-toggle=comment-delete]")!!.attr("data-request-uri"))
        assertTrue(doc.select("#comment-${mine.id} button[data-toggle=comment-edit]").isNotEmpty())
        assertTrue(doc.select("#comment-${theirs.id} button[data-toggle=comment-delete]").isEmpty(), "남의 댓글에는 구성원에게도 삭제 단추가 없다 (X-36, D-48)")
        assertTrue(doc.select("#comment-${theirs.id} button[data-toggle=comment-edit]").isNotEmpty(), "수정은 GitHub처럼 구성원에게 열려 있다")
        assertTrue(view(project).select("button[data-toggle=comment-delete]").isEmpty())
    }

    @Test
    fun `댓글 수정 폼에는 현재 내용과 첨부 영역이 있다`() {
        val project = newProject()
        val me = join(newUser(), project)
        val i = issue(project)
        val c = comment(i, me, "고칠 내용")
        val form = view(project, session = login(me)).selectFirst("#comment-editform-${c.id} form")!!
        assertEquals("${base(project)}/issue/1/comments/${c.id}", form.attr("action"))
        assertEquals("고칠 내용", form.selectFirst("textarea[name=contents]")!!.text())
        assertEquals("ISSUE_COMMENT", form.selectFirst("div#upload-${c.id}")!!.attr("data-resourceType"), form.select("div#upload-${c.id}").outerHtml())
    }

    @Test
    fun `댓글의 추천 단추`() {
        val project = newProject()
        val me = join(newUser(), project)
        val i = issue(project)
        val c = comment(i, newUser())
        val doc = view(project, session = login(me))
        assertEquals("${base(project)}/issue/1/comment/${c.id}/vote", doc.selectFirst("#comment-${c.id} button[data-request-type=comment-vote]")!!.attr("data-request-uri"))
        assertTrue(view(project).select("#comment-${c.id} i.vote-heart-disable-hover").isNotEmpty())
    }

    @Test
    fun `한 줄 댓글은 부모 댓글 아래에 보이고 목록에는 따로 나오지 않는다`() {
        val project = newProject()
        val me = join(newUser(), project)
        val i = issue(project)
        val parent = comment(i, me, "부모 댓글")
        val child = comment(i, me, "한 줄 댓글", parent = parent, at = 1_700_000_300_000L)
        val doc = view(project, session = login(me))
        assertEquals(1, doc.select(".span-left-pane #timeline ul.comments > li.comment").size)
        assertEquals("한 줄 댓글", doc.selectFirst("#comment-${parent.id} .child-comments .one-line-comment p")!!.text())
        assertTrue(doc.select("#comment-${parent.id} div#comment-${child.id}").isNotEmpty())
        val form = doc.selectFirst("#comment-${parent.id} .child-comment-input-form form")!!
        assertEquals("${base(project)}/issue/1/comments", form.attr("action"))
        assertEquals(parent.id.toString(), form.selectFirst("input[name=parentCommentId]")!!.attr("value"))
    }

    @Test
    fun `이벤트가 댓글 사이에 시간 순서로 나온다`() {
        val project = newProject()
        val me = join(newUser("나"), project)
        val i = issue(project)
        comment(i, me, "댓글")
        entityManager.persist(IssueEvent(created = Date(1_700_000_250_000L), senderLoginId = me.loginId, issue = i, eventType = EventType.ISSUE_STATE_CHANGED, oldValue = "open", newValue = "closed"))
        entityManager.flush()
        val doc = view(project, session = login(me))
        val items = doc.select(".span-left-pane #timeline ul.comments > li")
        assertEquals(2, items.size)
        assertTrue(items[0].hasClass("comment")); assertTrue(items[1].hasClass("event"))
        assertEquals("Closed", items[1].selectFirst(".state.closed")!!.text())
        assertTrue(items[1].text().contains("나"))
    }

    @Test
    fun `담당자 마일스톤 라벨 이벤트의 모양`() {
        val project = newProject()
        val me = join(newUser("나"), project); val other = newUser("그분")
        val milestone = milestones.save(Milestone(project = project, title = "v1", state = State.OPEN))
        val category = categories.save(IssueLabelCategory(project = project, name = "종류", isExclusive = false))
        labels.save(IssueLabel(project = project, category = category, name = "버그", color = "#f00"))
        val i = issue(project)
        fun event(type: EventType, old: String?, new: String?, at: Long) =
            entityManager.persist(IssueEvent(created = Date(at), senderLoginId = me.loginId, issue = i, eventType = type, oldValue = old, newValue = new))
        event(EventType.ISSUE_ASSIGNEE_CHANGED, null, other.loginId, 1_700_000_300_000L)
        event(EventType.ISSUE_MILESTONE_CHANGED, "-1", milestone.id.toString(), 1_700_000_400_000L)
        event(EventType.ISSUE_LABEL_CHANGED, "", "종류 - 버그 #f00", 1_700_000_500_000L)
        entityManager.flush()
        val doc = view(project, session = login(me))
        assertEquals("Assigned", doc.select("#timeline li.event .state.changed").first()!!.text())
        assertTrue(doc.select("#timeline li.event a[href=/${other.loginId}]").isNotEmpty())
        assertEquals("${base(project)}/milestone/${milestone.id}", doc.selectFirst("#timeline li.event a[href*=/milestone/]")!!.attr("href"))
        assertEquals("버그", doc.selectFirst("#timeline li.event .issue-label")!!.text())
        assertTrue(doc.selectFirst("#timeline li.event .issue-label")!!.attr("style").contains("#f00"))
    }

    @Test
    fun `본문 변경 이벤트는 보이지 않는다`() {
        val project = newProject()
        val me = join(newUser(), project)
        val i = issue(project)
        entityManager.persist(IssueEvent(created = Date(), senderLoginId = me.loginId, issue = i, eventType = EventType.ISSUE_BODY_CHANGED, oldValue = "a", newValue = "b")); entityManager.flush()
        assertTrue(view(project, session = login(me)).select("#timeline li.event").isEmpty())
    }

    @Test
    fun `이벤트만 있는 이슈도 색인의 댓글 목록 상자를 그린다 (v1_6 comments + events가 0보다 크면)`() {
        val project = newProject()
        val me = join(newUser(), project)
        val i = issue(project)
        assertTrue(view(project, session = login(me)).select(".issue-info #timeline ul.comments").isEmpty())
        entityManager.persist(IssueEvent(created = Date(), senderLoginId = me.loginId, issue = i, eventType = EventType.ISSUE_BODY_CHANGED, oldValue = "a", newValue = "b")); entityManager.flush()
        val box = view(project, session = login(me)).selectFirst(".issue-info #timeline ul.comments")!!
        assertTrue(box.select("li").isEmpty())
    }

    @Test
    fun `댓글 입력 폼은 댓글을 쓸 수 있으면 폼이고 아니면 비활성 상자이다`() {
        val project = newProject()
        val me = join(newUser(), project)
        issue(project)
        val form = view(project, session = login(me)).selectFirst("form#comment-form")!!
        assertEquals("${base(project)}/issue/1/comments", form.attr("action"))
        assertEquals("multipart/form-data", form.attr("enctype"))
        assertTrue(form.select("textarea[name=contents]").isNotEmpty())
        assertTrue(form.select("#upload[data-resource-type=ISSUE_COMMENT]").isNotEmpty())
        val anonymous = view(project)
        assertTrue(anonymous.select("form#comment-form").isEmpty())
        assertTrue(anonymous.select(".write-comment-box textarea.disabled").isNotEmpty())
    }

    @Test
    fun `초안에는 댓글 영역이 없다`() {
        val project = newProject()
        val me = join(newUser(), project)
        issue(project, draft = true, state = State.DRAFT, author = me)
        assertTrue(view(project, session = login(me)).select(".span-left-pane #comments, form#comment-form").isEmpty())
    }

    // --- 오른쪽 창 ---

    @Test
    fun `오른쪽 창은 수정 권한에 따라 입력 또는 읽기 전용이다`() {
        val project = newProject()
        val member = join(newUser(), project)
        val assignee = newUser("담당자")
        val milestone = milestones.save(Milestone(project = project, title = "v1", state = State.OPEN))
        val category = categories.save(IssueLabelCategory(project = project, name = "종류", isExclusive = false))
        val label = labels.save(IssueLabel(project = project, category = category, name = "버그", color = "#f00"))
        val i = issue(project, assignee = assignee, milestone = milestone, issueLabels = setOf(label), dueDate = Date(System.currentTimeMillis() + 3 * 86_400_000L))
        val editable = view(project, session = login(member)).selectFirst("form#issueUpdateForm")!!
        assertEquals("${base(project)}/issues", editable.attr("action"))
        assertEquals(i.id.toString(), editable.selectFirst("input[name=issues[0].id]")!!.attr("value"))
        assertEquals(assignee.loginId, editable.selectFirst("select#assignee[name=assigneeLoginId] option[selected]")!!.attr("value"))
        assertEquals(milestone.id.toString(), editable.selectFirst("select#milestone[name=milestone.id] option[selected]")!!.attr("value"))
        assertTrue(editable.select("input[name=dueDate][data-toggle=calendar]").isNotEmpty())
        assertTrue(editable.selectFirst("select#labelIds option[value=${label.id}]")!!.hasAttr("selected"))

        val readonly = view(project).selectFirst("form#issueUpdateForm")!!
        assertEquals("담당자", readonly.selectFirst("a.usf-group .name")!!.text())
        assertEquals("v1", readonly.select("a[href*=/milestone/]").text().trim())
        assertEquals(1, readonly.select("a.issue-label.static").size)
        assertTrue(readonly.select("select#assignee, select#milestone, select#labelIds").isEmpty())
    }

    @Test
    fun `담당자와 마일스톤이 없으면 안내 문구이다`() {
        val project = newProject()
        issue(project)
        val form = view(project).selectFirst("form#issueUpdateForm")!!
        assertTrue(form.text().contains("No assignee"))
        assertTrue(form.text().contains("No milestone") || form.select("a[href\$=newMilestoneForm]").isNotEmpty())
    }

    @Test
    fun `마일스톤 메뉴가 꺼져 있으면 마일스톤 칸이 없다`() {
        val project = newProject(milestone = false)
        issue(project)
        assertTrue(view(project).select("form#issueUpdateForm a[href*=milestone], form#issueUpdateForm select#milestone").isEmpty())
    }

    @Test
    fun `오른쪽 창 아래에는 댓글 목록 색인이 있다`() {
        val project = newProject()
        val me = join(newUser(), project)
        val i = issue(project)
        val c = comment(i, me, "색인 댓글")
        val index = view(project, session = login(me)).selectFirst(".issue-info #timeline li.index-comment")!!
        assertEquals("#comment-${c.id}", index.attr("data-location"))
        assertEquals("색인 댓글", index.selectFirst(".comment-body a")!!.text())
    }

    @Test
    fun `보이지 않는 입력값과 스크립트`() {
        val project = newProject()
        val i = issue(project)
        val doc = view(project)
        assertEquals("a50e7a35bfe3bb4fa8c6b3d4d8f5c4e9c1e0f2b8".length, doc.selectFirst("#issueBodyChecksum")!!.attr("value").length)
        assertEquals("0", doc.selectFirst("#numOfComments")!!.attr("value"))
        assertEquals(i.updatedDate!!.time.toString(), doc.selectFirst("#issueUpdateDate")!!.attr("value"))
        assertTrue(doc.select("script").any { "issue.View" in it.data() && "\"nextState\"" in it.data() && "${base(project)}/issue/1/nextstate" in it.data().replace("\\/", "/") })
        assertTrue(doc.select("#helpKeys").isNotEmpty())
    }

    // --- 접근 ---

    @Test
    fun `없는 이슈는 404 화면이고 JSON을 원하면 안내 JSON이다`() {
        val project = newProject()
        mockMvc.perform(get("${base(project)}/issue/99")).andExpect(status().isNotFound).andExpect(header().string("Vary", "Accept"))
        mockMvc.perform(get("${base(project)}/issue/99").header(HttpHeaders.ACCEPT, "application/json"))
            .andExpect(status().isOk).andExpect(jsonPath("$.title").value(99)).andExpect(jsonPath("$.body").value("Issue does not exist"))
    }

    @Test
    fun `비공개 프로젝트의 이슈는 비구성원에게 막힌다`() {
        val project = newProject(ProjectScope.PRIVATE)
        issue(project)
        mockMvc.perform(get("${base(project)}/issue/1").session(login(newUser()))).andExpect(status().isForbidden)
    }

    @Test
    fun `초안은 쓴 사람만 볼 수 있다`() {
        val project = newProject()
        val author = join(newUser(), project); val other = join(newUser(), project)
        issue(project, author = author, draft = true, state = State.DRAFT)
        mockMvc.perform(get("${base(project)}/issue/1").session(login(other))).andExpect(status().isForbidden)
        mockMvc.perform(get("${base(project)}/issue/1")).andExpect(status().isForbidden)
        view(project, session = login(author))
    }

    @Test
    fun `JSON을 원하면 이슈 요약 JSON이다`() {
        val project = newProject()
        issue(project, body = "가".repeat(300))
        val result = mockMvc.perform(get("${base(project)}/issue/1").header(HttpHeaders.ACCEPT, "application/json"))
            .andExpect(status().isOk).andExpect(jsonPath("$.id").value(1)).andExpect(jsonPath("$.title").value("이슈 제목")).andExpect(jsonPath("$.state").value("OPEN"))
            .andExpect(jsonPath("$.link").value("${base(project)}/issue/1")).andExpect(jsonPath("$.createdDate").exists()).andReturn()
        val body = tools.jackson.databind.json.JsonMapper.builder().build().readTree(result.response.contentAsString).get("body").stringValue()
        assertEquals(200, body.length); assertTrue(body.endsWith("..."))
    }

    @Test
    fun `최근 본 이슈의 주소는 리버스 라우트처럼 경로 조각을 인코딩한다 (v1_6 RecentIssue)`() {
        val project = newProject()
        project.name = "한글 이름"; projects.save(project)
        val me = join(newUser(), project)
        issue(project)
        mockMvc.perform(get("/{o}/{n}/issue/1", project.owner, project.name).session(login(me))).andExpect(status().isOk)
        val url = entityManager.createQuery("select r.url from RecentIssue r where r.user.id = :u", String::class.java).setParameter("u", me.id).singleResult
        assertEquals("/${project.owner}/%ED%95%9C%EA%B8%80%20%EC%9D%B4%EB%A6%84/issue/1", url)
    }

    @Test
    fun `보면 방문 기록이 남는다`() {
        val project = newProject()
        val me = join(newUser(), project)
        val i = issue(project)
        view(project, session = login(me))
        assertEquals(1, entityManager.createQuery("select r from RecentIssue r where r.user.id = :u and r.issue.id = :i").setParameter("u", me.id).setParameter("i", i.id).resultList.size)
        assertEquals(1, entityManager.createQuery("select r from RecentProject r where r.userId = :u").setParameter("u", me.id).resultList.size)
        view(project, session = login(me))
        assertEquals(1, entityManager.createQuery("select r from RecentIssue r where r.user.id = :u").setParameter("u", me.id).resultList.size)
    }

    @Test
    fun `타임라인 조각은 댓글과 이벤트 목록만 돌려준다`() {
        val project = newProject()
        val me = join(newUser(), project)
        val i = issue(project)
        comment(i, me, "조각 댓글")
        val doc = Jsoup.parse(mockMvc.perform(get("${base(project)}/issue/1/timeline")).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals("조각 댓글", doc.selectFirst("ul.comments li.comment .comment-body p")!!.text())
        assertTrue(doc.select("nav, footer, .project-menu-outer").isEmpty())
    }

    @Test
    fun `추천자 대화상자는 나를 포함한 전체 추천자 목록이고 나만 추천했어도 있다 (R-25)`() {
        val project = newProject()
        val me = join(newUser("나"), project)
        val other = newUser("다른사람")
        val i = issue(project)
        i.voters.addAll(listOf(me, other)); issues.save(i); entityManager.flush()
        val doc = view(project, session = login(me))
        // v1.6은 대화상자 목록에서 현재 사용자를 뺐다
        assertEquals(setOf("나", "다른사람"), doc.select("#voters .modal-body li .name").map { it.text() }.toSet())
        i.voters.remove(other); issues.save(i); entityManager.flush(); entityManager.clear()
        val onlyMe = view(project, session = login(me))
        assertEquals(listOf("나"), onlyMe.select("#voters .modal-body li .name").map { it.text() })
        assertTrue(onlyMe.select("#vote.voter-exists .voter-list li").isNotEmpty())
    }

    @Test
    fun `초안의 수정 화면과 타임라인은 작성자만 연다 (보안 점검 M-15, 열람 화면과 같은 규칙)`() {
        val project = newProject(); val author = join(newUser(), project); val other = join(newUser(), project)
        issue(project, 1, author, draft = true, state = State.DRAFT)
        for (path in listOf("${base(project)}/issue/1/editform", "${base(project)}/issue/1/timeline")) {
            mockMvc.perform(get(path).session(login(other))).andExpect(status().isForbidden)
            mockMvc.perform(get(path).session(login(author))).andExpect(status().isOk)
        }
    }

    @Test
    fun `다음 상태 단추는 이슈를 고칠 수 있는 사람에게만 준다`() {
        val project = newProject(); issue(project)
        fun nextState(session: MockHttpSession) = Regex("\"nextState\": \"(\\w*)\"").find(view(project, session = session).select("script").joinToString("\n") { it.data() })!!.groupValues[1]
        assertEquals("closed", nextState(login(join(newUser(), project)))); assertEquals("", nextState(login(newUser())))
    }

    private fun event(i: Issue, by: User, type: EventType, old: String?, new: String?, at: Long) { entityManager.persist(IssueEvent(created = Date(at), senderLoginId = by.loginId, issue = i, eventType = type, oldValue = old, newValue = new)); entityManager.flush() }

    @Test
    fun `라벨을 바꾼 이벤트는 붙인 것과 뗀 것을 모두 보이고 둘 다 비어 있으면 그리지 않는다`() {
        val project = newProject(); val me = join(newUser(), project); val category = categories.save(IssueLabelCategory(project = project, name = "우선순위", isExclusive = true))
        for (name in listOf("낮음", "높음")) labels.save(IssueLabel(project = project, category = category, name = name, color = "#f00"))
        val i = issue(project); event(i, me, EventType.ISSUE_LABEL_CHANGED, "우선순위 - 낮음 #f00", "우선순위 - 높음 #f00", 1_700_000_300_000L); event(i, me, EventType.ISSUE_LABEL_CHANGED, "", "", 1_700_000_400_000L)
        val shown = view(project).select("#timeline li.event"); assertEquals(1, shown.size)
        assertEquals(setOf("낮음", "높음"), shown.select(".issue-label").map { it.text() }.toSet()); assertEquals(1, shown.select(".label-added").size); assertEquals(1, shown.select(".label-deleted").size)
    }

    @Test
    fun `옮긴 이슈의 타임라인은 옛 프로젝트의 마일스톤을 가리고 커밋은 원래 프로젝트를 가리킨다`() {
        val old = newProject(ProjectScope.PRIVATE); val now = newProject(); val member = join(newUser(), old)
        val secret = milestones.save(Milestone(project = old, title = "비밀 마일스톤", state = State.OPEN)); val i = issue(now); val commit = "a".repeat(40)
        event(i, member, EventType.ISSUE_MILESTONE_CHANGED, "-1", secret.id.toString(), 1_700_000_300_000L); event(i, member, EventType.ISSUE_REFERRED_FROM_COMMIT, null, commit, 1_700_000_310_000L)
        event(i, member, EventType.ISSUE_MOVED, "${old.owner}/${old.name}", "${now.owner}/${now.name}", 1_700_000_320_000L); event(i, member, EventType.ISSUE_REFERRED_FROM_COMMIT, null, "b".repeat(40), 1_700_000_330_000L)
        val outside = view(now); assertTrue("비밀 마일스톤" !in outside.html()); assertTrue(outside.select("#timeline li.event a[href*=/milestone/]").isEmpty())
        val inside = view(now, session = login(member)); assertTrue("비밀 마일스톤" in inside.selectFirst("#timeline")!!.text()); assertTrue(inside.select("#timeline li.event a[href*=/milestone/]").isEmpty())
        assertEquals(listOf("${base(old)}/commit/$commit", "${base(now)}/commit/${"b".repeat(40)}"), inside.select("#timeline li.event a[href*=/commit/]").map { it.attr("href") })
        // 원래 프로젝트를 볼 수 없으면 그 이름과 커밋 번호 대신 일반 문구만 보인다
        assertEquals(listOf("${base(now)}/commit/${"b".repeat(40)}"), outside.select("#timeline li.event a[href*=/commit/]").map { it.attr("href") })
        for (secret in listOf(old.owner!!, old.name!!, commit)) assertTrue(secret !in outside.select("#timeline li.event").outerHtml(), secret)
        assertTrue("moved this issue from another project" in outside.select("#timeline").text()); assertEquals(base(old), inside.select("#timeline li.event a.link").map { it.attr("href") }.single { "commit" !in it })
    }

    @Test
    fun `하위 이슈 하나만 읽을 수 있는 비구성원에게는 부모와 형제를 보이지 않고 구성원에게는 공유받았어도 보인다`() {
        val project = newProject(ProjectScope.PRIVATE); val outsider = newUser(); val member = join(newUser(), project)
        val parent = issue(project, 1, title = "비밀 부모"); issue(project, 2, title = "비밀 형제", parent = parent); issue(project, 3, title = "내 이슈", parent = parent)
        fun share(who: User) { entityManager.persist(dev.yona.domain.issue.IssueSharer(created = java.time.LocalDate.now(), loginId = who.loginId, user = who, issue = issues.findByProjectIdAndNumber(project.id!!, 3))); entityManager.flush() }
        share(outsider); share(member)
        val doc = view(project, 3, login(outsider)); assertTrue("비밀 부모" !in doc.html()); assertTrue("비밀 형제" !in doc.html())
        val inside = view(project, 3, login(member)).html(); assertTrue("비밀 부모" in inside && "비밀 형제" in inside, "공유받았어도 구성원이면 보인다")
    }

    @Test
    fun `댓글과 이벤트가 늘어도 보기의 질의가 늘지 않는다`() {
        val project = newProject(); val me = join(newUser(), project); val i = issue(project)
        val category = categories.save(IssueLabelCategory(project = project, name = "종류", isExclusive = false)); labels.save(IssueLabel(project = project, category = category, name = "버그", color = "#f00"))
        fun more(count: Int) = repeat(count) { val by = newUser(); val c = comment(i, by, "댓글 $it"); comment(i, newUser(), "한 줄 $it", parent = c); event(i, by, EventType.ISSUE_LABEL_CHANGED, "", "종류 - 버그 #f00", 1_700_000_300_000L + it) }
        val session = login(me); var doc = view(project, session = session)
        fun queries(): Long { entityManager.flush(); entityManager.clear(); return dev.yona.support.QueryCounter.count { doc = view(project, session = session) } }
        more(2); val few = queries(); more(8); val many = queries()
        assertEquals(10, doc.select(".span-left-pane #timeline li.comment").size); assertEquals(10, doc.select(".span-left-pane .one-line-comment p").count { it.text().startsWith("한 줄") }); assertEquals(10, doc.select("#timeline li.event .issue-label").size)
        assertEquals(few, many, "댓글이나 이벤트마다 따로 읽는 질의가 있다")
    }

    @Test
    fun `볼 수 없는 풀 리퀘스트가 언급한 이벤트에는 제목과 번호와 프로젝트를 알리지 않는다`() {
        val old = newProject(ProjectScope.PRIVATE); val now = newProject(); val member = join(newUser(), old); val i = issue(now)
        val codeHidden = newProject().also { it.isCodeAccessibleMemberOnly = true; projects.save(it) }; join(member, codeHidden)
        for ((n, place) in listOf(old, codeHidden).withIndex()) {
            val pull = dev.yona.domain.pullrequest.PullRequest(title = "비밀 기능 $n", number = 70L + n, state = State.OPEN, toProject = place, fromProject = place); entityManager.persist(pull)
            event(i, member, EventType.ISSUE_REFERRED_FROM_PULL_REQUEST, null, pull.id.toString(), 1_700_000_300_000L + n)
        }
        for (session in listOf(null, login(newUser()))) {
            val shown = view(now, session = session).select("#timeline li.event"); assertEquals(2, shown.size); val html = shown.outerHtml()
            for (secret in listOf("비밀 기능", "-70", "-71", old.name!!, codeHidden.name!!)) assertTrue(secret !in html, "$secret: $html")
        }
        val inside = view(now, session = login(member)).select("#timeline li.event a[href*=/pullRequest/]")
        assertEquals(listOf("비밀 기능 0", "비밀 기능 1"), inside.map { it.text() }); assertEquals("${base(old)}/pullRequest/70", inside[0].attr("href"))
    }

    @Test
    fun `라벨 여러 개를 한 번에 바꾼 이벤트는 라벨마다 상자를 그린다`() {
        val project = newProject(); val me = join(newUser(), project)
        fun label(category: String, name: String, color: String) = labels.save(IssueLabel(project = project, category = categories.save(IssueLabelCategory(project = project, name = category)), name = name, color = color))
        val picked = listOf(label("종류", "버그", "#f00"), label("Backend", "A - B", "red"), label("Area", "버그 #2", "rgb(1, 2, 3)"))
        val value = dev.yona.domain.issue.IssueMassUpdateService.describe(picked); val i = issue(project)
        event(i, me, EventType.ISSUE_LABEL_CHANGED, "", value, 1_700_000_300_000L); event(i, me, EventType.ISSUE_LABEL_CHANGED, value, "", 1_700_000_310_000L)
        fun boxes() = view(project).select("#timeline li.event").map { line -> line.select(".issue-label").map { it.text() } }
        assertEquals(listOf(listOf("버그", "A - B", "버그 #2"), listOf("버그", "A - B", "버그 #2")), boxes())
        // 이벤트를 남긴 뒤에 색을 바꾸면 지금 색으로 그리고, 지운 라벨은 이름만 보인다
        picked[0].color = "#00ff00"; labels.save(picked[0]); labels.delete(picked[2]); entityManager.flush()
        assertEquals(listOf("버그", "A - B"), boxes()[0]); assertTrue("#00ff00" in view(project).select("#timeline .issue-label").first()!!.attr("style"))
    }

    @Test
    fun `볼 수 없는 프로젝트에 있을 때 바꾼 라벨과 코드를 볼 수 없는 프로젝트의 커밋은 이력에 드러나지 않는다`() {
        val old = newProject(ProjectScope.PRIVATE); val now = newProject().also { it.isCodeAccessibleMemberOnly = true; projects.save(it) }; val member = join(join(newUser(), old), now); val i = issue(now); val commit = "c".repeat(40)
        event(i, member, EventType.ISSUE_LABEL_CHANGED, "", "비밀종류 - 비밀라벨 #f00", 1_700_000_300_000L); event(i, member, EventType.ISSUE_MOVED, "${old.owner}/${old.name}", "${now.owner}/${now.name}", 1_700_000_310_000L)
        event(i, member, EventType.ISSUE_LABEL_CHANGED, "", "종류 - 여기라벨 #f00", 1_700_000_320_000L); event(i, member, EventType.ISSUE_REFERRED_FROM_COMMIT, null, commit, 1_700_000_330_000L); event(i, member, EventType.ISSUE_MOVED, "없는/프로젝트", "a/b", 1_700_000_290_000L)
        val outside = view(now, session = login(newUser())).select("#timeline li.event"); assertEquals(5, outside.size)
        for (secret in listOf("비밀종류", "비밀라벨", commit, "없는")) assertTrue(secret !in outside.outerHtml(), secret); assertTrue("여기라벨" in outside.outerHtml())
        val inside = view(now, session = login(member)).select("#timeline li.event").outerHtml(); for (shown in listOf("비밀라벨", "여기라벨", commit)) assertTrue(shown in inside, shown)
    }

    @Test
    fun `다른 비공개 프로젝트에 있는 하위 이슈는 볼 수 있는 사람에게만 제목이 보인다`() {
        val project = newProject(); val secret = newProject(ProjectScope.PRIVATE); val member = join(newUser(), secret); val parent = issue(project, 1); issue(secret, 5, title = "비밀 하위", parent = parent); issue(project, 2, title = "공개 하위", parent = parent)
        for ((session, sees) in listOf(null to false, login(member) to true)) {
            val list = mockMvc.perform(get("${base(project)}/issues").apply { session?.let { session(it) } }).andExpect(status().isOk).andReturn().response.contentAsString
            for (html in listOf(view(project, session = session).html(), list)) { assertTrue("공개 하위" in html); assertEquals(sees, "비밀 하위" in html) }
        }
    }

    @Test
    fun `목록의 진행 막대는 볼 수 있는 하위 이슈만 세고 하나도 없으면 보이지 않는다`() {
        val project = newProject(); val secret = newProject(ProjectScope.PRIVATE); val member = join(newUser(), secret)
        val parent = issue(project, 1); issue(secret, 5, title = "비밀 하위", parent = parent, state = State.CLOSED); issue(project, 2, title = "공개 하위", parent = parent)
        val hidden = issue(project, 3); issue(secret, 6, title = "비밀 하위 둘", parent = hidden, state = State.CLOSED)
        fun ratios(session: MockHttpSession?, filter: String = "") = Jsoup.parse(mockMvc.perform(get("${base(project)}/issues").param("filter", filter).apply { session?.let { session(it) } }).andExpect(status().isOk).andReturn().response.contentAsString)
            .select(".completion-ratio").map { it.text().replace(" ", "") }.sorted()
        assertEquals(1, ratios(null).size, "${ratios(null)}"); assertTrue("0/1" in ratios(null).single(), "${ratios(null)}")
        // v1.6에서 옮겨 온 자료에는 부모와 하위 이슈를 모두 가진 이슈가 있다. 펼친 목록은 형제를 보이지만 막대는 자기 하위 이슈를 센다
        val top = issue(project, 7); val middle = issue(project, 8, title = "가운데", parent = top); issue(project, 9, title = "맨 아래", parent = middle, state = State.CLOSED)
        assertEquals("1", ratios(null, "가운데").single(), "모두 닫혔으면 개수만 보인다")
        assertEquals(3, ratios(login(member)).size); assertTrue("1/2" in ratios(login(member)).joinToString(" "), "${ratios(login(member))}")
    }

    @Test
    fun `코드를 구성원에게만 연 프로젝트의 풀 리퀘스트가 여러 번 언급해도 볼 수 있는지는 한 번만 묻는다`() {
        val now = newProject(); val member = newUser(); val place = newProject().also { it.isCodeAccessibleMemberOnly = true; projects.save(it) }; join(member, place); val i = issue(now); val session = login(member); var at = 1_700_000_300_000L
        fun more(count: Int) = repeat(count) {
            val pull = dev.yona.domain.pullrequest.PullRequest(title = "기능", number = at, state = State.OPEN, toProject = place, fromProject = place); entityManager.persist(pull); event(i, member, EventType.ISSUE_REFERRED_FROM_PULL_REQUEST, null, pull.id.toString(), at++)
        }
        fun queries(): Long { entityManager.flush(); entityManager.clear(); return dev.yona.support.QueryCounter.count { view(now, session = session) } }
        more(2); queries(); val few = queries(); more(6); assertEquals(few, queries())
    }

    @Test
    fun `지워진 라벨의 분류 이름이 있는 라벨의 분류 이름으로 끝나도 나누지 않는다`() {
        val project = newProject(); val category = categories.save(IssueLabelCategory(project = project, name = "종류", isExclusive = false)); val bug = labels.save(IssueLabel(project = project, category = category, name = "버그", color = "#00ff00"))
        fun text(value: String) = Jsoup.parse(LabelEventBoxes.render(value, listOf(bug))).let { doc -> doc.text() to doc.select(".issue-label").size }
        assertEquals("버그" to 0, text("하위종류 - 버그 #ff0000"))
        assertEquals("기능 버그" to 0, text("상태 - 기능 #ff0000하위종류 - 버그 #0000ff"))
        assertEquals("기능 버그" to 1, text("상태 - 기능 #ff0000종류 - 버그 #00ff00")); assertEquals("기능 버그" to 1, text("상태 - 기능 rgb(1, 2, 3)종류 - 버그 #00ff00")); assertEquals("큰 기능" to 0, text("상태 - 큰 기능 red"))
        assertEquals("버그 버그 버그" to 2, text("종류 - 버그 #00ff00하위종류 - 버그 #0000ff종류 - 버그 #00ff00"))
    }
}
