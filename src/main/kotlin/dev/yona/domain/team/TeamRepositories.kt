package dev.yona.domain.team

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

/** 팀 저장소이다. */
interface TeamRepository : JpaRepository<Team, Long> {

    /** [owner] 조직에 [name]이라는 팀이 있는지 확인한다. 둘 다 대소문자를 구분하지 않는다. */
    fun existsByOrganizationNameIgnoreCaseAndNameIgnoreCase(owner: String, name: String): Boolean

    /** 조직의 팀을 모두 지운다. 딸린 행을 먼저 지워야 한다. */
    @Modifying(flushAutomatically = true)
    @Query("delete from Team t where t.organization.id = :organizationId")
    fun deleteOfOrganization(organizationId: Long)
}

/** 팀 구성원 저장소이다. */
interface TeamUserRepository : JpaRepository<TeamUser, Long> {

    /** 팀에 든 한 사람이다. */
    fun findByTeamIdAndUserId(teamId: Long, userId: Long): TeamUser?

    /** 팀의 모든 구성원이다. */
    fun findByTeamId(teamId: Long): List<TeamUser>

    /** 사용자를 조직의 모든 팀에서 뺀다. */
    @Modifying(flushAutomatically = true)
    @Query("delete from TeamUser tu where tu.user.id = :userId and tu.team.id in (select t.id from Team t where t.organization.id = :organizationId)")
    fun deleteOfOrganizationUser(organizationId: Long, userId: Long)

    /** 조직의 모든 팀의 구성원을 뺀다. */
    @Modifying(flushAutomatically = true)
    @Query("delete from TeamUser tu where tu.team.id in (select t.id from Team t where t.organization.id = :organizationId)")
    fun deleteOfOrganization(organizationId: Long)
}

/** 팀의 프로젝트 권한 저장소이다. */
interface TeamProjectRepository : JpaRepository<TeamProject, Long> {

    /** 팀이 이 프로젝트에 가진 권한이다. */
    fun findByTeamIdAndProjectId(teamId: Long, projectId: Long): TeamProject?

    /** 프로젝트에 권한을 가진 팀이다. 권한을 준 순서이다. */
    fun findByProjectIdOrderById(projectId: Long): List<TeamProject>

    /** 팀이 권한을 가진 모든 프로젝트이다. */
    fun findByTeamId(teamId: Long): List<TeamProject>

    /** 프로젝트에 대한 모든 팀의 권한을 거둔다. */
    @Modifying(flushAutomatically = true)
    @Query("delete from TeamProject tp where tp.project.id = :projectId")
    fun deleteOfProject(projectId: Long)

    /** 조직의 모든 팀의 프로젝트 권한을 거둔다. */
    @Modifying(flushAutomatically = true)
    @Query("delete from TeamProject tp where tp.team.id in (select t.id from Team t where t.organization.id = :organizationId)")
    fun deleteOfOrganization(organizationId: Long)
}
