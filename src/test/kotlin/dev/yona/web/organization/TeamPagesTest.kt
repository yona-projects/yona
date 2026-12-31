package dev.yona.web.organization

import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Organization
import dev.yona.domain.project.Project
import dev.yona.domain.team.Team
import dev.yona.domain.team.TeamPermission
import dev.yona.domain.team.TeamPermission.ADMIN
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

/** 팀 화면(구성원, 프로젝트, 설정)에서 하는 일과 보이는 단추가 권한대로인지 검증한다(`architecture/team-stage-4.md` 2.2절). */
@AutoConfigureMockMvc
@Transactional
class TeamPagesTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var teams: TeamRepository

    private lateinit var screen: TeamScreenClient
    private lateinit var organization: Organization
    private lateinit var team: Team
    private lateinit var admin: User
    private lateinit var maintainer: User
    private lateinit var teammate: User
    private lateinit var member: User

    @BeforeEach
    fun prepare() {
        screen = TeamScreenClient(mockMvc); organization = given.organization(); team = given.team(organization, "디자인")
        admin = given.orgUser(organization, RoleType.ORG_ADMIN); maintainer = given.orgUser(organization); teammate = given.orgUser(organization); member = given.orgUser(organization)
        given.put(team, teammate); given.put(team, maintainer, TeamRole.MAINTAINER)
    }

    private val home get() = "/organizations/${organization.name}/teams/${team.name}"
    private val everyone get() = listOf(admin, maintainer, teammate, member)
    private fun has(path: String, selector: String) = everyone.map { screen.page(it, home + path).select(selector).isNotEmpty() }
    private fun members() = given.membersOf(team)

    @Test
    fun `구성원 화면은 담당자부터 보이고 넣고 바꾸고 빼는 단추는 팀을 관리하는 사람에게만, 나가는 단추는 본인에게만 있다`() {
        assertEquals(listOf(maintainer.loginId, teammate.loginId), screen.page(member, home).select("#team-members [data-login]").map { it.attr("data-login") })
        assertEquals(listOf(true, true, false, false), has("", "#team-add-member"))
        assertEquals(listOf(true, true, false, false), has("", ".team-role-form"))
        assertEquals(listOf(false, true, true, false), has("", ".team-leave-form"))
        val candidates = screen.page(maintainer, home).select("#team-add-member option[value]").map { it.attr("value") }.filter { it.isNotEmpty() }.toSet()
        assertEquals(setOf(admin.loginId, member.loginId), candidates, "아직 팀에 없는 조직 구성원만 후보이다")
    }

    @Test
    fun `팀을 관리하는 사람이 구성원을 넣고 바꾸고 빼며 다른 사람은 자기만 나간다`() {
        assertEquals(listOf(403, 403), listOf(teammate, member).map { screen.send(it, "$home/members", "loginId" to member.loginId!!).status })
        assertEquals(303, screen.send(maintainer, "$home/members", "loginId" to member.loginId!!).status)
        assertEquals(403, screen.send(teammate, "$home/members/${member.id}/role", "role" to "MAINTAINER").status)
        assertEquals(400, screen.send(maintainer, "$home/members/${member.id}/role", "role" to "OWNER").status)
        assertEquals(303, screen.send(maintainer, "$home/members/${member.id}/role", "role" to "MAINTAINER").status)
        assertEquals(mapOf(maintainer.loginId to TeamRole.MAINTAINER, teammate.loginId to TeamRole.MEMBER, member.loginId to TeamRole.MAINTAINER), members().toMap<String?, TeamRole>())
        assertEquals(403, screen.send(teammate, "$home/members/${member.id}/remove").status)
        assertEquals(listOf(303, 303), listOf(screen.send(maintainer, "$home/members/${member.id}/remove").status, screen.send(teammate, "$home/members/${teammate.id}/remove").status))
        assertEquals(setOf(maintainer.loginId), members().keys.toSet<String?>())
        val outsider = given.user(); assertEquals(303, screen.send(maintainer, "$home/members", "loginId" to outsider.loginId!!).status)
        assertTrue(outsider.loginId !in members()); assertTrue(FLASH in screen.open(maintainer, home).contentAsString, "거절한 까닭이 다음 화면에 보인다")
    }

    @Test
    fun `프로젝트 권한은 그 프로젝트를 관리하는 사람이 정하고 조직의 모든 프로젝트는 조직 관리자만 정한다`() {
        val managed = given.project(organization, "managed"); val others = given.project(organization, "others"); given.join(teammate, managed, RoleType.MANAGER); given.join(teammate, others)
        fun options(user: User) = screen.page(user, "$home/projects").select("#team-add-project [name=projectId] option").map { it.text() }.filter { it.isNotBlank() }.toSet()
        assertEquals(listOf(setOf("managed", "others"), emptySet(), setOf("managed"), emptySet()), everyone.map { options(it) }, "관리하는 프로젝트만 고른다")
        fun grant(user: User, project: Project, permission: String) = screen.send(user, "$home/projects", "projectId" to "${project.id}", "permission" to permission).status
        // 담당자는 이 비공개 프로젝트를 읽을 수 없으므로 없는 것과 같다(I-368)
        assertEquals(listOf(404, 303, 403), listOf(grant(maintainer, managed, "WRITE"), grant(teammate, managed, "WRITE"), grant(teammate, others, "WRITE")))
        assertEquals(mapOf(managed.id!! to WRITE), given.projectsOf(team))
        assertEquals(listOf(400, 404), listOf(grant(admin, managed, "OWNER"), screen.send(admin, "$home/projects", "projectId" to "999999999", "permission" to "READ").status))
        assertEquals(400, grant(given.siteAdmin(), given.project(given.organization()), "READ"), "다른 조직의 프로젝트")
        assertEquals(listOf(true, false, true, false), has("/projects", "[data-project=managed] .team-permission-form"))
        assertEquals(303, grant(teammate, managed, "")); assertEquals(emptyMap(), given.projectsOf(team))

        fun all(user: User, permission: String) = screen.send(user, "$home/all-projects", "permission" to permission).status
        assertEquals(listOf(true, false, false, false), has("/projects", "#team-all-projects form"))
        assertEquals(listOf(403, 403, 303), listOf(all(maintainer, "READ"), all(teammate, "READ"), all(admin, "READ"))); assertEquals<TeamPermission?>(READ, teams.findById(team.id!!).get().allProjectsPermission)
        val warning = screen.page(admin, "$home/projects").select("#team-all-projects .modal").text(); assertTrue(warning.isNotBlank(), "비공개 프로젝트가 열린다는 확인 창")
        assertEquals(303, all(admin, "")); assertEquals(null, teams.findById(team.id!!).get().allProjectsPermission)
        assertEquals(ADMIN.name, listOf("READ", "WRITE", "ADMIN").last { it in screen.page(admin, "$home/projects").select("#team-all-projects option").map { o -> o.attr("value") } })
    }

    @Test
    fun `설정은 팀을 관리하는 사람이 고치고 이름을 바꾸면 새 주소로 가며 삭제는 조직 관리자만 한다`() {
        assertEquals(listOf(200, 200, 403, 403), everyone.map { screen.open(it, "$home/settings").status })
        assertEquals(listOf(true, true, false, false), has("", ".team-tabs a[href$=/settings]"))
        assertEquals(403, screen.send(teammate, "$home/settings", "name" to "빼앗은팀").status)
        val rejected = screen.send(maintainer, "$home/settings", "name" to "두 낱말"); assertEquals(400, rejected.status); assertTrue(org.jsoup.Jsoup.parse(rejected.contentAsString).select(".team-error").text().isNotBlank())
        val renamed = screen.send(maintainer, "$home/settings", "name" to "ux", "description" to "새 설명")
        assertEquals(303, renamed.status); assertTrue(renamed.getHeader("Location")!!.endsWith("/teams/ux/settings"), renamed.getHeader("Location"))
        val saved = teams.findById(team.id!!).get(); assertEquals(listOf("ux", "새 설명", false), listOf(saved.name, saved.description, saved.notificationsEnabled), "체크하지 않은 멘션 알림은 꺼진 것이다")
        assertEquals(listOf(true, false), listOf(admin, maintainer).map { screen.page(it, "$home/settings").select("#team-delete").isNotEmpty() })
        assertEquals(listOf(403, 303), listOf(maintainer, admin).map { screen.send(it, "$home/delete").status }); assertTrue(teams.findById(team.id!!).isEmpty)
    }

    private companion object {
        /** 그룹 구성원만 넣을 수 있다는 안내이다. */
        const val FLASH = "Only members of this group can join the team."
    }

    @Test
    fun `저장이 거절되면 보낸 이름과 설명과 멘션 알림이 그대로 있다 (I-124)`() {
        given.team(organization, "taken")
        fun kept(vararg form: Pair<String, String>) = org.jsoup.Jsoup.parse(screen.send(maintainer, "$home/settings", "name" to "taken", "description" to "쓴 설명", *form).contentAsString).let { page -> listOf(page.select("#team-settings [name=name]").attr("value"), page.select("#team-settings [name=description]").text(), page.select("#team-notifications").hasAttr("checked")) }
        assertEquals(listOf(listOf("taken", "쓴 설명", false), listOf("taken", "쓴 설명", true)), listOf(kept(), kept("notificationsEnabled" to "true")))
    }

    @Test
    fun `넣을 사람이 없으면 구성원을 넣는 폼이 없다 (I-209)`() {
        assertEquals(1, screen.page(maintainer, home).select("#team-add-member").size)
        given.put(team, admin); given.put(team, member); assertEquals(0, screen.page(maintainer, home).select("#team-add-member").size)
    }

    @Test
    fun `읽을 수 없는 프로젝트의 번호는 없는 번호와 같이 404이다 (I-368)`() {
        val secret = given.project(); val open = given.project(scope = dev.yona.domain.enumeration.ProjectScope.PUBLIC)
        assertEquals(listOf(404, 404, 403), listOf(secret.id!!, 999_999_999L, open.id!!).map { screen.send(member, "$home/projects", "projectId" to it.toString(), "permission" to "READ").status })
    }
}
