package dev.yona.domain.team

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.audit.AuditDetails
import dev.yona.domain.audit.AuditRecorder
import dev.yona.domain.audit.auditOrganization
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.OwnedNames
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectNameLocks
import dev.yona.domain.project.ProjectNameRules
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.SessionPermissions
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * 팀을 바꾸는 요청을 거절한 이유이다.
 *
 * @property messageKey 화면에 보일 안내의 메시지 키이다
 */
enum class TeamError(val messageKey: String) {
    /** 할 수 있는 사람이 아니다. */
    FORBIDDEN("error.forbidden"),

    /** 이름이 규칙([dev.yona.domain.project.ProjectNameRules])에 맞지 않는다. 비었거나 공백이 있거나 너무 길다. */
    INVALID_NAME("team.error.invalidName"),

    /** 같은 조직의 팀이나 프로젝트가 쓰는 이름이다. */
    NAME_TAKEN("team.error.nameTaken"),

    /** 설명이 너무 길다. */
    DESCRIPTION_TOO_LONG("team.error.descriptionTooLong"),

    /** 없는 사용자이거나 이 조직의 구성원이 아니다. */
    NOT_ORGANIZATION_MEMBER("team.error.notOrganizationMember"),

    /** 이미 팀에 있다. */
    ALREADY_MEMBER("team.error.alreadyMember"),

    /** 팀에 없다. */
    NOT_MEMBER("team.error.notMember"),

    /** 팀이 없다. 그사이 다른 요청이 지웠다. */
    UNKNOWN_TEAM("team.error.unknown"),

    /** 다른 조직의 프로젝트이다. */
    OTHER_ORGANIZATION("team.error.otherOrganization")
}

/** 팀을 만든 결과이다. 거절했으면 [team]이 `null`이고 [error]에 이유가 있다. */
data class TeamCreation(val team: Team?, val error: TeamError?)

/**
 * 팀을 만들고 고치는 규칙이다(X-44, `decisions.md` D-84). 규칙 표는 `yona-v2-wiki/architecture/team-stage-1.md` 3절에 있다.
 *
 * 거절하면 [TeamError]를 돌려주고 아무것도 바꾸지 않는다. 받아들이면 `null`이다. 값이 지금과 같으면 저장하지 않고 감사 기록도 남기지 않는다.
 */
