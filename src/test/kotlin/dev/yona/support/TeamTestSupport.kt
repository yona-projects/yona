package dev.yona.support

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.OrganizationUser
import dev.yona.domain.project.OrganizationUserRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.team.Team
import dev.yona.domain.team.TeamPermission
import dev.yona.domain.team.TeamProject
import dev.yona.domain.team.TeamProjectRepository
import dev.yona.domain.team.TeamRepository
import dev.yona.domain.team.TeamRole
import dev.yona.domain.team.TeamUser
import dev.yona.domain.team.TeamUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import org.springframework.stereotype.Component
import java.util.Date

/** 팀 시험이 함께 쓰는 자료 만들기이다. 팀의 행은 서비스를 거치지 않고 직접 넣어, 아직 만들지 않은 규칙과 상관없이 상태를 갖춘다. */
@Component
class TeamTestSupport(
    private val users: UserRepository, private val siteAdmins: SiteAdminRepository, private val roles: RoleRepository,
    private val organizations: OrganizationRepository, private val organizationUsers: OrganizationUserRepository,
    private val projects: ProjectRepository, private val projectUsers: ProjectUserRepository,
    private val teams: TeamRepository, private val teamUsers: TeamUserRepository, private val teamProjects: TeamProjectRepository
) {
    private var sequence = 0
    private fun next() = "${++sequence}x${System.nanoTime() % 1_000_000}"

    fun user(name: String = "tm"): User { val id = "$name${next()}"; return users.save(User(loginId = id, name = name, email = "$id@example.com", state = UserState.ACTIVE)) }
    fun siteAdmin(): User = user("site").also { siteAdmins.save(SiteAdmin(admin = it)) }
    fun organization(): Organization = organizations.save(Organization(name = "tmorg${next()}", created = Date()))
    fun orgUser(organization: Organization, role: RoleType = RoleType.ORG_MEMBER): User = user().also { belong(it, organization, role) }
    fun belong(user: User, organization: Organization, role: RoleType = RoleType.ORG_MEMBER) { organizationUsers.save(OrganizationUser(user = user, organization = organization, role = roles.findById(role.id).get())) }

    fun project(organization: Organization? = null, name: String = "p${next()}", scope: ProjectScope = ProjectScope.PRIVATE, owner: String? = null): Project =
        projects.save(Project(owner = organization?.name ?: owner ?: "tmowner", name = name, vcs = "GIT", projectScope = scope, organization = organization))
    fun manager(project: Project): User = user().also { join(it, project, RoleType.MANAGER) }
    fun join(user: User, project: Project, role: RoleType = RoleType.MEMBER) { projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(role.id).get())) }

    fun team(organization: Organization, name: String = "team${next()}"): Team = teams.save(Team(organization = organization, name = name, createdDate = Date()))
    fun put(team: Team, user: User, role: TeamRole = TeamRole.MEMBER) { teamUsers.save(TeamUser(team = team, user = user, role = role, createdDate = Date())) }
    fun grant(team: Team, project: Project, permission: TeamPermission) { teamProjects.save(TeamProject(team = team, project = project, permission = permission, createdDate = Date())) }

    /** 지금 데이터베이스에 있는 팀 구성원이다: 팀 이름 -> 로그인 ID와 역할. */
    fun membersOf(team: Team): Map<String, TeamRole> = teamUsers.findAll().filter { it.team?.id == team.id }.associate { it.user!!.loginId!! to it.role!! }

    /** 지금 데이터베이스에 있는 팀의 프로젝트 권한이다: 프로젝트 번호 -> 권한. */
    fun projectsOf(team: Team): Map<Long, TeamPermission> = teamProjects.findAll().filter { it.team?.id == team.id }.associate { it.project!!.id!! to it.permission!! }
}
