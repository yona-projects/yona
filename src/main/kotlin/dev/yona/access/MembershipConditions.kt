package dev.yona.access

import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Organization
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.team.Team
import dev.yona.domain.team.TeamPermission
import dev.yona.domain.team.TeamProject
import dev.yona.domain.team.TeamUser
import dev.yona.domain.user.Role
import dev.yona.domain.user.User
import jakarta.persistence.criteria.CommonAbstractCriteria
import jakarta.persistence.criteria.CriteriaBuilder
import jakarta.persistence.criteria.Path
import jakarta.persistence.criteria.Predicate
import jakarta.persistence.criteria.Root

/**
 * 여러 프로젝트나 여러 사용자를 한 번에 고르는 질의에 넣는 구성원 조건이다. 한 사람과 한 프로젝트를 묻는 [dev.yona.security.SessionPermissions]와 뜻이 같아야 한다.
 *
 * JPQL 조각만 만들고 데이터베이스를 읽지 않는다. 매개변수의 이름은 부르는 쪽이 정하고 값도 부르는 쪽이 넣는다. 별칭은 하위 질의 안에서만 쓰므로 한 질의에 여러 번 넣을 수 있다.
 *
 * 팀으로 얻은 권한(X-44)의 규칙은 [dev.yona.domain.team.TeamAccess]와 같다.
 */
object MembershipConditions {

    /** 구성원과 같은 일을 하는 팀의 단계이다. */
    private const val WRITERS = "(dev.yona.domain.team.TeamPermission.WRITE, dev.yona.domain.team.TeamPermission.ADMIN)"

    /** 프로젝트를 볼 수 있는 팀의 단계이다. */
    private const val READERS = "(dev.yona.domain.team.TeamPermission.READ, dev.yona.domain.team.TeamPermission.WRITE, dev.yona.domain.team.TeamPermission.ADMIN)"

    /**
     * [user] 식의 사용자가 [project] 식의 프로젝트에 [levels] 가운데 하나의 권한이 있는 팀에 있는 조건이다. [organization]은 그 프로젝트가 속한 조직의 번호를 나타내는 식이다.
     */
    private fun inTeam(user: String, project: String, organization: String, levels: String): String =
        "exists (select 1 from TeamUser teaming where teaming.user.id = $user and teaming.team.organization.id = $organization and (teaming.team.allProjectsPermission in $levels or " +
            "exists (select 1 from TeamProject granting where granting.team.id = teaming.team.id and granting.project.id = $project and granting.permission in $levels)))"

    /** [path]의 프로젝트에 `:[user]`가 구성원이나 쓰기 이상의 팀으로 접근하는 조건이다. 역할은 보지 않는다. */
    fun member(path: String, user: String): String =
        "(${registered(path, user)} or ${inTeam(":$user", "$path.id", "$path.organization.id", WRITERS)})"

    /** [path]의 프로젝트에 `:[user]`가 구성원이나 읽기 이상의 팀으로 접근하는 조건이다. */
    fun reader(path: String, user: String): String =
        "(${registered(path, user)} or ${inTeam(":$user", "$path.id", "$path.organization.id", READERS)})"

    private fun registered(path: String, user: String): String =
        "exists (select 1 from ProjectUser membership where membership.project.id = $path.id and membership.user.id = :$user)"

    /**
     * [path]의 프로젝트가 코드를 구성원에게만 열어도 `:[user]`가 코드를 보는 조건이다([dev.yona.security.SessionPermissions.codeMember]). 직접 추가한 팀이면 단계는 보지 않는다. 프로젝트를
     * 읽을 수 있는지는 따로 넣어야 한다.
     */
    fun codeMember(path: String, user: String): String =
        "(${registered(path, user)} or exists (select 1 from TeamUser teaming, TeamProject granting where granting.team.id = teaming.team.id and granting.project.id = $path.id " +
            "and teaming.user.id = :$user and teaming.team.organization.id = $path.organization.id))"

    /**
     * `:[user]`가 [path]의 프로젝트에 들어가 있는 조건이다. 구성원으로 등록되었거나 읽기 이상의 팀에 있으면 참이다. 사이트 관리자 역할(`:[siteManagerRole]`)로 등록된 것은 뺀다. "참여 중인 프로젝트"와
     * "내가 속한 프로젝트"는 모두 이 조건을 쓰며, 앞의 것은 부르는 쪽이 내 소유를 더 뺀다(로드맵 I-01).
     */
    fun joined(path: String, user: String, siteManagerRole: String): String =
        "(exists (select 1 from ProjectUser membership where membership.project.id = $path.id and membership.user.id = :$user and membership.role.id <> :$siteManagerRole) or " +
            "${inTeam(":$user", "$path.id", "$path.organization.id", READERS)})"

    /** 위와 같은 조건을 Criteria로 만든다. 한쪽을 바꾸면 다른 쪽도 바꿔야 한다. `in (하위 질의)`는 괄호가 두 겹인 SQL이 되어 Cubrid가 값 하나로 읽고 실패하므로 `exists`를 쓴다. */
    fun joined(root: Root<Project>, query: CommonAbstractCriteria, cb: CriteriaBuilder, userId: Long): Predicate {
        val sub = query.subquery(Long::class.java)
        val membership = sub.from(ProjectUser::class.java)
        sub.select(cb.literal(1L)).where(
            cb.equal(membership.get<Any>("project"), root), cb.equal(membership.get<User>("user").get<Long>("id"), userId),
            cb.notEqual(membership.get<Role>("role").get<Long>("id"), RoleType.SITEMANAGER.id)
        )
        val inTeam = query.subquery(Long::class.java); val teaming = inTeam.from(TeamUser::class.java); val team = teaming.join<TeamUser, Team>("team")
        val given = inTeam.subquery(Long::class.java); val granting = given.from(TeamProject::class.java)
        given.select(cb.literal(1L)).where(cb.equal(granting.get<Team>("team"), team), cb.equal(granting.get<Project>("project"), root), granting.get<TeamPermission>("permission").`in`(TeamPermission.entries))
        inTeam.select(cb.literal(1L)).where(
            cb.equal(teaming.get<User>("user").get<Long>("id"), userId), cb.equal(team.get<Organization>("organization"), root.get<Organization>("organization")),
            cb.or(team.get<TeamPermission>("allProjectsPermission").`in`(TeamPermission.entries), cb.exists(given))
        )
        return cb.or(cb.exists(sub), cb.exists(inTeam))
    }

    /** `:[user]`가 든 팀의 번호를 고르는 하위 질의이다. */
    fun teamIdsOf(user: String): String = "select teaming.team.id from TeamUser teaming where teaming.user.id = :$user"

    /** [team]이 가리키는 팀에 [userId]의 사용자가 든 조건을 Criteria로 만든다. */
    fun inTeam(team: Path<Team>, query: CommonAbstractCriteria, cb: CriteriaBuilder, userId: Long): Predicate {
        val sub = query.subquery(Long::class.java); val teaming = sub.from(TeamUser::class.java)
        sub.select(cb.literal(1L)).where(cb.equal(teaming.get<Team>("team"), team), cb.equal(teaming.get<User>("user").get<Long>("id"), userId))
        return cb.exists(sub)
    }

    /** [userPath]의 사용자가 `:[project]`에 구성원이나 읽기 이상의 팀으로 접근하는 조건이다. */
    fun readableBy(userPath: String, project: String): String =
        "(exists (select 1 from ProjectUser membership where membership.user.id = $userPath.id and membership.project.id = :$project) or " +
            "${inTeam("$userPath.id", ":$project", "(select placed.organization.id from Project placed where placed.id = :$project)", READERS)})"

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
