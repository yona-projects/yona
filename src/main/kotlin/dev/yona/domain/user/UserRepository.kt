package dev.yona.domain.user

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

/**
 * 사용자 저장소이다. 조회 규칙은 v1.6 `User.findByLoginKey`와 같다.
 */
interface UserRepository : JpaRepository<User, Long> {

    /**
     * 로그인 ID로 조회한다. v1.6의 `ieq`처럼 대소문자를 구별하지 않는다. 대소문자만 다른 계정이 이미 여럿 있으면 정확히 같은 계정을, 없으면 가장 먼저 만든 계정을 돌려준다.
     */
    fun findByLoginIdIgnoreCase(loginId: String): User? =
        findAllByLoginIdIgnoreCaseOrderById(loginId).let { found -> found.firstOrNull { it.loginId == loginId } ?: found.firstOrNull() }

    /**
     * 여러 로그인 ID의 사용자를 한 번에 찾아, 로그인 ID로 사용자를 돌려주는 함수를 만든다. 찾는 규칙은 [findByLoginIdIgnoreCase]와 같다. 줄마다 작성자를 읽는 화면이 쓴다.
     */
    fun lookupByLoginIds(loginIds: Collection<String?>): (String?) -> User? {
        val found = loginIds.mapNotNull { it?.lowercase() }.distinct().chunked(IN_LIMIT).flatMap { findAllByLowerLoginIds(it) }.groupBy { it.loginId?.lowercase() }
        return { loginId -> loginId?.let { id -> found[id.lowercase()]?.let { same -> same.firstOrNull { it.loginId == id } ?: same.first() } } }
    }

    /** 소문자로 바꾼 로그인 ID가 [loginIds]에 있는 사용자를 만든 순서로 조회한다. */
    @Query("select u from User u where lower(u.loginId) in :loginIds order by u.id")
    fun findAllByLowerLoginIds(loginIds: Collection<String>): List<User>

    /** 대소문자를 구별하지 않고 로그인 ID가 같은 사용자를 만든 순서로 모두 조회한다. */
    fun findAllByLoginIdIgnoreCaseOrderById(loginId: String): List<User>

    /** 로그인 ID 여러 개를 한꺼번에 찾아 표로 돌려준다. 찾는 일은 [lookupByLoginIds]가 한다. 키는 받은 로그인 ID이고 없는 것은 담지 않는다. */
    fun findAllByLoginIdIgnoreCase(loginIds: Collection<String>): Map<String, User> =
        lookupByLoginIds(loginIds).let { find -> loginIds.distinct().mapNotNull { login -> find(login)?.let { login to it } }.toMap() }

    /** 사용자의 행을 쓰기 잠금으로 읽는다. 같은 사용자의 이메일을 바꾸는 요청을 하나씩 처리하는 데 쓴다. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    fun lockById(id: Long): User?

    /** 대소문자를 가리지 않고 [loginId]와 같은 로그인 ID를 등록된 표기로 돌려준다. 읽어 둔 엔티티가 아니라 데이터베이스의 값이다. */
    @Query("select u.loginId from User u where lower(u.loginId) = lower(:loginId)")
    fun findLoginIdsIgnoreCase(loginId: String): List<String>

    /** [currentState]의 결과이다. */
    data class CurrentState(val state: dev.yona.domain.enumeration.UserState?)

    /**
     * 지금 저장된 상태이다. 이 트랜잭션에서 읽어 둔 엔티티가 있어도 데이터베이스의 값을 읽는다. 없는 사용자이면 `null`이다.
     * 상태 열은 비어 있을 수 있어(v1.6과 같다. 잠기지 않은 사용자이다) 없는 사용자와 구분하려고 감싸서 돌려준다.
     */
    @Query("select new dev.yona.domain.user.UserRepository\$CurrentState(u.state) from User u where u.id = :id")
    fun currentState(id: Long): CurrentState?

    /** 선호 언어만 바꾼다. 읽어 둔 사용자를 통째로 저장하면 그 사이 다른 요청이 바꾼 상태나 비밀번호를 옛 값으로 되돌리므로 열 하나만 고친다. */
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query("update User u set u.lang = :lang where u.id = :id")
    fun updateLanguage(id: Long, lang: String): Int

