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
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.SessionPermissions
import jakarta.persistence.EntityManager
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

    /** 팀이나 그 조직이 없다. 그사이 다른 요청이 지웠다. */
    UNKNOWN_TEAM("team.error.unknown"),

    /** 다른 조직의 프로젝트이다. */
    OTHER_ORGANIZATION("team.error.otherOrganization"),

    /** 프로젝트가 없다. 그사이 다른 요청이 지웠다. */
    UNKNOWN_PROJECT("error.notfound.project")
}

/** 팀을 만든 결과이다. 거절했으면 [team]이 `null`이고 [error]에 이유가 있다. */
data class TeamCreation(val team: Team?, val error: TeamError?)

/**
 * 팀을 만들고 고치는 규칙이다(X-44, `decisions.md` D-84). 규칙 표는 `yona-v2-wiki/architecture/team-stage-1.md` 3절에 있다.
 *
 * 바꾸는 요청은 모두 같은 순서로 한다: 새 이름이 있으면 이름의 자물쇠, 조직 행, 다시 읽기, 권한 다시 확인, 저장. 이름의 자물쇠를 나중에 잠그면 조직 이름을 바꾸는 요청과 서로 기다리다 멈추고(I-83),
 * 다시 읽지 않으면 기다리는 사이에 거둔 권한이 되살아난다(I-80).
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
    private val projects: ProjectRepository,
    private val users: UserRepository,
    private val permissions: SessionPermissions,
    private val accessControl: AccessControl,
    private val names: OwnedNames,
    private val nameLocks: ProjectNameLocks,
    private val audit: AuditRecorder,
    private val entities: EntityManager
) {

    /** [user]가 [organization]에 팀을 만들 수 있으면 `true`이다. */
    @Transactional(readOnly = true)
    fun canCreate(organization: Organization, user: User?): Boolean =
        managesOrganization(organization, user) || (organization.membersCanCreateTeams != false && permissions.belongsToOrganization(user?.id, organization.id))

    /** [user]가 [team]의 구성원과 설정을 바꿀 수 있으면 `true`이다: 팀 담당자, 조직 관리자, 사이트 관리자. */
    @Transactional(readOnly = true)
    fun canManage(team: Team, user: User?): Boolean {
        val userId = user?.id ?: return false
        return managesOrganization(requireNotNull(team.organization), user) || members.existsByTeamIdAndUserIdAndRole(requireNotNull(team.id), userId, TeamRole.MAINTAINER)
    }

    /** 팀을 만들고 만든 사람을 담당자로 넣는다. 조직 구성원이 아닌 사이트 관리자는 넣지 않는다. 빈 설명은 없는 것으로 저장한다. */
    fun create(organization: Organization, name: String?, description: String?, actor: User?, notificationsEnabled: Boolean = true): TeamCreation {
        if (!canCreate(organization, actor)) return TeamCreation(null, TeamError.FORBIDDEN)
        val text = cleaned(description)
        violation(name, text)?.let { return TeamCreation(null, it) }
        lockName(organization, requireNotNull(name))
        // 조직에서 내보내는 요청이 확인과 저장 사이에 끼어들면 조직 밖의 사람이 담당자로 남는다(I-82)
        val current = hold(organization, actor) ?: return TeamCreation(null, TeamError.UNKNOWN_TEAM)
        if (!canCreate(current, actor)) return TeamCreation(null, TeamError.FORBIDDEN)
        if (names.taken(requireNotNull(current.name), name)) return TeamCreation(null, TeamError.NAME_TAKEN)
        val team = teams.save(Team(organization = current, name = name, description = text, notificationsEnabled = notificationsEnabled, createdDate = Date()))
        if (permissions.belongsToOrganization(actor?.id, current.id)) members.save(TeamUser(team = team, user = actor, role = TeamRole.MAINTAINER, createdDate = Date()))
        audit.record(teamEvent("org.team_created", team, mapOf("description" to text)))
        return TeamCreation(team, null)
    }

    /** 이름, 설명, 멘션 알림을 바꾼다. `null`인 것은 그대로 둔다. 설명을 비우려면 빈 문자열을 준다. */
    fun update(team: Team, name: String?, description: String?, notificationsEnabled: Boolean?, actor: User?): TeamError? {
        if (!canManage(team, actor)) return TeamError.FORBIDDEN
        val text = cleaned(description)
        violation(name ?: team.name, text)?.let { return it }
        if (name != null) lockName(requireNotNull(team.organization), name)
        return changing(team, actor, { canManage(it, actor) }) { current ->
            // 자기 이름의 대소문자만 바꾸는 것은 자기 이름과 겹치는 것이 아니다
            if (name != null && !name.equals(current.name, ignoreCase = true) && names.taken(requireNotNull(current.organization?.name), name)) return@changing TeamError.NAME_TAKEN
            val before = mapOf("name" to current.name, "description" to current.description, "notificationsEnabled" to (current.notificationsEnabled != false))
            if (name != null) current.name = name
            if (description != null && text != cleaned(current.description)) current.description = text
            if (notificationsEnabled != null) current.notificationsEnabled = notificationsEnabled
            val changes = AuditDetails.diff(before, mapOf("name" to current.name, "description" to current.description, "notificationsEnabled" to (current.notificationsEnabled != false)))
            if (changes.isEmpty()) return@changing null
            teams.save(current)
            audit.record(teamEvent("org.team_updated", current, changes))
            null
        }
    }

    /** 팀과 그 구성원, 권한을 지운다. 조직 관리자와 사이트 관리자만 한다. */
    fun delete(team: Team, actor: User?): TeamError? = changing(team, actor, { managesOrganization(requireNotNull(it.organization), actor) }) { current ->
        val id = requireNotNull(current.id)
        audit.record(teamEvent("org.team_deleted", current))
        teams.deleteReviewRequests(id)
        grants.deleteAll(grants.findByTeamId(id)); members.deleteAll(members.findByTeamId(id)); teams.delete(current)
        null
    }

    /** 조직 구성원 [loginId]를 팀에 넣는다. */
    fun addMember(team: Team, loginId: String?, actor: User?): TeamError? {
        if (!canManage(team, actor)) return TeamError.FORBIDDEN
        val user = loginId?.let { users.findByLoginId(it) } ?: return TeamError.NOT_ORGANIZATION_MEMBER
        return changing(team, actor, { canManage(it, actor) }) { current ->
            // 조직에서 내보내는 요청도 같은 조직 행을 잠그므로 여기서는 나갔는지가 정해져 있다
            if (!permissions.belongsToOrganization(user.id, current.organization?.id)) return@changing TeamError.NOT_ORGANIZATION_MEMBER
            if (memberOf(current, requireNotNull(user.id)) != null) return@changing TeamError.ALREADY_MEMBER
            members.save(TeamUser(team = current, user = user, role = TeamRole.MEMBER, createdDate = Date()))
            audit.record(memberEvent("org.team_member_added", current, user, mapOf("role" to TeamRole.MEMBER.name)))
            null
        }
    }

    /** 팀 안의 역할을 바꾼다. */
    fun changeRole(team: Team, userId: Long, role: TeamRole, actor: User?): TeamError? = changing(team, actor, { canManage(it, actor) }) { current ->
        val row = memberOf(current, userId) ?: return@changing TeamError.NOT_MEMBER
        val before = row.role
        if (before == role) return@changing null
        row.role = role; members.save(row)
        audit.record(memberEvent("org.team_member_role_changed", current, requireNotNull(row.user), mapOf("from" to before?.name, "to" to role.name)))
        null
    }

    /** 팀에서 뺀다. 본인은 팀을 관리할 수 없어도 스스로 나갈 수 있다. */
    fun removeMember(team: Team, userId: Long, actor: User?): TeamError? = changing(team, actor, { actor?.id == userId || canManage(it, actor) }) { current ->
        val row = memberOf(current, userId) ?: return@changing TeamError.NOT_MEMBER
        members.delete(row)
        audit.record(memberEvent("org.team_member_removed", current, requireNotNull(row.user), mapOf("role" to row.role?.name, "self" to (actor?.id == userId))))
        null
    }

    /** 팀이 [project]에 가질 권한을 정한다. [permission]이 `null`이면 거둔다. 그 프로젝트를 관리하는 사람이 한다. */
    fun setProjectPermission(team: Team, project: Project, permission: TeamPermission?, actor: User?): TeamError? {
        if (!managesProject(project, actor)) return TeamError.FORBIDDEN
        if (!sameOrganization(team, project)) return TeamError.OTHER_ORGANIZATION
        // 프로젝트를 지우는 요청과 겹치면 없는 프로젝트를 가리키는 행이 생긴다. 행을 잠그고 권한과 조직을 다시 본다(I-120). 조직보다 먼저 잠근다. Cubrid는 프로젝트를 고칠 때마다 그 조직의 행을 확인하므로
        // 거꾸로 잠그면 이슈를 만드는 요청과도 서로 기다린다(I-366)
        entities.flush()
        if (projects.lockById(requireNotNull(project.id)) == 0) return TeamError.UNKNOWN_PROJECT
        return changing(team, actor, { true }) { current ->
            val target = projects.findById(requireNotNull(project.id)).get().also { entities.refresh(it) }
            if (!managesProject(target, actor)) return@changing TeamError.FORBIDDEN
            if (!sameOrganization(current, target)) return@changing TeamError.OTHER_ORGANIZATION
            val row = grants.findByTeamIdAndProjectId(requireNotNull(current.id), requireNotNull(target.id))?.also { entities.refresh(it) }
            val before = row?.permission
            if (before == permission) return@changing null
            when {
                permission == null -> grants.delete(requireNotNull(row))
                row == null -> grants.save(TeamProject(team = current, project = target, permission = permission, createdDate = Date()))
                else -> { row.permission = permission; grants.save(row) }
            }
            val details = mapOf("project" to "${target.owner}/${target.name}", "from" to before?.name, "to" to permission?.name)
            audit.record(teamEvent("org.team_project_permission_changed", current, details).copy(projectId = target.id))
            null
        }
    }

    /** 팀이 조직의 모든 프로젝트에 가질 권한을 정한다. [permission]이 `null`이면 거둔다. 비공개 프로젝트도 열리므로 조직 관리자와 사이트 관리자만 한다. */
    fun setAllProjectsPermission(team: Team, permission: TeamPermission?, actor: User?): TeamError? = changing(team, actor, { managesOrganization(requireNotNull(it.organization), actor) }) { current ->
        val before = current.allProjectsPermission
        if (before == permission) return@changing null
        current.allProjectsPermission = permission; teams.save(current)
        audit.record(teamEvent("org.team_all_projects_permission_changed", current, mapOf("from" to before?.name, "to" to permission?.name)))
        null
    }

    /** 조직의 일반 구성원이 팀을 만들 수 있는지를 정한다. 조직 관리자와 사이트 관리자만 한다. */
    fun setMembersCanCreate(organization: Organization, allowed: Boolean, actor: User?): TeamError? {
        if (!managesOrganization(organization, actor)) return TeamError.FORBIDDEN
        val current = hold(organization, actor) ?: return TeamError.UNKNOWN_TEAM
        if (!managesOrganization(current, actor)) return TeamError.FORBIDDEN
        if ((current.membersCanCreateTeams != false) == allowed) return null
        current.membersCanCreateTeams = allowed; organizations.save(current)
        audit.record(auditOrganization("org.team_policy_changed", current, mapOf("membersCanCreateTeams" to allowed)))
        return null
    }

    // --- 도우미 ---

    /**
     * [team]의 조직 행을 커밋까지 잠그고 다시 읽은 팀으로 [act]를 한다. [allowed]는 잠그기 전과 뒤에 모두 확인한다. 팀을 바꾸는 요청은 모두 이것을 거쳐 차례대로 처리된다. 그러지 않으면 팀을 지우는 요청과
     * 겹쳐 없는 팀에 행을 넣다가 오류가 난다(I-77).
     */
    private inline fun changing(team: Team, actor: User?, allowed: (Team) -> Boolean, act: (Team) -> TeamError?): TeamError? {
        if (!allowed(team)) return TeamError.FORBIDDEN
        hold(requireNotNull(team.organization), actor) ?: return TeamError.UNKNOWN_TEAM
        val id = requireNotNull(team.id)
        if (!teams.existsById(id)) return TeamError.UNKNOWN_TEAM
        val current = teams.findById(id).get().also { entities.refresh(it) }
        return if (allowed(current)) act(current) else TeamError.FORBIDDEN
    }

    /**
     * 조직 행을 커밋까지 잠그고 다시 읽은 조직이다. 그사이 지워졌으면 `null`이다. 아직 쓰지 않은 변경은 다시 읽기 전에 쓴다. 기다리는 사이에 [actor]의 역할이 바뀌었을 수 있으므로 요청 안에서 기억한 판정도
     * 잊는다.
     */
    private fun hold(organization: Organization, actor: User?): Organization? {
        entities.flush()
        val id = requireNotNull(organization.id)
        if (organizations.lockById(id) == 0) return null
        permissions.forget(actor?.id)
        return organizations.findById(id).get().also { entities.refresh(it) }
    }

    /** 팀에 든 [userId]의 지금 행이다. 조직 행을 잠근 뒤에 부른다. */
    private fun memberOf(team: Team, userId: Long): TeamUser? = members.findByTeamIdAndUserId(requireNotNull(team.id), userId)?.also { entities.refresh(it) }

    /** 조직 관리자나 사이트 관리자이면 `true`이다. */
    private fun managesOrganization(organization: Organization, user: User?): Boolean = user != null && accessControl.isAllowed(user, organization.asResource(), Operation.UPDATE)

    /** 프로젝트를 관리하는 사람이면 `true`이다. */
    private fun managesProject(project: Project, user: User?): Boolean = accessControl.isAllowed(user, project.asResource(), Operation.UPDATE)

    private fun sameOrganization(team: Team, project: Project): Boolean = project.organization != null && project.organization?.id == team.organization?.id

    /** 설명의 줄바꿈을 한 글자로 맞춘다. 화면의 글자 수 제한은 줄바꿈을 하나로 세지만 폼은 두 글자(CRLF)로 보낸다. 빈 설명은 없는 것이다. */
    private fun cleaned(description: String?): String? = description?.replace("\r\n", "\n")?.takeIf { it.isNotBlank() }

    /** 이름과 설명이 규칙에 맞지 않으면 그 이유이다. */
    private fun violation(name: String?, description: String?): TeamError? = when {
        ProjectNameRules.violations(name).isNotEmpty() -> TeamError.INVALID_NAME
        description != null && description.length > MAX_DESCRIPTION -> TeamError.DESCRIPTION_TOO_LONG
        else -> null
    }

    /** 조직 아래의 이름을 커밋까지 잠근다. 프로젝트를 만드는 요청과 같은 자물쇠라 둘이 겹쳐도 한쪽만 이름을 얻는다. 비었는지는 잠근 뒤에 [OwnedNames]로 확인한다. 조직 행보다 먼저 잠가야 한다. */
    private fun lockName(organization: Organization, name: String) = nameLocks.holdUntilCompletion(requireNotNull(organization.name), name, organization)

    private fun teamEvent(action: String, team: Team, details: Map<String, Any?> = emptyMap()) =
        auditOrganization(action, requireNotNull(team.organization), details).copy(targetType = "team", targetId = team.id?.toString(), targetLabel = team.path)

    private fun memberEvent(action: String, team: Team, user: User, details: Map<String, Any?>) =
        teamEvent(action, team, mapOf("team" to team.path) + details).copy(targetType = "user", targetId = user.id?.toString(), targetLabel = user.loginId)

    private companion object {
        /** 설명의 최대 글자 수이다. 열의 길이와 같다. */
        const val MAX_DESCRIPTION = 255
    }
}
