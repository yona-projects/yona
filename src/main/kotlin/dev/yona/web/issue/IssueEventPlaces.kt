package dev.yona.web.issue

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.issue.IssueEvent
import dev.yona.domain.issue.Milestone
import dev.yona.domain.issue.MilestoneRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.user.User
import org.springframework.stereotype.Component
import java.util.Date

/**
 * 이슈의 이벤트가 가리키는 프로젝트를 보는 사람이 볼 수 있는지 판단한다. 이슈를 옮기면 이벤트가 따라가므로, 옮긴 이슈의 이력에는 볼 수 없는 프로젝트의 이름, 라벨, 커밋이 들어 있을 수 있다.
 * 이슈 화면의 타임라인과 외부 REST의 이벤트 목록이 함께 쓴다. 옮길 때마다 이동 이벤트가 남거나 그 전의 내용이 지워지므로([dev.yona.domain.issue.IssueService.update]) 이동 이벤트로 그때의 프로젝트를 알 수 있다.
 */
@Component
class IssueEventPlaces(
    private val projectService: ProjectService, private val accessControl: AccessControl, private val milestones: MilestoneRepository, private val pullRequests: PullRequestRepository
) {

    /** 이벤트가 일어난 때의 프로젝트이다. [path]는 `소유자/이름`이고 [at]은 이슈가 그곳을 떠난 시각이다. */
    internal class Place(val path: String?, val at: Date?)

    /**
     * 지금 [current]에 있는 이슈의 [events](시간 순서)를 [viewer]에게 보일 준비를 한다.
     *
     * @param allows 사용자의 권한과 따로 더 걸 조건이다. 거짓인 프로젝트는 볼 수 없는 것으로 본다(토큰의 범위)
     */
    fun of(events: List<IssueEvent>, current: Project, viewer: User?, allows: (Project) -> Boolean = { true }): Places {
        // 이동 이벤트를 거꾸로 따라가며 이벤트가 일어난 때의 프로젝트를 찾는다. 마지막으로 옮긴 뒤의 이벤트는 지금 프로젝트의 것이다
        val places = HashMap<Long, Place>(); var place: Place? = null
        for (event in events.asReversed()) {
            place?.let { places[requireNotNull(event.id)] = it }
            if (event.eventType == EventType.ISSUE_MOVED) place = Place(event.oldValue, event.created)
        }
        fun numbers(type: EventType) = events.filter { it.eventType == type }.flatMap { listOfNotNull(it.oldValue?.toLongOrNull(), it.newValue?.toLongOrNull()) }.distinct().chunked(IDS_PER_QUERY)
        return Places(
            places, current, viewer, allows, numbers(EventType.ISSUE_MILESTONE_CHANGED).flatMap { milestones.findAllById(it) }.associateBy { requireNotNull(it.id) },
            numbers(EventType.ISSUE_REFERRED_FROM_PULL_REQUEST).flatMap { pullRequests.findAllById(it) }.associateBy { requireNotNull(it.id) }
        )
    }

    private companion object {
        /** `in` 조건 하나에 넣는 번호의 수이다. */
        const val IDS_PER_QUERY = 1000
    }

    /** 이벤트 목록 하나를 그리는 동안의 판단이다. 이벤트가 가리키는 마일스톤과 풀 리퀘스트는 한 번에 읽어 두고, 프로젝트는 한 번만 조회해 결과를 다시 쓴다. */
    inner class Places internal constructor(
        private val places: Map<Long, Place>, private val current: Project, private val viewer: User?, private val allows: (Project) -> Boolean, internal val milestones: Map<Long, Milestone>,
        internal val pullRequests: Map<Long, PullRequest>
    ) {
        private val found = HashMap<Pair<String, Date?>, Project?>()
        private val readable = HashMap<Long, Boolean>()
        private val codeReadable = HashMap<Long, Boolean>()

        /** [event]가 일어난 때의 프로젝트이다. 볼 수 없거나 없어진 프로젝트이면 `null`이다. */
        fun of(event: IssueEvent): Project? = places[event.id].let { if (it == null) current else find(it.path, it.at) }

        /** [at]에 `소유자/이름`이 [path]이던 프로젝트이다. 볼 수 없거나 없어진 프로젝트이면 `null`이다. 이름만으로는 볼 수 있는 프로젝트였는지 알 수 없으므로 없어진 것도 드러내지 않는다. */
        fun find(path: String?, at: Date?): Project? {
            val (owner, name) = path?.split("/", limit = 2)?.takeIf { it.size == 2 } ?: return null
            val key = path to at
            if (key !in found) found[key] = projectService.findByPlaceAt(owner, name, at ?: Date(0))
            return found[key]?.takeIf(::isReadable)
        }

        /** [project]를 볼 수 있는지이다. 이슈가 지금 있는 프로젝트는 이슈를 보는 사람이 이미 아는 곳이므로 언제나 참이다. */
        fun isReadable(project: Project): Boolean =
            project.id == current.id || readable.getOrPut(requireNotNull(project.id)) { allows(project) && accessControl.isAllowed(viewer, project.asResource(), Operation.READ) }

        /** [project]의 커밋과 풀 리퀘스트를 볼 수 있는지이다. 코드를 구성원에게만 연 프로젝트이면 구성원이어야 한다. */
        fun isCodeReadable(project: Project): Boolean = codeReadable.getOrPut(requireNotNull(project.id)) {
            allows(project) && accessControl.isAllowed(viewer, project.asResource(), Operation.READ) && (project.isCodeAccessibleMemberOnly != true || projectService.hasMember(project, viewer))
        }

        /**
         * [event]의 값 [value](이전 값이나 새 값)를 그대로 알려도 되면 그 값이고, 볼 수 없는 프로젝트의 것이면 `null`이다. 화면의 타임라인이 가리는 것과 같은 값을 가린다: 프로젝트의 이름, 라벨, 커밋 번호와
         * 마일스톤, 풀 리퀘스트의 번호이다. 마일스톤과 풀 리퀘스트는 번호로 프로젝트를 알 수 있고, 지워진 것의 번호는 가리키는 것이 없어 그대로 둔다.
         */
        fun visibleValue(event: IssueEvent, value: String?): String? = value?.takeIf {
            when (event.eventType) {
                EventType.ISSUE_MOVED -> find(it, event.created) != null
                EventType.ISSUE_LABEL_CHANGED -> of(event) != null
                EventType.ISSUE_REFERRED_FROM_COMMIT -> of(event)?.let(::isCodeReadable) == true
                EventType.ISSUE_MILESTONE_CHANGED -> it.toLongOrNull()?.let(milestones::get)?.project?.let(::isReadable) != false
                EventType.ISSUE_REFERRED_FROM_PULL_REQUEST -> it.toLongOrNull()?.let(pullRequests::get)?.toProject?.let(::isCodeReadable) != false
                else -> true
            }
        }
    }
}