    /** 저장된 비밀번호 해시가 아직 [before]일 때만 [after]로 바꾸고 바꾼 수를 돌려준다. 그 사이 비밀번호가 바뀌었으면 0이다. */
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query("update User u set u.password = :after where u.id = :id and u.password = :before")
    fun replacePassword(id: Long, before: String, after: String): Int

    /** [state]인 사용자 가운데 자기에게 붙은 [containerType] 첨부가 없는 사용자를 만든 순서로 조회한다. 아바타가 없는 사용자를 찾는 데 쓴다. */
    @Query("select u from User u where u.state = :state and not exists (select 1 from Attachment a where a.containerType = :containerType and a.containerId = u.id) order by u.id")
    fun findWithoutAttachment(state: dev.yona.domain.enumeration.UserState, containerType: dev.yona.domain.enumeration.ResourceType): List<User>

    /** [state]인 사용자의 이메일을 사용자를 만든 순서로 조회한다. */
    @Query("select u.email from User u where u.state = :state and u.email is not null order by u.id")
    fun findEmailsByState(state: dev.yona.domain.enumeration.UserState): List<String>

    /** 같은 로그인 ID의 사용자가 있는지 확인한다 (v1.6 `User.isLoginIdExist`, `ieq`). */
    fun existsByLoginIdIgnoreCase(loginId: String): Boolean

    /**
     * 로그인 ID나 이름에 [query]가 들어 있는 삭제되지 않은 사용자를 조회한다 (v1.6 `UserApp.users`, `icontains`).
     */
    @Query(
        "select u from User u where u.state <> dev.yona.domain.enumeration.UserState.DELETED and " +
            "(lower(u.loginId) like lower(concat('%', :#{T(dev.yona.util.LikeEscape).escape(#query)}, '%')) escape '\\' or lower(u.name) like lower(concat('%', :#{T(dev.yona.util.LikeEscape).escape(#query)}, '%')) escape '\\') order by u.id"
    )
    fun search(query: String, pageable: org.springframework.data.domain.Pageable): org.springframework.data.domain.Page<User>

    /** 프로젝트로 풀 리퀘스트를 보낸 적이 있는 사용자를 이름순으로 조회한다 (v1.6 `User.findPullRequestContributorsByProjectId`). */
    @Query("select distinct u from PullRequest r join r.contributor u where r.toProject.id = :projectId order by u.name, u.id")
    fun findPullRequestContributors(projectId: Long): List<User>

    /** 같은 대표 이메일의 사용자가 있는지 확인한다 (v1.6 `User.isEmailExist`의 첫 조건, `ieq`). */
    fun existsByEmailIgnoreCase(email: String): Boolean

    /** [id]가 아닌 사용자가 대표 이메일로 쓰는지 대소문자를 가리지 않고 확인한다. */
    fun existsByEmailIgnoreCaseAndIdNot(email: String, id: Long): Boolean

    /** 대표 이메일을 대소문자 구별 없이 비교해 가장 먼저 만든 사용자를 조회한다 (v1.6 `User.findByEmail`의 마지막 대체 조회). */
    fun findFirstByEmailIgnoreCaseOrderById(email: String): User?

    /** 대표 이메일(`n4user.email`)로 정확히 일치하는 사용자를 조회한다. */
    fun findByEmail(email: String): User?

    /** 이메일이 [prefix]로 시작(대소문자 무시)하는 사용자를 찾는다. */
    fun findByEmailStartingWithIgnoreCase(prefix: String): List<User>

    /** 사용자가 프로젝트에 가입을 신청한 상태인지 확인한다 (v1.6 `User.enrolled(project)`). */
    @Query("select count(u) > 0 from User u join u.enrolledProjects p where u.id = :userId and p.id = :projectId")
    fun hasEnrolled(userId: Long, projectId: Long): Boolean

    /** 사용자가 조직에 가입을 신청한 상태인지 확인한다 (v1.6 `User.enrolled(organization)`). */
    @Query("select count(u) > 0 from User u join u.enrolledOrganizations o where u.id = :userId and o.id = :organizationId")
    fun hasEnrolledOrganization(userId: Long, organizationId: Long): Boolean