@Service
@Transactional
class TeamService(
    private val teams: TeamRepository,
    private val members: TeamUserRepository,
    private val grants: TeamProjectRepository,
    private val organizations: OrganizationRepository,
    private val users: UserRepository,
    private val permissions: SessionPermissions,
    private val accessControl: AccessControl,
    private val names: OwnedNames,
    private val nameLocks: ProjectNameLocks,
    private val audit: AuditRecorder
) {

    /** [user]가 [organization]에 팀을 만들 수 있으면 `true`이다. */
    @Transactional(readOnly = true)
    fun canCreate(organization: Organization, user: User?): Boolean =
        managesOrganization(organization, user) || (organization.membersCanCreateTeams != false && permissions.belongsToOrganization(user?.id, organization.id))

    /** [user]가 [team]의 구성원과 설정을 바꿀 수 있으면 `true`이다: 팀 담당자, 조직 관리자, 사이트 관리자. */
    @Transactional(readOnly = true)
    fun canManage(team: Team, user: User?): Boolean {
        val userId = user?.id ?: return false
        return managesOrganization(requireNotNull(team.organization), user) || members.findByTeamIdAndUserId(requireNotNull(team.id), userId)?.role == TeamRole.MAINTAINER
    }

    /** 팀을 만들고 만든 사람을 담당자로 넣는다. 조직 구성원이 아닌 사이트 관리자는 넣지 않는다. */
    fun create(organization: Organization, name: String?, description: String?, actor: User?, notificationsEnabled: Boolean = true): TeamCreation {
        if (!canCreate(organization, actor)) return TeamCreation(null, TeamError.FORBIDDEN)
        violation(name, description)?.let { return TeamCreation(null, it) }
        if (!claimName(organization, requireNotNull(name))) return TeamCreation(null, TeamError.NAME_TAKEN)
        val team = teams.save(Team(organization = organization, name = name, description = description, notificationsEnabled = notificationsEnabled, createdDate = Date()))
        if (permissions.belongsToOrganization(actor?.id, organization.id)) members.save(TeamUser(team = team, user = actor, role = TeamRole.MAINTAINER, createdDate = Date()))
        audit.record(teamEvent("org.team_created", team, mapOf("description" to description)))
        return TeamCreation(team, null)
    }

    /** 이름, 설명, 멘션 알림을 바꾼다. */
    fun update(team: Team, name: String?, description: String?, notificationsEnabled: Boolean, actor: User?): TeamError? {
        if (!canManage(team, actor)) return TeamError.FORBIDDEN
        violation(name, description)?.let { return it }
        if (!holds(team)) return TeamError.UNKNOWN_TEAM
        // 자기 이름의 대소문자만 바꾸는 것은 자기 이름과 겹치는 것이 아니다
        if (!name.equals(team.name, ignoreCase = true) && !claimName(requireNotNull(team.organization), requireNotNull(name))) return TeamError.NAME_TAKEN
        val changes = AuditDetails.diff(
            mapOf("name" to team.name, "description" to team.description, "notificationsEnabled" to (team.notificationsEnabled != false)),
            mapOf("name" to name, "description" to description, "notificationsEnabled" to notificationsEnabled)
        )
        if (changes.isEmpty()) return null
        team.name = name; team.description = description; team.notificationsEnabled = notificationsEnabled
        teams.save(team)
        audit.record(teamEvent("org.team_updated", team, changes))
        return null
    }

    /** 팀과 그 구성원, 권한을 지운다. 조직 관리자와 사이트 관리자만 한다. */
    fun delete(team: Team, actor: User?): TeamError? {
        if (!managesOrganization(requireNotNull(team.organization), actor)) return TeamError.FORBIDDEN
        if (!holds(team)) return TeamError.UNKNOWN_TEAM
        val id = requireNotNull(team.id)
        audit.record(teamEvent("org.team_deleted", team))
        teams.deleteReviewRequests(id)
        grants.deleteAll(grants.findByTeamId(id)); members.deleteAll(members.findByTeamId(id)); teams.delete(team)
        return null
    }

    /** 조직 구성원 [loginId]를 팀에 넣는다. */
    fun addMember(team: Team, loginId: String?, actor: User?): TeamError? {
        if (!canManage(team, actor)) return TeamError.FORBIDDEN
        val user = loginId?.let { users.findByLoginId(it) } ?: return TeamError.NOT_ORGANIZATION_MEMBER
        // 조직에서 내보내는 요청이 확인과 저장 사이에 끼어들면 조직 구성원이 아닌 사람이 팀에 남는다. 내보내기와 같은 행을 잠근다
        if (!holds(team)) return TeamError.UNKNOWN_TEAM
        if (!permissions.belongsToOrganization(user.id, team.organization?.id)) return TeamError.NOT_ORGANIZATION_MEMBER
        if (members.findByTeamIdAndUserId(requireNotNull(team.id), requireNotNull(user.id)) != null) return TeamError.ALREADY_MEMBER
        members.save(TeamUser(team = team, user = user, role = TeamRole.MEMBER, createdDate = Date()))
        audit.record(memberEvent("org.team_member_added", team, user, mapOf("role" to TeamRole.MEMBER.name)))
        return null
    }

    /** 팀 안의 역할을 바꾼다. */
    fun changeRole(team: Team, userId: Long, role: TeamRole, actor: User?): TeamError? {
        if (!canManage(team, actor)) return TeamError.FORBIDDEN
        if (!holds(team)) return TeamError.UNKNOWN_TEAM
        val row = members.findByTeamIdAndUserId(requireNotNull(team.id), userId) ?: return TeamError.NOT_MEMBER
        val before = row.role
        if (before == role) return null
        row.role = role; members.save(row)
        audit.record(memberEvent("org.team_member_role_changed", team, requireNotNull(row.user), mapOf("from" to before?.name, "to" to role.name)))
        return null
    }

    /** 팀에서 뺀다. 본인은 팀을 관리할 수 없어도 스스로 나갈 수 있다. */
    fun removeMember(team: Team, userId: Long, actor: User?): TeamError? {
        if (actor?.id != userId && !canManage(team, actor)) return TeamError.FORBIDDEN
        if (!holds(team)) return TeamError.UNKNOWN_TEAM
        val row = members.findByTeamIdAndUserId(requireNotNull(team.id), userId) ?: return TeamError.NOT_MEMBER
        members.delete(row)
        audit.record(memberEvent("org.team_member_removed", team, requireNotNull(row.user), mapOf("role" to row.role?.name, "self" to (actor?.id == userId))))
        return null
    }

    /** 팀이 [project]에 가질 권한을 정한다. [permission]이 `null`이면 거둔다. 그 프로젝트를 관리하는 사람이 한다. */
    fun setProjectPermission(team: Team, project: Project, permission: TeamPermission?, actor: User?): TeamError? {
        if (!accessControl.isAllowed(actor, project.asResource(), Operation.UPDATE)) return TeamError.FORBIDDEN
        val organizationId = project.organization?.id
        if (organizationId == null || organizationId != team.organization?.id) return TeamError.OTHER_ORGANIZATION
        // 같은 팀과 프로젝트의 요청 둘이 겹치면 둘 다 "아직 없다"고 읽고 행을 넣어 하나가 고유 제약에 걸린다
        if (!holds(team)) return TeamError.UNKNOWN_TEAM
        val row = grants.findByTeamIdAndProjectId(requireNotNull(team.id), requireNotNull(project.id))
        val before = row?.permission
        if (before == permission) return null
        when {
            permission == null -> grants.delete(requireNotNull(row))
            row == null -> grants.save(TeamProject(team = team, project = project, permission = permission, createdDate = Date()))
            else -> { row.permission = permission; grants.save(row) }
        }
        val details = mapOf("project" to "${project.owner}/${project.name}", "from" to before?.name, "to" to permission?.name)
        audit.record(teamEvent("org.team_project_permission_changed", team, details).copy(projectId = project.id))
        return null
    }

    /** 팀이 조직의 모든 프로젝트에 가질 권한을 정한다. [permission]이 `null`이면 거둔다. 비공개 프로젝트도 열리므로 조직 관리자와 사이트 관리자만 한다. */
    fun setAllProjectsPermission(team: Team, permission: TeamPermission?, actor: User?): TeamError? {
        if (!managesOrganization(requireNotNull(team.organization), actor)) return TeamError.FORBIDDEN
        if (!holds(team)) return TeamError.UNKNOWN_TEAM
        val before = team.allProjectsPermission
        if (before == permission) return null
        team.allProjectsPermission = permission; teams.save(team)
        audit.record(teamEvent("org.team_all_projects_permission_changed", team, mapOf("from" to before?.name, "to" to permission?.name)))
        return null
    }

    /** 조직의 일반 구성원이 팀을 만들 수 있는지를 정한다. 조직 관리자와 사이트 관리자만 한다. */
    fun setMembersCanCreate(organization: Organization, allowed: Boolean, actor: User?): TeamError? {
        if (!managesOrganization(organization, actor)) return TeamError.FORBIDDEN
        if ((organization.membersCanCreateTeams != false) == allowed) return null
        organization.membersCanCreateTeams = allowed; organizations.save(organization)
        audit.record(auditOrganization("org.team_policy_changed", organization, mapOf("membersCanCreateTeams" to allowed)))
        return null
    }

    // --- 도우미 ---

    /**
     * 조직 행을 커밋까지 잠그고 팀이 아직 있으면 `true`이다. 팀을 바꾸는 요청은 모두 이것을 먼저 거쳐 차례대로 처리된다. 그러지 않으면 팀을 지우는 요청과 겹쳐 없는 팀에 행을 넣다가 오류가 난다(로드맵 I-77).
     */
    private fun holds(team: Team): Boolean { organizations.lockById(requireNotNull(team.organization?.id)); return teams.existsById(requireNotNull(team.id)) }

    /** 조직 관리자나 사이트 관리자이면 `true`이다. */
    private fun managesOrganization(organization: Organization, user: User?): Boolean = user != null && accessControl.isAllowed(user, organization.asResource(), Operation.UPDATE)

    /** 이름과 설명이 규칙에 맞지 않으면 그 이유이다. */
    private fun violation(name: String?, description: String?): TeamError? = when {
        ProjectNameRules.violations(name).isNotEmpty() -> TeamError.INVALID_NAME
        description != null && description.length > MAX_DESCRIPTION -> TeamError.DESCRIPTION_TOO_LONG
        else -> null
    }

    /** 조직 아래의 이름을 잠그고 비었는지 확인한다. 프로젝트를 만드는 요청과 같은 자물쇠라 둘이 겹쳐도 한쪽만 이름을 얻는다. */
    private fun claimName(organization: Organization, name: String): Boolean {
        val owner = requireNotNull(organization.name)
        nameLocks.holdUntilCompletion(owner, name, organization)
        return !names.taken(owner, name)
    }

    private fun teamEvent(action: String, team: Team, details: Map<String, Any?> = emptyMap()) =
        auditOrganization(action, requireNotNull(team.organization), details).copy(targetType = "team", targetId = team.id?.toString(), targetLabel = team.path)

    private fun memberEvent(action: String, team: Team, user: User, details: Map<String, Any?>) =
        teamEvent(action, team, mapOf("team" to team.path) + details).copy(targetType = "user", targetId = user.id?.toString(), targetLabel = user.loginId)

    private companion object {
        /** 설명의 최대 글자 수이다. 열의 길이와 같다. */
        const val MAX_DESCRIPTION = 255
    }
}
