package dev.yona.access

import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.user.Role
import dev.yona.domain.user.User
import jakarta.persistence.criteria.CommonAbstractCriteria
import jakarta.persistence.criteria.CriteriaBuilder
import jakarta.persistence.criteria.Predicate
import jakarta.persistence.criteria.Root

/**
 * 여러 프로젝트나 여러 사용자를 한 번에 고르는 질의에 넣는 구성원 조건이다. 한 사람과 한 프로젝트를 묻는 [dev.yona.security.SessionPermissions]와 뜻이 같아야 한다.
 *
 * JPQL 조각만 만들고 데이터베이스를 읽지 않는다. 매개변수의 이름은 부르는 쪽이 정하고 값도 부르는 쪽이 넣는다. 별칭은 하위 질의 안에서만 쓰므로 한 질의에 여러 번 넣을 수 있다.
 */
object MembershipConditions {

    /** [path]의 프로젝트에 `:[user]`가 구성원으로 접근하는 조건이다. 역할은 보지 않는다. */
    fun member(path: String, user: String): String =
        "exists (select 1 from ProjectUser membership where membership.project.id = $path.id and membership.user.id = :$user)"

    /** [member]와 같지만 사이트 관리자 역할(`:[siteManagerRole]`)로 들어간 것은 뺀다. */
    fun joined(path: String, user: String, siteManagerRole: String): String =
        "exists (select 1 from ProjectUser membership where membership.project.id = $path.id and membership.user.id = :$user and membership.role.id <> :$siteManagerRole)"

    /** [joined]와 같은 조건을 Criteria로 만든다. `in (하위 질의)`는 괄호가 두 겹인 SQL이 되어 Cubrid가 값 하나로 읽고 실패하므로 `exists`를 쓴다. */
    fun joined(root: Root<Project>, query: CommonAbstractCriteria, cb: CriteriaBuilder, userId: Long): Predicate {
        val sub = query.subquery(Long::class.java)
        val membership = sub.from(ProjectUser::class.java)
        sub.select(cb.literal(1L)).where(
            cb.equal(membership.get<Any>("project"), root), cb.equal(membership.get<User>("user").get<Long>("id"), userId),
            cb.notEqual(membership.get<Role>("role").get<Long>("id"), RoleType.SITEMANAGER.id)
        )
        return cb.exists(sub)
    }

    /** [userPath]의 사용자가 `:[project]`에 구성원으로 접근하는 조건이다. */
    fun accessibleTo(userPath: String, project: String): String =
        "exists (select 1 from ProjectUser membership where membership.user.id = $userPath.id and membership.project.id = :$project)"

    /** [path]의 프로젝트가 속한 조직에 `:[user]`가 속하는 조건이다. 역할은 보지 않는다. */
    fun inOrganization(path: String, user: String): String =
        "$path.organization.id in (select belonging.organization.id from OrganizationUser belonging where belonging.user.id = :$user)"

    /** [path]의 프로젝트가 속한 조직에서 `:[user]`가 `:[adminRole]` 역할인 조건이다. */
    fun inAdministeredOrganization(path: String, user: String, adminRole: String): String =
        "$path.organization.id in (select belonging.organization.id from OrganizationUser belonging where belonging.user.id = :$user and belonging.role.id = :$adminRole)"

    /** [userPath]의 사용자가 `:[organization]`에 속하는 조건이다. 역할은 보지 않는다. */
    fun belongsTo(userPath: String, organization: String): String =
        "exists (select 1 from OrganizationUser belonging where belonging.user.id = $userPath.id and belonging.organization.id = :$organization)"
}