    /** 조직에 가입을 신청한 사용자이다 (v1.6 `organization.enrolledUsers`). */
    @Query("select u from User u join u.enrolledOrganizations o where o.id = :organizationId")
    fun findEnrolledUsersOfOrganization(organizationId: Long): List<User>

    /** 프로젝트에 가입을 신청한 사용자이다 (v1.6 `project.enrolledUsers`). */
    @Query("select u from User u join u.enrolledProjects p where p.id = :projectId")
    fun findEnrolledUsers(projectId: Long): List<User>

    /** 프로젝트에 가입을 신청한 사용자 수이다 (v1.6 `project.enrolledUsers.size`). */
    @Query("select count(u) from User u join u.enrolledProjects p where p.id = :projectId")
    fun countEnrolledUsers(projectId: Long): Long

    /**
     * 프로젝트의 구성원을 이름 순으로 조회한다. 사이트 관리자 행(모든 프로젝트에 자동으로 들어가는 `SITEMANAGER` 역할)은
     * 제외한다 (v1.6 `User.findUsersByProject`).
     */
    @Query(
        "select u from User u where u.id in (select pu.user.id from ProjectUser pu " +
            "where pu.project.id = :projectId and pu.role.id <> :excludedRoleId) order by u.name asc"
    )
    fun findMembersOfProject(projectId: Long, excludedRoleId: Long): List<User>

    /** 여러 프로젝트의 구성원을 `(프로젝트 번호, 사용자)`로 이름 순으로 조회한다. 대상은 [findMembersOfProject]와 같지만 구성원 행이 둘이면 두 번 나온다. */
    @Query("select pu.project.id, u from ProjectUser pu join pu.user u where pu.project.id in :projectIds and pu.role.id <> :excludedRoleId order by u.name asc")
    fun findMembersOfProjects(projectIds: Collection<Long>, excludedRoleId: Long): List<Array<Any>>

    /** 프로젝트에서 [roleId] 역할인 사용자이다 (v1.6 `User.findUsersByProject(projectId, roleType)`). */
    @Query("select u from User u where u.id in (select pu.user.id from ProjectUser pu where pu.project.id = :projectId and pu.role.id = :roleId) order by u.name asc")
    fun findUsersByProjectRole(projectId: Long, roleId: Long): List<User>

    /** 조직에서 [roleId] 역할인 사용자이다 (v1.6 `User.findUsersByOrganization(organizationId, roleType)`). */
    @Query("select u from User u where u.id in (select ou.user.id from OrganizationUser ou where ou.organization.id = :organizationId and ou.role.id = :roleId) order by u.name asc")
    fun findUsersByOrganizationRole(organizationId: Long, roleId: Long): List<User>

    /** 로그인 ID로 정확히 일치하는 사용자를 조회한다 (v1.6 `User.findByLoginId`는 `eq`). */
    fun findByLoginId(loginId: String): User?

    /** 로그인 ID가 [loginIds]에 있는 사용자를 한꺼번에 조회한다. 없는 로그인 ID는 건너뛴다. */
    fun findByLoginIdIn(loginIds: Collection<String>): List<User>

    /** 소문자로 바꾼 대표 이메일이 [addresses]에 있는 사용자를 번호 순으로 조회한다. */
    @org.springframework.data.jpa.repository.Query("select u from User u where lower(u.email) in :addresses order by u.id")
    fun findAllByLowerEmailIn(addresses: Collection<String>): List<User>

    /**
     * 로그인 ID 또는 이메일로 사용자를 찾는다. 로그인 ID가 우선이고, 없을 때만 이메일로 찾는다
     * (v1.6 `User.findByLoginKey`).
     */
    fun findByLoginKey(loginIdOrEmail: String): User? =
        findByLoginIdIgnoreCase(loginIdOrEmail) ?: findByEmail(loginIdOrEmail)

    private companion object {
        /** 한 질의에 넣는 값의 최대 개수이다(A-704). */
        const val IN_LIMIT = 1000
    }
}
