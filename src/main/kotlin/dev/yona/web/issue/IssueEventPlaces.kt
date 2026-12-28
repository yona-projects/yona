package dev.yona.web.issue

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.issue.IssueEvent
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.domain.user.User
import org.springframework.stereotype.Component

/**
 * 이슈의 이벤트가 가리키는 프로젝트를 보는 사람이 볼 수 있는지 판단한다. 이슈를 옮기면 이벤트가 따라가므로, 옮긴 이슈의 이력에는 볼 수 없는 프로젝트의 이름, 라벨, 커밋이 들어 있을 수 있다.
 * 이슈 화면의 타임라인과 외부 REST의 이벤트 목록이 함께 쓴다.
 */
@Component
class IssueEventPlaces(private val projectService: ProjectService, private val accessControl: AccessControl) {

    /** 지금 [current]에 있는 이슈의 [events](시간 순서)를 [viewer]에게 보일 준비를 한다. */
    fun of(events: List<IssueEvent>, current: Project, viewer: User?): Places {
        // 이동 이벤트를 거꾸로 따라가며 이벤트가 일어난 때의 프로젝트를 찾는다. 마지막으로 옮긴 뒤의 이벤트는 지금 프로젝트의 것이다
        val places = HashMap<Long, String>(); var place: String? = null
        for (event in events.asReversed()) {
            place?.let { places[requireNotNull(event.id)] = it }
            if (event.eventType == EventType.ISSUE_MOVED) place = event.oldValue.orEmpty()
        }
        return Places(places, current, viewer)
    }

    /** 이벤트 목록 하나를 그리는 동안의 판단이다. 프로젝트마다 한 번만 조회하고 결과를 다시 쓴다. */
    inner class Places internal constructor(private val places: Map<Long, String>, private val current: Project, private val viewer: User?) {
        private val found = HashMap<String, Project?>()
        private val readable = HashMap<Long, Boolean>()
        private val codeReadable = HashMap<Long, Boolean>()

        /** [event]가 일어난 때의 프로젝트이다. 볼 수 없거나 없어진 프로젝트이면 `null`이다. */
        fun of(event: IssueEvent): Project? = places[event.id]?.let(::find) ?: current.takeIf { event.id !in places }

        /** `소유자/이름`인 [path]의 프로젝트이다. 볼 수 없거나 없어진 프로젝트이면 `null`이다. 이름만으로는 볼 수 있는 프로젝트였는지 알 수 없으므로 없어진 것도 드러내지 않는다. */
        fun find(path: String?): Project? {
            val (owner, name) = path?.split("/", limit = 2)?.takeIf { it.size == 2 } ?: return null
            if (path !in found) found[path] = projectService.findByOwnerAndProjectName(owner, name)
            return found[path]?.takeIf(::isReadable)
        }

        /** [project]를 볼 수 있는지이다. 이슈가 지금 있는 프로젝트는 이슈를 보는 사람이 이미 아는 곳이므로 언제나 참이다. */
        fun isReadable(project: Project): Boolean =
            project.id == current.id || readable.getOrPut(requireNotNull(project.id)) { accessControl.isAllowed(viewer, project.asResource(), Operation.READ) }

        /** [project]의 커밋과 풀 리퀘스트를 볼 수 있는지이다. 코드를 구성원에게만 연 프로젝트이면 구성원이어야 한다. */
        fun isCodeReadable(project: Project): Boolean = codeReadable.getOrPut(requireNotNull(project.id)) {
            accessControl.isAllowed(viewer, project.asResource(), Operation.READ) && (project.isCodeAccessibleMemberOnly != true || projectService.hasMember(project, viewer))
        }
    }
}
