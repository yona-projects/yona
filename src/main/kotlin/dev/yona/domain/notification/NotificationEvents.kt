package dev.yona.domain.notification

import dev.yona.access.AccessControl
import dev.yona.access.GlobalResource
import dev.yona.access.ResourceLookup
import dev.yona.config.YonaProperties
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.misc.UnwatchRepository
import dev.yona.domain.misc.WatchRepository
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.io.LineEnding
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * 새로 만들 알림 이벤트이다. v1.6 `NotificationEvent`의 `createFrom`과 각 `after…`가 채우던 값이다.
 *
 * @property sender 이벤트를 일으킨 사용자
 * @property resourceType 이벤트가 걸린 리소스 종류
 * @property resourceId 그 리소스의 번호
 * @property receivers 받을 사용자(저장하기 전에 읽기 권한과 프로젝트 알림 설정으로 거른다)
 */
data class NewNotification(
    val sender: User, val resourceType: ResourceType, val resourceId: String, val eventType: EventType, val title: String?,
    val oldValue: String?, val newValue: String?, val receivers: Collection<User>
) {
    /** 앞뒤의 값을 같은 줄바꿈으로 맞춘다. 표기가 다르면 메일이 모든 줄을 바뀐 것으로 표시한다(I-752). */
    fun sameLineEnding(): NewNotification = copy(oldValue = oldValue?.let(LineEnding::unix), newValue = newValue?.let(LineEnding::unix))
}

/**
 * 알림 이벤트를 저장한다. v1.6 `NotificationEvent.add`, `addWithoutSkipEvent`, `filterReceivers`, `deleteBy`
 * (`app/models/NotificationEvent.java:400-520`)에 해당한다. 이벤트마다 메일로 보낼 대기열 행(`notification_mail`)도 함께 만든다.
 */
