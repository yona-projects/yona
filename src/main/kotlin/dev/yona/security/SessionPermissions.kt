package dev.yona.security

import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationUserRepository
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.team.TeamAccess
import dev.yona.domain.team.TeamPermission
import dev.yona.domain.user.SiteAdminRepository
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.context.request.RequestAttributes
import org.springframework.web.context.request.RequestContextHolder

/**
 * 사이트 관리자, 프로젝트 매니저, 조직 역할 판정의 단일 진입점이다. v1.6 `User.isSiteManager`, `isManagerOf(Project)`,
 * `isMemberOf(Organization, RoleType)`, `isAdminOf`에 해당한다.
 *
 * v1.6은 이 세 판정을 세션 사용자 객체에 처음 계산한 값으로 기억해 승격이나 해임이 로그인 동안 반영되지 않았다(R-106). 지금은 요청 하나 안에서만
 * 기억하므로 현재 요청의 **세션 사용자**에 대한 반복 질문은 DB를 한 번만 보고, 다음 요청에는 바뀐 권한이 바로 반영된다.
 *
 * 다음은 기억하지 않고 매번 DB에서 조회한다. v1.6도 새로 읽은 인스턴스나 정적 메서드를 쓰는 경우이다.
 * - API 토큰 헤더로 식별한 사용자: 요청마다 DB에서 새로 읽는다(`User.findUserIfTokenExist`).
 * - 현재 요청의 사용자가 아닌 다른 사용자에 대한 질문
 * - 요청 밖(예약 작업 등)에서의 질문
 * - 프로젝트 멤버 여부([projectMember]): v1.6 `User.isMemberOf(Project)`는 기억하지 않는다.
 *
 * 팀으로 얻은 권한(X-44, `decisions.md` D-84)도 여기서 더한다. 읽기는 프로젝트를 보고 의견을 쓰기만 하고([projectReader]), 쓰기는 구성원, 관리는 매니저와 같다. 구성원, 읽기, 코드의 판정은 등록된 구성원이면 팀을 묻지 않고, 관리의 판정은 등록된 매니저가 아니면 팀도 묻는다.
 */
