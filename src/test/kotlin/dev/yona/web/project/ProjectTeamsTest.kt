package dev.yona.web.project

import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Organization
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamPermission.WRITE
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

/** 프로젝트 설정의 팀 화면이 팀과 권한의 출처를 보이고 프로젝트를 관리하는 사람만 고치는지 검증한다(`architecture/team-stage-4.md` 3절). */
@AutoConfigureMockMvc
@Transactional
class ProjectTeamsTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projects: ProjectRepository

    private lateinit var screen: TeamScreenClient
    private lateinit var organization: Organization
    private lateinit var project: Project
    private lateinit var outsideManager: User

    @BeforeEach
    fun prepare() { screen = TeamScreenClient(mockMvc); organization = given.organization(); project = ready(given.project(organization)); outsideManager = given.manager(project) }

    private fun ready(project: Project) = project.also { menuSettings.save(ProjectMenuSetting(project = it, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true)) }
    private fun url(project: Project) = "/${project.owner}/${project.name}/setting/teams"

    @Test
    fun `팀마다 권한의 출처와 구성원을 보이고 직접 추가한 팀에만 고치는 단추가 있다`() {
        val direct = given.team(organization, "direct"); val whole = given.team(organization, "whole", all = READ); val both = given.team(organization, "both", all = WRITE); given.team(organization, "nothing")
        given.grant(direct, project, WRITE); given.grant(both, project, READ); val someone = given.orgUser(organization); given.put(direct, someone); given.put(whole, given.orgUser(organization))
        val rows = screen.page(outsideManager, url(project)).select("#project-teams [data-team]").associateBy { it.attr("data-team") }
        assertEquals(setOf("direct", "whole", "both"), rows.keys)
        assertEquals(mapOf("direct" to (true to false), "whole" to (false to true), "both" to (true to true)), rows.mapValues { (_, row) -> row.select(".team-source-direct").isNotEmpty() to row.select(".team-source-all").isNotEmpty() })
        assertEquals(mapOf("direct" to true, "whole" to false, "both" to true), rows.mapValues { (_, row) -> row.select(".team-permission-form").isNotEmpty() })
        assertEquals(mapOf("direct" to "WRITE", "whole" to "READ", "both" to "WRITE"), rows.mapValues { (_, row) -> row.attr("data-permission") }, "실제로 쓰는 단계는 높은 쪽이다")
        assertEquals(listOf("@${someone.loginId}"), rows.getValue("direct").select(".team-access-members .member-id").map { it.text() })
    }

    @Test
    fun `프로젝트를 관리하는 사람만 열고 팀을 더하고 바꾸고 뺀다`() {
        val team = given.team(organization, "crew"); val member = given.user().also { given.join(it, project) }; val foreign = given.team(given.organization(), "foreign")
        assertEquals(listOf(200, 403), listOf(outsideManager, member).map { screen.open(it, url(project)).status })
        assertEquals(setOf("crew"), screen.page(outsideManager, url(project)).select("#project-add-team [name=teamId] option").map { it.text() }.filter { it.isNotBlank() }.toSet())
        fun set(user: User, team: dev.yona.domain.team.Team, permission: String) = screen.send(user, url(project), "teamId" to "${team.id}", "permission" to permission).status
        assertEquals(listOf(403, 303, 400, 400), listOf(set(member, team, "READ"), set(outsideManager, team, "READ"), set(outsideManager, foreign, "READ"), set(outsideManager, team, "OWNER")))
        assertEquals(mapOf(project.id!! to READ), given.projectsOf(team))
        assertEquals(303, set(outsideManager, team, "WRITE")); assertEquals(mapOf(project.id!! to WRITE), given.projectsOf(team))
        assertEquals(303, set(outsideManager, team, "")); assertEquals(emptyMap(), given.projectsOf(team)); assertEquals(emptyMap(), given.projectsOf(foreign))
    }

    @Test
    fun `조직의 프로젝트에만 화면과 항목이 있고 코드를 구성원에게만 열면 모든 프로젝트 팀은 코드를 보지 못한다고 알린다`() {
        val owner = given.user(); val personal = ready(given.project(owner = owner.loginId)); given.join(owner, personal, RoleType.MANAGER)
        assertEquals(listOf(200, 404), listOf(screen.open(outsideManager, url(project)).status, screen.open(owner, url(personal)).status))
        assertEquals(listOf(1, 0), listOf(outsideManager to project, owner to personal).map { (user, p) -> screen.page(user, "/${p.owner}/${p.name}/settingform").select("nav.shell-sidebar a[href$=/setting/teams]").size })
        given.team(organization, "whole", all = WRITE)
        fun notice() = screen.page(outsideManager, url(project)).select("#team-code-notice").size
        assertEquals(0, notice()); project.isCodeAccessibleMemberOnly = true; projects.save(project); assertEquals(1, notice())
    }

    @Test
    fun `자신을 관리자로 만든 팀을 빼면 볼 수 있는 화면으로 간다`() {
        val team = given.team(organization); val member = given.orgUser(organization); given.put(team, member); given.grant(team, project, dev.yona.domain.team.TeamPermission.ADMIN); val other = given.team(organization)
        fun after(user: User, team: dev.yona.domain.team.Team, permission: String) = screen.send(user, url(project), "teamId" to "${team.id}", "permission" to permission).getHeader("Location")!!.substringAfter("//localhost").removePrefix("http:")
        assertEquals(listOf(url(project), "/"), listOf(after(member, other, "READ"), after(member, team, "")))
    }
}
