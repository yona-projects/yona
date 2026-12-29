package dev.yona.web.user

import dev.yona.domain.issue.IssueLabelRepository
import dev.yona.domain.issue.IssueLabelCategoryRepository
import dev.yona.domain.issue.IssueLabelCategory
import dev.yona.domain.issue.IssueLabel
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Assignee
import dev.yona.domain.issue.AssigneeRepository
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import jakarta.servlet.http.Cookie
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 사용자 페이지(`GET /:user`)를 검증한다.
 *
 * 원본: `app/controllers/UserApp.java:724-875`(`userInfo`), `app/views/user/view.scala.html`, `partial_issues.scala.html`,
 * `partial_pullRequests.scala.html`, `partial_projectlist.scala.html`, `app/models/Issue.java:524-529`,
 * `app/models/PullRequest.java:219-225`.
 */
@AutoConfigureMockMvc
@Transactional
class UserPageTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var assignees: AssigneeRepository
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository
    @Autowired private lateinit var labelCategories: IssueLabelCategoryRepository
    @Autowired private lateinit var issueLabels: IssueLabelRepository

    private var sequence = 0

    private fun newUser(state: UserState = UserState.ACTIVE, guest: Boolean = false, englishName: String? = null, created: Date = Date()): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "up$n", name = "이름$n", englishName = englishName, email = "up$n@example.com", state = state, isGuest = guest, createdDate = created, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    private fun project(owner: User, name: String, scope: ProjectScope = ProjectScope.PUBLIC, pushed: Date? = null): Project =
        projects.save(Project(owner = owner.loginId, name = name, vcs = "GIT", projectScope = scope, createdDate = Date(), lastPushedDate = pushed))

    private fun join(user: User, project: Project, role: RoleType = RoleType.MEMBER) =
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(role.id).get()))

    private fun daysAgo(days: Int) = Date(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days.toLong()))

    private var issueNumber = 0L

    private fun issue(project: Project, title: String, author: User, assignee: User? = null, updated: Date = daysAgo(1), state: State = State.OPEN): Issue =
        issues.save(Issue(
            project = project, number = ++issueNumber, title = title, body = "b", state = state, authorId = author.id, authorLoginId = author.loginId, authorName = author.name,
            assignee = assignee?.let { assignees.save(Assignee(user = it, project = project)) }, numOfComments = 0, weight = 0, createdDate = updated, updatedDate = updated
        ))

    private fun pullRequest(to: Project, from: Project, contributor: User, title: String, updated: Date = daysAgo(1), state: State = State.OPEN): PullRequest =
        pullRequests.save(PullRequest(title = title, fromProject = from, toProject = to, contributor = contributor, created = updated, updated = updated, state = state, number = ++issueNumber))

    private fun page(path: String, session: MockHttpSession? = null, vararg params: Pair<String, String>): Document =
        Jsoup.parse(mockMvc.perform(get(path).apply { session?.let { session(it) }; params.forEach { (k, v) -> param(k, v) } }).andExpect(status().isOk).andReturn().response.contentAsString)

    private fun titles(doc: Document, selector: String) = doc.select("$selector li.post-item a.title").filter { !it.hasClass("project") && it.text().isNotBlank() }.map { it.text().trim() }

    @Test
    fun `로그인하지 않은 사람의 구독 단추는 로그인 창을 연다`() {
        val owner = newUser(); val member = newUser(); join(member, project(owner, "watchlogin"))
        fun logins(session: MockHttpSession?) = page("/${member.loginId}", session).select("a.watchBtn").map { it.attr("data-login") }
        assertEquals(listOf("required"), logins(null).distinct()); assertEquals(listOf(""), logins(login(newUser())).distinct())
    }

    @Test
    fun `프로필 상자에 이름과 로그인 ID와 이메일과 가입일이 보인다`() {
        val u = newUser(englishName = "Gil Dong", created = Date(1_709_640_000_000L))
        val doc = page("/${u.loginId}")
        assertEquals(u.name, doc.selectFirst(".site-breadcrumb-inner h3")!!.text())
        assertEquals("Gil Dong", doc.selectFirst(".whoami .name")!!.text())
        assertEquals("@${u.loginId}", doc.selectFirst(".whoami .loginid")!!.text())
        assertEquals(u.email, doc.selectFirst(".whoami .email")!!.text())
        assertEquals("Mar 05, 2024", doc.selectFirst(".user-since .since")!!.text())
        assertTrue(doc.select(".whoami .edit").isEmpty())
    }

    @Test
    fun `내 페이지에는 프로필 수정 버튼이 있다`() {
        val me = newUser()
        val doc = page("/${me.loginId}", login(me))
        assertEquals("/user/editform", doc.selectFirst(".whoami .edit a")!!.attr("href"))
    }

    @Test
    fun `사이트 관리자와 잠긴 사용자와 게스트에게 표시가 붙는다`() {
        val admin = newUser(); siteAdmins.save(SiteAdmin(admin = admin))
        assertEquals("SITE ADMIN", page("/${admin.loginId}").selectFirst(".user-status .bg-success")!!.text())
        assertEquals("BLOCKED", page("/${newUser(state = UserState.LOCKED).loginId}").selectFirst(".user-status .bg-danger")!!.text())
        // 삭제한 사용자에는 BLOCKED를 붙이지 않는다. v1.6은 삭제한 사용자도 잠긴 것으로 보아 붙였다(R-52-4)
        assertNull(page("/${newUser(state = UserState.DELETED).loginId}").selectFirst(".user-status .bg-danger"))
        assertEquals("OUR GUEST", page("/${newUser(guest = true).loginId}").selectFirst(".guest-user .left-mark")!!.text())
    }

    @Test
    fun `조직 이름이면 조직 페이지로 보낸다`() {
        organizations.save(Organization(name = "acme", descr = "d", created = Date()))
        mockMvc.perform(get("/acme")).andExpect(status().isSeeOther).andExpect(redirectedUrl("/organizations/acme"))
    }

    @Test
    fun `없는 사용자는 404이고 daysAgo 쿠키를 남기지 않는다 (R-48-4)`() {
        val result = mockMvc.perform(get("/nobody-here")).andExpect(status().isNotFound).andReturn()
        // v1.6은 사용자를 찾기 전에 기간 쿠키부터 저장해 404 응답에도 쿠키가 실렸다
        assertNull(result.response.getCookie("daysAgo"))
    }

    @Test
    fun `daysAgo를 주지 않으면 14일이고 쿠키에 저장된다`() {
        val u = newUser()
        val result = mockMvc.perform(get("/${u.loginId}")).andExpect(status().isOk).andReturn()
        assertEquals("14", Jsoup.parse(result.response.contentAsString).selectFirst("#daysAgoBtn")!!.attr("value"))
        assertEquals("14", result.response.getCookie("daysAgo")!!.value)
    }

    @Test
    fun `숫자가 아니거나 너무 큰 daysAgo 쿠키는 오류 대신 기본 14일로 본다 (R-48-5)`() {
        val u = newUser()
        for (bad in listOf("abc", "99999999999", "1.5")) {
            val result = mockMvc.perform(get("/${u.loginId}").cookie(jakarta.servlet.http.Cookie("daysAgo", bad))).andExpect(status().isOk).andReturn()
            assertEquals("14", Jsoup.parse(result.response.contentAsString).selectFirst("#daysAgoBtn")!!.attr("value"), "쿠키 $bad")
            assertEquals("14", result.response.getCookie("daysAgo")!!.value, "쿠키 $bad")
        }
    }

    @Test
    fun `daysAgo를 주면 그 값을 쓰고 쿠키에 저장한다`() {
        val u = newUser()
        val result = mockMvc.perform(get("/${u.loginId}").param("daysAgo", "30")).andReturn()
        assertEquals("30", Jsoup.parse(result.response.contentAsString).selectFirst("#daysAgoBtn")!!.attr("value"))
        assertEquals("30", result.response.getCookie("daysAgo")!!.value)
    }

    @Test
    fun `daysAgo를 주지 않으면 쿠키 값을 쓴다`() {
        val u = newUser()
        val result = mockMvc.perform(get("/${u.loginId}").cookie(Cookie("daysAgo", "7"))).andReturn()
        assertEquals("7", Jsoup.parse(result.response.contentAsString).selectFirst("#daysAgoBtn")!!.attr("value"))
        assertNull(result.response.getCookie("daysAgo"))
    }

    @Test
    fun `daysAgo가 음수이면 1일이다`() {
        val u = newUser()
        val result = mockMvc.perform(get("/${u.loginId}").param("daysAgo", "-3")).andReturn()
        assertEquals("1", Jsoup.parse(result.response.contentAsString).selectFirst("#daysAgoBtn")!!.attr("value"))
        assertEquals("1", result.response.getCookie("daysAgo")!!.value)
    }

    @Test
    fun `selected로 활성 탭을 고르고 기본은 issues이다`() {
        val u = newUser()
        fun active(doc: Document) = doc.select(".user-stream-box > ul.nav-tabs a.nav-link.active").map { it.attr("href") }
        assertEquals(listOf("#issues"), active(page("/${u.loginId}")))
        assertEquals(listOf("#projects"), active(page("/${u.loginId}", null, "selected" to "projects")))
        assertTrue(page("/${u.loginId}", null, "selected" to "projects").selectFirst("#projects")!!.hasClass("active"))
    }

    @Test
    fun `최근 N일의 시작은 오늘 0시에서 달력으로 N일 전 0시이다`() {
        // v1.6 JodaDateUtil.before(days) = new DateTime(today()).minusDays(days): 현재 시각이 아니라 자정 기준이다
        val u = newUser(); val other = newUser(); val p = project(other, "p")
        val startOfToday = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant()
        val boundary = startOfToday.minus(14, java.time.temporal.ChronoUnit.DAYS)
        issue(p, "경계 직후", u, updated = Date.from(boundary.plusSeconds(60)))
        issue(p, "경계 직전", u, updated = Date.from(boundary.minusSeconds(60)))
        val doc = page("/${u.loginId}")
        assertEquals(listOf("경계 직후"), titles(doc, "#openIssues"))
    }

    @Test
    fun `이슈 탭의 빈 메시지는 그 탭에 이슈가 없을 때 보인다 (C168)`() {
        val u = newUser(); val p = project(newUser(), "tabs")
        issue(p, "열린 이슈만", u)
        val onlyOpen = page("/${u.loginId}")
        // v1.6은 두 탭 모두 전체 이슈가 비었을 때만 메시지를 그려 닫힌 이슈만 없어도 안내가 없었다
        assertTrue(onlyOpen.select("#openIssues .error-wrap").isEmpty()); assertEquals(1, onlyOpen.select("#closedIssues .error-wrap").size)
        val v = newUser(); issue(p, "닫힌 이슈만", v, state = State.CLOSED)
        val onlyClosed = page("/${v.loginId}")
        assertEquals(1, onlyClosed.select("#openIssues .error-wrap").size); assertTrue(onlyClosed.select("#closedIssues .error-wrap").isEmpty())
    }

    @Test
    fun `이슈 탭에는 최근 기간에 갱신된 담당 이슈와 작성 이슈가 상태별로 보인다`() {
        val u = newUser(); val other = newUser(); val p = project(other, "p")
        issue(p, "내가 쓴 열린 이슈", u); issue(p, "내게 할당된 닫힌 이슈", other, assignee = u, state = State.CLOSED)
        issue(p, "남의 이슈", other); issue(p, "오래된 이슈", u, updated = daysAgo(20))
        val doc = page("/${u.loginId}")
        assertEquals(listOf("내가 쓴 열린 이슈"), titles(doc, "#openIssues"))
        assertEquals(listOf("내게 할당된 닫힌 이슈"), titles(doc, "#closedIssues"))
        assertEquals(listOf("1", "1"), doc.select("#issues > ul.nav-tabs .num-badge").map { it.text() })
        assertEquals("2", doc.selectFirst(".user-stream-box > ul.nav-tabs li:first-child .num-badge")!!.text())
    }

    @Test
    fun `초안 이슈는 열린 탭에도 닫힌 탭에도 보이지 않는다 (v1_6은 OPEN과 CLOSED만 거른다)`() {
        val u = newUser(); val p = project(u, "p")
        issue(p, "열린 이슈", u); issue(p, "초안 이슈", u, state = State.DRAFT)
        val doc = page("/${u.loginId}")
        assertEquals(listOf("열린 이슈"), titles(doc, "#openIssues"))
        assertEquals(emptyList(), titles(doc, "#closedIssues"))
        assertEquals(listOf("1", "0"), doc.select("#issues > ul.nav-tabs .num-badge").map { it.text() })
    }

    @Test
    fun `초안은 누구에게도 이슈 건수에 넣지 않는다 (R-48-1, v1_6은 거르지 않았다 본인 초안도 어느 목록에도 안 보여 건수가 목록 합과 달랐다, 고쳤다 user-F10)`() {
        val u = newUser(); val p = project(u, "p")
        issue(p, "열린 이슈", u)
        issue(p, "초안 이슈", u, state = State.DRAFT).also { it.isDraft = true; issues.save(it) }
        fun total(doc: Document) = doc.selectFirst(".user-stream-box > ul.nav-tabs li:first-child .num-badge")!!.text()
        assertEquals("1", total(page("/${u.loginId}")), "익명")
        assertEquals("1", total(page("/${u.loginId}", login(newUser()))), "다른 사용자")
        assertEquals("1", total(page("/${u.loginId}", login(u))), "작성자 본인(초안은 어느 목록에도 안 보이므로 건수에서도 뺀다)")
    }

    @Test
    fun `daysAgo를 늘리면 오래된 이슈도 보인다`() {
        val u = newUser(); val p = project(u, "p")
        issue(p, "오래된 이슈", u, updated = daysAgo(20))
        assertEquals(listOf("오래된 이슈"), titles(page("/${u.loginId}", null, "daysAgo" to "30"), "#openIssues"))
    }

    @Test
    fun `읽을 수 없는 프로젝트의 이슈는 보이지 않는다`() {
        val u = newUser(); val viewer = newUser()
        val hidden = project(u, "hidden", ProjectScope.PRIVATE); val open = project(u, "open")
        issue(hidden, "비공개 이슈", u); issue(open, "공개 이슈", u)
        assertEquals(listOf("공개 이슈"), titles(page("/${u.loginId}", login(viewer)), "#openIssues"))
        assertEquals(listOf("공개 이슈"), titles(page("/${u.loginId}"), "#openIssues"))
        join(viewer, hidden)
        assertEquals(setOf("공개 이슈", "비공개 이슈"), titles(page("/${u.loginId}", login(viewer)), "#openIssues").toSet())
    }

    @Test
    fun `풀 리퀘스트 탭에는 최근에 갱신한 내가 보낸 풀 리퀘스트가 보인다`() {
        val u = newUser(); val other = newUser(); val target = project(other, "target"); val fork = project(u, "fork")
        pullRequest(target, fork, u, "내 PR"); pullRequest(target, fork, other, "남의 PR"); pullRequest(target, fork, u, "오래된 PR", updated = daysAgo(20))
        val doc = page("/${u.loginId}")
        assertEquals(listOf("내 PR"), titles(doc, "#pullRequests"))
        assertEquals("1", doc.select(".user-stream-box > ul.nav-tabs li")[1].selectFirst(".num-badge")!!.text())
    }

    @Test
    fun `풀 리퀘스트 탭에는 열린 요청만 보이고 닫힌 것과 병합된 것은 빠진다 (R-48-3, v1_6은 상태를 가리지 않았다)`() {
        val u = newUser(); val other = newUser(); val target = project(other, "target"); val fork = project(u, "fork")
        pullRequest(target, fork, u, "열림"); pullRequest(target, fork, u, "닫힘", state = State.CLOSED); pullRequest(target, fork, u, "병합", state = State.MERGED)
        assertEquals(listOf("열림"), titles(page("/${u.loginId}"), "#pullRequests"))
    }

    @Test
    fun `프로젝트 탭에는 읽을 수 있는 소속 프로젝트가 최근 푸시 순 다음 이름 순으로 보인다`() {
        val u = newUser(); val other = newUser()
        val a = project(other, "a-none"); val b = project(other, "b-old", pushed = daysAgo(5)); val c = project(other, "c-new", pushed = daysAgo(1))
        val d = project(other, "d-none"); val hidden = project(other, "z-hidden", ProjectScope.PRIVATE)
        listOf(a, b, c, d, hidden).forEach { join(u, it) }
        val doc = page("/${u.loginId}", null, "selected" to "projects")
        assertEquals(listOf("c-new", "b-old", "a-none", "d-none").map { "${other.loginId} / $it" }, doc.select("#projects li.project .project-name").map { it.text() })
    }

    private fun Document.projectNames(pane: String) = select("#projects #$pane li.project .project-name").map { it.text() }
    private fun Document.activePane() = select("#projects > .tab-content > .tab-pane.active").map { it.id() }

    @Test
    fun `프로젝트 탭은 개인 프로젝트와 참여 중인 프로젝트를 나눠 보이고 개인 프로젝트를 먼저 연다 (A-684)`() {
        val me = newUser(); val other = newUser()
        val org = organizations.save(Organization(name = "grp${me.loginId}", created = Date()))
        val own = project(me, "mine"); val theirs = project(other, "theirs")
        val orgs = projects.save(Project(owner = org.name, name = "site", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date(), organization = org))
        listOf(own, theirs, orgs).forEach { join(me, it, RoleType.MANAGER) }
        val doc = page("/${me.loginId}", login(me), "selected" to "projects")
        assertEquals(listOf("mine"), doc.projectNames("personalProjects"))
        assertEquals(listOf("${org.name} / site", "${other.loginId} / theirs"), doc.projectNames("joinedProjects"))
        assertEquals(listOf("personalProjects"), doc.activePane())
        assertEquals(listOf("1", "2"), doc.select("#projects > .nav-tabs .num-badge").map { it.text() })
        assertEquals("3", doc.selectFirst("a[href=#projects] .num-badge")!!.text())
    }

    @Test
    fun `개인 프로젝트가 없으면 참여 중인 프로젝트를 먼저 연다 (A-684)`() {
        val me = newUser(); val other = newUser()
        assertEquals(listOf("personalProjects"), page("/${me.loginId}", null, "selected" to "projects").activePane())
        join(me, project(other, "only"))
        assertEquals(listOf("joinedProjects"), page("/${me.loginId}", null, "selected" to "projects").activePane())
    }

    @Test
    fun `내 페이지의 프로젝트 목록에는 소유하지 않은 프로젝트의 탈퇴 링크가 있다`() {
        val me = newUser(); val other = newUser()
        val joined = project(other, "joined"); val own = project(me, "own")
        join(me, joined); join(me, own, RoleType.MANAGER)
        val doc = page("/${me.loginId}", login(me), "selected" to "projects")
        assertEquals(listOf("/info/leave/${other.loginId}/joined"), doc.select("#projects a.leaveProject").map { it.attr("data-leave-url") })
        assertTrue(page("/${me.loginId}", null, "selected" to "projects").select("a.leaveProject").isEmpty())
    }

    @Test
    fun `게스트가 보면 활동 탭이 없다`() {
        val u = newUser(); val guest = newUser(guest = true)
        val doc = page("/${u.loginId}", login(guest))
        assertTrue(doc.select(".user-stream-box ul.nav-tabs").isEmpty())
        assertNotNull(doc.selectFirst(".user-info-box"))
    }

    @Test
    fun `이슈 줄의 라벨 링크는 프로젝트 이슈 목록의 열린 이슈로 가는 주소이다`() {
        val u = newUser(); val p = projects.save(Project(owner = u.loginId, name = "lbl", vcs = "GIT", projectScope = dev.yona.domain.enumeration.ProjectScope.PUBLIC))
        val category = labelCategories.save(IssueLabelCategory(project = p, name = "종류", isExclusive = false))
        val label = issueLabels.save(IssueLabel(project = p, category = category, name = "버그", color = "#f00"))
        issue(p, "라벨 있음", u, assignee = u).also { it.labels.add(label); issues.save(it) }
        assertEquals("/${u.loginId}/lbl/issues?state=open&labelIds=${label.id}", page("/${u.loginId}").selectFirst("a.issue-label.list-label")!!.attr("href"))
    }

    @Test
    fun `daysAgo는 365일까지로 자르고 잘렸으면 알린다 (08-22)`() {
        val u = newUser(); val p = project(u, "long-ago")
        issue(p, "한 해 안의 이슈", u, updated = daysAgo(364)); issue(p, "아주 오래된 이슈", u, updated = daysAgo(400))
        for (value in listOf("366", "36500", Int.MAX_VALUE.toString())) {
            val result = mockMvc.perform(get("/${u.loginId}").param("daysAgo", value)).andExpect(status().isOk).andReturn().response
            val doc = Jsoup.parse(result.contentAsString)
            assertEquals(listOf("한 해 안의 이슈"), titles(doc, "#openIssues"), value)
            assertEquals("365", doc.selectFirst("#daysAgoBtn")!!.attr("value")); assertEquals("365", doc.selectFirst("#daysAgoBtn")!!.attr("max"))
            assertEquals("365", result.getCookie("daysAgo")!!.value)
            assertTrue("365" in doc.selectFirst("#daysAgoLimited")!!.text())
        }
        assertNull(page("/${u.loginId}", null, "daysAgo" to "365").selectFirst("#daysAgoLimited"))
    }

    @Test
    fun `전에 저장한 쿠키의 일수도 365일과 1일 사이로 자르고 고친 값을 저장한다`() {
        val u = newUser()
        for ((old, days) in listOf("36500" to "365", "-5" to "1")) {
            val result = mockMvc.perform(get("/${u.loginId}").cookie(Cookie("daysAgo", old))).andExpect(status().isOk).andReturn().response
            assertEquals(days, Jsoup.parse(result.contentAsString).selectFirst("#daysAgoBtn")!!.attr("value"))
            assertEquals(days, result.getCookie("daysAgo")!!.value)
        }
    }

    @Test
    fun `이슈와 풀 리퀘스트는 최근에 갱신한 200개까지만 보이고 잘렸으면 알린다 (08-22)`() {
        val u = newUser(); val other = newUser(); val open = project(other, "many"); val hidden = project(other, "secret", ProjectScope.PRIVATE)
        val base = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2)
        for (i in 1..201) { issue(open, "이슈 $i", u, updated = Date(base + i * 1000L)); pullRequest(open, open, u, "요청 $i", updated = Date(base + i * 1000L)) }
        val exact = newUser(); for (i in 1..200) issue(open, "꼭 맞는 이슈 $i", exact)
        // 더 최근이지만 읽을 수 없는 것이 자리를 차지하지 않는다
        repeat(5) { issue(hidden, "비공개 이슈", u); pullRequest(hidden, hidden, u, "비공개 요청") }
        issue(open, "초안", u, state = State.DRAFT)
        for (session in listOf(null, login(newUser()))) {
            val doc = page("/${u.loginId}", session)
            assertEquals((201 downTo 2).map { "이슈 $it" }, titles(doc, "#openIssues"))
            assertEquals((201 downTo 2).map { "요청 $it" }, doc.select("#pullRequests li.post-item a.title").map { it.text().trim() }.filter { it.startsWith("요청") })
            assertTrue("200" in doc.selectFirst("#issues .activity-truncated")!!.text()); assertTrue("200" in doc.selectFirst("#pullRequests .activity-truncated")!!.text())
            assertEquals(listOf("200+", "200+"), doc.select(".user-stream-box > ul.nav-tabs li .num-badge").take(2).map { it.text() })
        }
        val whole = page("/${exact.loginId}")
        assertEquals(200, titles(whole, "#openIssues").size); assertNull(whole.selectFirst(".activity-truncated"))
        assertEquals("200", whole.selectFirst(".user-stream-box > ul.nav-tabs li .num-badge")!!.text())
    }

    @Test
    fun `코드를 구성원에게만 연 프로젝트의 풀 리퀘스트는 구성원이 아니면 보이지 않는다 (R-159와 같다)`() {
        val u = newUser(); val member = newUser(); val closed = project(newUser(), "code-closed").also { it.isCodeAccessibleMemberOnly = true; projects.save(it) }
        join(member, closed); pullRequest(closed, closed, u, "숨은 요청")
        fun shown(session: MockHttpSession?) = "숨은 요청" in page("/${u.loginId}", session).text()
        assertEquals(listOf(false, false, true), listOf(shown(null), shown(login(newUser())), shown(login(member))))
    }
}
