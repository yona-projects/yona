package dev.yona.domain.notification

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.UserRepository
import dev.yona.domain.user.User
import dev.yona.support.QueryCounter
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.EntityManager
import dev.yona.config.YonaProperties
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ResourceType
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals

/**
 * 보관 기간이 지난 알림 이벤트를 지우는 동작을 검증한다.
 *
 * 원본: `NotificationEvent.scheduleDeleteOldNotifications`(`app/models/NotificationEvent.java:1577-1597`).
 */
@Transactional
class NotificationCleanerTest : AbstractIntegrationTest() {

    @Autowired private lateinit var events: NotificationEventRepository
    @Autowired private lateinit var mails: NotificationMailRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var entityManager: EntityManager
    @Autowired private lateinit var entityManagerFactory: EntityManagerFactory
    @Autowired private lateinit var transactions: org.springframework.transaction.support.TransactionTemplate

    private fun cleaner(days: Int) = NotificationCleaner(events, mails, YonaProperties(notificationKeepTime = days), dev.yona.observability.JobMetrics(io.micrometer.core.instrument.simple.SimpleMeterRegistry(), java.time.Clock.systemUTC()), transactions)

    private fun event(daysAgo: Int) = events.save(
        NotificationEvent(title = "t$daysAgo", senderId = 1, created = Date(System.currentTimeMillis() - daysAgo * 86_400_000L), resourceType = ResourceType.ISSUE_POST, resourceId = "1", eventType = EventType.NEW_ISSUE)
    )

    @Test
    fun `보관 일수보다 오래된 알림만 지운다`() {
        val old = event(11); val recent = event(9)
        val deleted = cleaner(10).deleteOld()
        assertEquals(1, deleted)
        assertEquals(listOf(recent.id), events.findAll().map { it.id })
        assertEquals(false, events.existsById(old.id!!))
    }

    @Test
    fun `보관 일수가 0 이하이면 아무것도 지우지 않는다`() {
        event(1000)
        assertEquals(0, cleaner(-1).deleteOld())
        assertEquals(0, cleaner(0).deleteOld())
        assertEquals(1, events.count())
    }

    @Test
    fun `보내지 않은 메일 대기열이 남은 알림도 대기열과 함께 지운다`() {
        val old = event(11); val recent = event(9)
        mails.save(NotificationMail(notificationEvent = old)); val kept = mails.save(NotificationMail(notificationEvent = recent)); events.flush()
        cleaner(10).deleteOld()
        events.flush()
        assertEquals(listOf(recent.id), events.findAll().map { it.id })
        assertEquals(listOf(kept.id), mails.findAll().map { it.id })
    }

    @Test
    fun `오래된 알림을 한 건씩이 아니라 묶음으로 지운다`() {
        val receiver = users.save(User(loginId = "cleaner1", name = "cleaner1", email = "cleaner1@example.com", state = UserState.ACTIVE))
        fun statements(count: Int): Long {
            repeat(count) { val old = event(11); old.receivers.add(receiver); mails.save(NotificationMail(notificationEvent = old)) }
            events.flush(); entityManager.clear()
            return QueryCounter.count(entityManagerFactory) { assertEquals(count, cleaner(10).deleteOld()) }
        }
        assertEquals(statements(1), statements(8))
        assertEquals(0L, events.count()); assertEquals(0L, mails.count())
        assertEquals(0L, (entityManager.createNativeQuery("select count(*) from notification_event_n4user").singleResult as Number).toLong())
    }
}
