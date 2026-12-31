package dev.yona.access

import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Project
import dev.yona.domain.team.TeamGrant
import dev.yona.domain.team.TeamPermission
import dev.yona.domain.user.User
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component

/**
 * 구성원의 번호와 사용자가 속한 곳을 **등록한 순서대로** 읽는다. 담당자와 멘션 후보처럼 순서대로 모아 앞에서 자르는 곳에서 쓴다. 순서가 필요 없으면 [MembershipConditions]를 질의에 넣는다.
 */
@Component
class MembershipReader(private val entityManager: EntityManager) {

    /**
     * 프로젝트에 구성원으로 접근하는 사용자의 번호이다. 등록된 사람이 앞이고 읽기 이상의 팀으로 들어온 사람이 팀에 들어간 순서로 뒤에 온다. [withSiteManagers]가 `false`이면 사이트 관리자
     * 역할로 들어간 사람을 뺀다.
     */
    fun projectReaderIds(projectId: Long, withSiteManagers: Boolean): List<Long> =
        (registeredIds(projectId, withSiteManagers) + teamMembers(projectId) { it.atLeast(TeamPermission.READ) }).distinct()

    private fun registeredIds(projectId: Long, withSiteManagers: Boolean): List<Long> {
        val narrowing = if (withSiteManagers) "" else " and pu.role.id <> :siteManager"
        return entityManager.createQuery("select pu.user.id from ProjectUser pu where pu.project.id = :project$narrowing order by pu.id", java.lang.Long::class.java).setParameter("project", projectId)
            .also { if (!withSiteManagers) it.setParameter("siteManager", RoleType.SITEMANAGER.id) }.resultList.map { it.toLong() }
    }

    /** 팀으로 들어온 사용자의 번호이다. 팀마다 [chosen]에 맞는 것만 고른다. 규칙은 [dev.yona.domain.team.TeamAccess]와 같다. */
    private fun teamMembers(projectId: Long, chosen: (TeamGrant) -> Boolean): List<Long> =
        entityManager.createQuery(
            "select tu.user.id, t.allProjectsPermission, tp.permission from TeamUser tu join tu.team t left join TeamProject tp on tp.team.id = t.id and tp.project.id = :project " +
                "where t.organization.id = (select p.organization.id from Project p where p.id = :project) order by tu.id", Array<Any?>::class.java
        ).setParameter("project", projectId).resultList
            .filter { (_, all, own) -> chosen(TeamGrant.ofTeam(all as TeamPermission?, own as TeamPermission?)) }.map { (it[0] as Number).toLong() }

    /** 프로젝트가 코드를 구성원에게만 열어도 코드를 볼 수 있는 사용자의 번호이다([dev.yona.security.SessionPermissions.codeMember]). "조직의 모든 프로젝트"로만 들어온 팀은 빠지므로 [projectReaderIds]와 다르다. */
    fun codeMemberIds(projectId: Long): List<Long> = (registeredIds(projectId, withSiteManagers = true) + teamMembers(projectId) { it.direct }).distinct()

    /** 조직에 속한 사용자의 번호이다. [adminsOnly]이면 조직 관리자만이다. */
    fun organizationMemberIds(organizationId: Long, adminsOnly: Boolean = false): List<Long> {
        val narrowing = if (adminsOnly) " and ou.role.id = :admin" else ""
        return entityManager.createQuery("select ou.user.id from OrganizationUser ou where ou.organization.id = :organization$narrowing order by ou.id", java.lang.Long::class.java)
            .setParameter("organization", organizationId).also { if (adminsOnly) it.setParameter("admin", RoleType.ORG_ADMIN.id) }.resultList.map { it.toLong() }
    }

    /** 프로젝트에 구성원으로 접근하는 사용자이다. 사이트 관리자 역할로 들어간 사람도 있다. 순서는 [projectReaderIds]와 같다. */
    fun projectReaders(projectId: Long): List<User> {
        val registered = entityManager.createQuery("select pu.user from ProjectUser pu where pu.project.id = :project order by pu.id", User::class.java).setParameter("project", projectId).resultList
        val known = registered.mapNotNull { it.id }.toSet()
        return registered + projectTeamUsers(projectId, TeamPermission.READ).filterNot { it.id in known }
    }

    /** 팀으로 [least] 이상의 권한을 얻은 사용자이다. 팀에 들어간 순서이고 한 번씩만 나온다. 구성원으로 등록되어 있는지는 보지 않는다. */
    fun projectTeamUsers(projectId: Long, least: TeamPermission): List<User> {
        val ids = teamMembers(projectId) { it.atLeast(least) }.distinct()
        // SQL Server는 한 문장의 매개변수가 2,100개를 넘으면 거절하므로 나누어 읽는다(A-704)
        val byId = ids.chunked(MAX_IDS).flatMap { part -> entityManager.createQuery("select u from User u where u.id in :ids", User::class.java).setParameter("ids", part).resultList }.associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    /** 조직에 속한 사용자이다. */
    fun organizationMembers(organizationId: Long): List<User> =
        entityManager.createQuery("select ou.user from OrganizationUser ou where ou.organization.id = :organization order by ou.id", User::class.java).setParameter("organization", organizationId).resultList

    /** 사용자가 속한 조직의 번호이다. 역할은 보지 않는다. */
    fun organizationIdsOf(userId: Long): List<Long> =
        entityManager.createQuery("select ou.organization.id from OrganizationUser ou where ou.user.id = :user order by ou.id", java.lang.Long::class.java).setParameter("user", userId)
            .resultList.map { it.toLong() }.distinct()

    /**
     * 사용자가 구성원이나 팀으로 들어가 있는 프로젝트이다([MembershipConditions.joined]). 내 소유는 사이트 관리자 역할로만 등록되어 있어도 있다(I-687). 번호 순서이다 (v1.6 `Project.findProjectsByMember`. v1.6은 사이트 관리자 역할로 들어간 것도
     * 넣어 사이드바와 달랐다).
     */
    fun projectsOf(userId: Long): List<Project> =
        entityManager.createQuery("select p from Project p where ${MembershipConditions.joined("p", "user", "siteManager")} or $OWNED order by p.id", Project::class.java)
            .setParameter("user", userId).setParameter("siteManager", RoleType.SITEMANAGER.id).resultList

    /** [projectsOf] 가운데 팀이 아니라 구성원으로 등록되어 들어가 있거나 자신이 소유한 프로젝트의 번호이다. */
    fun registeredProjectIds(userId: Long): Set<Long> =
        entityManager.createQuery("select p.id from Project p where exists (select 1 from ProjectUser pu where pu.project.id = p.id and pu.user.id = :user and pu.role.id <> :siteManager) or $OWNED", java.lang.Long::class.java)
            .setParameter("user", userId).setParameter("siteManager", RoleType.SITEMANAGER.id).resultList.mapTo(HashSet()) { it.toLong() }

    /** [projectsOf]에 사이트 관리자 역할로 들어간 것까지 더한 프로젝트이다. 참여한 곳이 아니라 다룰 수 있는 곳을 고를 때 쓴다. */
    fun reachableProjects(userId: Long): List<Project> =
        entityManager.createQuery("select p from Project p where ${MembershipConditions.reader("p", "user")} order by p.id", Project::class.java).setParameter("user", userId).resultList

    private companion object {
        /** 한 질의에 넘기는 번호의 수이다. */
        const val MAX_IDS = 1000

        /** `:user`의 사용자가 프로젝트 `p`를 소유한 조건이다. */
        const val OWNED = "exists (select 1 from User me where me.id = :user and lower(me.loginId) = lower(p.owner))"
    }
}
