package dev.yona.domain.project

import dev.yona.domain.team.TeamRepository
import org.springframework.stereotype.Component

/** 이름을 누가 쓰고 있는지이다. [messageKey]는 그 이름을 쓰려는 사용자에게 보일 안내이고 [apiMessage]는 외부 REST가 답하는 글이다. */
enum class NameHolder(val messageKey: String, val apiMessage: String) {
    PROJECT("project.name.duplicate", "a project with the same name exists"),
    TEAM("project.name.duplicate.team", "a team with the same name exists")
}

/**
 * 한 소유자 아래에서 이름이 이미 쓰이고 있는지 답하는 한곳이다. 프로젝트를 만들거나 가져오거나 포크하거나 이름을 바꾸거나 이전받는 경로와 팀을 만들거나 이름을 바꾸는 경로가 모두 이것으로 확인한다.
 * 조직의 팀과 프로젝트는 이름이 겹치지 않는다(X-44, D-84). 겹치면 `@조직/이름`이 둘을 함께 가리킨다.
 * 동시에 같은 이름을 차지하는 것은 막지 않는다. 확인하기 전에 [ProjectNameLocks]로 이름을 잠근다.
 */
@Component
class OwnedNames(private val projects: ProjectRepository, private val teams: TeamRepository) {

    /** [owner] 아래에서 [name]을 쓰고 있는 것이다. 쓰이지 않으면 `null`이다. 대소문자를 구분하지 않는다. [exceptProjectId]의 프로젝트가 쓰는 것은 세지 않는다. 이름을 바꿀 때 쓴다. */
    fun holder(owner: String, name: String, exceptProjectId: Long? = null): NameHolder? = when {
        usedByProject(owner, name, exceptProjectId) -> NameHolder.PROJECT
        teams.existsByOrganizationNameIgnoreCaseAndNameIgnoreCase(owner, name) -> NameHolder.TEAM
        else -> null
    }

    /** [owner] 아래에서 [name]이 쓰이고 있으면 `true`이다. */
    fun taken(owner: String, name: String): Boolean = holder(owner, name) != null

    private fun usedByProject(owner: String, name: String, exceptProjectId: Long?): Boolean =
        if (exceptProjectId == null) projects.existsByOwnerIgnoreCaseAndNameIgnoreCase(owner, name)
        else projects.findByOwnerIgnoreCaseAndNameIgnoreCase(owner, name).let { it != null && it.id != exceptProjectId }
}
