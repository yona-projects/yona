package dev.yona.domain.team

import dev.yona.access.AccessControl
import dev.yona.access.MembershipReader
import dev.yona.access.ReadConditions
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.project.Organization
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.security.OAuthOrgPolicyGuard
import dev.yona.security.SessionPermissions
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 팀 목록의 한 줄이다.
 *
 * @property memberCount 구성원 수이다
 * @property projectCount 직접 추가한 프로젝트 가운데 보는 사람이 읽을 수 있는 것의 수이다
 */
data class TeamSummary(val team: Team, val memberCount: Int, val projectCount: Int)

/**
 * 프로젝트에 들어온 팀 하나이다.
 *
 * @property direct 이 프로젝트에 직접 추가한 권한이다. 없으면 `null`이다
 * @property allProjects 조직의 모든 프로젝트에 가진 권한이다. 없으면 `null`이다
 * @property members 팀의 구성원이다
 */
data class ProjectTeam(val team: Team, val direct: TeamPermission?, val allProjects: TeamPermission?, val members: List<User>) {
    /** 실제로 쓰는 권한이다. 둘 가운데 높은 쪽이다. */
    val permission: TeamPermission get() = listOfNotNull(direct, allProjects).max()
}

/**
 * 팀을 화면과 외부에 보여 주기 위해 읽는다(X-44, `architecture/team-stage-4.md`). 바꾸는 규칙은 [TeamService]에, 권한 판정은 [TeamAccess]에 있다.
 *
 * 팀은 조직에 속한 사람과 사이트 관리자에게만 보인다. 읽을 수 없는 프로젝트는 이름도 수도 알리지 않는다.
 */