@Service
class NotificationEvents(
    private val events: NotificationEventRepository,
    private val mails: NotificationMailRepository,
    private val watches: WatchRepository,
    private val unwatches: UnwatchRepository,
    private val projectNotifications: UserProjectNotificationRepository,
    private val lookup: ResourceLookup,
    private val accessControl: AccessControl,
    private val properties: YonaProperties,
    private val exclusions: NotificationExclusions
) {

    /**
     * 이벤트를 저장한다. 같은 리소스의 직전 이벤트가 설정한 시간(`notificationDraftTime`) 안에 같은 사용자가 만든 같은 종류이면 합친다.
     * A→B 다음에 B→C이면 A→C 하나가 되고, B→A이면 둘 다 없어진다. 서로 다른 일을 알리는 종류([NEVER_MERGED])는 합치지 않는다. 거른 수신자가 없으면 저장하지 않는다.
     *
     * @return 저장한 이벤트. 저장하지 않았으면 `null`
     */
    @Transactional
    fun add(given: NewNotification): NotificationEvent? {
        val note = given.sameLineEnding()
        var oldValue = note.oldValue
        lastEvent(note)?.takeIf { note.eventType !in NEVER_MERGED && sameUserAndType(note, it) }?.let { last ->
            // 직전이 A -> B이고 지금이 B -> C이면 A -> C로 합친다.
            oldValue = last.oldValue
            delete(last)
            // A -> B 다음의 B -> A는 둘 다 지운다.
            if (oldValue == note.newValue) return null
        }
        val excluded = exclusions.current()
        val receivers = filterReceivers(note).filter { it.id !in excluded }
        if (receivers.isEmpty()) return null
        return save(note, oldValue, receivers)
    }

    /**
     * [sender]의 [eventType] 알림을 [add]로 저장하면 직전 것과 합쳐지면서 이전 값이 될 값이다. 합쳐지지 않으면 [oldValue]이다. 이전 값과 견주어 받을 사람을 정할 때 쓴다. 바로 앞의 값과 견주면 앞의 알림에서 받기로
     * 했던 사람이 합쳐지면서 빠진다(I-123).
     */
    @Transactional(readOnly = true)
    fun mergedOldValue(type: ResourceType, resourceId: String, eventType: EventType, sender: User, oldValue: String?): String? {
        val last = mergeable(type, resourceId, eventType, sender) ?: return oldValue
        return last.oldValue
    }

    /** [sender]의 [eventType] 알림을 [add]로 저장하면 지워질 직전 알림을 받기로 한 사용자이다. 합쳐지지 않으면 비어 있다. 일부에게만 알리는 변경이 모두에게 알린 앞의 변경을 지우지 않게 할 때 쓴다. */
    @Transactional(readOnly = true)
    fun mergedReceivers(type: ResourceType, resourceId: String, eventType: EventType, sender: User): Set<User> =
        mergeable(type, resourceId, eventType, sender)?.receivers?.toSet().orEmpty()

    private fun mergeable(type: ResourceType, resourceId: String, eventType: EventType, sender: User): NotificationEvent? {
        val note = NewNotification(sender, type, resourceId, eventType, null, null, null, emptyList())
        return lastEvent(note)?.takeIf { eventType !in NEVER_MERGED && sameUserAndType(note, it) }
    }

    /**
     * 리소스에 걸린 [eventType] 이벤트의 새 값을 바꾼다. 받은 메일의 본문을 정리한 뒤 알림 내용을 맞출 때 쓴다.
     * 이벤트를 저장하지 않았으면(받을 사람이 없었으면) 아무 일도 하지 않는다.
     */
    @Transactional
    fun replaceNewValue(type: ResourceType, resourceId: String, eventType: EventType, newValue: String?) {
        events.findByResourceTypeAndResourceId(type, resourceId).filter { it.eventType == eventType }.forEach {
            it.newValue = newValue
            events.save(it)
        }
    }

    /**
     * 연달아 일어난 변경을 합치지 않는 방식이다(공유자, 라벨 변경). 직전 이벤트의 값을 정확히 되돌릴 때만 직전 이벤트를 지우고 저장하지 않는다.
     * 수신자는 공유자를 추가하는 이벤트(`ISSUE_SHARER_CHANGED`에서 이전 값이 비고 새 값이 있는 경우)일 때만 거른다.
     */
    @Transactional
    fun addWithoutSkip(given: NewNotification): NotificationEvent? {
        val note = given.sameLineEnding()
        lastEvent(note)?.takeIf { sameUserAndType(note, it) && note.oldValue == it.newValue && note.newValue == it.oldValue }?.let {
            delete(it)
            return null
        }
        val addingSharer = note.eventType == EventType.ISSUE_SHARER_CHANGED && note.oldValue.isNullOrBlank() && !note.newValue.isNullOrBlank()
        val receivers = if (addingSharer) filterReceivers(note) else note.receivers.toList()
        if (receivers.isEmpty()) return null
        return save(note, note.oldValue, receivers)
    }

    /**
     * 리소스에 걸린 [eventType] 이벤트 가운데 다음 알림과 합칠 수 있는 최근 것을 지운다. 합치면 이전 값이 다음 알림에 실리므로, 이전 값을 새로 받을 사람에게 알리면 안 될 때 쓴다.
     */
    @Transactional
    fun forgetRecent(type: ResourceType, resourceId: String, eventType: EventType) {
        val since = draftSince()
        events.findByResourceTypeAndResourceId(type, resourceId).filter { it.eventType == eventType && it.created?.before(since) != true }.forEach { delete(it) }
    }

    /** 리소스에 걸린 이벤트와 대기열을 모두 지운다. */
    @Transactional
    fun deleteBy(type: ResourceType, resourceId: String) {
        events.findByResourceTypeAndResourceId(type, resourceId).forEach { delete(it) }
    }

    private fun lastEvent(note: NewNotification): NotificationEvent? =
        events.findFirstByResourceIdAndResourceTypeAndCreatedAfterOrderByIdDesc(note.resourceId, note.resourceType, draftSince())

    /** 이 시각 뒤의 이벤트는 다음 것과 합칠 수 있다. */
    private fun draftSince() = Date(System.currentTimeMillis() - properties.notificationDraftTime.toMillis())

    private fun sameUserAndType(note: NewNotification, last: NotificationEvent) = last.eventType == note.eventType && last.senderId == note.sender.id

    private fun save(note: NewNotification, oldValue: String?, receivers: Collection<User>): NotificationEvent {
        val event = events.save(
            NotificationEvent(
                title = note.title, senderId = note.sender.id, created = Date(), resourceType = note.resourceType, resourceId = note.resourceId,
                eventType = note.eventType, oldValue = oldValue, newValue = note.newValue, receivers = LinkedHashSet(receivers)
            )
        )
        mails.save(NotificationMail(notificationEvent = event))
        return event
    }

    private fun delete(event: NotificationEvent) {
        mails.deleteAll(mails.findByNotificationEventId(requireNotNull(event.id)))
        events.delete(event)
        events.flush()
    }

    /**
     * 수신자 중 아이디가 없거나, 이벤트의 리소스를 읽을 수 없거나, 프로젝트를 구독 중이면서 이 종류의 알림을 끈 사용자를 뺀다
     * (프로젝트를 구독하지 않으면 설정과 관계없이 남긴다). 프로젝트에 속하지 않은 리소스(조직 등)는 거르지 않는다.
     */
    private fun filterReceivers(note: NewNotification): List<User> {
        val resource = lookup.get(note.resourceType, note.resourceId)
        val project: Project = (if (resource is GlobalResource) null else resource.project) ?: return note.receivers.toList()
        val projectId = requireNotNull(project.id)
        // 받는 사람마다 조회하지 않도록 프로젝트의 구독, 구독 해제, 이 종류의 알림을 끈 설정을 한 번씩만 읽는다
        val muted = projectNotifications.findByProjectIdAndNotificationTypeAndAllowed(projectId, note.eventType, false).mapNotNullTo(HashSet()) { it.user?.id }
        val watching = if (muted.isEmpty()) emptySet() else
            watches.findByResourceTypeAndResourceId(ResourceType.PROJECT, projectId.toString()).mapNotNullTo(HashSet()) { it.user?.id } -
                unwatches.findByResourceTypeAndResourceId(ResourceType.PROJECT, projectId.toString()).mapNotNullTo(HashSet()) { it.user?.id }
        return accessControl.readersAmong(note.receivers.filter { it.loginId != null && it.id != null && !(it.id in muted && it.id in watching) }, resource)
    }

    private companion object {
        /** 이전 값이 바뀌기 전의 상태가 아니라 판정이나 리뷰어이고 본문이 있는 이력이라 합치면 앞의 알림을 잃는 종류이다(`decisions.md` D-35 10번). 리뷰 요청은 받는 사람이 요청마다 다르므로 합치면 앞사람이 받지 못한다.
         * 삭제, 새 커밋, 가입 승인은 프로젝트나 조직에 걸리는 알림이라 리소스가 같아도 서로 다른 일이다. v1.6은 합쳐서 앞의 알림이 지워졌다(D-162). */
        val NEVER_MERGED = setOf(
            EventType.PULL_REQUEST_REVIEW_SUBMITTED, EventType.PULL_REQUEST_REVIEW_DISMISSED, EventType.PULL_REQUEST_REVIEW_REQUESTED,
            EventType.RESOURCE_DELETED, EventType.NEW_COMMIT, EventType.MEMBER_ENROLL_ACCEPT, EventType.ORGANIZATION_MEMBER_ENROLL_ACCEPT
        )
    }
}
