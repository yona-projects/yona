package dev.yona.domain.project

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.RequestState
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.misc.AttachmentService
import dev.yona.domain.misc.FavoriteOrganizationRepository
import dev.yona.domain.misc.FavoriteProjectRepository
import dev.yona.domain.notification.OrganizationMemberRequestEvent
import dev.yona.domain.user.Role
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.io.InputStream

/**
 * 조직 설정과 구성원 관리, 삭제이다. v1.6 `OrganizationApp`의 `addMember`, `editMember`, `deleteMember`, `leave`,
 * `updateOrganizationInfo`, `deleteOrganization`과 `Organization.updateWith`, `cleanEnrolledUsers`에 해당한다.
 *
 * 거부 이유는 사용자에게 보여 줄 메시지 키(`String`)로 돌려주고, 성공이면 `null`이다. v1.6가 정하는 검사 순서를 그대로 따른다.
 */
@Service
@Transactional
class OrganizationManagementService(
    private val teams: dev.yona.domain.team.TeamCleanup,
    private val nameLocks: ProjectNameLocks,
    private val organizations: OrganizationRepository,
    private val organizationUsers: OrganizationUserRepository,
    private val projects: ProjectRepository,
    private val users: UserRepository,
    private val roles: RoleRepository,
    private val accessControl: AccessControl,
    private val attachments: AttachmentService,
    private val favoriteOrganizations: FavoriteOrganizationRepository,
    private val favoriteProjects: FavoriteProjectRepository,
    private val repositories: RepositoryService,
    private val events: ApplicationEventPublisher,
    private val audit: dev.yona.domain.audit.AuditRecorder,
    private val oauthApps: dev.yona.domain.oauth2server.OAuthClientService,
    private val notifications: dev.yona.domain.notification.NotificationEvents
) {

    @PersistenceContext
    private lateinit var em: EntityManager

    /** 조직 구성원으로 고를 수 있는 역할이다(조직 관리자, 조직 멤버) (v1.6 `Role.findOrganizationRoles`). */
    @Transactional(readOnly = true)
    fun organizationRoles(): List<Role> = roles.findAllById(listOf(RoleType.ORG_ADMIN.id, RoleType.ORG_MEMBER.id)).sortedBy { it.id }

    /** 조직 구성원 행이다. 입력 순서(번호 순)이다. */
    @Transactional(readOnly = true)
    fun members(organization: Organization): List<OrganizationUser> = organizationUsers.findMembers(requireNotNull(organization.id))

    /** 조직의 가입 신청자이다. */
    @Transactional(readOnly = true)
    fun enrolledUsers(organization: Organization): List<User> = users.findEnrolledUsersOfOrganization(requireNotNull(organization.id))

    // --- 구성원 추가 ---

    /**
     * [loginId]의 사용자를 일반 구성원으로 추가한다. 검사 순서: 사용자 없음, 게스트 사용자, 조직 없음, 권한(조직 관리자), 이미 구성원.
     * 추가하면 이미 구성원인 가입 신청자의 신청을 정리하고 승인 이벤트를 알린다.
     *
     * @return 거부 이유의 메시지 키. 성공이면 `null`
     */
    fun addMember(organization: Organization?, actor: User?, loginId: String?): String? {
        val target = loginId?.let { users.findByLoginId(it) } ?: return "organization.member.unknownUser"
        if (target.isGuest == true) return "error.forbidden.to.guest.user"
        if (organization == null) return "organization.member.unknownOrganization"
        if (!accessControl.isAllowed(actor, organization.asResource(), Operation.UPDATE)) return "organization.member.needManagerRole"
        val orgId = requireNotNull(organization.id)
        // 행에 유일 제약이 없으므로 조직을 잠그고 확인한다. 추가 단추를 두 번 누르면 행이 둘 생겼다
        organizations.lockById(orgId)
        if (organizationUsers.findByUserForUpdate(orgId, requireNotNull(target.id)).isNotEmpty()) return "organization.member.alreadyMember"

        organizationUsers.save(OrganizationUser(user = target, organization = organizations.getReferenceById(orgId), role = roles.getReferenceById(RoleType.ORG_MEMBER.id)))
        cleanEnrolledUsers(organization, actor)
        events.publishEvent(OrganizationMemberRequestEvent(organization, target, RequestState.ACCEPT, actor))
        audit.record(orgMemberEvent("org.member_added", organization, target, mapOf("role" to RoleType.ORG_MEMBER.name)))
        return null
    }

    /** 이미 구성원인데 가입 신청이 남은 사용자의 신청을 정리하고 승인 이벤트를 알린다 (v1.6 `Organization.cleanEnrolledUsers`). */
    fun cleanEnrolledUsers(organization: Organization, actor: User?) {
        val orgId = requireNotNull(organization.id)
        val memberIds = organizationUsers.findMembers(orgId).mapNotNull { it.user?.id }.toSet()
        users.findEnrolledUsersOfOrganization(orgId).filter { it.id in memberIds }.forEach { user ->
            user.enrolledOrganizations.removeIf { it.id == orgId }
            users.save(user)
            events.publishEvent(OrganizationMemberRequestEvent(organization, user, RequestState.ACCEPT, actor))
        }
    }

    // --- 역할 변경, 삭제, 탈퇴 ---

    /**
     * 구성원의 역할을 바꾼다. 검사 순서: 역할 번호, 구성원 여부, 권한, 마지막 관리자.
     * 조직 역할(조직 관리자, 조직 멤버)이 아니면 알 수 없는 역할이다. v1.6은 역할의 종류를 가리지 않아, 마지막 관리자를 프로젝트 관리자 같은 역할로 바꾸면 조직을 관리할 사람이
     * 없어지고 그 사용자는 어느 목록에도 보이지 않았다. 없는 번호는 아무것도 바꾸지 않고 성공으로 답했다(R-120).
     *
     * @return 거부 이유의 메시지 키. 성공이면 `null`
     */
    fun editMember(organization: Organization, actor: User?, userId: Long, roleIdParam: String?): String? {
        val roleId = roleIdParam?.toLongOrNull()?.takeIf { it == RoleType.ORG_ADMIN.id || it == RoleType.ORG_MEMBER.id } ?: return "organization.member.unknownRole"
        val orgId = requireNotNull(organization.id)
        if (!organizationUsers.existsByOrganizationIdAndUserId(orgId, userId)) return "organization.member.isNotAMember"
        if (!accessControl.isAllowed(actor, organization.asResource(), Operation.UPDATE)) return "organization.member.needManagerRole"
        organizations.lockById(orgId)
        if (roleId != RoleType.ORG_ADMIN.id && isLastAdmin(orgId, userId)) return "organization.member.atLeastOneAdmin"
        val rows = organizationUsers.findByUserForUpdate(orgId, userId)
        val row = rows.firstOrNull() ?: return "organization.member.isNotAMember"
        val before = row.role?.id
        row.role = roles.getReferenceById(roleId)
        organizationUsers.save(row)
        organizationUsers.deleteAll(rows.drop(1))
        if (before != roleId) {
            audit.record(orgMemberEvent("org.member_role_changed", organization, users.getReferenceById(userId), mapOf("from" to orgRoleName(before), "to" to orgRoleName(roleId))))
        }
        return null
    }

    /**
     * 구성원을 내보낸다(본인 탈퇴 포함). 검사 순서: 구성원 여부, 권한(본인이면 통과), 마지막 관리자.
     *
     * @return 거부 이유의 메시지 키. 성공이면 `null`
     */
    fun removeMember(organization: Organization, actor: User?, userId: Long): String? {
        val orgId = requireNotNull(organization.id)
        if (!organizationUsers.existsByOrganizationIdAndUserId(orgId, userId)) return "organization.member.isNotAMember"
        if (!accessControl.isAllowed(actor, organization.asResource(), Operation.UPDATE) && actor?.id != userId) {
            return "organization.member.needManagerRole"
        }
        val removed = removeRows(orgId, userId) ?: return "organization.member.atLeastOneAdmin"
        if (removed.isNotEmpty()) {
            audit.record(orgMemberEvent("org.member_removed", organization, users.getReferenceById(userId), mapOf("role" to orgRoleName(removed.first().role?.id), "self" to (actor?.id == userId))))
        }
        return null
    }

    /** 조직을 잠그고 사용자의 구성원 행을 모두 지운 뒤 지운 행을 돌려준다. 마지막 관리자이면 지우지 않고 `null`이다. 감사 기록은 부르는 쪽이 남긴다. */
    private fun removeRows(orgId: Long, userId: Long): List<OrganizationUser>? {
        organizations.lockById(orgId)
        if (isLastAdmin(orgId, userId)) return null
        return organizationUsers.findByUserForUpdate(orgId, userId).also { organizationUsers.deleteAll(it); teams.leftOrganization(orgId, userId) }
    }

    /**
     * 본인이 조직에서 나간다. 조직 관리자이고 관리자가 한 명뿐이면 마지막 관리자가 빠지지 않도록 거부한다.
     * v1.6 `validateForLeave`는 조건이 거꾸로(`!isAllowed`)여서 일반 구성원이 관리자 한 명일 때 나가지 못하고 마지막 관리자는 나갈 수 있었다(C157).
     * 막는 기준은 본인이 조직 관리자 역할인 것이다. `isAllowed`는 사이트 관리자를 항상 허용해 일반 구성원인 사이트 관리자까지 막았다(v1.6은 탈퇴가 되었다).
     *
     * @return 거부 이유의 메시지 키. 성공이면 `null`
     */
    fun leave(organization: Organization, actor: User): String? {
        val removed = removeRows(requireNotNull(organization.id), requireNotNull(actor.id)) ?: return "organization.member.atLeastOneAdmin"
        if (removed.isNotEmpty()) audit.record(orgMemberEvent("org.member_removed", organization, actor, mapOf("role" to orgRoleName(removed.first().role?.id), "self" to true)))
        return null
    }

    // --- 설정 ---

    /**
     * 이름을 바꿀 수 없는 이유이다. 자기 조직의 이름과 대소문자만 다르면(같은 이름 포함) 중복이 아니다. 사용자 로그인 ID나 다른 조직과 겹치면 중복이다.
     * v1.6은 바뀐 이름인지는 대소문자를 구별하고 중복은 무시해, 대소문자만 바꾸면 자기 자신과 겹친다며 거부했다(R-19-2).
     */
    @Transactional(readOnly = true)
    fun isDuplicateName(organization: Organization, newName: String): Boolean {
        if (organization.name.equals(newName, ignoreCase = true)) return false
        return users.existsByLoginIdIgnoreCase(newName) || organizations.existsByNameIgnoreCase(newName)
    }

    /**
     * 이름과 설명을 저장한다. 이름이 바뀌면 조직의 모든 프로젝트 소유자를 바꾸고 Git 저장소 디렉터리도 옮긴다.
     * 로고를 올렸으면 이전 로고를 지우고 새로 저장한다. 즐겨찾기한 조직의 이름도 바꾼다.
     *
     * @throws ProjectChangedException 이름을 바꾸려는데 그 사이 다른 요청이 조직의 이름이나 조직의 프로젝트를 바꿨을 때, 또는 다른 작업이 끝나지 않아 시작하지 못했을 때
     */
    fun update(organization: Organization, name: String, descr: String?, logoName: String?, logo: (() -> InputStream)?, uploader: String?) {
        val orgId = requireNotNull(organization.id)
        // 로고의 행을 바꾸기 전에 잠그고 확인한다
        val owned = if (organization.name != name) nameLocks.holdOrganization(organization, name) else emptyList()
        // 팀에 권한을 주는 요청처럼 프로젝트, 조직의 순서로 잠근다. 순서가 다르면 서로 기다리다 하나가 실패한다(I-366)
        owned.mapNotNull { it.id }.sorted().forEach { projects.lockById(it) }
        organizations.lockById(orgId)
        if (logoName != null && logo != null) {
            attachments.deleteAll(ResourceType.ORGANIZATION, orgId)
            attachments.store(logo(), logoName, ResourceType.ORGANIZATION, orgId, uploader)
        }

        owned.forEach { project ->
            if (name != project.owner && !repositories.moveRepository(project, name, requireNotNull(project.name))) {
                throw IllegalStateException("fail repository move to $name/${project.name}")
            }
            project.owner = name
            projects.save(project)
            favoriteProjects.relocate(project)
        }
        val before = mapOf("name" to organization.name, "descr" to organization.descr)
        organization.name = name
        organization.descr = descr
        organizations.save(organization)
        val changes = linkedMapOf<String, Any?>().apply {
            putAll(dev.yona.domain.audit.AuditDetails.diff(before, mapOf("name" to name, "descr" to descr)))
            if (logoName != null && logo != null) put("logoChanged", true)
        }
        if (changes.isNotEmpty()) audit.record(dev.yona.domain.audit.auditOrganization("org.settings_changed", organization, changes))

        favoriteOrganizations.findByOrganizationId(orgId).forEach {
            it.organizationName = name
            favoriteOrganizations.save(it)
        }
    }

    // --- 삭제 ---

    /** 삭제 불가 이유이다. */
    enum class DeleteDenied(val messageKey: String) {
        NOT_ALLOWED("organization.member.needManagerRole"),
        HAS_PROJECTS("organization.delete.impossible.project.exist")
    }

    /** 조직을 지울 수 있는지 확인한다. 권한이 없거나 프로젝트가 남아 있으면 이유를 돌려준다. */
    @Transactional(readOnly = true)
    fun checkDeletable(organization: Organization, actor: User?): DeleteDenied? {
        if (!accessControl.isAllowed(actor, organization.asResource(), Operation.DELETE)) return DeleteDenied.NOT_ALLOWED
        if (projects.findByOrganizationId(requireNotNull(organization.id)).isNotEmpty()) return DeleteDenied.HAS_PROJECTS
        return null
    }

    /** 조직과 구성원 행, 가입 신청, 로고(쓰는 곳이 없으면 원본 파일도), 조직에 걸린 알림을 지운다. 즐겨찾기는 외래 키 규칙(`CASCADE`)으로 지워진다. */
    fun delete(organization: Organization) {
        val orgId = requireNotNull(organization.id)
        // 팀을 만들거나 바꾸는 요청과 차례를 맞춘다. 그러지 않으면 정리한 뒤에 생긴 팀이 조직을 가리켜 삭제가 실패한다(I-125)
        organizations.lockById(orgId)
        audit.record(dev.yona.domain.audit.auditOrganization("org.deleted", organization))
        attachments.deleteAll(dev.yona.domain.enumeration.ResourceType.ORGANIZATION, orgId)
        notifications.deleteBy(dev.yona.domain.enumeration.ResourceType.ORGANIZATION, orgId.toString())
        // 추가 항목(X-39, D-78): 조직이 소유한 OAuth 앱과 그 앱의 인가와 승인도 지운다(토큰이 주인 없이 남지 않게 한다)
        oauthApps.deleteOwnedBy(dev.yona.domain.oauth2server.ClientOwner.of(organization))
        em.createNativeQuery("delete from organization_oauth_approval where organization_id = :id").setParameter("id", orgId).executeUpdate()
        em.createNativeQuery("delete from organization_oauth_policy where organization_id = :id").setParameter("id", orgId).executeUpdate()
        teams.organizationDeleted(orgId)
        em.createNativeQuery("delete from user_enrolled_organization where organization_id = :id").setParameter("id", orgId).executeUpdate()
        em.createNativeQuery("delete from favorite_organization where organization_id = :id").setParameter("id", orgId).executeUpdate()
        em.createNativeQuery("delete from organization_user where organization_id = :id").setParameter("id", orgId).executeUpdate()
        em.createNativeQuery("delete from organization where id = :id").setParameter("id", orgId).executeUpdate()
        em.flush()
        em.clear()
    }

    private fun orgMemberEvent(action: String, organization: Organization, user: User, details: Map<String, Any?>) =
        dev.yona.domain.audit.auditOrganization(action, organization, details).copy(targetType = "user", targetId = user.id?.toString(), targetLabel = user.loginId)

    private fun orgRoleName(id: Long?): String? = id?.let { value -> RoleType.entries.firstOrNull { it.id == value }?.name ?: value.toString() }

    /** [userId]가 조직의 하나뿐인 관리자이면 `true`이다. 조직을 잠근 뒤에 불러야 동시에 나가는 다른 관리자를 놓치지 않는다. */
    private fun isLastAdmin(orgId: Long, userId: Long): Boolean =
        organizationUsers.findByRoleForUpdate(orgId, RoleType.ORG_ADMIN.id).mapNotNull { it.user?.id }.distinct() == listOf(userId)
}
