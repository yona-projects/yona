package dev.yona.domain.project

import org.springframework.stereotype.Component

/**
 * 한 소유자 아래에서 이름이 이미 쓰이고 있는지 답하는 한곳이다. 프로젝트를 만들거나 가져오거나 포크하거나 이름을 바꾸거나 이전받는 경로가 모두 이것으로 확인한다.
 * 동시에 같은 이름을 차지하는 것은 막지 않는다. 확인하기 전에 [ProjectNameLocks]로 이름을 잠근다.
 */
@Component
class OwnedNames(private val projects: ProjectRepository) {

    /** [owner] 아래에서 [name]이 쓰이고 있으면 `true`이다. 대소문자를 구분하지 않는다. */
    fun taken(owner: String, name: String): Boolean = projects.existsByOwnerIgnoreCaseAndNameIgnoreCase(owner, name)

    /** [taken]과 같지만 [projectId]의 프로젝트가 쓰는 것은 세지 않는다. 이름을 바꿀 때 쓴다. */
    fun takenByOther(owner: String, name: String, projectId: Long?): Boolean =
        projects.findByOwnerIgnoreCaseAndNameIgnoreCase(owner, name).let { it != null && it.id != projectId }
}
