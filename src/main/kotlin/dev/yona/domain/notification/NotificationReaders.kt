package dev.yona.domain.notification

import dev.yona.access.AccessControl
import dev.yona.access.GlobalResource
import dev.yona.access.ProjectResource
import dev.yona.access.Resource
import dev.yona.access.ResourceLookup
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.user.User
import org.springframework.stereotype.Component

/**
 * 저장된 알림을 지금 누구에게 보여도 되는지 정한다. 알림을 만든 뒤 프로젝트가 비공개로 바뀌었거나 구성원에서 빠졌거나 코드를 구성원에게만 열었으면, 받은 사람이라도 본문을 보이지 않는다.
 * 메일을 보내기 직전, 웹의 알림 목록, REST의 최근 알림이 함께 쓴다.
 */
@Component
class NotificationReaders(private val lookup: ResourceLookup, private val accessControl: AccessControl) {

    /**
     * [receivers] 가운데 [event]의 대상을 지금도 읽을 수 있는 사람이다. 대상이 있어야 한다([ResourceLookup.exists]).
     * 권한이 없는 사람에게 일부러 알리는 것(공유 해제, 가입 신청의 처리)과 프로젝트에 남기는 삭제 알림과 조직의 알림은 거르지 않는다([NotificationEvents]가 저장할 때와 같다).
     */
    fun among(event: NotificationEvent, receivers: Collection<User>): Collection<User> {
        val resource = lookup.get(requireNotNull(event.resourceType), requireNotNull(event.resourceId))
        if (isOpen(event, resource)) return receivers
        val project = if (isCommitNote(event, resource)) resource.project else null
        // 새 커밋 알림은 커밋을 볼 수 있는 사람에게 보낸다. 받는 사람마다 구성원을 조회하지 않게 커밋 리소스로 한 번에 거른다
        return accessControl.readersAmong(receivers, if (project != null) ProjectResource("${project.id}:", ResourceType.COMMIT, project) else resource)
    }

    /** [viewer]가 받은 [event]를 목록에 보여도 되면 `true`이다. 대상이 없어졌으면 판단할 수 없어 받은 그대로 보인다(v1.6과 같다). */
    fun mayRead(event: NotificationEvent, viewer: User): Boolean {
        val resource = try { lookup.get(event.resourceType ?: return true, event.resourceId ?: return true) } catch (e: RuntimeException) { return true }
        return isOpen(event, resource) || isReadable(event, resource, viewer)
    }

    /** [viewer]가 [event]의 대상인 [resource]를 지금 읽을 수 있으면 `true`이다. 일부러 알리는 종류도 가리지 않고 본다. */
    fun isReadable(event: NotificationEvent, resource: Resource, viewer: User): Boolean =
        accessControl.isAllowed(viewer, resource, Operation.READ) && !isCommitHidden(event, resource, viewer)

    /** 받는 사람의 읽기 권한과 관계없이 알리는 알림이면 `true`이다. */
    private fun isOpen(event: NotificationEvent, resource: Resource): Boolean = when (event.eventType) {
        EventType.ISSUE_SHARER_CHANGED -> event.newValue.isNullOrBlank()
        EventType.MEMBER_ENROLL_REQUEST, EventType.MEMBER_ENROLL_ACCEPT, EventType.RESOURCE_DELETED -> true
        else -> resource is GlobalResource && resource.type != ResourceType.PROJECT
    }

    /** 새 커밋 알림은 프로젝트에 걸려 있지만 본문이 커밋 메시지이므로 코드를 볼 수 있는 사람에게만 보인다. */
    private fun isCommitHidden(event: NotificationEvent, resource: Resource, user: User): Boolean =
        isCommitNote(event, resource) && resource.project?.let { accessControl.isCodeHidden(user, it) } == true

    private fun isCommitNote(event: NotificationEvent, resource: Resource): Boolean = event.eventType == EventType.NEW_COMMIT && resource.type == ResourceType.PROJECT
}
