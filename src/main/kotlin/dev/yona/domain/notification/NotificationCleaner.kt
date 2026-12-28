package dev.yona.domain.notification

import dev.yona.config.YonaProperties
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.util.Date

/**
 * 보관 기간이 지난 알림 이벤트를 지운다. v1.6 `NotificationEvent.scheduleDeleteOldNotifications`
 * (`app/models/NotificationEvent.java:1577-1597`)에 해당한다.
 *
 * `yona.notification-keep-time`(일)이 0보다 클 때만 동작한다. 기동 1분 뒤부터 하루에 한 번 실행한다.
 */
@Component
class NotificationCleaner(
    private val events: NotificationEventRepository,
    private val mails: NotificationMailRepository,
    private val properties: YonaProperties,
    private val jobs: dev.yona.observability.JobMetrics,
    private val transactions: TransactionTemplate
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 하루에 한 번 정리한다. 보관 기간을 정하지 않았으면 아무것도 하지 않는다. */
    @Scheduled(initialDelay = 60_000, fixedRate = 86_400_000)
    fun scheduled() {
        try {
            val deleted = jobs.run("notification_cleanup") { deleteOld() }
            if (deleted > 0) log.info("보관 기간이 지난 알림 이벤트를 {}건 지웠다", deleted)
        } catch (e: Exception) {
            log.warn("오래된 알림 이벤트를 지우지 못했다", e)
        }
    }

    /**
     * 만든 지 보관 일수가 지난 알림 이벤트를 지운다. 메일 발송을 끈 사이트에는 보내지 않은 대기열 행이 남아 있고 외래 키로 이벤트를 가리키므로 먼저 지운다.
     * 본문이 큰 이벤트를 읽지 않고 번호만 [BATCH]건씩 읽어 묶음마다 따로 확정하므로, 오래 쌓인 사이트에서 처음 켜도 메모리와 잠금이 늘지 않는다.
     *
     * @param now 기준 시각. 테스트에서 지정한다
     * @return 지운 이벤트 수
     */
    fun deleteOld(now: Date = Date()): Int {
        val days = properties.notificationKeepTime
        if (days <= 0) return 0
        val threshold = Date(now.time - days * 86_400_000L)
        var total = 0
        do {
            val deleted = transactions.execute { deleteBatch(threshold) } ?: 0
            total += deleted
        } while (deleted == BATCH)
        return total
    }

    private fun deleteBatch(threshold: Date): Int {
        val ids = events.findIdsCreatedBefore(threshold, PageRequest.of(0, BATCH))
        if (ids.isEmpty()) return 0
        mails.deleteByEventIds(ids)
        events.deleteReceivers(ids)
        events.deleteAllByIdInBatch(ids)
        return ids.size
    }

    private companion object {
        /** 한 번에 지우는 이벤트 수이다. */
        const val BATCH = 500
    }
}