@Service
@Transactional(readOnly = true)
class TeamDirectory(
    private val teams: TeamRepository,
    private val members: TeamUserRepository,
    private val grants: TeamProjectRepository,
    private val memberships: MembershipReader,
    private val permissions: SessionPermissions,
    private val orgPolicy: OAuthOrgPolicyGuard,
    private val accessControl: AccessControl,
    private val readConditions: ReadConditions,
    private val entityManager: EntityManager
) {

    /** [viewer]가 [organization]의 팀을 볼 수 있으면 `true`이다. 조직이 승인하지 않은 OAuth 앱의 요청이면 구성원이어도 볼 수 없다(D-78). */
    fun visibleTo(organization: Organization, viewer: User?): Boolean =
        !orgPolicy.blocks(organization) && (permissions.siteManager(viewer?.id) || permissions.belongsToOrganization(viewer?.id, organization.id))

    /**
     * [viewer]가 [project]에 들어온 팀과 그 구성원을 알아도 되는지이다. 팀을 볼 수 있는 사람과, 프로젝트 설정의 팀 화면에서 이미 보는 프로젝트 관리자이다. 팀의 구성원이 결과로 드러나는 곳(리뷰 요청의 후보와 거르기)에서
     * 확인한다.
     */
    fun visibleIn(project: Project, viewer: User?): Boolean = viewer != null && project.organization?.let { visibleTo(it, viewer) || manages(viewer, project) } == true

    /** [user]의 팀 안의 역할이다. 팀에 없으면 `null`이다. */
    fun roleOf(team: Team, user: User): TeamRole? = members.findByTeamIdAndUserId(requireNotNull(team.id), requireNotNull(user.id))?.role

    /** 조직에서 이름으로 팀을 찾는다. 대소문자를 구분하지 않는다. */
    fun find(organization: Organization, name: String): Team? = teams.findByOrganizationIdAndNameIgnoreCase(requireNotNull(organization.id), name)

    /**
     * [viewer]가 [organization]의 프로젝트에서 부를 수 있는 팀 가운데 이름이나 `조직/이름`에 [query]가 든 것이다. 알림을 끈 팀과, 글을 볼 수 있는 활성 구성원이 없는 팀은 불러도 아무에게도 가지 않으므로
     * 뺀다. [readers]는 글을 볼 수 있는 사람이고 누구나 볼 수 있으면 `null`이다. 이름 순서이다.
     */
    fun mentionable(organization: Organization, viewer: User?, query: String, readers: Set<Long>?): List<Team> {
        if (!visibleTo(organization, viewer)) return emptyList()
        val reached = members.findOfOrganization(requireNotNull(organization.id)).filter { row -> row.user?.let { it.state == dev.yona.domain.enumeration.UserState.ACTIVE && (readers == null || it.id in readers) } == true }.mapTo(HashSet()) { it.team?.id }
        return teams.findByOrganizationId(requireNotNull(organization.id)).filter { it.id in reached && it.notificationsEnabled != false && "${organization.name}/${it.name}".contains(query, ignoreCase = true) }.sortedBy { it.name.orEmpty().lowercase() }
    }

    /** 번호로 팀을 찾는다. */
    fun find(id: Long): Team? = teams.findById(id).orElse(null)

    /** 조직의 팀을 이름 순서로 돌려준다. 프로젝트의 수는 [viewer]가 읽을 수 있고 [counted]인 것만 센다. */
    fun list(organization: Organization, viewer: User, counted: (Project) -> Boolean = { true }): List<TeamSummary> {
        val id = requireNotNull(organization.id); val readable = readableProjects(id, viewer)
        val people = members.findOfOrganization(id).groupingBy { it.team?.id }.eachCount()
        val projects = added(grants.findOfOrganization(id)).filter { it.project?.id in readable && counted(requireNotNull(it.project)) }.groupingBy { it.team?.id }.eachCount()
        return teams.findByOrganizationId(id).sortedBy { it.name.orEmpty().lowercase() }.map { TeamSummary(it, people[it.id] ?: 0, projects[it.id] ?: 0) }
    }

    /** 팀의 구성원이다. 담당자가 먼저이고 그다음은 이름 순서이다. */
    fun members(team: Team): List<TeamUser> =
        members.findByTeamId(requireNotNull(team.id)).sortedWith(compareBy({ it.role != TeamRole.MAINTAINER }, { it.user?.name.orEmpty().lowercase() }, { it.user?.loginId.orEmpty().lowercase() }))

    /** 팀에 넣을 수 있는 사람, 곧 아직 팀에 없는 조직의 활성 구성원이다. 이름 순서이다. */
    fun candidates(team: Team): List<User> {
        val already = members.findByTeamId(requireNotNull(team.id)).mapNotNull { it.user?.id }.toSet()
        return memberships.organizationMembers(requireNotNull(team.organization?.id)).distinctBy { it.id }.filter { it.id !in already && it.state == dev.yona.domain.enumeration.UserState.ACTIVE }.sortedBy { it.name.orEmpty().lowercase() }
    }

    /** 팀을 직접 추가한 프로젝트 가운데 [viewer]가 읽을 수 있는 것이다. 이름 순서이다. */
    fun projects(team: Team, viewer: User): List<TeamProject> {
        val readable = readableProjects(requireNotNull(team.organization?.id), viewer)
        return added(grants.findByTeamId(requireNotNull(team.id))).filter { it.project?.id in readable }.sortedBy { it.project?.name.orEmpty().lowercase() }
    }

    /** [viewer]가 팀에 권한을 줄 수 있는 프로젝트, 곧 이 조직에서 자신이 관리하고 아직 팀에 추가하지 않은 것이다. 이름 순서이다. */
    fun grantableProjects(team: Team, viewer: User): List<Project> {
        val organization = requireNotNull(team.organization); val already = added(grants.findByTeamId(requireNotNull(team.id))).mapNotNull { it.project?.id }.toSet()
        // 조직 관리자가 아니면 자신이 들어가 있는 프로젝트만 관리할 수 있으므로 조직의 프로젝트를 하나씩 확인하지 않는다
        val candidates = if (accessControl.isAllowed(viewer, organization.asResource(), Operation.UPDATE)) ofOrganization(requireNotNull(organization.id))
        else memberships.projectsOf(requireNotNull(viewer.id)).filter { it.organization?.id == organization.id && manages(viewer, it) }
        return candidates.filter { it.id !in already }.sortedBy { it.name.orEmpty().lowercase() }
    }

    /** [viewer]가 [project]를 관리하면 `true`이다. 팀의 권한을 정할 수 있는지와 같다. */
    fun manages(viewer: User, project: Project): Boolean = accessControl.isAllowed(viewer, project.asResource(), Operation.UPDATE)

    /** [project]에 들어온 팀이다. 팀 이름 순서이다. */
    fun teamsOf(project: Project): List<ProjectTeam> {
        val organizationId = project.organization?.id ?: return emptyList()
        val direct = added(grants.findByProjectIdOrderById(requireNotNull(project.id))).filter { it.team?.organization?.id == organizationId }.associate { it.team?.id to it.permission }
        val people = members.findOfOrganization(organizationId).groupBy({ it.team?.id }, { requireNotNull(it.user) })
        return teams.findByOrganizationId(organizationId).filter { it.id in direct || it.allProjectsPermission != null }.sortedBy { it.name.orEmpty().lowercase() }
            .map { team -> ProjectTeam(team, direct[team.id], team.allProjectsPermission, people[team.id].orEmpty().sortedBy { it.name.orEmpty().lowercase() }) }
    }

    /** [project]에 아직 직접 추가하지 않은 조직의 팀이다. 이름 순서이다. */
    fun addableTeams(project: Project): List<Team> {
        val already = added(grants.findByProjectIdOrderById(requireNotNull(project.id))).mapNotNull { it.team?.id }.toSet()
        return teams.findByOrganizationId(project.organization?.id ?: return emptyList()).filter { it.id !in already }.sortedBy { it.name.orEmpty().lowercase() }
    }

    /** 단계가 비어 있는 행은 추가한 것이 아니다. 가져온 자료에 있을 수 있다(I-315, I-367). */
    private fun added(rows: List<TeamProject>): List<TeamProject> = rows.filter { it.permission != null }

    private fun ofOrganization(organizationId: Long): List<Project> =
        entityManager.createQuery("select p from Project p where p.organization.id = :organization", Project::class.java).setParameter("organization", organizationId).resultList

    private fun readableProjects(organizationId: Long, viewer: User): Set<Long> {
        val readable = readConditions.project(viewer, "p")
        return entityManager.createQuery("select p.id from Project p where p.organization.id = :organization and ${readable.clause}", java.lang.Long::class.java)
            .setParameter("organization", organizationId).also { readable.bind(it) }.resultList.map { it.toLong() }.toSet()
    }
}
