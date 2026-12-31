package dev.yona.domain.team

import dev.yona.domain.project.Project
import org.springframework.stereotype.Component
import java.util.Date

/**
 * 조직과 프로젝트가 바뀔 때 팀의 기록을 맞춘다(X-44 T1). 부르는 쪽의 트랜잭션에서 돌고 감사 기록은 남기지 않는다. 원인이 된 일(탈퇴, 삭제, 이전, 포크)을 부르는 쪽이 이미 기록한다.
 */
@Component
class TeamCleanup(private val teams: TeamRepository, private val members: TeamUserRepository, private val grants: TeamProjectRepository) {

    /** 조직에서 빠진 사용자를 그 조직의 모든 팀에서 뺀다. 팀에는 조직 구성원만 있을 수 있다. */
    fun leftOrganization(organizationId: Long, userId: Long) = members.deleteOfOrganizationUser(organizationId, userId)

    /** 지울 조직의 팀과 딸린 행을 모두 지운다. */
    fun organizationDeleted(organizationId: Long) {
        teams.deleteReviewRequestsOfOrganization(organizationId); grants.deleteOfOrganization(organizationId); members.deleteOfOrganization(organizationId); teams.deleteOfOrganization(organizationId)
    }

    /** 다른 소유자에게 간 프로젝트에서 이전 조직 팀의 권한과 대기 중인 리뷰 요청을 거둔다. 팀은 자기 조직의 프로젝트에만 권한을 가진다. */
    fun projectTransferred(projectId: Long) { teams.deleteReviewRequestsOfProject(projectId); grants.deleteOfProject(projectId) }

    /** 같은 조직으로 포크했으면 원본에 직접 추가한 팀과 권한을 [fork]에 복사한다. 다른 곳으로 포크했으면 아무것도 하지 않는다. 부르는 쪽이 조직 행을 잠근 뒤에 부른다. */
    fun forked(original: Project, fork: Project) {
        val organizationId = original.organization?.id ?: return
        if (fork.organization?.id != organizationId) return
        grants.findByProjectIdOrderById(requireNotNull(original.id)).filter { it.permission != null }.forEach { grants.save(TeamProject(team = it.team, project = fork, permission = it.permission, createdDate = Date())) }
    }
}
