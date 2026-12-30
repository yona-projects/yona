package dev.yona.web.organization

import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Organization
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamPermission.WRITE
import dev.yona.domain.team.TeamRepository
import dev.yona.domain.team.TeamRole
import dev.yona.domain.user.User
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamScreenClient
import dev.yona.support.TeamTestSupport
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 조직의 팀 목록과 팀 만들기 화면을 검증한다(`architecture/team-stage-4.md` 2절). */
@AutoConfigureMockMvc
@Transactional
class OrganizationTeamsTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var teams: TeamRepository

    private lateinit var screen: TeamScreenClient
    private lateinit var organization: Organization
    private lateinit var admin: User
    private lateinit var member: User
    private lateinit var stranger: User
    private lateinit var siteAdmin: User

    @BeforeEach
    fun prepare() {
        screen = TeamScreenClient(mockMvc); organization = given.organization()
        admin = given.orgUser(organization, RoleType.ORG_ADMIN); member = given.orgUser(organization); stranger = given.user(); siteAdmin = given.siteAdmin()
    }

    private val base get() = "/organizations/${organization.name}"
    private fun statuses(path: String) = listOf(admin, member, siteAdmin, stranger).map { screen.open(it, path).status }
    private fun names() = teams.findAll().filter { it.organization?.id == organization.id }.map { it.name }

    @Test
    fun `팀 목록과 팀 화면은 조직에 속한 사람과 사이트 관리자만 보고 없는 팀인지도 남에게 알리지 않는다`() {
        val team = given.team(organization, "디자인")
        for (path in listOf("/teams", "/teams/${team.name}", "/teams/${team.name}/projects")) assertEquals(listOf(200, 200, 200, 403), statuses(base + path), path)
        assertEquals(listOf(404, 404, 404, 403), statuses("$base/teams/없는팀"))
        assertEquals(listOf(404, 404, 404, 404), statuses("/organizations/no-such-org/teams"))
        assertEquals(303, screen.open(null, "$base/teams").status, "로그인하지 않으면 로그인 화면으로 간다")
    }

    @Test
    fun `사이드바의 팀은 조직에 속한 사람과 사이트 관리자에게만 있고 팀 화면에서 켜져 있다`() {
        val team = given.team(organization)
        val shown = listOf(admin, member, siteAdmin, stranger).map { screen.page(it, base).select("nav.shell-sidebar a[href$=/teams]").size }
        assertEquals(listOf(1, 1, 1, 0), shown)
        for (path in listOf("/teams", "/teamform", "/teams/${team.name}/projects")) assertTrue(screen.page(admin, base + path).select("nav.shell-sidebar a.active").attr("href").endsWith("/teams"), path)
    }

    @Test
    fun `목록과 팀의 프로젝트에는 보는 사람이 읽을 수 있는 프로젝트만 나온다`() {
        val team = given.team(organization, "readers", all = null); val secret = given.project(organization, "secretplan"); val open = given.project(organization, "openplan", dev.yona.domain.enumeration.ProjectScope.PUBLIC)
        given.grant(team, secret, READ); given.grant(team, open, WRITE); val insider = given.orgUser(organization); given.put(team, insider)
        fun count(user: User) = screen.page(user, "$base/teams").select("#team-list [data-team=readers] .team-project-count").text().filter { it.isDigit() }
        assertEquals(listOf("2", "2", "1"), listOf(admin, insider, member).map { count(it) })
        fun projects(user: User) = screen.page(user, "$base/teams/readers/projects").select("#team-projects [data-project]").map { it.attr("data-project") }.toSet()
        assertEquals(listOf(setOf("secretplan", "openplan"), setOf("secretplan", "openplan"), setOf("openplan")), listOf(admin, insider, member).map { projects(it) })
        assertEquals("1", screen.page(member, "$base/teams").select("#team-list [data-team=readers] .team-member-count").text().filter { it.isDigit() })
    }

    @Test
    fun `조직 구성원이 한글 이름의 팀을 만들면 담당자가 되고 잘못된 값은 까닭과 함께 다시 보이며 조직 밖의 사람은 만들지 못한다`() {
        given.project(organization, "taken")
        val made = screen.send(member, "$base/teams", "name" to "디자인", "description" to "화면을 만든다")
        assertEquals(303, made.status); assertTrue(made.getHeader("Location")!!.endsWith("/teams/%EB%94%94%EC%9E%90%EC%9D%B8"), made.getHeader("Location"))
        assertEquals(mapOf(member.loginId!! to TeamRole.MAINTAINER), given.membersOf(teams.findAll().single { it.name == "디자인" && it.organization?.id == organization.id }))
        for ((name, description) in listOf("디자인 팀" to "", "" to "", "taken" to "", "디자인" to "", "long" to "가".repeat(256))) {
            val rejected = screen.send(member, "$base/teams", "name" to name, "description" to description); assertEquals(400, rejected.status, name)
            val form = org.jsoup.Jsoup.parse(rejected.contentAsString).selectFirst("#team-form")!!
            assertEquals(name, form.selectFirst("[name=name]")!!.attr("value")); assertEquals(description, form.selectFirst("[name=description]")!!.text()); assertTrue(form.select(".team-error").text().isNotBlank(), name)
        }
        assertEquals(listOf(200, 200, 200, 403), statuses("$base/teamform"))
        assertEquals(403, screen.send(stranger, "$base/teams", "name" to "outside").status)
        assertEquals(listOf<String?>("디자인"), names())
    }

    @Test
    fun `조직 설정에서 팀 만들기를 막으면 구성원에게 단추와 화면이 없고 조직 관리자는 만든다`() {
        fun buttons() = listOf(admin, member).map { screen.page(it, "$base/teams").select("#new-team").size }
        assertEquals(listOf(1, 1), buttons())
        assertEquals(403, screen.send(member, "$base/team-policy", "membersCanCreate" to "false").status)
        assertEquals("true", screen.page(admin, "$base/settingform").select("#team-policy [name=membersCanCreate][checked]").attr("value"))
        assertEquals(303, screen.send(admin, "$base/team-policy", "membersCanCreate" to "false").status)
        assertEquals("false", screen.page(admin, "$base/settingform").select("#team-policy [name=membersCanCreate][checked]").attr("value"))
        assertEquals(listOf(1, 0), buttons()); assertEquals(listOf(200, 403, 200, 403), statuses("$base/teamform"))
        assertEquals(listOf(303, 403), listOf(admin, member).map { screen.send(it, "$base/teams", "name" to "by${it.id}").status })
    }
}