@Component
class SessionPermissions(
    private val siteAdmins: SiteAdminRepository,
    private val projectUsers: ProjectUserRepository,
    private val organizationUsers: OrganizationUserRepository,
    private val teams: TeamAccess
) {

    /** 사용자가 사이트 관리자이면 `true`이다. [userId]가 `null`이면 `false`이다. */
    fun siteManager(userId: Long?): Boolean {
        if (userId == null) return false
        val compute = { siteAdmins.existsByAdminId(userId) }
        return memoOf(userId)?.siteManager(compute) ?: compute()
    }

    /** 사용자가 프로젝트의 매니저이거나 관리 권한이 있는 팀에 있으면 `true`이다. */
    fun projectManager(userId: Long?, projectId: Long?): Boolean {
        if (userId == null || projectId == null) return false
        val compute = { projectManagerNow(userId, projectId) }
        return memoOf(userId)?.projectManager(projectId, compute) ?: compute()
    }

    /** 사용자가 프로젝트에 어떤 역할로든 속해 있거나 쓰기 이상의 권한이 있는 팀에 있으면 `true`이다. 등록은 v1.6처럼 기억하지 않고 매번 조회한다. */
    fun projectMember(userId: Long?, projectId: Long?): Boolean {
        if (userId == null || projectId == null) return false
        return registeredInProject(userId, projectId) || teams.of(userId, projectId).atLeast(TeamPermission.WRITE)
    }

    /** 사용자가 프로젝트에 속해 있거나 읽기 이상의 권한이 있는 팀에 있으면 `true`이다. */
    fun projectReader(userId: Long?, projectId: Long?): Boolean =
        registeredInProject(userId, projectId) || (userId != null && projectId != null && teams.of(userId, projectId).atLeast(TeamPermission.READ))

    /** [projectManager]와 같지만 기억한 값을 쓰지 않고 등록을 매번 조회한다 (v1.6 정적 `ProjectUser.isManager`). */
    fun projectManagerNow(userId: Long?, projectId: Long?): Boolean =
        userId != null && projectId != null &&
            (projectUsers.existsByUserIdAndProjectIdAndRoleId(userId, projectId, RoleType.MANAGER.id) || teams.of(userId, projectId).atLeast(TeamPermission.ADMIN))

    /**
     * 사용자가 프로젝트에 구성원으로 **등록되어** 있으면(역할 무관) `true`이다. 접근할 수 있는지를 묻는 [projectMember]와 다르다. 탈퇴와 가입 신청처럼 등록한 행을 다루는 곳에서 쓴다.
     */
    fun registeredInProject(userId: Long?, projectId: Long?): Boolean =
        userId != null && projectId != null && projectUsers.existsByUserIdAndProjectId(userId, projectId)

    /**
     * 사용자가 프로젝트에서 나갈 수 있으면 `true`이다. 소유자는 나갈 수 없고, 프로젝트를 만들 때 기본 관리자에게 주는 사이트 관리자 행은 탈퇴로 지우지 않는다(I-491).
     */
    fun canLeaveProject(userId: Long?, project: dev.yona.domain.project.Project, owner: Boolean): Boolean =
        userId != null && !owner && projectUsers.existsByUserIdAndProjectIdAndRoleIdNot(userId, requireNotNull(project.id), dev.yona.domain.enumeration.RoleType.SITEMANAGER.id)

    /**
     * 프로젝트가 코드를 구성원에게만 열어도 코드를 볼 수 있으면 `true`이다. 등록된 구성원과, 단계와 상관없이 그 프로젝트에 **직접 추가한** 팀의 사람이다. "조직의 모든 프로젝트"로만 권한을 받은
     * 팀은 관리 권한이어도 아니다. 프로젝트 관리자가 따로 닫은 것을 조직 전체 설정이 열지 않게 한다. 프로젝트를 읽을 수 있는지는 따로 확인해야 한다.
     */
    fun codeMember(userId: Long?, projectId: Long?): Boolean =
        registeredInProject(userId, projectId) || (userId != null && projectId != null && teams.of(userId, projectId).direct)

    /** 코드를 구성원에게만 연 프로젝트의 코드를 쓸 수 있으면 `true`이다. 등록된 사람과, 직접 추가한 팀에서 쓰기 이상의 권한을 받은 사람이다(`decisions.md` D-178). */
    fun codeWriter(userId: Long?, projectId: Long?): Boolean =
        registeredInProject(userId, projectId) || (userId != null && projectId != null && teams.of(userId, projectId).code.let { it != null && it >= TeamPermission.WRITE })

    /** 코드를 구성원에게만 연 프로젝트의 저장소를 관리할 수 있으면 `true`이다. 매니저로 등록된 사람과, 직접 추가한 팀에서 관리 권한을 받은 사람이다(`decisions.md` D-178). */
    fun codeManager(userId: Long?, projectId: Long?): Boolean =
        userId != null && projectId != null && (projectUsers.existsByUserIdAndProjectIdAndRoleId(userId, projectId, RoleType.MANAGER.id) || teams.of(userId, projectId).code == TeamPermission.ADMIN)

    /** 사용자가 조직에 어떤 역할로든 속해 있으면 `true`이다. 매번 조회한다 (v1.6 `OrganizationUser.exist`). */
    fun belongsToOrganization(userId: Long?, organizationId: Long?): Boolean =
        userId != null && organizationId != null && organizationUsers.existsByOrganizationIdAndUserId(organizationId, userId)

    /** 사용자가 관리자(`ORG_ADMIN`)인 조직이다. 관리자가 된 순서이다 (v1.6 `OrganizationUser.findByAdmin`). */
    fun administeredOrganizations(userId: Long?): List<Organization> =
        if (userId == null) emptyList() else organizationUsers.findByUserIdAndRoleId(userId, RoleType.ORG_ADMIN.id).sortedBy { it.id }.mapNotNull { it.organization }

    /** 사용자가 조직에서 [roleType] 역할을 가지고 있으면 `true`이다. */
    fun organizationRole(userId: Long?, organizationId: Long?, roleType: RoleType): Boolean {
        if (userId == null || organizationId == null) return false
        val compute = { organizationUsers.existsByOrganizationIdAndUserIdAndRoleId(organizationId, userId, roleType.id) }
        return memoOf(userId)?.orgMember(organizationId, roleType.name, compute) ?: compute()
    }

    /** 지금 요청에서 [userId]에 대해 기억한 판정을 잊는다. 행을 잠그고 기다린 뒤에 권한을 다시 확인할 때 쓴다. */
    fun forget(userId: Long?) {
        if (userId != null) RequestContextHolder.getRequestAttributes()?.removeAttribute(memoKey(userId), RequestAttributes.SCOPE_REQUEST)
    }

    /**
     * [userId]가 현재 요청의 세션 사용자일 때만 그 사용자의 기억을 돌려준다. API 토큰 사용자이거나 다른 사용자이거나 요청 밖이면 `null`이다.
     */
    private fun memoOf(userId: Long): SessionUserMemo? {
        val authentication = SecurityContextHolder.getContext().authentication as? YonaAuthentication ?: return null
        if (authentication.viaToken || authentication.principal.userId != userId) return null
        // 판정은 요청 하나 안에서만 기억한다. v1.6은 로그인 동안 기억해 승격과 해임이 반영되지 않았다(R-106)
        val attributes = RequestContextHolder.getRequestAttributes() ?: return null
        return attributes.getAttribute(memoKey(userId), RequestAttributes.SCOPE_REQUEST) as? SessionUserMemo
            ?: SessionUserMemo().also { attributes.setAttribute(memoKey(userId), it, RequestAttributes.SCOPE_REQUEST) }
    }

    private fun memoKey(userId: Long) = "dev.yona.security.requestMemo.$userId"
}
