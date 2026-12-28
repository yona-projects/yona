package dev.yona.web.organization

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.misc.AttachmentService
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.OrganizationUser
import dev.yona.domain.project.OrganizationUserRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.io.File
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 조직 홈(`GET /organizations/:name`)과 조직 목록(`GET /orgs`)을 검증한다.
 *
 * 원본: `app/controllers/OrganizationApp.java:117-124, 466-482`, `app/views/organization/view.scala.html`,
 * `header.scala.html`, `menu.scala.html`, `list.scala.html`, `app/models/Organization.java:90-140`.
 */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-org-view"])
class OrganizationViewTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var organizationUsers: OrganizationUserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository
    @Autowired private lateinit var attachments: AttachmentService

    private var sequence = 0

    @AfterEach
    fun clean() {
        File("build/tmp/it-org-view").deleteRecursively()
    }

    private fun newUser(name: String? = null, guest: Boolean = false): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(
            User(
                loginId = "ov$n", name = name ?: "ov$n", email = "ov$n@example.com", state = UserState.ACTIVE, isGuest = guest,
                passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)
            )
        )
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    private fun newOrg(descr: String? = "조직 설명", created: Date = Date()): Organization =
        organizations.save(Organization(name = "vorg${++sequence}", descr = descr, created = created))

    private fun join(org: Organization, user: User, role: RoleType): User {
        organizationUsers.save(OrganizationUser(user = user, organization = org, role = roles.findById(role.id).get()))
        return user
    }

    private fun orgProject(org: Organization, scope: ProjectScope = ProjectScope.PUBLIC, name: String? = null): Project {
        val project = projects.save(Project(owner = org.name, name = name ?: "op${++sequence}", vcs = "GIT", projectScope = scope, organization = org, overview = "개요", createdDate = Date()))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        return project
    }

    private fun page(path: String, session: MockHttpSession? = null): Document =
        Jsoup.parse(mockMvc.perform(get(path).apply { session?.let { session(it) } }).andExpect(status().isOk).andReturn().response.contentAsString)

    // --- 홈 ---

    @Test
    fun `없는 조직은 404이다`() {
        mockMvc.perform(get("/organizations/nothing-here")).andExpect(status().isNotFound)
    }

    @Test
    fun `조직 이름은 대소문자를 구별하지 않고 찾는다`() {
        val org = newOrg()
        mockMvc.perform(get("/organizations/${org.name!!.uppercase()}")).andExpect(status().isOk)
    }

    @Test
    fun `홈의 제목과 머리글`() {
        val org = newOrg()
        val page = page("/organizations/${org.name}")
        assertEquals(org.name, page.title())
        assertEquals(org.name, page.selectFirst(".project-breadcrumb .project-author a")?.text())
        assertEquals("/organizations/${org.name}", page.selectFirst(".project-breadcrumb .project-author a")?.attr("href"))
        assertEquals("group", page.selectFirst(".group-title-head")?.text())
        page.selectFirst(".project-header-outer")!!.let { assertTrue(it.hasClass("has-banner") && it.attr("style").contains("/assets/images/group_default.png"), "조직 머리는 로고를 배경으로 깐다(A-514): ${it.className()} ${it.attr("style")}") }
        assertTrue(page.selectFirst(".project-header-avatar img")!!.attr("src").contains("/assets/images/group_default.png"))
        assertEquals("조직 설명", page.selectFirst("#project-description")?.text())
    }

    @Test
    fun `조직 로고가 있으면 머리글에 쓴다`() {
        val org = newOrg()
        val file = File.createTempFile("logo", ".png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1)) }
        val logo = attachments.store(file, "logo.png", ResourceType.ORGANIZATION, org.id!!, "x").attachment
        assertTrue(page("/organizations/${org.name}").selectFirst(".project-header-avatar img")!!.attr("src").endsWith("/files/${logo.id}"))
    }

    @Test
    fun `메뉴는 홈 이슈 게시판 풀 리퀘스트이고 홈이 활성이다`() {
        val org = newOrg()
        val items = page("/organizations/${org.name}").select("nav.shell-sidebar li.nav-item")
        assertEquals(listOf("Group Home", "Issue", "Board", "Pull request"), items.map { it.text().trim() })
        assertEquals(listOf("/organizations/${org.name}", "/organizations/${org.name}/issues", "/organizations/${org.name}/boards", "/organizations/${org.name}/pullrequests"), items.map { it.selectFirst("a")!!.attr("href") })
        assertTrue(items[0].selectFirst("a")!!.hasClass("active"))
    }

    @Test
    fun `주소의 대소문자가 달라도 활성 탭이 표시된다 (v1_6은 빈 값이었다, 고쳤다 organization-F9)`() {
        val org = newOrg()
        val upper = org.name!!.uppercase()
        assertTrue(page("/organizations/$upper").select("nav.shell-sidebar li.nav-item")[0].selectFirst("a")!!.hasClass("active"))
        assertTrue(page("/organizations/$upper/issues").select("nav.shell-sidebar li.nav-item")[1].selectFirst("a")!!.hasClass("active"))
    }

    @Test
    fun `설정 메뉴는 조직 관리자와 사이트 관리자에게만 보인다`() {
        val org = newOrg()
        val admin = join(org, newUser(), RoleType.ORG_ADMIN)
        val member = join(org, newUser(), RoleType.ORG_MEMBER)
        val siteAdmin = newUser().also { siteAdmins.save(SiteAdmin(admin = it)) }
        assertEquals("/organizations/${org.name}/settingform", page("/organizations/${org.name}", login(admin)).selectFirst("nav.shell-sidebar a.nav-link[href\$=/settingform]")?.attr("href"))
        assertNotNull(page("/organizations/${org.name}", login(siteAdmin)).selectFirst("nav.shell-sidebar a.nav-link[href\$=/settingform]"))
        assertNull(page("/organizations/${org.name}", login(member)).selectFirst("nav.shell-sidebar a.nav-link[href\$=/settingform]"))
        assertNull(page("/organizations/${org.name}").selectFirst("nav.shell-sidebar a.nav-link[href\$=/settingform]"))
    }

    @Test
    fun `새 프로젝트 버튼은 조직 관리자와 사이트 관리자에게만 보인다`() {
        val org = newOrg()
        val admin = join(org, newUser(), RoleType.ORG_ADMIN)
        val member = join(org, newUser(), RoleType.ORG_MEMBER)
        val siteAdmin = newUser().also { siteAdmins.save(SiteAdmin(admin = it)) }
        for (allowed in listOf(admin, siteAdmin)) {
            assertEquals("/projectform?owner=${org.name}", page("/organizations/${org.name}", login(allowed)).selectFirst(".project-search-wrap a.ybtn-primary")?.attr("href"), allowed.loginId)
        }
        assertNull(page("/organizations/${org.name}", login(member)).selectFirst(".project-search-wrap a.ybtn-primary"))
    }

    @Test
    fun `가입 신청 버튼은 조직에 속하지 않은 로그인 사용자에게만 보인다`() {
        val org = newOrg()
        val outsider = newUser()
        val member = join(org, newUser(), RoleType.ORG_MEMBER)
        val button = page("/organizations/${org.name}", login(outsider)).selectFirst("#enrollBtn")
        assertEquals("/organizations/${org.name}/enroll", button?.attr("href"))
        assertEquals("Send sign-up request", button?.text()?.trim())
        assertNull(page("/organizations/${org.name}", login(member)).selectFirst("#enrollBtn"))
        assertNull(page("/organizations/${org.name}").selectFirst("#enrollBtn"))
    }

    @Test
    fun `이미 신청했으면 신청 취소 버튼을 보여 준다`() {
        val org = newOrg()
        val applicant = newUser()
        applicant.enrolledOrganizations.add(org)
        users.save(applicant)
        val button = page("/organizations/${org.name}", login(applicant)).selectFirst("#enrollBtn")
        assertEquals("/organizations/${org.name}/cancel/enroll", button?.attr("href"))
        assertEquals("Cancel sign-up request", button?.text()?.trim())
    }

    @Test
    fun `홈에는 볼 수 있는 프로젝트를 이름순으로 보여 준다`() {
        val org = newOrg()
        orgProject(org, name = "zeta")
        orgProject(org, name = "alpha")
        orgProject(org, ProjectScope.PRIVATE, name = "secret")
        val names = page("/organizations/${org.name}").select("ul.all-projects li.project .header > a.black").map { it.text() }
        assertEquals(listOf("alpha", "zeta"), names)
    }

    @Test
    fun `홈의 프로젝트는 올린 로고가 있으면 그 이미지를, 없으면 기본 로고를 이름 앞에 보여 준다(A-494)`() {
        val org = newOrg()
        val withLogo = orgProject(org, name = "logo-yes")
        orgProject(org, name = "logo-no")
        val png = File.createTempFile("plogo", ".png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1)) }
        val file = attachments.store(png, "logo.png", ResourceType.PROJECT, withLogo.id!!, "x").attachment
        val items = page("/organizations/${org.name}").select("ul.all-projects li.project")
        val yes = items.first { it.selectFirst(".header > a.black")!!.text() == "logo-yes" }
        val no = items.first { it.selectFirst(".header > a.black")!!.text() == "logo-no" }
        assertEquals("/files/${file.id}", yes.selectFirst(".owner-avatar-wrap img")?.attr("src"))
        assertEquals("/assets/images/project_default_logo.png", no.selectFirst(".owner-avatar-wrap img")?.attr("src"))
    }

    @Test
    fun `홈의 프로젝트는 대소문자를 구분하지 않고 이름순으로 보여 준다 (C148)`() {
        val org = newOrg()
        orgProject(org, name = "Zeta")
        orgProject(org, name = "alpha")
        orgProject(org, name = "Beta")
        val names = page("/organizations/${org.name}").select("ul.all-projects li.project .header > a.black").map { it.text() }
        assertEquals(listOf("alpha", "Beta", "Zeta"), names)
    }

    @Test
    fun `조직 구성원은 비공개 프로젝트를 구성원일 때만 보고 관리자는 모두 본다`() {
        val org = newOrg()
        val admin = join(org, newUser(), RoleType.ORG_ADMIN)
        val member = join(org, newUser(), RoleType.ORG_MEMBER)
        val mine = orgProject(org, ProjectScope.PRIVATE, name = "mine")
        orgProject(org, ProjectScope.PRIVATE, name = "other")
        projectUsers.save(ProjectUser(user = member, project = mine, role = roles.findById(RoleType.MEMBER.id).get()))
        fun names(user: User) = page("/organizations/${org.name}", login(user)).select("ul.all-projects li.project .header > a.black").map { it.text() }
        assertEquals(listOf("mine"), names(member))
        assertEquals(listOf("mine", "other"), names(admin))
    }

    @Test
    fun `프로젝트 항목의 구성`() {
        val org = newOrg()
        val project = orgProject(org, ProjectScope.PROTECTED, name = "proj")
        val item = page("/organizations/${org.name}", login(join(org, newUser(), RoleType.ORG_ADMIN))).selectFirst("li.project")!!
        assertEquals("/${org.name}/proj", item.selectFirst(".header a.black")?.attr("href"))
        assertEquals("G", item.selectFirst(".project-protected")?.text())
        assertEquals("개요", item.selectFirst(".desc")?.text())
        assertEquals("proj 개요", item.attr("data-value"))
        assertEquals("project-item", item.attr("data-item"))
        assertNotNull(item.selectFirst(".name-tag"))
        assertNotNull(project.id)
    }

    @Test
    fun `개요가 없는 프로젝트 항목의 검색 값은 이름 뒤에 빈 문자열이 붙는다 (Twirl은 null을 빈 문자열로 쓴다)`() {
        val org = newOrg()
        val project = orgProject(org, name = "noover")
        project.overview = null
        projects.save(project)
        val item = page("/organizations/${org.name}", login(join(org, newUser(), RoleType.ORG_ADMIN))).selectFirst("li.project")!!
        assertEquals("noover ", item.attr("data-value"))
    }

    @Test
    fun `구성원 영역은 조직에 속한 사람과 사이트 관리자에게만 보인다`() {
        val org = newOrg()
        val admin = join(org, newUser("관리자"), RoleType.ORG_ADMIN)
        val member = join(org, newUser("멤버"), RoleType.ORG_MEMBER)
        val outsider = newUser()
        val full = page("/organizations/${org.name}", login(admin))
        val boxes = full.select(".col-lg-3 .bubble-wrap")
        assertEquals(2, boxes.size)
        assertEquals("Group Manager", boxes[0].selectFirst("h3")?.text())
        assertEquals(listOf("관리자"), boxes[0].select(".project-members li.member a:not(.avatar-wrap)").map { it.text() })
        assertEquals("Group Member", boxes[1].selectFirst("h3")?.text())
        assertEquals(listOf("멤버"), boxes[1].select(".project-members li.member a:not(.avatar-wrap)").map { it.text() })
        assertNull(page("/organizations/${org.name}", login(outsider)).selectFirst(".col-lg-3 .bubble-wrap"))
        assertNull(page("/organizations/${org.name}").selectFirst(".col-lg-3 .bubble-wrap"))
        assertNotNull(member.id)
    }

    @Test
    fun `탈퇴 버튼은 v1 6 규칙을 따른다`() {
        // 관리자가 한 명뿐이면 그 관리자에게는 탈퇴 버튼이 없고(마지막 관리자 보호), 일반 구성원에게는 있다 (C157, v1.6은 조건이 거꾸로였다).
        val org = newOrg()
        val admin = join(org, newUser(), RoleType.ORG_ADMIN)
        val member = join(org, newUser(), RoleType.ORG_MEMBER)
        assertNull(page("/organizations/${org.name}", login(admin)).selectFirst("#groupLeaveBtn"))
        assertEquals("/organizations/${org.name}/member/leave", page("/organizations/${org.name}", login(member)).selectFirst("#groupLeaveBtn")?.attr("data-href"))
        join(org, newUser(), RoleType.ORG_ADMIN)
        assertNotNull(page("/organizations/${org.name}", login(admin)).selectFirst("#groupLeaveBtn"))
        assertNotNull(page("/organizations/${org.name}", login(member)).selectFirst("#groupLeaveBtn"))
    }

    @Test
    fun `탈퇴 확인 대화상자와 스크립트가 있다`() {
        val org = newOrg()
        val page = page("/organizations/${org.name}")
        assertEquals("Do you want to leave this group?", page.selectFirst("#alertLeave .modal-body p")?.text())
        assertTrue(page.select("script").any { "organization.View" in it.data() })
        assertTrue(page.select("script").any { "organization.Global" in it.data() })
    }

    // --- 목록 ---

    @Test
    fun `목록은 게스트에게 막혀 있다`() {
        mockMvc.perform(get("/orgs").session(login(newUser(guest = true)))).andExpect(status().isSeeOther)
    }

    @Test
    fun `목록의 구성과 최신순 정렬`() {
        val first = newOrg("첫째")
        val second = newOrg("둘째")
        val page = page("/orgs", login(newUser()))
        assertEquals("Project list", page.title())
        assertEquals("Group List", page.selectFirst(".site-breadcrumb-inner h3")!!.text().trim())
        assertEquals("/orgs", page.selectFirst("nav.shell-sidebar a.nav-link.active")!!.attr("href"))
        assertEquals(listOf(second.name, first.name), page.select("ul.all-projects li.project .header a.black").map { it.text() })
        assertEquals("둘째", page.selectFirst("ul.all-projects li.project .desc")?.text())
    }

    @Test
    fun `목록의 그룹은 올린 로고가 있으면 그 이미지를, 없으면 기본 로고를 이름 앞에 보여 준다(A-497)`() {
        val withLogo = newOrg("logo-yes-org")
        val without = newOrg("logo-no-org")
        val png = File.createTempFile("ologo", ".png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1)) }
        val logo = attachments.store(png, "logo.png", ResourceType.ORGANIZATION, withLogo.id!!, "x").attachment
        val items = page("/orgs", login(newUser())).select("ul.all-projects li.project")
        val yes = items.first { it.selectFirst(".header a.black")!!.text() == withLogo.name }
        val no = items.first { it.selectFirst(".header a.black")!!.text() == without.name }
        assertEquals("/files/${logo.id}", yes.selectFirst(".owner-avatar-wrap img")?.attr("src"))
        assertEquals("/assets/images/group_default.png", no.selectFirst(".owner-avatar-wrap img")?.attr("src"), "올리지 않았을 때만 기본 그림이다")
    }

    @Test
    fun `검색어는 이름이나 설명에 들어 있는 조직을 찾는다`() {
        val a = newOrg("backend team")
        newOrg("frontend")
        val byName = page("/orgs?filter=${a.name}", login(newUser()))
        assertEquals(listOf(a.name), byName.select("li.project .header a.black").map { it.text() })
        val byDesc = page("/orgs?filter=BACKEND", login(newUser()))
        assertEquals(listOf(a.name), byDesc.select("li.project .header a.black").map { it.text() })
    }

    @Test
    fun `검색어의 밑줄과 퍼센트는 글자 그대로 찾는다 (R-96, v1_6은 이스케이프하지 않아 와일드카드였다)`() {
        val a = newOrg("wxa-team"); val b = newOrg("w_b-team")
        val names = page("/orgs?filter=w_b-", login(newUser())).select("li.project .header a.black").map { it.text() }
        assertEquals(listOf(b.name), names, "밑줄은 한 글자 와일드카드가 아니라 밑줄 자체이다")
        val all = Jsoup.parse(mockMvc.perform(get("/orgs").param("filter", "w%-team").session(login(newUser()))).andExpect(status().isOk).andReturn().response.contentAsString)
            .select("li.project .header a.black").map { it.text() }
        assertEquals(emptyList(), all, "퍼센트도 글자 그대로라 w%-team이라는 이름만 맞는다 ($a)")
    }

    @Test
    fun `조직이 없으면 안내를 보여 준다`() {
        val page = page("/orgs?filter=zzzz-no-match", login(newUser()))
        assertEquals("You do not belong to any group", page.selectFirst(".error-wrap p")?.text())
        assertFalse(page.select("ul.all-projects").isNotEmpty())
    }

    @Test
    fun `쪽 번호가 1보다 작으면 404이다`() {
        mockMvc.perform(get("/orgs?pageNum=0").session(login(newUser()))).andExpect(status().isNotFound)
    }
}
