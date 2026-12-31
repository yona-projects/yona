package dev.yona.web.issue

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 마일스톤을 검증한다. 목록, 만들기, 수정, 삭제, 열기/닫기, 보기(이슈 목록 제외).
 *
 * 원본: `app/controllers/MilestoneApp.java`, `app/models/Milestone.java`,
 * `app/views/milestone/{list,create,edit,view}.scala.html`.
 */
@AutoConfigureMockMvc
@Transactional
class MilestoneTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var milestones: MilestoneRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var attachments: AttachmentRepository
    @Autowired private lateinit var entityManager: EntityManager

    private var sequence = 0

    private fun newUser(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "ms$n", name = "ms$n", email = "ms$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    private fun newProject(scope: ProjectScope = ProjectScope.PUBLIC): Project {
        val n = ++sequence
        val project = projects.save(Project(owner = "mo$n", name = "mp$n", vcs = "GIT", projectScope = scope))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        return project
    }

    private fun join(user: User, project: Project, role: RoleType): User {
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(role.id).get()))
        return user
    }

    private fun manager(project: Project) = join(newUser(), project, RoleType.MANAGER)

    private fun base(project: Project) = "/${project.owner}/${project.name}"

    private fun daysFromNow(days: Int): Date = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, days); set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 0) }.time

    private fun newMilestone(project: Project, title: String, state: State = State.OPEN, dueDate: Date? = null, contents: String? = null) =
        milestones.save(Milestone(project = project, title = title, state = state, dueDate = dueDate, contents = contents))

    private fun newIssue(project: Project, milestone: Milestone?, state: State, number: Long) = issues.save(
        Issue(project = project, number = number, title = "이슈 $number", state = state, milestone = milestone, createdDate = Date(), updatedDate = Date())
    )

    private fun page(path: String, session: MockHttpSession? = null): Document =
        Jsoup.parse(mockMvc.perform(get(path).apply { session?.let { session(it) } }).andExpect(status().isOk).andReturn().response.contentAsString)

    // --- 목록 ---

    @Test
    fun `목록의 제목과 탭`() {
        val project = newProject()
        val doc = page("${base(project)}/milestones")
        assertEquals("${project.name} - milestone - ${project.owner}/${project.name}", doc.title())
        assertEquals(listOf("Open", "Closed", "All"), doc.select("ul.nav-tabs li a").filter { "state=" in it.attr("href") }.map { it.text() })
        assertNotNull(doc.selectFirst(".tab-wrap ul.nav-tabs a.nav-link.active"))
        assertEquals("No milestone entered.", doc.selectFirst(".error-wrap p")?.text())
    }

    @Test
    fun `기본은 열린 마일스톤이고 마감일이 빠른 순이다`() {
        val project = newProject()
        newMilestone(project, "늦음", dueDate = daysFromNow(10))
        newMilestone(project, "이름", dueDate = daysFromNow(2))
        newMilestone(project, "닫힘", State.CLOSED, daysFromNow(1))
        val doc = page("${base(project)}/milestones")
        assertEquals(listOf("이름", "늦음"), doc.select("a.milestone-name").map { it.text() })
        assertEquals(listOf("닫힘"), page("${base(project)}/milestones?state=closed").select("a.milestone-name").map { it.text() })
        assertEquals(3, page("${base(project)}/milestones?state=all").select("a.milestone-name").size)
    }

    @Test
    fun `마일스톤이 하나뿐이면 비어 있는 필터 상자를 두지 않고 둘 이상이면 정렬과 검색을 둔다(A-519)`() {
        val project = newProject()
        newMilestone(project, "하나", dueDate = daysFromNow(5))
        val one = page("${base(project)}/milestones")
        assertNull(one.selectFirst(".filter-wrap.milestone"), "하나뿐이면 필터 상자(높이 30px의 빈 칸)가 없어야 한다")
        newMilestone(project, "둘", dueDate = daysFromNow(9))
        val two = page("${base(project)}/milestones")
        assertNotNull(two.selectFirst(".filter-wrap.milestone .filters"), "둘 이상이면 정렬이 있다")
        assertNotNull(two.selectFirst(".filter-wrap.milestone .search-bar"), "둘 이상이면 검색이 있다")
    }

    @Test
    fun `마감일이 없는 마일스톤은 먼저 나오고 내림차순이면 나중에 나온다`() {
        val project = newProject()
        newMilestone(project, "기한없음")
        newMilestone(project, "기한있음", dueDate = daysFromNow(3))
        assertEquals(listOf("기한없음", "기한있음"), page("${base(project)}/milestones").select("a.milestone-name").map { it.text() })
        assertEquals(listOf("기한있음", "기한없음"), page("${base(project)}/milestones?orderBy=dueDate&orderDir=desc").select("a.milestone-name").map { it.text() })
    }

    @Test
    fun `완료율 순으로 정렬한다`() {
        val project = newProject()
        val half = newMilestone(project, "절반")
        val full = newMilestone(project, "전부")
        newIssue(project, half, State.CLOSED, 1); newIssue(project, half, State.OPEN, 2)
        newIssue(project, full, State.CLOSED, 3)
        entityManager.flush()
        assertEquals(listOf("절반", "전부"), page("${base(project)}/milestones?orderBy=completionRate&orderDir=asc").select("a.milestone-name").map { it.text() })
        assertEquals(listOf("전부", "절반"), page("${base(project)}/milestones?orderBy=completionRate&orderDir=desc").select("a.milestone-name").map { it.text() })
    }

    @Test
    fun `각 항목은 이슈 수와 완료율과 마감일을 보여 준다`() {
        val project = newProject()
        val m = newMilestone(project, "v1", dueDate = daysFromNow(5))
        newIssue(project, m, State.CLOSED, 1); newIssue(project, m, State.OPEN, 2); newIssue(project, m, State.OPEN, 3)
        entityManager.flush()
        val item = page("${base(project)}/milestones").selectFirst("li.milestone")!!
        assertEquals("1 / 3", item.selectFirst(".issue-item")!!.text())
        assertEquals("33 %", item.selectFirst(".completion-rate")!!.text().replace(Regex("\\s+"), " ").trim())
        assertTrue(item.selectFirst(".progress-bar")!!.attr("style").contains("width: 33%"))
        assertEquals(SimpleDateFormat("yyyy-MM-dd").format(m.dueDate!!), item.selectFirst(".due-date strong")!!.text())
        assertTrue(item.selectFirst(".due-date .date")!!.text().contains("days left"))
        assertEquals(listOf("#2", "#3"), item.select(".state-label.open ~ .item-name .number").map { it.text() }.sorted())
        assertEquals("/${project.owner}/${project.name}/milestone/${m.id}", item.selectFirst("a.milestone-name")!!.attr("href"))
    }

    @Test
    fun `이슈가 없으면 완료율을 보이지 않고 지난 마감일은 over이다`() {
        val project = newProject()
        newMilestone(project, "지남", dueDate = daysFromNow(-3))
        val item = page("${base(project)}/milestones").selectFirst("li.milestone")!!
        assertEquals("", item.selectFirst(".completion-rate")!!.text().trim())
        assertTrue(item.selectFirst(".due-date")!!.hasClass("over"))
        assertTrue(item.selectFirst(".due-date .date")!!.text().contains("days past"))
    }

    @Test
    fun `새 마일스톤 버튼은 만들 수 있는 사용자에게만 보인다`() {
        val project = newProject()
        assertTrue(page("${base(project)}/milestones").select("a[href\$=newMilestoneForm]").isEmpty())
        assertEquals("New milestone", page("${base(project)}/milestones", login(manager(project))).selectFirst("a[href\$=newMilestoneForm]")?.text())
    }

    @Test
    fun `비공개 프로젝트의 목록은 비구성원에게 막힌다`() {
        val project = newProject(ProjectScope.PRIVATE)
        mockMvc.perform(get("${base(project)}/milestones")).andExpect(status().isForbidden)
    }

    // --- 만들기 ---

    @Test
    fun `만들기 폼은 로그인한 구성원에게만 열린다`() {
        val project = newProject()
        mockMvc.perform(get("${base(project)}/newMilestoneForm")).andExpect(status().is3xxRedirection)
        mockMvc.perform(get("${base(project)}/newMilestoneForm").session(login(newUser()))).andExpect(status().isForbidden)
        val doc = page("${base(project)}/newMilestoneForm", login(manager(project)))
        assertEquals("New milestone - ${project.owner}/${project.name}", doc.title())
        val form = doc.selectFirst("form#milestone-form")!!
        assertEquals("${base(project)}/milestones", form.attr("action"))
        assertEquals("post", form.attr("method").lowercase())
        assertEquals("250", form.selectFirst("input#title[name=title]")!!.attr("maxlength"))
        val editor = form.selectFirst("textarea[name=contents]")!!
        assertEquals("2", editor.attr("tabindex"))
        assertEquals("content-body", editor.attr("data-editor-mode"))
        assertTrue(editor.id().startsWith("editor-contents-"))
        assertTrue(form.select("[data-toggle=markdown-editor] .markdown-help .help-nav").size == 10)
        assertEquals(listOf("OPEN", "CLOSED"), form.select("input[name=state]").map { it.attr("value") })
        assertTrue(form.selectFirst("input#milestone-open")!!.hasAttr("checked"))
        assertTrue(form.select("input#dueDate[name=dueDate]").isNotEmpty())
        assertTrue(doc.select("script").any { "milestone.Write" in it.data() })
        assertTrue(doc.select("#upload[data-resource-type=MILESTONE]").isNotEmpty())
    }

    @Test
    fun `만들기 폼은 멀티파트로 보내고 올려 둔 임시 첨부가 마일스톤으로 옮겨진다 (R-23)`() {
        val project = newProject()
        val user = manager(project)
        // v1.6 폼에는 enctype이 없어 브라우저가 일반 폼으로 보냈고, 서버는 멀티파트일 때만 임시 첨부 번호를 읽어 첨부가 옮겨지지 않았다
        assertEquals("multipart/form-data", page("${base(project)}/newMilestoneForm", login(user)).selectFirst("form#milestone-form")!!.attr("enctype"))
        val temp = attachments.save(Attachment(name = "a.txt", hash = "h-r23", containerType = ResourceType.USER, containerId = user.id!!, mimeType = "text/plain", size = 1L, createdDate = Date(), ownerLoginId = user.loginId))
        mockMvc.perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("${base(project)}/milestones").session(login(user))
                .param("title", "v-attach").param("contents", "c").param("state", "OPEN").param("temporaryUploadFiles", temp.id.toString())
        ).andExpect(status().isSeeOther)
        entityManager.flush(); entityManager.clear()
        val moved = attachments.findById(temp.id!!).get()
        assertEquals(ResourceType.MILESTONE, moved.containerType)
        assertEquals(milestones.findAll().single { it.title == "v-attach" }.id, moved.containerId)
    }

    @Test
    fun `마일스톤을 만들면 마감일은 그날의 마지막 초가 되고 보기 화면으로 간다`() {
        val project = newProject()
        val result = mockMvc.perform(
            post("${base(project)}/milestones").session(login(manager(project)))
                .param("title", "v1.0").param("contents", "설명").param("state", "OPEN").param("dueDate", "2030-05-06")
        ).andExpect(status().isSeeOther).andReturn()
        val created = milestones.findAll().single { it.project?.id == project.id }
        assertEquals("v1.0", created.title)
        assertEquals("설명", created.contents)
        assertEquals(State.OPEN, created.state)
        assertEquals("2030-05-06 23:59:59", SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(created.dueDate!!))
        assertEquals("${base(project)}/milestone/${created.id}", result.response.getHeader("Location"))
    }

    @Test
    fun `마감일 없이도 만들 수 있다`() {
        val project = newProject()
        mockMvc.perform(post("${base(project)}/milestones").session(login(manager(project))).param("title", "v2").param("state", "OPEN")).andExpect(status().isSeeOther)
        assertNull(milestones.findAll().single { it.project?.id == project.id }.dueDate)
    }

    @Test
    fun `제목이 비어 있으면 오류와 함께 폼을 다시 보여 준다`() {
        val project = newProject()
        val doc = Jsoup.parse(
            mockMvc.perform(post("${base(project)}/milestones").session(login(manager(project))).param("title", "").param("contents", "남아야 함").param("state", "OPEN"))
                .andExpect(status().isOk).andReturn().response.contentAsString
        )
        assertEquals("This field is required", doc.selectFirst("input#title.error ~ .message div")?.text())
        assertEquals("남아야 함", doc.selectFirst("textarea[name=contents]")!!.text())
        assertTrue(milestones.findAll().none { it.project?.id == project.id })
    }

    @Test
    fun `같은 제목이 있으면 안내와 함께 폼을 다시 보여 준다`() {
        val project = newProject()
        newMilestone(project, "v1")
        val doc = Jsoup.parse(
            mockMvc.perform(post("${base(project)}/milestones").session(login(manager(project))).param("title", "v1").param("state", "OPEN"))
                .andExpect(status().isOk).andReturn().response.contentAsString
        )
        assertEquals("This milestone title already exists. Please enter a different title.", doc.selectFirst("input#title ~ .message div")?.text())
        assertTrue(doc.html().contains("This milestone title already exists. Please enter a different title."))
        assertEquals(1, milestones.findAll().count { it.project?.id == project.id })
    }

    @Test
    fun `제목이 겹치고 마감일 형식도 틀리면 경고는 마감일 문구가 남는다 (v1_6은 validateDueDate가 나중에 덮는다)`() {
        val project = newProject()
        newMilestone(project, "v1")
        val html = mockMvc.perform(post("${base(project)}/milestones").session(login(manager(project))).param("title", "v1").param("dueDate", "2026-13-45").param("state", "OPEN"))
            .andExpect(status().isOk).andReturn().response.contentAsString
        val duplicated = "This milestone title already exists. Please enter a different title."
        // 제목 입력란의 필드 오류로만 한 번 나오고, 경고 문구는 마감일 형식이다
        assertEquals(1, Regex(Regex.escape(duplicated)).findAll(html).count())
        assertTrue(html.contains("Invalid format. Enter the due date in YYYY-MM-DD format."))
    }

    @Test
    fun `마감일 형식이 틀리면 안내한다`() {
        val project = newProject()
        val doc = Jsoup.parse(
            mockMvc.perform(post("${base(project)}/milestones").session(login(manager(project))).param("title", "v1").param("dueDate", "2030/01/01").param("state", "OPEN"))
                .andExpect(status().isOk).andReturn().response.contentAsString
        )
        assertTrue(doc.html().contains("Invalid format. Enter the due date in YYYY-MM-DD format."))
        assertEquals("2030/01/01", doc.selectFirst("input#dueDate")!!.attr("value"))
        assertTrue(milestones.findAll().none { it.project?.id == project.id })
    }

    @Test
    fun `구성원이 아니면 만들 수 없다`() {
        val project = newProject()
        mockMvc.perform(post("${base(project)}/milestones").session(login(newUser())).param("title", "x").param("state", "OPEN")).andExpect(status().isForbidden)
        mockMvc.perform(post("${base(project)}/milestones").param("title", "x").param("state", "OPEN")).andExpect(status().isForbidden)
    }

    // --- 수정 ---

    @Test
    fun `수정 폼에는 현재 값이 들어 있다`() {
        val project = newProject()
        val m = newMilestone(project, "v1", State.CLOSED, daysFromNow(4), "설명")
        val doc = page("${base(project)}/milestone/${m.id}/editform", login(manager(project)))
        assertEquals("Edit milestone - ${project.owner}/${project.name}", doc.title())
        assertEquals("${base(project)}/milestone/${m.id}/edit", doc.selectFirst("form#milestone-form")!!.attr("action"))
        assertEquals("v1", doc.selectFirst("input#title")!!.attr("value"))
        assertEquals("설명", doc.selectFirst("textarea[name=contents]")!!.text())
        assertTrue(doc.selectFirst("input#milestone-close")!!.hasAttr("checked"))
        assertFalse(doc.selectFirst("input#milestone-open")!!.hasAttr("checked"))
        assertEquals(SimpleDateFormat("yyyy-MM-dd").format(m.dueDate!!), doc.selectFirst("input#dueDate")!!.attr("value"))
        assertEquals(m.id.toString(), doc.selectFirst("#upload")!!.attr("data-resource-id"))
    }

    @Test
    fun `마일스톤을 고친다`() {
        val project = newProject()
        val m = newMilestone(project, "v1", dueDate = daysFromNow(4))
        mockMvc.perform(
            post("${base(project)}/milestone/${m.id}/edit").session(login(manager(project)))
                .param("title", "v1.1").param("contents", "새 설명").param("state", "CLOSED").param("dueDate", "2031-01-02")
        ).andExpect(status().isSeeOther).andExpect(redirectedUrl("${base(project)}/milestone/${m.id}"))
        entityManager.flush(); entityManager.clear()
        val changed = milestones.findById(m.id!!).get()
        assertEquals("v1.1", changed.title)
        assertEquals("새 설명", changed.contents)
        assertEquals(State.CLOSED, changed.state)
        assertEquals("2031-01-02 23:59:59", SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(changed.dueDate!!))
    }

    @Test
    fun `제목을 바꾸지 않으면 중복 검사를 하지 않고 바꾸면 한다`() {
        val project = newProject()
        val m = newMilestone(project, "v1")
        newMilestone(project, "v2")
        val session = login(manager(project))
        mockMvc.perform(post("${base(project)}/milestone/${m.id}/edit").session(session).param("title", "v1").param("contents", "c").param("state", "OPEN")).andExpect(status().isSeeOther)
        val doc = Jsoup.parse(
            mockMvc.perform(post("${base(project)}/milestone/${m.id}/edit").session(session).param("title", "v2").param("contents", "c").param("state", "OPEN")).andExpect(status().isOk).andReturn().response.contentAsString
        )
        assertTrue(doc.html().contains("This milestone title already exists. Please enter a different title."))
    }

    @Test
    fun `내용이 오지 않으면 413 화면이다`() {
        val project = newProject()
        val m = newMilestone(project, "v1")
        mockMvc.perform(post("${base(project)}/milestone/${m.id}/edit").session(login(manager(project))).param("title", "v1").param("state", "OPEN"))
            .andExpect(status().isPayloadTooLarge)
    }

    @Test
    fun `수정은 구성원만 할 수 있다`() {
        val project = newProject()
        val m = newMilestone(project, "v1")
        val outsider = login(newUser())
        mockMvc.perform(get("${base(project)}/milestone/${m.id}/editform").session(outsider)).andExpect(status().isForbidden)
        mockMvc.perform(post("${base(project)}/milestone/${m.id}/edit").session(outsider).param("title", "x").param("contents", "c").param("state", "OPEN")).andExpect(status().isForbidden)
        val member = login(join(newUser(), project, RoleType.MEMBER))
        mockMvc.perform(get("${base(project)}/milestone/${m.id}/editform").session(member)).andExpect(status().isOk)
    }

    // --- 삭제, 열기, 닫기 ---

    @Test
    fun `지우면 이슈의 마일스톤이 비워지고 목록으로 간다`() {
        val project = newProject()
        val m = newMilestone(project, "v1")
        val issue = newIssue(project, m, State.OPEN, 1)
        entityManager.flush(); entityManager.clear()
        mockMvc.perform(delete("${base(project)}/milestone/${m.id}/delete").session(login(manager(project))))
            .andExpect(status().isSeeOther).andExpect(redirectedUrl("${base(project)}/milestones"))
        entityManager.flush(); entityManager.clear()
        assertNull(milestones.findById(m.id!!).orElse(null))
        assertNull(issues.findById(issue.id!!).get().milestone)
    }

    @Test
    fun `Ajax로 지우면 204와 목록 주소를 알린다`() {
        val project = newProject()
        val m = newMilestone(project, "v1")
        mockMvc.perform(delete("${base(project)}/milestone/${m.id}/delete").session(login(manager(project))).header("X-Requested-With", "XMLHttpRequest"))
            .andExpect(status().isNoContent).andExpect(header().string("Location", "${base(project)}/milestones"))
    }

    @Test
    fun `다른 프로젝트의 마일스톤은 지울 수 없다 (v1_6은 500이었다, 404로 고쳤다, milestone-F1)`() {
        val project = newProject()
        val otherProject = newProject()
        val other = newMilestone(otherProject, "남의 것")
        val user = manager(project)
        join(user, otherProject, RoleType.MANAGER)
        mockMvc.perform(delete("${base(project)}/milestone/${other.id}/delete").session(login(user))).andExpect(status().isNotFound)
        assertNotNull(milestones.findById(other.id!!).orElse(null))
    }

    @Test
    fun `다른 프로젝트 경로로는 마일스톤을 보거나 고치거나 열고 닫지 못한다 (v1_6은 번호만 보고 200과 303이었다, 고쳤다, milestone-F1)`() {
        val project = newProject()
        val otherProject = newProject()
        val other = newMilestone(otherProject, "남의 것")
        val user = manager(project)
        join(user, otherProject, RoleType.MANAGER)
        val session = login(user)
        mockMvc.perform(get("${base(project)}/milestone/${other.id}").session(session)).andExpect(status().isNotFound)
        mockMvc.perform(get("${base(project)}/milestone/${other.id}/editform").session(session)).andExpect(status().isNotFound)
        mockMvc.perform(post("${base(project)}/milestone/${other.id}/close").session(session)).andExpect(status().isNotFound)
        mockMvc.perform(post("${base(project)}/milestone/${other.id}/open").session(session)).andExpect(status().isNotFound)
        mockMvc.perform(post("${base(project)}/milestone/${other.id}/edit").session(session).param("title", "x").param("state", "open")).andExpect(status().isNotFound)
        mockMvc.perform(get("${base(otherProject)}/milestone/${other.id}").session(session)).andExpect(status().isOk)
    }

    @Test
    fun `열고 닫는다`() {
        val project = newProject()
        val m = newMilestone(project, "v1")
        val session = login(manager(project))
        mockMvc.perform(post("${base(project)}/milestone/${m.id}/close").session(session)).andExpect(status().isSeeOther).andExpect(redirectedUrl("${base(project)}/milestone/${m.id}"))
        entityManager.flush(); entityManager.clear()
        assertEquals(State.CLOSED, milestones.findById(m.id!!).get().state)
        mockMvc.perform(post("${base(project)}/milestone/${m.id}/open").session(session)).andExpect(status().isSeeOther)
        entityManager.flush(); entityManager.clear()
        assertEquals(State.OPEN, milestones.findById(m.id!!).get().state)
    }

    // --- 보기 ---

    @Test
    fun `보기 화면의 머리와 설명`() {
        val project = newProject()
        val m = newMilestone(project, "v1", dueDate = daysFromNow(2), contents = "**굵게**")
        val doc = page("${base(project)}/milestone/${m.id}")
        assertEquals("v1 - ${project.owner}/${project.name}", doc.title())
        assertEquals("v1", doc.selectFirst("h4 a.title")!!.text())
        assertTrue(doc.selectFirst("h4 .due-date strong")!!.text().isNotBlank())
        assertEquals("Open", doc.selectFirst("h4 .badge.badge-issue-open")!!.text())
        assertEquals("<strong>굵게</strong>", doc.selectFirst(".milestone-desc .markdown-wrap p")!!.html())
        assertTrue(doc.select(".progress .progress-bar").isNotEmpty())
    }

    @Test
    fun `보기 화면은 왼쪽 본문 머리에 제목과 진행률을, 이슈 탭 줄 오른쪽 끝에 검색바를 두고 설명과 단추는 오른쪽 열에 둔다(A-528)`() {
        val project = newProject()
        val m = newMilestone(project, "v1", dueDate = daysFromNow(2), contents = "설명")
        newIssue(project, m, State.OPEN, 1)
        entityManager.flush()
        val doc = page("${base(project)}/milestone/${m.id}", login(manager(project)))
        val row = doc.selectFirst(".milesion-wrap > .row")!!
        val left = row.selectFirst("> .col-lg-9")!!
        val head = left.selectFirst("> .milestone-head")!!
        assertNotNull(head.selectFirst("h4 a.title"), "제목"); assertNotNull(head.selectFirst(".progress"), "진행률")
        assertNull(head.selectFirst("input.textbox"), "머리에는 검색바가 없다(탭 줄로 옮겼다)")
        val issues = left.selectFirst("> #issues")!!
        assertTrue(left.children().indexOf(head) < left.children().indexOf(issues), "머리가 이슈 탭과 필터보다 위이다")
        val bar = issues.selectFirst("> .milestone-tabbar")!!
        assertNotNull(bar.selectFirst("> ul.nav-tabs"), "탭"); assertNotNull(bar.selectFirst("> .milestone-search input.textbox[data-toggle=item-search]"), "탭 줄 안의 검색바")
        assertTrue(bar.children().last()!!.hasClass("milestone-search"), "검색바는 탭 줄의 오른쪽 끝(마지막)이다")
        val info = row.selectFirst("> .col-lg-3.milestone-info")!!
        assertNotNull(info.selectFirst(".milestone-desc")); assertNotNull(info.selectFirst(".actrow a.ybtn"), "수정 같은 단추는 오른쪽 열에 있다")
        assertEquals("${base(project)}/milestones", info.selectFirst("> a.milestone-back")?.attr("href"), "목록으로 가는 글자 링크는 설명 위에 따로 있다(A-530)")
        assertNull(info.selectFirst("h4"), "오른쪽 열에는 제목이 없다")
    }

    @Test
    fun `동작 단추는 수정, 종료(또는 다시 열기), 삭제 순의 세로 묶음이고 위험한 삭제가 맨 아래이다(A-530)`() {
        val project = newProject()
        val m = newMilestone(project, "v1")
        val me = login(manager(project))
        val open = page("${base(project)}/milestone/${m.id}", me).selectFirst(".milestone-info .milestone-actions")!!
        assertEquals(listOf("수정", "종료", "삭제"), open.children().map { it.attr("data-action") }, "열린 마일스톤의 단추 순서: ${open.children().map { it.text() }}")
        assertTrue(open.children().all { it.hasClass("ybtn") }, "모두 같은 단추 모양")
        assertTrue(open.children().last()!!.hasClass("ybtn-danger"), "삭제는 위험 색이고 맨 아래이다")
        val closed = newMilestone(project, "v0", State.CLOSED)
        val c = page("${base(project)}/milestone/${closed.id}", me).selectFirst(".milestone-info .milestone-actions")!!
        assertEquals(listOf("수정", "다시열기", "삭제"), c.children().map { it.attr("data-action") })
    }

    @Test
    fun `설명이 없으면 빈 칸이다`() {
        val project = newProject()
        val m = newMilestone(project, "v1")
        assertTrue(page("${base(project)}/milestone/${m.id}").select(".content.empty-content").isNotEmpty())
    }

    @Test
    fun `버튼은 권한에 따라 보인다`() {
        val project = newProject()
        val m = newMilestone(project, "v1")
        val anonymous = page("${base(project)}/milestone/${m.id}")
        assertTrue(anonymous.select(".milesion-wrap a[href\$=editform], .milesion-wrap a[href=#deleteConfirm], .milesion-wrap button[data-request-uri\$=close]").isEmpty(), anonymous.select("a[href\$=editform]").outerHtml())
        val doc = page("${base(project)}/milestone/${m.id}", login(manager(project)))
        assertTrue(doc.select("a[href\$=/milestone/${m.id}/editform]").isNotEmpty())
        assertTrue(doc.select("a[href=#deleteConfirm]").isNotEmpty())
        assertEquals("${base(project)}/milestone/${m.id}/close", doc.selectFirst("button[data-request-method=post]")!!.attr("data-request-uri"))
        assertEquals("${base(project)}/milestone/${m.id}/delete", doc.selectFirst("#deleteConfirm button[data-request-method=delete]")!!.attr("data-request-uri"))
    }

    @Test
    fun `닫힌 마일스톤에는 열기 버튼이 있다`() {
        val project = newProject()
        val m = newMilestone(project, "v1", State.CLOSED)
        val doc = page("${base(project)}/milestone/${m.id}", login(manager(project)))
        assertEquals("${base(project)}/milestone/${m.id}/open", doc.selectFirst("button[data-request-method=post]")!!.attr("data-request-uri"))
    }

    @Test
    fun `비공개 프로젝트의 마일스톤은 비구성원에게 막힌다`() {
        val project = newProject(ProjectScope.PRIVATE)
        val m = newMilestone(project, "v1")
        mockMvc.perform(get("${base(project)}/milestone/${m.id}")).andExpect(status().isForbidden)
    }

    // --- 보기 화면의 이슈 ---

    @Test
    fun `보기 화면은 이슈 탭의 개수와 해당 상태의 이슈 목록을 보인다`() {
        val project = newProject()
        val m = newMilestone(project, "v1")
        val parent = newIssue(project, m, State.OPEN, 1)
        newIssue(project, m, State.CLOSED, 2)
        issues.save(Issue(project = project, number = 3, title = "자식", state = State.OPEN, milestone = m, parent = parent, createdDate = Date(), updatedDate = Date()))
        newIssue(project, null, State.OPEN, 4)
        entityManager.flush()
        val doc = page("${base(project)}/milestone/${m.id}")
        val tabs = doc.select("#issues ul.nav-tabs li")
        // 탭의 수는 아래 목록과 같다(하위 이슈 포함)
        assertEquals(listOf("Open2", "Closed1", "All3"), tabs.map { it.text().replace(" ", "") })
        assertEquals("${base(project)}/milestone/${m.id}?state=open#issues", tabs[0].selectFirst("a")!!.attr("href"))
        assertTrue(tabs[0].selectFirst("a")!!.hasClass("active"))
        // 목록은 마일스톤의 열린 이슈를 번호 내림차순으로 모두 보인다(하위 이슈 포함).
        assertEquals(listOf("#3", "#1"), doc.select("#issues li.post-item .post-id").map { it.text() })
        assertEquals(listOf("#2"), page("${base(project)}/milestone/${m.id}?state=closed").select("#issues li.post-item .post-id").map { it.text() })
        assertEquals(listOf("#3", "#2", "#1"), page("${base(project)}/milestone/${m.id}?state=all").select("#issues li.post-item .post-id").map { it.text() })
    }

    @Test
    fun `일괄 변경의 마일스톤 선택지는 진행 중인(열린) 마일스톤만이다`() {
        val project = newProject()
        val current = newMilestone(project, "진행중", dueDate = daysFromNow(3))
        newMilestone(project, "끝난것", State.CLOSED, daysFromNow(-3))
        newIssue(project, current, State.OPEN, 1)
        entityManager.flush()
        val me = login(manager(project))
        // 마일스톤 보기와 이슈 목록 모두 같은 선택지를 쓴다.
        for (path in listOf("${base(project)}/milestone/${current.id}", "${base(project)}/issues")) {
            val titles = page(path, me).select("#milestone ul.mass-update-list li[data-value] a").map { it.text() }
            assertEquals(2, titles.size, "$path 선택지는 마일스톤 없음과 진행중뿐이다: $titles")
            assertEquals("진행중", titles.last(), path)
            assertTrue("끝난것" !in titles, "$path 에 닫힌 마일스톤이 보인다: $titles")
        }
    }

    @Test
    fun `보기 화면에는 일괄 변경 막대와 이슈 검색 상자가 있다`() {
        val project = newProject()
        val m = newMilestone(project, "v1")
        newIssue(project, m, State.OPEN, 1)
        val doc = page("${base(project)}/milestone/${m.id}")
        assertTrue(doc.select("#issues .mass-update-wrap form#mass-update-form").isNotEmpty())
        assertEquals("search at current milestone", doc.selectFirst(".milestone-tabbar input.textbox[data-toggle=item-search]")!!.attr("placeholder"))
        assertEquals("issue-item", doc.selectFirst(".milestone-tabbar input.textbox")!!.attr("data-items"))
        assertTrue(doc.select("script").any { "milestone.View" in it.data() })
    }

    @Test
    fun `예전에 닫힘으로 바뀐 초안도 마일스톤 목록과 개수에 드러나지 않는다`() {
        val project = newProject(); val m = newMilestone(project, "v1")
        newIssue(project, m, State.CLOSED, 1)
        issues.save(Issue(project = project, number = 2, title = "숨길 초안", state = State.CLOSED, isDraft = true, milestone = m, createdDate = Date(), updatedDate = Date())); entityManager.flush()
        assertTrue("숨길 초안" !in page("${base(project)}/milestones").html())
        assertEquals(listOf(listOf<Any>(m.id!!, State.CLOSED, 1L)), issues.countByMilestoneIds(listOf(m.id!!)).map { it.toList() }); assertEquals(1L, issues.countByProjectIdAndState(project.id!!, State.CLOSED))
    }

    @Test
    fun `제목이 너무 길거나 열림과 닫힘이 아닌 상태이면 폼을 다시 보여 준다`() {
        val project = newProject(); val session = login(manager(project)); val m = newMilestone(project, "v1")
        for (path in listOf("/milestones", "/milestone/${m.id}/edit")) {
            fun send(title: String, state: String) = Jsoup.parse(mockMvc.perform(post(base(project) + path).session(session).param("title", title).param("contents", "c").param("state", state)).andExpect(status().isOk).andReturn().response.contentAsString)
            assertTrue(send("가".repeat(256), "OPEN").select("#milestone-form .message").text().contains("255"), path); assertTrue(send("새 제목", "MERGED").select("#milestone-form").isNotEmpty(), path)
        }
        entityManager.flush(); assertEquals(listOf("v1"), milestones.findByProjectId(project.id!!, org.springframework.data.domain.Sort.by("id")).map { it.title })
    }

    @Test
    fun `자기 자신은 중복된 제목이 아니다`() {
        val project = newProject(); val m = newMilestone(project, "v2.0 beta"); newMilestone(project, "v3")
        assertTrue(milestoneService.isUniqueTitle(project, "v2.0 beta", m.id)); assertTrue(!milestoneService.isUniqueTitle(project, "v3", m.id)); assertTrue(!milestoneService.isUniqueTitle(project, "v3"))
    }

    @Autowired private lateinit var milestoneService: dev.yona.domain.issue.MilestoneService

    @Test
    fun `수정 폼은 고른 첨부만 옮기고 다른 글에 쓰려고 올려 둔 첨부는 그대로 둔다 (R-23)`() {
        val project = newProject(); val m = newMilestone(project, "v1"); val user = manager(project); val session = login(user)
        fun temporary(name: String) = attachments.save(Attachment(name = name, hash = name, containerType = ResourceType.USER, containerId = user.id!!, mimeType = "text/plain", size = 1L, createdDate = Date(), ownerLoginId = user.loginId))
        val mine = temporary("mine.txt"); val other = temporary("other.txt")
        assertEquals("multipart/form-data", page("${base(project)}/milestone/${m.id}/editform", session).selectFirst("#milestone-form")!!.attr("enctype"))
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("${base(project)}/milestone/${m.id}/edit").session(session).param("title", "v1").param("contents", "c").param("state", "OPEN").param("temporaryUploadFiles", mine.id.toString())).andExpect(status().isSeeOther)
        entityManager.flush(); entityManager.clear()
        assertEquals(listOf(ResourceType.MILESTONE, ResourceType.USER), listOf(mine, other).map { attachments.findById(it.id!!).get().containerType })
    }

    @Test
    fun `목록과 완료율 정렬은 마일스톤과 이슈가 늘어도 질의가 늘지 않는다`() {
        fun build(count: Int): Project = newProject().also { p -> for (n in 1..count) { val m = newMilestone(p, "m$n"); for (k in 1..3) newIssue(p, m, if (k <= n % 3) State.CLOSED else State.OPEN, n * 10L + k) }; entityManager.flush() }
        val small = build(2); val large = build(8)
        fun queries(p: Project, sort: String): Long { val path = "${base(p)}/milestones?state=all&orderBy=$sort"; page(path); entityManager.clear(); return dev.yona.support.QueryCounter.count { page(path) } }
        for (sort in listOf("dueDate", "completionRate")) assertEquals(queries(small, sort), queries(large, sort), sort)
        val doc = page("${base(large)}/milestones?state=all"); assertEquals(24, doc.select("a[href*=/issue/]").map { it.attr("href") }.toSet().size)
    }

    @Test
    fun `입력 오류로 다시 그린 수정 폼에 고친 제목과 내용이 남는다`() {
        val project = newProject(); val session = login(manager(project)); val m = newMilestone(project, "v1", contents = "옛 내용")
        fun refused(vararg params: Pair<String, String>) = Jsoup.parse(mockMvc.perform(post("${base(project)}/milestone/${m.id}/edit").session(session).param("state", "OPEN").apply { params.forEach { (k, v) -> param(k, v) } }).andExpect(status().isOk).andReturn().response.contentAsString)
        val byDate = refused("title" to "고친 제목", "contents" to "길게 고친 내용", "dueDate" to "2026-13-40")
        assertEquals("고친 제목", byDate.selectFirst("[name=title]")!!.attr("value")); assertEquals("길게 고친 내용", byDate.selectFirst("textarea[name=contents]")!!.text())
        assertEquals("", refused("title" to "가".repeat(256), "contents" to "").selectFirst("textarea[name=contents]")!!.text(), "비운 내용도 고친 것이다")
        // 보내지 않은 값은 저장된 값이다
        assertEquals("옛 내용", refused("title" to "가".repeat(256)).selectFirst("textarea[name=contents]")!!.text())
    }

    @Test
    fun `입력 오류로 다시 그린 만들기 폼에 고른 상태가 남는다`() {
        val project = newProject(); val session = login(manager(project))
        fun checked(state: String?) = Jsoup.parse(mockMvc.perform(post("${base(project)}/milestones").session(session).param("title", "v1").param("contents", "내용").param("dueDate", "2026-13-40").apply { state?.let { param("state", it) } }).andReturn().response.contentAsString)
            .select("input[name=state][checked]").map { it.attr("value") }
        assertEquals(listOf("CLOSED"), checked("CLOSED")); assertEquals(listOf("OPEN"), checked("OPEN")); assertEquals(listOf("OPEN"), checked(null))
    }
}
