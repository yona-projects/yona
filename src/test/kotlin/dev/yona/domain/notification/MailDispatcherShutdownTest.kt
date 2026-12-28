package dev.yona.domain.notification

import dev.yona.config.YonaProperties
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.ObjectProvider
import org.springframework.mail.javamail.JavaMailSender
import java.util.Collections
import kotlin.test.assertEquals

/** 서버를 끌 때 대기 중인 메일을 버리지 않는지 검증한다. */
class MailDispatcherShutdownTest {

    @Test
    fun `서버를 끌 때 보내는 중이거나 대기 중인 메일을 마저 보낸다`() {
        val sent = Collections.synchronizedList(ArrayList<String>())
        val sender = Mockito.mock(JavaMailSender::class.java)
        Mockito.doAnswer { Thread.sleep(200); sent += it.getArgument<MimeMessage>(0).subject; null }.`when`(sender).send(Mockito.any(MimeMessage::class.java))
        @Suppress("UNCHECKED_CAST")
        val provider = Mockito.mock(ObjectProvider::class.java) as ObjectProvider<JavaMailSender>
        Mockito.`when`(provider.ifAvailable).thenReturn(sender)
        val dispatcher = MailDispatcher(MailTransport(provider, YonaProperties()))
        for (subject in listOf("첫째", "둘째")) dispatcher.sendAsync("시험", MimeMessage(Session.getInstance(java.util.Properties())).also { it.subject = subject })
        dispatcher.shutdown()
        assertEquals(listOf("첫째", "둘째"), sent.toList())
    }
}
