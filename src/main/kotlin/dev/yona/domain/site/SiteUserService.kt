package dev.yona.domain.site

import dev.yona.util.LegacyText
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/** 한 쪽 분량의 사용자 목록이다. [pageIndex]는 0부터이다. */
data class UserPage(val items: List<User>, val pageIndex: Int, val totalPageCount: Int)

/**
 * 사이트 관리의 사용자 관리이다. v1.6 `User.findUsers`, `User.changeState`, `Project.isOnlyManager`와
 * `SiteApp`의 사용자 관련 액션(`app/controllers/SiteApp.java:131-205, 238-275`)이 쓰던 조회와 변경에 해당한다.
 */
@Service
@Transactional
class SiteUserService(
    private val entityManager: EntityManager,
    private val users: UserRepository,
    private val siteAdmins: SiteAdminRepository,
    private val audit: dev.yona.domain.audit.AuditRecorder,
    private val organizations: dev.yona.domain.project.OrganizationRepository,
    private val membership: dev.yona.access.MembershipReader
) {

    /**
     * 사용자를 가입 최근 순으로 한 쪽(30명) 찾는다. 기본 관리자(번호 1)와 익명 사용자는 항상 뺀다.
     *
     * [state]가 `GUEST`이면 게스트 표시가 있는 사용자(상태는 가리지 않음), `SITE_ADMIN`이면 사이트 관리자로 등록된 사용자, 그 밖에는 그 상태이다.
     * [query]가 비어 있지 않으면 로그인 ID, 이름, 영문 이름, 이메일 중 하나에 대소문자 구분 없이 포함된 사용자만 찾는다.
     */
    @Transactional(readOnly = true)
    fun findUsers(pageIndex: Int, query: String?, state: UserState): UserPage {
        val clauses = mutableListOf("u.id <> :defaultAdmin", "u.loginId <> :anonymous")
        val params = linkedMapOf<String, Any?>("defaultAdmin" to DEFAULT_ADMIN_ID, "anonymous" to ANONYMOUS_LOGIN_ID)
        when (state) {
            UserState.GUEST -> clauses += "u.isGuest = true"
            // v1.6은 사이트 관리자 행의 번호가 1인 것을 뺐다. 기본 관리자의 행이 1번이 아닌 데이터에서 어긋나므로 사용자 번호로 뺀다(R-52-6).
            UserState.SITE_ADMIN -> clauses += listOf("u.id in (select sa.admin.id from SiteAdmin sa)", "(u.state is null or u.state <> :deleted)").also { params["deleted"] = UserState.DELETED }
            else -> { clauses += "u.state = :state"; params["state"] = state }
        }
        if ((query != null && LegacyText.isNotBlank(query))) {
            clauses += listOf("loginId", "name", "englishName", "email").joinToString(" or ", "(", ")") { "lower(u.$it) like :query escape '\\'" }
            params["query"] = dev.yona.util.LikeEscape.contains(query)
        }
        val where = clauses.joinToString(" and ")
        fun <T> typed(jpql: String, type: Class<T>) = entityManager.createQuery(jpql, type).also { q -> params.forEach { (k, v) -> if (Regex(":$k\\b").containsMatchIn(jpql)) q.setParameter(k, v) } }
        val total = typed("select count(u) from User u where $where", java.lang.Long::class.java).singleResult.toLong()
        val items = typed("select u from User u where $where order by u.createdDate desc, u.id desc", User::class.java)
            .setFirstResult(dev.yona.util.PageOffsets.of(pageIndex, PAGE_SIZE)).setMaxResults(PAGE_SIZE).resultList
        return UserPage(items, pageIndex, Math.ceil(total.toDouble() / PAGE_SIZE).toInt())
    }

    /** 사용자가 사이트 관리자인지 확인한다 (v1.6 `User.isSiteManager`). */
    @Transactional(readOnly = true)
    fun isSiteManager(user: User?): Boolean = user?.id?.let { siteAdmins.existsByAdminId(it) } ?: false

    /** [userIds] 가운데 사이트 관리자의 번호이다. 목록 화면이 줄마다 묻지 않게 한다. */
    @Transactional(readOnly = true)
    fun siteManagerIds(userIds: Collection<Long>): Set<Long> = userIds.distinct().chunked(1000).flatMap { siteAdmins.findAdminIds(it) }.toSet()

    /** 사이트 관리자로 등록된 사용자 수이다. 기본 관리자와 삭제된 사용자는 뺀다. 목록의 사이트 관리자 탭 배지에 쓴다. */
    @Transactional(readOnly = true)
    fun siteAdminBadgeCount(): Long = siteAdmins.countOthers(DEFAULT_ADMIN_ID, listOf(UserState.DELETED))

    /**
     * 사이트 관리자가 삭제하거나 잠그면 안 되는 계정인지 판단한다. 요청한 관리자 자신과 기본 `admin`이다. 둘 다 사라지면 사이트를 관리할 수 없게 될 수 있다(site-F4).
     *
     * @param actor 요청한 사용자
     * @param targetId 삭제하거나 잠글 사용자 번호
     */
    fun isProtectedFromLoss(actor: User?, targetId: Long?): Boolean = targetId != null && (targetId == actor?.id || targetId == DEFAULT_ADMIN_ID)

    /** 사용자가 어느 프로젝트의 유일한 매니저인지 확인한다 (v1.6 `Project.isOnlyManager`). */
    @Transactional(readOnly = true)
    fun isOnlyManager(userId: Long): Boolean = entityManager.createQuery(
        "select count(pu) from ProjectUser pu where pu.user.id = :user and pu.role.id = :manager and not exists " +
            "(select 1 from ProjectUser other where other.project.id = pu.project.id and other.role.id = :manager and other.user.id <> :user)",
        java.lang.Long::class.java
    ).setParameter("user", userId).setParameter("manager", RoleType.MANAGER.id).singleResult > 0

    /** 사용자가 어느 조직의 유일한 관리자인지 확인한다. 삭제하면 조직에 관리자가 없어져 남은 구성원이 구성원과 설정을 관리할 수 없다. */
    @Transactional(readOnly = true)
    fun isOnlyOrganizationAdmin(userId: Long): Boolean = entityManager.createQuery(
        "select count(ou) from OrganizationUser ou where ou.user.id = :user and ou.role.id = :admin and not exists " +
            "(select 1 from OrganizationUser other where other.organization.id = ou.organization.id and other.role.id = :admin and other.user.id <> :user)",
        java.lang.Long::class.java
    ).setParameter("user", userId).setParameter("admin", RoleType.ORG_ADMIN.id).singleResult > 0

    /**
     * 사용자를 삭제한 것으로 처리한다. 프로젝트 구성원에서 모두 빼고 상태를 [UserState.DELETED]로 바꾼다.
     * 사용자 행은 남기고 이름 앞에 `[DELETED]`를 붙이며 이메일과 비밀번호를 지운다. 이미 삭제된 사용자이면 아무것도 하지 않는다.
     */
    fun deleteUser(user: User) {
        if (user.state == UserState.DELETED) return
        // 지우면 이름과 이메일이 지워지므로 로그인 ID와 이전 상태만 남긴다(개인정보는 기록에 남기지 않는다)
        audit.record(dev.yona.domain.audit.auditUser("site.user_deleted", user, mapOf("previousState" to user.state?.name)))
        // 속한 조직의 팀에 넣는 요청과 차례를 맞춘다. 그러지 않으면 정리한 뒤에 팀에 들어가 삭제한 계정이 남는다(I-125). 서로 기다리지 않도록 번호 순서로 잠근다
        membership.organizationIdsOf(requireNotNull(user.id)).sorted().forEach { organizations.lockById(it) }
        entityManager.createQuery("delete from ProjectUser pu where pu.user.id = :user").setParameter("user", user.id).executeUpdate()
        // v1.6은 프로젝트 구성원 행만 지워 삭제된 계정이 조직 구성원 목록과 수, 즐겨찾기, 구독, 이슈 공유에 남았다. 함께 지운다(R-52-5)
        for (table in listOf("organization_user", "user_enrolled_organization", "favorite_project", "favorite_issue", "favorite_organization", "watch", "issue_sharer")) {
            entityManager.createNativeQuery("delete from $table where user_id = :id").setParameter("id", user.id).executeUpdate()
        }
        applyState(user, UserState.DELETED)
    }

    /**
     * 사용자의 상태를 바꾼다 (v1.6 `User.changeState`). 삭제로 바꾸면 이름, 이메일, 비밀번호, 가입 신청, 알림 수신 기록, 담당 이슈를 정리한다.
     */
    fun changeState(user: User, state: UserState) {
        val previous = user.state
        applyState(user, state)
        if (previous != state) audit.record(dev.yona.domain.audit.auditUser("site.user_state_changed", user, mapOf("from" to previous?.name, "to" to state.name)))
    }

    private fun applyState(user: User, state: UserState) {
        user.state = state
        user.lastStateModifiedDate = Date()
        // 관리자가 정한 상태를 가입 때 받은 인증 링크가 다시 바꾸지 못하게 한다
        entityManager.createQuery("delete from UserVerification v where v.user.id = :id").setParameter("id", user.id).executeUpdate()
        if (state == UserState.DELETED) {
            val id = requireNotNull(user.id)
            user.name = "[DELETED]" + user.name
            user.password = ""
            user.passwordSalt = ""
            user.email = "deleted-${user.loginId}@noreply.yona.io"
            user.rememberMe = false
            user.enrolledProjects.clear()
            entityManager.createNativeQuery("delete from notification_event_n4user where n4user_id = :id").setParameter("id", id).executeUpdate()
            entityManager.createQuery("update Issue i set i.assignee = null where i.assignee.id in (select a.id from Assignee a where a.user.id = :id)")
                .setParameter("id", id).executeUpdate()
            entityManager.createQuery("delete from Assignee a where a.user.id = :id").setParameter("id", id).executeUpdate()
            // 추가 항목(X-14): 풀 리퀘스트 담당자에서도 뺀다
            entityManager.createNativeQuery("delete from pull_request_assignee where user_id = :id").setParameter("id", id).executeUpdate()
            // 추가 항목(X-27): 대기 중인 리뷰 요청에서도 뺀다
            entityManager.createNativeQuery("delete from pull_request_review_request where user_id = :id").setParameter("id", id).executeUpdate()
            // 추가 항목(X-5): 삭제 처리한 사용자의 API 토큰은 모두 지운다
            entityManager.createNativeQuery("delete from api_token_scope where api_token_id in (select id from api_token where user_id = :id)").setParameter("id", id).executeUpdate()
            entityManager.createNativeQuery("delete from api_token where user_id = :id").setParameter("id", id).executeUpdate()
            // 추가 항목(X-4): GPG 키도 지운다. 하위 키 행이 주 키 행을 가리키므로 하위 키부터 지운다
            entityManager.createNativeQuery("delete from gpg_key where user_id = :id and parent_id is not null").setParameter("id", id).executeUpdate()
            entityManager.createNativeQuery("delete from gpg_key where user_id = :id").setParameter("id", id).executeUpdate()
            // 추가 항목(X-1): 사용자가 만든 OAuth 앱과 그 앱의 인가와 승인, 사용자가 승인한 인가와 승인도 지운다
            for (table in listOf("oauth_authorization", "oauth_consent")) {
                entityManager.createNativeQuery("delete from $table where user_id = :id or client_row_id in (select id from oauth_client where owner_type = 'USER' and owner_id = :id)").setParameter("id", id).executeUpdate()
            }
            entityManager.createNativeQuery("delete from oauth_client where owner_type = 'USER' and owner_id = :id").setParameter("id", id).executeUpdate()
            // 추가 항목(X-8): 사용자가 잠근 LFS 파일 잠금도 지운다
            entityManager.createNativeQuery("delete from lfs_lock where owner_user_id = :id").setParameter("id", id).executeUpdate()
            // 추가 항목(X-2): 2단계 인증 데이터도 지운다
            for (table in listOf("two_factor_backup_code", "known_device", "two_factor_credential")) entityManager.createNativeQuery("delete from $table where user_id = :id").setParameter("id", id).executeUpdate()
            // 추가 항목(X-16): SSO와 LDAP의 연결을 지운다. 행이 남으면 같은 신원으로 다시 로그인할 때 삭제된 계정을 찾아 거절되고 이메일과 이름도 남는다. 사용자 행은 남으므로 연쇄 삭제되지 않는다
            entityManager.createNativeQuery("delete from linked_account where user_credential_id in (select id from user_credential where user_id = :id)").setParameter("id", id).executeUpdate()
            entityManager.createNativeQuery("delete from user_credential where user_id = :id").setParameter("id", id).executeUpdate()
            // 보조 이메일을 지운다. v1.6은 대표 이메일만 가짜 주소로 바꿔, 확인된 보조 이메일로 삭제된 사용자를 찾을 수 있었다
            entityManager.createQuery("delete from Email e where e.user.id = :id").setParameter("id", id).executeUpdate()
            // 사이트 관리자 등록을 지운다. 남으면 관리자 목록과 마지막 관리자 판정에 삭제된 계정이 들어간다
            entityManager.createQuery("delete from SiteAdmin sa where sa.admin.id = :id").setParameter("id", id).executeUpdate()
            // 추가 항목(X-44): 모든 팀에서 뺀다
            entityManager.createNativeQuery("delete from team_user where user_id = :id").setParameter("id", id).executeUpdate()
            // 추가 항목(X-3): SSH 키도 지운다
            entityManager.createNativeQuery("delete from ssh_key where user_id = :id").setParameter("id", id).executeUpdate()
        }
        users.save(user)
    }

    /** 게스트 여부를 뒤집는다 (v1.6 `SiteApp.toggleGuestMode`). */
    fun toggleGuest(user: User) {
        user.isGuest = user.isGuest != true
        users.save(user)
        audit.record(dev.yona.domain.audit.auditUser("site.guest_mode_changed", user, mapOf("guest" to (user.isGuest == true))))
    }

    /**
     * [actor]가 [target]의 사이트 관리자 권한을 해제해도 되는지 확인한다. 자기 자신, 기본 `admin`, 활성 상태인 마지막 사이트 관리자는 해제할 수 없다.
     * v1.6은 보호가 없어 모든 관리자의 권한을 거두면 관리 기능에 들어갈 사람이 없어질 수 있었다(R-52-2). 삭제 쪽(`isOnlyManager`)에는 보호가 있었다.
     */
    @Transactional(readOnly = true)
    fun mayRevokeSiteAdmin(actor: User?, target: User): Boolean =
        target.id != actor?.id && target.id != DEFAULT_ADMIN_ID && siteAdmins.countOthers(requireNotNull(target.id), listOf(UserState.DELETED, UserState.LOCKED)) > 0

    /** 사이트 관리자이면 권한을 거두고 아니면 부여한다 (v1.6 `SiteApp.toggleSiteAdminRole`). */
    fun toggleSiteAdmin(user: User) {
        val id = requireNotNull(user.id)
        siteAdmins.findAll().filter { it.admin?.id == id }.let { rows ->
            if (rows.isNotEmpty()) siteAdmins.deleteAll(rows) else siteAdmins.save(SiteAdmin(admin = user))
            audit.record(dev.yona.domain.audit.auditUser(if (rows.isNotEmpty()) "site.admin_revoked" else "site.admin_granted", user))
        }
    }

    companion object {
        /** 한 쪽의 사용자 수이다 (v1.6 `User.USER_COUNT_PER_PAGE`). */
        const val PAGE_SIZE = 30

        /** 기본 관리자의 사용자 번호이다 (v1.6 `User.SITE_MANAGER_ID`). */
        const val DEFAULT_ADMIN_ID = 1L

        /** 익명 사용자의 로그인 ID이다. v1.6 `User.anonymous`는 `NullUser`이고 로그인 ID가 빈 문자열이라 목록에서 빼는 것은 그런 행뿐이다. 로그인 ID `anonymous`인 실제 사용자는 나온다. */
        const val ANONYMOUS_LOGIN_ID = ""
    }
}
