package dev.yona.domain.team

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

/** 팀 저장소이다. */
interface TeamRepository : JpaRepository<Team, Long> {

    /** [owner] 조직에 [name]이라는 팀이 있는지 확인한다. 둘 다 대소문자를 구분하지 않는다. */
    fun existsByOrganizationNameIgnoreCaseAndNameIgnoreCase(owner: String, name: String): Boolean

    /** 조직의 모든 팀이다. */
    fun findByOrganizationId(organizationId: Long): List<Team>

    /** 조직에서 [name]이라는 팀을 찾는다. 대소문자를 구분하지 않는다. */
    fun findByOrganizationIdAndNameIgnoreCase(organizationId: Long, name: String): Team?

    /** 이름이 [owners] 가운데 하나인 조직에서 이름이 [names] 가운데 하나인 팀이다. 둘 다 소문자로 준다. 짝이 맞는지는 부르는 쪽이 본다. */
    @Query("select t from Team t join fetch t.organization o where lower(o.name) in :owners and lower(t.name) in :names")
    fun findNamed(owners: List<String>, names: List<String>): List<Team>

    /** 팀에 대기 중인 리뷰 요청을 지운다. */
    @Modifying(flushAutomatically = true)
    @Query("delete from pull_request_review_team_request where team_id = :teamId", nativeQuery = true)
    fun deleteReviewRequests(teamId: Long)

    /** 조직의 모든 팀에 대기 중인 리뷰 요청을 지운다. */
    @Modifying(flushAutomatically = true)
    @Query("delete from pull_request_review_team_request where team_id in (select id from team where organization_id = :organizationId)", nativeQuery = true)
    fun deleteReviewRequestsOfOrganization(organizationId: Long)

    /** 프로젝트가 받은 풀 리퀘스트에서 팀에 대기 중인 리뷰 요청을 지운다. */
    @Modifying(flushAutomatically = true)
    @Query("delete from pull_request_review_team_request where pull_request_id in (select id from pull_request where to_project_id = :projectId)", nativeQuery = true)
    fun deleteReviewRequestsOfProject(projectId: Long)

    /** 조직의 팀을 모두 지운다. 딸린 행을 먼저 지워야 한다. */
    @Modifying(flushAutomatically = true)
    @Query("delete from Team t where t.organization.id = :organizationId")
    fun deleteOfOrganization(organizationId: Long)
}

/** 팀 구성원 저장소이다. */
interface TeamUserRepository : JpaRepository<TeamUser, Long> {

    /** 팀에 든 한 사람이다. */
    fun findByTeamIdAndUserId(teamId: Long, userId: Long): TeamUser?

    /** 팀에 [role]로 들어 있는지 확인한다. 읽어 둔 행이 아니라 지금 값을 본다. */
    fun existsByTeamIdAndUserIdAndRole(teamId: Long, userId: Long, role: TeamRole): Boolean

    /** 팀의 모든 구성원이다. */
    fun findByTeamId(teamId: Long): List<TeamUser>

    /** [teamIds]의 팀에 든 구성원이다. 팀에 들어간 순서이다. */
    @Query("select tu from TeamUser tu join fetch tu.user where tu.team.id in :teamIds order by tu.id")
    fun findOfTeams(teamIds: List<Long>): List<TeamUser>

    /** 조직의 모든 팀의 구성원이다. */
    @Query("select tu from TeamUser tu join fetch tu.team t join fetch tu.user where t.organization.id = :organizationId")
    fun findOfOrganization(organizationId: Long): List<TeamUser>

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

    /** 조직의 모든 팀이 가진 프로젝트 권한이다. */
    @Query("select tp from TeamProject tp join fetch tp.team t join fetch tp.project where t.organization.id = :organizationId")
    fun findOfOrganization(organizationId: Long): List<TeamProject>

    /** 프로젝트에 대한 모든 팀의 권한을 거둔다. */
    @Modifying(flushAutomatically = true)
    @Query("delete from TeamProject tp where tp.project.id = :projectId")
    fun deleteOfProject(projectId: Long)

    /** 조직의 모든 팀의 프로젝트 권한을 거둔다. */
    @Modifying(flushAutomatically = true)
    @Query("delete from TeamProject tp where tp.team.id in (select t.id from Team t where t.organization.id = :organizationId)")
    fun deleteOfOrganization(organizationId: Long)
}
