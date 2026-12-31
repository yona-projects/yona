package dev.yona.support

import dev.yona.access.AccessControl
import dev.yona.access.ProjectResource
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Assignee
import dev.yona.domain.issue.AssigneeRepository
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.OrganizationUser
import dev.yona.domain.project.OrganizationUserRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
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
import dev.yona.security.LegacyPasswordHasher
import org.springframework.stereotype.Component
import java.util.Date

/** 팀 시험이 함께 쓰는 자료 만들기이다. 팀의 행은 서비스를 거치지 않고 직접 넣어, 아직 만들지 않은 규칙과 상관없이 상태를 갖춘다. */
@Component
class TeamTestSupport(
    private val users: UserRepository, private val siteAdmins: SiteAdminRepository, private val roles: RoleRepository,
    private val organizations: OrganizationRepository, private val organizationUsers: OrganizationUserRepository,
    private val projects: ProjectRepository, private val projectUsers: ProjectUserRepository,
    private val issues: IssueRepository, private val assignees: AssigneeRepository,
    private val pullRequests: PullRequestRepository,
    private val teams: TeamRepository, private val teamUsers: TeamUserRepository, private val teamProjects: TeamProjectRepository
) {
    private var sequence = 0
    private fun next() = "${++sequence}x${System.nanoTime() % 1_000_000}"

    fun user(name: String = "tm"): User {
        val id = "$name${next()}"
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = id, name = name, email = "$id@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash(PASSWORD, salt)))
    }
    fun siteAdmin(): User = user("site").also { siteAdmins.save(SiteAdmin(admin = it)) }
    fun organization(): Organization = organizations.save(Organization(name = "tmorg${next()}", created = Date()))
    fun orgUser(organization: Organization, role: RoleType = RoleType.ORG_MEMBER): User = user().also { belong(it, organization, role) }
    fun belong(user: User, organization: Organization, role: RoleType = RoleType.ORG_MEMBER) { organizationUsers.save(OrganizationUser(user = user, organization = organization, role = roles.findById(role.id).get())) }

    fun project(organization: Organization? = null, name: String = "p${next()}", scope: ProjectScope = ProjectScope.PRIVATE, owner: String? = null): Project =
        projects.save(Project(owner = organization?.name ?: owner ?: "tmowner", name = name, vcs = "GIT", projectScope = scope, organization = organization))
    fun manager(project: Project): User = user().also { join(it, project, RoleType.MANAGER) }
    fun join(user: User, project: Project, role: RoleType = RoleType.MEMBER) { projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(role.id).get())) }

    fun team(organization: Organization, name: String = "team${next()}", all: TeamPermission? = null): Team =
        teams.save(Team(organization = organization, name = name, allProjectsPermission = all, createdDate = Date()))

    /** 조직 구성원 한 명을 새 팀에 넣고, 팀에 [project]의 [permission]과 조직의 모든 프로젝트의 [all]을 준다. */
    fun teammate(organization: Organization, project: Project? = null, permission: TeamPermission? = null, all: TeamPermission? = null): User =
        orgUser(organization).also { user -> val team = team(organization, all = all); put(team, user); if (project != null && permission != null) grant(team, project, permission) }

    fun put(team: Team, user: User, role: TeamRole = TeamRole.MEMBER) { teamUsers.save(TeamUser(team = team, user = user, role = role, createdDate = Date())) }
    fun grant(team: Team, project: Project, permission: TeamPermission) { teamProjects.save(TeamProject(team = team, project = project, permission = permission, createdDate = Date())) }

    fun leave(team: Team, user: User) = teamUsers.deleteAll(teamUsers.findAll().filter { it.team?.id == team.id && it.user?.id == user.id })

    /** [author]가 쓴 열린 이슈를 만든다. */
    fun issue(project: Project, author: User = user("author"), assignee: User? = null, title: String = "이슈"): Issue = issues.save(
        Issue(
            project = project, number = (++sequence).toLong(), title = title, state = State.OPEN, authorId = author.id, authorLoginId = author.loginId, createdDate = Date(), updatedDate = Date(),
            assignee = assignee?.let { assignees.save(Assignee(user = it, project = project)) }
        )
    )

    /** [author]가 보낸 열린 풀 리퀘스트를 만든다. 저장소의 브랜치는 만들지 않는다. */
    fun pullRequest(project: Project, author: User, head: String? = null): PullRequest = pullRequests.save(
        PullRequest(
            toProject = project, fromProject = project, number = (++sequence).toLong(), title = "요청", body = "본문", contributor = author, state = State.OPEN, toBranch = "refs/heads/master", fromBranch = "refs/heads/feature",
            created = Date(), updated = Date(), mergedCommitIdFrom = head, mergedCommitIdTo = head
        )
    )

    companion object {
        /** 만든 사용자의 비밀번호이다. */
        const val PASSWORD = "1234"
    }

    /** 지금 데이터베이스에 있는 팀 구성원이다: 팀 이름 -> 로그인 ID와 역할. */
    fun membersOf(team: Team): Map<String, TeamRole> = teamUsers.findAll().filter { it.team?.id == team.id }.associate { it.user!!.loginId!! to it.role!! }

    /** 지금 데이터베이스에 있는 팀의 프로젝트 권한이다: 프로젝트 번호 -> 권한. */
    fun projectsOf(team: Team): Map<Long, TeamPermission> = teamProjects.findAll().filter { it.team?.id == team.id }.associate { it.project!!.id!! to it.permission!! }
}

/** 사용자가 프로젝트와 그 안의 (남이 만든) 리소스에 할 수 있는 일을 모두 모은다. 탈퇴는 등록한 사람의 일이라 뺀다. 두 사람이 똑같은 일을 하는지 견줄 때 쓴다. */
fun AccessControl.abilities(user: User, project: Project): Set<String> {
    val types = listOf(ResourceType.ISSUE_POST, ResourceType.ISSUE_COMMENT, ResourceType.BOARD_POST, ResourceType.MILESTONE, ResourceType.CODE, ResourceType.PULL_REQUEST, ResourceType.COMMENT_THREAD, ResourceType.WIKI_PAGE, ResourceType.PROJECT_LABELS)
    val inside = Operation.entries.flatMap { operation -> types.filter { isAllowed(user, ProjectResource("0", it, project), operation) }.map { "$operation $it" } }
    val outside = (Operation.entries - Operation.LEAVE).filter { isAllowed(user, project.asResource(), it) }.map { "$it PROJECT" }
    val made = ResourceType.entries.filter { isProjectResourceCreatable(user, project, it) }.map { "CREATE $it" }
    val privileged = listOfNotNull("BYPASS".takeIf { canBypass(user, project) }, "TEMPLATE".takeIf { canChangeIssueTemplate(user, project) })
    return (inside + outside + made + privileged).toSet()
}
