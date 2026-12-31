package dev.yona.domain.team

import dev.yona.domain.audit.AuditLogRepository
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.user.User
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/**
 * 팀을 만들고 고치는 규칙(X-44 T1, `team-stage-1.md` 3절)을 검증한다. 동작마다 할 수 있는 사람과 없는 사람을 한 시험에서 함께 보고, 거절했을 때 아무것도 바뀌지 않는지도 본다.
 */
@Transactional
class TeamServiceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: TeamService
    @Autowired private lateinit var teams: TeamRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var logs: AuditLogRepository
    @Autowired private lateinit var em: EntityManager

    private lateinit var organization: Organization
    private lateinit var admin: User; private lateinit var member: User; private lateinit var stranger: User; private lateinit var site: User

    @BeforeEach
    fun prepare() {
        organization = given.organization()
        admin = given.orgUser(organization, RoleType.ORG_ADMIN); member = given.orgUser(organization); stranger = given.user(); site = given.siteAdmin()
    }

    private fun again(team: Team): Team? { em.flush(); em.clear(); return teams.findById(team.id!!).orElse(null) }

    /** [prefix]로 시작하는 조치의 감사 기록이다: 조치와 대상 이름. */
    private fun recorded(prefix: String = "org.team_") = logs.findAll().filter { it.action.orEmpty().startsWith(prefix) }.sortedBy { it.id }

    @Test
    fun `팀은 조직 구성원과 관리자와 사이트 관리자가 만들고 남과 로그인하지 않은 사람은 만들지 못한다`() {
        val results = mapOf("admin" to admin, "member" to member, "site" to site, "stranger" to stranger, "anonymous" to null).mapValues { (name, actor) -> service.create(organization, "t-$name", "설명", actor) }
        assertEquals(mapOf("admin" to null, "member" to null, "site" to null, "stranger" to TeamError.FORBIDDEN, "anonymous" to TeamError.FORBIDDEN), results.mapValues { it.value.error })
        assertEquals(setOf("t-admin", "t-member", "t-site"), teams.findAll().filter { it.organization?.id == organization.id }.map { it.name }.toSet())
        assertEquals<Any?>(mapOf(member.loginId to TeamRole.MAINTAINER), given.membersOf(results.getValue("member").team!!), "만든 사람이 담당자이다")
        assertEquals(emptyMap(), given.membersOf(results.getValue("site").team!!), "조직 구성원이 아닌 사이트 관리자는 팀에 들어가지 않는다")
        val created = again(results.getValue("member").team!!)!!
        assertEquals(listOf<Any?>("설명", null, true), listOf(created.description, created.allProjectsPermission, created.notificationsEnabled))
        assertEquals(listOf("org.team_created ${organization.name}/t-admin", "org.team_created ${organization.name}/t-member", "org.team_created ${organization.name}/t-site"), recorded().map { "${it.action} ${it.targetLabel}" })
    }

    @Test
    fun `조직이 막으면 일반 구성원은 팀을 만들지 못하고 관리자는 만든다`() {
        assertEquals(listOf<TeamError?>(TeamError.FORBIDDEN, TeamError.FORBIDDEN), listOf(service.setMembersCanCreate(organization, false, member), service.setMembersCanCreate(organization, false, stranger)))
        assertEquals(true, service.canCreate(organization, member), "거절했으면 바뀌지 않는다")
        assertEquals(null, service.setMembersCanCreate(organization, false, admin))
        em.flush(); em.clear(); val saved = organizations.findById(organization.id!!).get()
        assertEquals(listOf(false, true, true), listOf(member, admin, site).map { service.canCreate(saved, it) })
        assertEquals(TeamError.FORBIDDEN, service.create(saved, "blocked", null, member).error)
        assertEquals(null, service.setMembersCanCreate(saved, true, site)); assertEquals(true, service.canCreate(saved, member))
        assertEquals(2, recorded("org.team_policy_changed").size)
    }

    @Test
    fun `이름은 프로젝트 이름과 같은 규칙이고 공백을 쓸 수 없으며 같은 조직의 팀이나 프로젝트와 겹칠 수 없다`() {
        given.project(organization, "Api"); given.team(organization, "Design")
        val other = given.organization().also { given.team(it, "backend"); given.project(it, "web") }
        val expected = mapOf(
            null to TeamError.INVALID_NAME, "" to TeamError.INVALID_NAME, "디자인 팀" to TeamError.INVALID_NAME, " design2" to TeamError.INVALID_NAME, "a/b" to TeamError.INVALID_NAME, ".." to TeamError.INVALID_NAME, "x".repeat(300) to TeamError.INVALID_NAME,
            "design" to TeamError.NAME_TAKEN, "API" to TeamError.NAME_TAKEN, "디자인" to null, "backend" to null, "web" to null, "a-b_c.1" to null
        )
        assertEquals(expected, expected.keys.associateWith { service.create(organization, it, null, admin).error }, "다른 조직(${other.name})의 이름은 겹치지 않는다")
        assertEquals(listOf(TeamError.DESCRIPTION_TOO_LONG, null), listOf(service.create(organization, "long", "가".repeat(256), admin).error, service.create(organization, "long", "가".repeat(255), admin).error))
    }

    @Test
    fun `팀의 설정은 담당자와 조직 관리자와 사이트 관리자가 바꾸고 일반 팀원은 바꾸지 못한다`() {
        val team = given.team(organization, "core"); given.team(organization, "taken")
        val maintainer = given.orgUser(organization).also { given.put(team, it, TeamRole.MAINTAINER) }; given.put(team, member)
        assertEquals(mapOf("maintainer" to true, "admin" to true, "site" to true, "member" to false, "stranger" to false, "anonymous" to false),
            mapOf("maintainer" to maintainer, "admin" to admin, "site" to site, "member" to member, "stranger" to stranger, "anonymous" to null).mapValues { service.canManage(team, it.value) })
        assertEquals(TeamError.FORBIDDEN, service.update(team, "renamed", "x", false, member))
        assertEquals("core", again(team)!!.name)
        assertEquals(TeamError.NAME_TAKEN, service.update(teams.findById(team.id!!).get(), "TAKEN", null, true, maintainer))
        assertEquals(null, service.update(teams.findById(team.id!!).get(), "Core", "새 설명", false, maintainer), "자기 이름의 대소문자는 바꿀 수 있다")
        val changed = again(team)!!
        assertEquals(listOf<Any?>("Core", "새 설명", false), listOf(changed.name, changed.description, changed.notificationsEnabled))
        assertEquals(null, service.update(changed, "Core", "새 설명", false, maintainer))
        assertEquals(1, recorded("org.team_updated").size, "값이 같으면 기록하지 않는다")
    }

    @Test
    fun `팀은 조직 관리자와 사이트 관리자만 지우고 구성원과 권한도 함께 없어진다`() {
        val team = given.team(organization); val project = given.project(organization)
        given.put(team, member, TeamRole.MAINTAINER); given.grant(team, project, TeamPermission.WRITE)
        assertEquals(TeamError.FORBIDDEN, service.delete(team, member), "담당자도 지우지 못한다")
        assertEquals(1, given.membersOf(team).size)
        assertEquals(null, service.delete(team, admin))
        assertEquals(listOf<Any?>(null, emptyMap<String, TeamRole>(), emptyMap<Long, TeamPermission>()), listOf(again(team), given.membersOf(team), given.projectsOf(team)))
        assertEquals(null, service.delete(given.team(organization), site)); assertEquals(2, recorded("org.team_deleted").size)
    }

    @Test
    fun `담당자는 조직 구성원만 팀에 넣고 이미 있는 사람과 조직 밖의 사람은 넣지 못한다`() {
        val team = given.team(organization); val maintainer = given.orgUser(organization).also { given.put(team, it, TeamRole.MAINTAINER) }
        assertEquals(
            listOf(TeamError.FORBIDDEN, null, TeamError.ALREADY_MEMBER, TeamError.NOT_ORGANIZATION_MEMBER, TeamError.NOT_ORGANIZATION_MEMBER, TeamError.NOT_ORGANIZATION_MEMBER, null),
            listOf(service.addMember(team, admin.loginId, member), service.addMember(team, member.loginId, maintainer), service.addMember(team, member.loginId, admin), service.addMember(team, stranger.loginId, admin),
                service.addMember(team, "no-such-user", admin), service.addMember(team, null, admin), service.addMember(team, admin.loginId, site))
        )
        assertEquals<Any?>(mapOf(maintainer.loginId to TeamRole.MAINTAINER, member.loginId to TeamRole.MEMBER, admin.loginId to TeamRole.MEMBER), given.membersOf(team))
        assertEquals(listOf(member.loginId, admin.loginId), recorded("org.team_member_added").map { it.targetLabel })
    }

    @Test
    fun `팀 안의 역할은 관리하는 사람이 바꾸고 팀에 없는 사람의 역할은 바꾸지 못한다`() {
        val team = given.team(organization); given.put(team, member)
        assertEquals(TeamError.FORBIDDEN, service.changeRole(team, member.id!!, TeamRole.MAINTAINER, member), "스스로 담당자가 될 수 없다")
        assertEquals<Any?>(mapOf(member.loginId to TeamRole.MEMBER), given.membersOf(team))
        assertEquals(listOf(null, TeamError.NOT_MEMBER), listOf(service.changeRole(team, member.id!!, TeamRole.MAINTAINER, admin), service.changeRole(team, stranger.id!!, TeamRole.MAINTAINER, admin)))
        assertEquals<Any?>(mapOf(member.loginId to TeamRole.MAINTAINER), given.membersOf(team))
        assertEquals(null, service.changeRole(team, member.id!!, TeamRole.MAINTAINER, admin)); assertEquals(1, recorded("org.team_member_role_changed").size)
    }

    @Test
    fun `팀에서 빼는 것은 관리하는 사람과 본인이 하고 다른 팀원은 하지 못한다`() {
        val team = given.team(organization); val (first, second, third) = (1..3).map { given.orgUser(organization).also { user -> given.put(team, user) } }
        assertEquals(TeamError.FORBIDDEN, service.removeMember(team, second.id!!, first)); assertEquals(3, given.membersOf(team).size)
        assertEquals(listOf(null, null, TeamError.NOT_MEMBER), listOf(service.removeMember(team, first.id!!, first), service.removeMember(team, second.id!!, admin), service.removeMember(team, stranger.id!!, admin)))
        assertEquals(setOf(third.loginId), given.membersOf(team).keys)
        assertEquals(listOf(first.loginId, second.loginId), recorded("org.team_member_removed").map { it.targetLabel })
    }

    @Test
    fun `프로젝트 권한은 그 프로젝트의 관리자와 조직 관리자가 주고 팀 담당자는 주지 못한다`() {
        val team = given.team(organization); val project = given.project(organization); val elsewhere = given.project(given.organization()); val manager = given.manager(project)
        val maintainer = given.orgUser(organization).also { given.put(team, it, TeamRole.MAINTAINER) }
        assertEquals(TeamError.FORBIDDEN, service.setProjectPermission(team, project, TeamPermission.READ, maintainer)); assertEquals(emptyMap(), given.projectsOf(team))
        assertEquals(null, service.setProjectPermission(team, project, TeamPermission.READ, manager)); assertEquals<Any?>(mapOf(project.id to TeamPermission.READ), given.projectsOf(team))
        assertEquals(null, service.setProjectPermission(team, project, TeamPermission.ADMIN, admin)); assertEquals<Any?>(mapOf(project.id to TeamPermission.ADMIN), given.projectsOf(team))
        assertEquals(TeamError.OTHER_ORGANIZATION, service.setProjectPermission(team, elsewhere, TeamPermission.READ, site))
        assertEquals(null, service.setProjectPermission(team, project, null, manager)); assertEquals(emptyMap(), given.projectsOf(team))
        assertEquals(null, service.setProjectPermission(team, project, null, manager), "없는 권한을 거두면 아무 일도 없다")
        val logs = recorded("org.team_project_permission_changed")
        assertEquals(listOf<Pair<String?, String?>>(null to "READ", "READ" to "ADMIN", "ADMIN" to null), logs.map { row -> details(row.details).let { it["from"] to it["to"] } })
        assertEquals(setOf(project.id), logs.map { it.projectId }.toSet(), "프로젝트의 감사 화면에도 나온다")
    }

    @Test
    fun `조직의 모든 프로젝트 권한은 조직 관리자와 사이트 관리자만 정한다`() {
        val team = given.team(organization); val maintainer = given.orgUser(organization).also { given.put(team, it, TeamRole.MAINTAINER) }
        assertEquals(TeamError.FORBIDDEN, service.setAllProjectsPermission(team, TeamPermission.READ, maintainer)); assertEquals(null, again(team)!!.allProjectsPermission)
        assertEquals(null, service.setAllProjectsPermission(teams.findById(team.id!!).get(), TeamPermission.WRITE, admin)); assertEquals(TeamPermission.WRITE, again(team)!!.allProjectsPermission)
        assertEquals(null, service.setAllProjectsPermission(teams.findById(team.id!!).get(), null, site)); assertEquals(null, again(team)!!.allProjectsPermission)
        assertEquals(listOf<Pair<String?, String?>>(null to "WRITE", "WRITE" to null), recorded("org.team_all_projects_permission_changed").map { row -> details(row.details).let { it["from"] to it["to"] } })
    }

    private fun details(json: String?): Map<String, String?> = tools.jackson.databind.json.JsonMapper.builder().build().readTree(json ?: "{}").let { node -> node.propertyNames().associateWith { node[it].takeIf { v -> !v.isNull }?.asString() } }

    @Test
    fun `설명의 줄바꿈은 한 글자로 세고 빈 설명은 없는 것과 같아 기록을 남기지 않는다 (I-88, I-89)`() {
        val organization = given.organization(); val admin = given.orgUser(organization, RoleType.ORG_ADMIN)
        val lines = List(4) { "가".repeat(63) }; val team = service.create(organization, "lines", lines.joinToString("\r\n"), admin).team!!
        assertEquals(lines.joinToString("\n"), team.description); assertEquals(TeamError.DESCRIPTION_TOO_LONG, service.create(organization, "long", "가".repeat(256), admin).error)
        val plain = service.create(organization, "plain", null, admin).team!!; val before = recorded("org.team_updated").size
        assertEquals(null, service.update(plain, "plain", "", true, admin)); assertEquals(before, recorded("org.team_updated").size)
        assertEquals(null, service.update(team, "lines", " ", true, admin)); assertEquals(null, team.description); assertEquals(before + 1, recorded("org.team_updated").size)
    }
}
