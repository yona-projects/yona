package dev.yona.observability

import dev.yona.domain.notification.NotificationMailRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 알림 메일 대기열 지표가 조회 실패를 빈 대기열과 구별하는지 검증한다. */
class BackgroundQueueMetricsTest {

    @Test
    fun `대기열을 세지 못하면 0이 아니라 값이 없음을 알린다`() {
        val mails = mock(NotificationMailRepository::class.java)
        val registry = SimpleMeterRegistry()
        BackgroundQueueMetrics(mails).bindTo(registry)
        val gauge = registry.find("yona.notification.mail.queue").gauge()!!
        `when`(mails.count()).thenReturn(3)
        assertEquals(3.0, gauge.value())
        `when`(mails.count()).thenThrow(IllegalStateException("연결 없음"))
        assertTrue(gauge.value().isNaN(), "${gauge.value()}")
    }
}
