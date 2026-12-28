package dev.yona.domain.notification

import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import jakarta.mail.internet.MimeMessage
import dev.yona.access.AccessControl
import dev.yona.access.GlobalResource
import dev.yona.access.ResourceLookup
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ResourceType
import dev.yona.config.YonaProperties
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.util.Date

/**
 * 알림 메일 대기열을 주기적으로 비우며 메일을 보낸다. v1.6 `NotificationMail.startSchedule`의 `sendMail`
 * (`app/models/NotificationMail.java:100-170`)에 해당하고, Akka 스케줄러를 `@Scheduled`로 바꿨다(D-14, D-18).
 *
 * 기동 후 `yona.notification-mail-init-delay`가 지나면 `yona.notification-mail-interval`마다 실행한다. 알림 이벤트를 만든 지
 * `yona.notification-mail-delay`가 지난 것만 보내므로 그 사이 연달아 일어난 알림을 묶을 수 있다.
 * 대기열 행은 보냈는지와 관계없이 지운다. 같은 알림을 다시 보내지 않기 위해서이며 v1.6도 그렇다.
 */
@Component
class NotificationMailScheduler(
    private val mails: NotificationMailRepository,
    private val events: NotificationEventRepository,
    private val merger: NotificationMerger,
    private val sender: NotificationMailSender,
    private val lookup: ResourceLookup,
    private val properties: YonaProperties,
    private val transactions: TransactionTemplate,
    private val jobs: dev.yona.observability.JobMetrics,
    private val users: UserRepository,
    private val accessControl: AccessControl
) {

    private val log = LoggerFactory.getLogger(javaClass)

    init {
        if (properties.notificationMailEnabled) jobs.period("notification_mail", properties.notificationMailInterval) else jobs.exclude("notification_mail")
    }

    /** 설정에 따라 주기적으로 실행한다. `yona.notification-mail-enabled`가 꺼져 있으면 아무것도 하지 않는다. */
    @Scheduled(
        initialDelayString = "#{@schedulingDelays.notificationMailInitDelayMillis}",
        fixedRateString = "#{@schedulingDelays.notificationMailIntervalMillis}"
    )
    fun scheduled() {
        if (!properties.notificationMailEnabled) return
        try {
            jobs.run("notification_mail") { sendDue() }
        } catch (e: Exception) {
            log.warn("알림 메일을 보내는 중 오류가 발생했다", e)
        }
    }

    /**
     * 보낼 때가 된 알림을 메일로 보낸다.
     *
     * 1. 만든 지 지연 시간이 지난 알림의 대기열 행을 지우고 알림 번호를 모은다.
     * 2. 알림을 읽어 같은 사용자의 상태 변경과 댓글을 묶는다.
     * 3. 대상 리소스가 아직 있는 알림만 보낸다. 하나가 실패해도 나머지는 계속 보낸다. 묶음마다 짧은 트랜잭션에서 메일을 만들고 트랜잭션 밖에서 보내, 메일 서버가 느려도
     *    데이터베이스 연결을 쥐지 않는다. 알림을 만든 뒤 읽기 권한을 잃은 사람은 이때 뺀다.
     *
     * 대기열은 [BATCH]건씩 끊어 처리한다. 메일을 오래 꺼 두어 많이 밀렸어도 메모리와 질의의 인자 수가 늘지 않고, 도중에 멈춰도 아직 지우지 않은 묶음은 다음에 보낸다.
     *
     * @param now 기준 시각. 테스트에서 지정한다
     */
    fun sendDue(now: Date = Date()) {
        val until = Date(now.time - properties.notificationMailDelay.toMillis())
        do {
            val ids = transactions.execute { extractEventIdsAndDelete(until) }.orEmpty()
            if (ids.isNotEmpty()) sendBatch(ids)
        } while (ids.size == BATCH)
    }

    private fun sendBatch(ids: List<Long>) {
        val bundles = transactions.execute {
            merger.merge(events.findAllById(ids).sortedWith(compareBy({ it.created }, { it.id })))
                .map { Bundle(requireNotNull(it.main.id), it.sources.mapNotNull { e -> e.id }, it.receivers.mapNotNull { u -> u.id }) }
        }.orEmpty()
        for (bundle in bundles) {
            try {
                transactions.execute { compose(bundle) }.orEmpty().forEach(sender::deliver)
            } catch (e: Exception) {
                log.warn("알림 메일을 보내는 중 오류가 발생했다", e)
            }
        }
    }

    /** 묶은 알림 한 건([MergedNotification])의 번호들이다. 묶은 트랜잭션이 끝난 뒤 다시 읽는 데 쓴다. */
    private class Bundle(val mainId: Long, val sourceIds: List<Long>, val receiverIds: List<Long>)

    /** [bundle]을 다시 읽어 메일을 만든다. 그 사이 알림이나 대상 리소스가 지워졌으면 비어 있다. */
    private fun compose(bundle: Bundle): List<MimeMessage> {
        val found = events.findAllById(bundle.sourceIds + bundle.mainId).associateBy { it.id }
        val main = found[bundle.mainId] ?: return emptyList()
        if (!lookup.exists(requireNotNull(main.resourceType), requireNotNull(main.resourceId))) return emptyList()
        val receivers = stillAllowed(main, bundle.receiverIds.chunked(IN_LIMIT).flatMap { users.findAllById(it) }).associateBy { it.id }
        return sender.prepare(MergedNotification(main, bundle.sourceIds.mapNotNullTo(mutableListOf()) { found[it] }, bundle.receiverIds.mapNotNullTo(LinkedHashSet()) { receivers[it] }))
    }

    /**
     * 받는 사람 가운데 지금도 대상을 읽을 수 있는 사람이다. 알림을 만든 뒤 보내기까지 시간이 지나므로 그 사이 프로젝트가 비공개로 바뀌었거나 구성원에서 빠졌으면 본문을 보내지 않는다.
     * 권한이 없는 사람에게 일부러 알리는 것(공유 해제, 가입 신청의 처리)과 대상이 이미 없어 판단할 수 없는 것(삭제)과 조직의 알림은 거르지 않는다([NotificationEvents]가 저장할 때와 같다).
     */
    private fun stillAllowed(event: NotificationEvent, receivers: Collection<User>): Collection<User> {
        val resource = lookup.get(requireNotNull(event.resourceType), requireNotNull(event.resourceId))
        val unchecked = when (event.eventType) {
            EventType.ISSUE_SHARER_CHANGED -> event.newValue.isNullOrBlank()
            EventType.MEMBER_ENROLL_REQUEST, EventType.MEMBER_ENROLL_ACCEPT, EventType.RESOURCE_DELETED -> true
            else -> resource is GlobalResource && resource.type != ResourceType.PROJECT
        }
        return if (unchecked) receivers else accessControl.readersAmong(receivers, resource)
    }

    private fun extractEventIdsAndDelete(until: Date): List<Long> {
        val ids = mutableListOf<Long>()
        for (mail in mails.findCreatedBefore(until, PageRequest.of(0, BATCH))) {
            try {
                val eventId = requireNotNull(mail.notificationEvent?.id)
                mails.delete(mail)
                ids += eventId
            } catch (e: Exception) {
                log.warn("알림 이벤트를 모으는 중 오류가 발생했다", e)
            }
        }
        mails.flush()
        return ids
    }

    private companion object {
        /** 한 번에 대기열에서 꺼내 보내는 알림 수이다. */
        const val BATCH = 500

        /** 한 질의의 `in`에 넣는 값의 최대 개수이다. SQL Server의 매개변수 한도(2,100개)를 넘지 않게 한다. */
        const val IN_LIMIT = 1000
    }
}
