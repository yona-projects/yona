package dev.yona.access

import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component

/**
 * 구성원의 번호와 사용자가 속한 곳을 **등록한 순서대로** 읽는다. 담당자와 멘션 후보처럼 순서대로 모아 앞에서 자르는 곳에서 쓴다. 순서가 필요 없으면 [MembershipConditions]를 질의에 넣는다.
 */
@Component
class MembershipReader(private val entityManager: EntityManager) {

    /** 프로젝트에 구성원으로 접근하는 사용자의 번호이다. [withSiteManagers]가 `false`이면 사이트 관리자 역할로 들어간 사람을 뺀다. */
    fun projectMemberIds(projectId: Long, withSiteManagers: Boolean): List<Long> {
        val narrowing = if (withSiteManagers) "" else " and pu.role.id <> :siteManager"
        return entityManager.createQuery("select pu.user.id from ProjectUser pu where pu.project.id = :project$narrowing order by pu.id", java.lang.Long::class.java).setParameter("project", projectId)
            .also { if (!withSiteManagers) it.setParameter("siteManager", RoleType.SITEMANAGER.id) }.resultList.map { it.toLong() }
    }

    /** 조직에 속한 사용자의 번호이다. [adminsOnly]이면 조직 관리자만이다. */
    fun organizationMemberIds(organizationId: Long, adminsOnly: Boolean = false): List<Long> {
        val narrowing = if (adminsOnly) " and ou.role.id = :admin" else ""
        return entityManager.createQuery("select ou.user.id from OrganizationUser ou where ou.organization.id = :organization$narrowing order by ou.id", java.lang.Long::class.java)
            .setParameter("organization", organizationId).also { if (adminsOnly) it.setParameter("admin", RoleType.ORG_ADMIN.id) }.resultList.map { it.toLong() }
    }

    /** 프로젝트에 구성원으로 접근하는 사용자이다. 사이트 관리자 역할로 들어간 사람도 있다. */
    fun projectMembers(projectId: Long): List<User> =
        entityManager.createQuery("select pu.user from ProjectUser pu where pu.project.id = :project order by pu.id", User::class.java).setParameter("project", projectId).resultList

    /** 조직에 속한 사용자이다. */
    fun organizationMembers(organizationId: Long): List<User> =
        entityManager.createQuery("select ou.user from OrganizationUser ou where ou.organization.id = :organization order by ou.id", User::class.java).setParameter("organization", organizationId).resultList

    /** 사용자가 속한 조직의 번호이다. 역할은 보지 않는다. */
    fun organizationIdsOf(userId: Long): List<Long> =
        entityManager.createQuery("select ou.organization.id from OrganizationUser ou where ou.user.id = :user order by ou.id", java.lang.Long::class.java).setParameter("user", userId)
            .resultList.map { it.toLong() }.distinct()

    /** 사용자가 구성원으로 접근하는 프로젝트이다. 사이트 관리자 역할로 들어간 것도 있다 (v1.6 `Project.findProjectsByMember`). */
    fun projectsOf(userId: Long): List<Project> =
        entityManager.createQuery("select pu.project from ProjectUser pu where pu.user.id = :user order by pu.id", Project::class.java).setParameter("user", userId).resultList.distinctBy { it.id }
}
