package dev.yona.domain.project

import dev.yona.domain.enumeration.RequestState
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.misc.WatchService
import dev.yona.domain.notification.ProjectMemberRequestEvent
import dev.yona.domain.user.Role
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 프로젝트 구성원 관리이다. v1.6 `ProjectApp`의 `members`, `newMember`, `editMember`, `deleteMember`와
 * `ProjectUser`, `Project.cleanEnrolledUsers`에 해당한다.
 */
@Service
@Transactional
class ProjectMemberService(
    private val projects: ProjectRepository,
    private val projectUsers: ProjectUserRepository,
    private val users: UserRepository,
    private val roles: RoleRepository,
    private val watchService: WatchService,
    private val events: ApplicationEventPublisher,
    private val audit: dev.yona.domain.audit.AuditRecorder
) {

    /** 구성원 추가가 실패한 이유이다. [messageKey]는 사용자에게 보여 줄 메시지 키이다. */
    enum class AddFailure(val messageKey: String) {
        NOT_EXIST("project.member.notExist"),
        ALREADY_MEMBER("project.member.alreadyMember")
    }

    /** 구성원 추가 결과이다. 실패하면 [failure]가 있다. */
    data class AddResult(val newMember: User?, val failure: AddFailure?)

    /** 프로젝트 구성원이다. 사이트 관리자 역할은 빼고 사용자 이름 오름차순이다. */
    @Transactional(readOnly = true)
    fun members(project: Project): List<ProjectUser> = projectUsers.findMembers(requireNotNull(project.id), RoleType.SITEMANAGER.id)

    /** 프로젝트 역할로 고를 수 있는 역할이다(관리자, 멤버) (v1.6 `Role.findProjectRoles`). */
    @Transactional(readOnly = true)
    fun projectRoles(): List<Role> = roles.findAllById(listOf(RoleType.MANAGER.id, RoleType.MEMBER.id)).sortedBy { it.id }

    /** 번호로 사용자를 찾는다. 없으면 `null`이다(v1.6은 `NullPointerException`으로 500이었다). */
    @Transactional(readOnly = true)
    fun user(userId: Long): User? = users.findById(userId).orElse(null)

    /** 가입을 신청한 사용자이다. */
    @Transactional(readOnly = true)
    fun enrolledUsers(project: Project): List<User> = users.findEnrolledUsers(requireNotNull(project.id))

    /**
     * 이미 구성원인데 가입 신청이 남아 있는 사용자의 신청을 정리하고 승인 이벤트를 알린다
     * (v1.6 `Project.cleanEnrolledUsers`).
     */
    fun cleanEnrolledUsers(project: Project, actor: User?) {
        val enrolled = users.findEnrolledUsers(requireNotNull(project.id))
        val memberIds = projectUsers.findMembersIncludingSiteManager(project.id!!).mapNotNull { it.user?.id }.toSet()
        enrolled.filter { it.id in memberIds }.forEach { user ->
            user.enrolledProjects.removeIf { it.id == project.id }
            users.save(user)
            events.publishEvent(ProjectMemberRequestEvent(project, user, RequestState.ACCEPT, actor))
        }
    }

    /**
     * [loginId]의 사용자를 구성원(역할 멤버)으로 추가한다. 추가하면 그 사용자의 가입 신청을 정리하고 승인 이벤트를 알린다.
     * 사용자가 없거나 이미 구성원이면 추가하지 않고 이유를 돌려준다.
     */
    fun addMember(project: Project, actor: User?, loginId: String?): AddResult {
        val user = loginId?.let { users.findByLoginIdIgnoreCase(it) }
            ?: return AddResult(null, AddFailure.NOT_EXIST)
        // 행에 유일 제약이 없으므로 프로젝트를 잠그고 확인한다. 추가 단추를 두 번 누르면 행이 둘 생겨, 내보낸 뒤에도 비공개 프로젝트를 읽을 수 있었다.
        // v1.6 `user.isMemberOf(project)`는 역할을 가리지 않으므로 사이트 관리자 행도 센다
        projects.lockById(requireNotNull(project.id))
        if (projectUsers.findAllForUpdate(requireNotNull(user.id), project.id!!).isNotEmpty()) return AddResult(null, AddFailure.ALREADY_MEMBER)
        assignRole(requireNotNull(user.id), project, requireNotNull(roles.findById(RoleType.MEMBER.id).orElse(null)))
        cleanEnrolledUsers(project, actor)
        events.publishEvent(ProjectMemberRequestEvent(project, user, RequestState.ACCEPT, actor))
        audit.record(dev.yona.domain.audit.auditProjectMember("project.member_added", project, user, mapOf("role" to RoleType.MEMBER.name)))
        return AddResult(user, null)
    }

    /** 새 구성원이 프로젝트를 구독하게 한다 (v1.6 `Watch.watch`). */
    fun watch(user: User, project: Project) {
        watchService.watch(user, ResourceType.PROJECT, requireNotNull(project.id).toString())
    }

    /** [userId]가 [project]의 구성원인지이다. 사이트 관리자 행은 세지 않는다. */
    fun isCurrentMember(project: Project, userId: Long): Boolean =
        projectUsers.findFirstByUserIdAndProjectIdAndRoleIdNot(userId, requireNotNull(project.id), RoleType.SITEMANAGER.id) != null

    /** 사용자의 역할을 [roleId]로 정한다. 구성원이 아니면 새로 만든다 (v1.6 `ProjectUser.assignRole`). */
    fun changeRole(project: Project, userId: Long, roleId: Long) {
        // v1.6 `ProjectUser`는 `Role.findById(roleId)`로 역할을 채우므로 없는 번호이면 역할이 `null`이 된다
        projects.lockById(requireNotNull(project.id))
        val before = memberRows(project, userId).firstOrNull()?.role?.id
        assignRole(userId, project, roles.findById(roleId).orElse(null))
        if (before != roleId) {
            val target = users.findById(userId).orElse(null)
            audit.record(
                (if (target != null) dev.yona.domain.audit.auditProjectMember("project.member_role_changed", project, target, mapOf("from" to roleName(before), "to" to roleName(roleId)))
                else dev.yona.domain.audit.auditProject("project.member_role_changed", project, mapOf("userId" to userId, "from" to roleName(before), "to" to roleName(roleId))))
            )
        }
    }

    /**
     * 사용자의 역할을 [role]로 정한다. 구성원이 아니면 새로 만들고, 옛 데이터에 겹친 행이 있으면 하나만 남긴다. 프로젝트를 만들거나 이전하는 일의 일부로 부르며
     * 감사 기록은 부르는 쪽이 남긴다.
     *
     * @param onlyIf 정하면 지금 이 역할의 행이 있을 때만 바꾼다
     */
    fun assignRole(project: Project, userId: Long, role: RoleType, onlyIf: RoleType? = null) {
        projects.lockById(requireNotNull(project.id))
        if (onlyIf != null && memberRows(project, userId).none { it.role?.id == onlyIf.id }) return
        assignRole(userId, project, roles.getReferenceById(role.id))
    }

    private fun roleName(id: Long?): String? = id?.let { value -> RoleType.entries.firstOrNull { it.id == value }?.name ?: value.toString() }

    /** 구성원에서 뺀다. 사이트 관리자 행을 뺀 그 사용자의 행을 모두 지운다. 구성원이 아니면 아무것도 하지 않는다 (v1.6 `ProjectUser.delete`). */
    fun removeMember(project: Project, userId: Long) {
        projects.lockById(requireNotNull(project.id))
        val rows = memberRows(project, userId)
        if (rows.isEmpty()) return
        projectUsers.deleteAll(rows)
        val removed = users.findById(userId).orElse(null)
        audit.record(
            if (removed != null) dev.yona.domain.audit.auditProjectMember("project.member_removed", project, removed, mapOf("role" to roleName(rows.first().role?.id)))
            else dev.yona.domain.audit.auditProject("project.member_removed", project, mapOf("userId" to userId))
        )
    }

    /** 사이트 관리자 행을 뺀 사용자의 구성원 행이다. 유일 제약이 없는 옛 데이터에는 여럿일 수 있다. */
    private fun memberRows(project: Project, userId: Long): List<ProjectUser> =
        projectUsers.findAllForUpdate(userId, requireNotNull(project.id)).filter { it.role?.id != RoleType.SITEMANAGER.id }

    private fun assignRole(userId: Long, project: Project, role: Role?) {
        val rows = memberRows(project, userId)
        val row = rows.firstOrNull() ?: ProjectUser(user = users.getReferenceById(userId), project = project)
        row.role = role
        projectUsers.save(row)
        projectUsers.deleteAll(rows.drop(1))
    }
}
