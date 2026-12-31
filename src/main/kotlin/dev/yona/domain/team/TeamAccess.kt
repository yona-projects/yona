package dev.yona.domain.team

import dev.yona.util.RequestMemo
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component

/**
 * 한 사람이 팀으로 얻은 프로젝트 권한이다.
 *
 * @property permission 속한 팀들이 가진 권한 가운데 가장 높은 것이다. 없으면 `null`이다
 * @property code 코드를 구성원에게만 연 프로젝트의 코드에 쓰는 권한이다. 그 프로젝트에 직접 추가한 팀들의 권한 가운데 가장 높은 것이고, 직접 추가한 팀에 들어 있지 않으면 `null`이다. 직접 추가한 팀이 "조직의 모든
 *   프로젝트"의 권한도 가졌으면 그 팀의 권한은 둘 중 높은 쪽이다. "조직의 모든 프로젝트"로만 권한을 받은 다른 팀의 권한은 섞이지 않는다
 */
data class TeamGrant(val permission: TeamPermission?, val code: TeamPermission?) {

    /** 그 프로젝트에 직접 추가한 팀에 들어 있으면 `true`이다. 단계는 보지 않는다. */
    val direct: Boolean get() = code != null

    /** [required] 이상의 권한이면 `true`이다. */
    fun atLeast(required: TeamPermission): Boolean = permission != null && permission >= required

    companion object {
        /** 팀 하나가 주는 권한이다. [all]은 조직의 모든 프로젝트에, [own]은 그 프로젝트에 직접 준 권한이고 높은 쪽이 팀의 권한이다. */
        fun ofTeam(all: TeamPermission?, own: TeamPermission?): TeamGrant = listOfNotNull(all, own).maxOrNull().let { TeamGrant(it, it.takeIf { own != null }) }

        /** 팀으로 얻은 권한이 없다. */
        val NONE = TeamGrant(null, null)
    }
}

/**
 * 사용자가 팀으로 얻은 프로젝트 권한을 구하는 단 한 곳이다(X-44, `decisions.md` D-84). 여러 건을 고르는 질의는 같은 규칙을 [dev.yona.access.MembershipConditions]에 적는다.
 *
 * 팀의 조직과 프로젝트의 조직이 같을 때만 센다. 가져온 데이터가 어긋나 있어도 다른 조직의 팀이 프로젝트를 열지 못한다.
 */
@Component
class TeamAccess(private val entityManager: EntityManager) {

    /** [userId]의 사용자가 [projectId]의 프로젝트에 팀으로 얻은 권한이다. 팀이 몇 개여도 질의는 한 번이고, 읽기 요청 안에서는 결과를 기억한다. */
    fun of(userId: Long, projectId: Long): TeamGrant = RequestMemo.value("teamGrant:$userId:$projectId") { read(userId, projectId) } ?: TeamGrant.NONE

    private fun read(userId: Long, projectId: Long): TeamGrant {
        val rows = entityManager.createQuery(
            "select t.allProjectsPermission, tp.permission from TeamUser tu join tu.team t left join TeamProject tp on tp.team.id = t.id and tp.project.id = :project " +
                "where tu.user.id = :user and t.organization.id = (select p.organization.id from Project p where p.id = :project)", Array<Any?>::class.java
        ).setParameter("project", projectId).setParameter("user", userId).resultList
        val teams = rows.map { (all, own) -> TeamGrant.ofTeam(all as TeamPermission?, own as TeamPermission?) }
        return TeamGrant(teams.mapNotNull { it.permission }.maxOrNull(), teams.mapNotNull { it.code }.maxOrNull())
    }
}
