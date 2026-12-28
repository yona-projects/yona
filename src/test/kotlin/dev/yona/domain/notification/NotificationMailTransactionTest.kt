package dev.yona.domain.notification

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import jakarta.mail.internet.MimeMessage
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.env.Environment
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 메일 서버가 응답하지 않아도 서버의 다른 일이 멈추지 않는지 검증한다. 메일을 보내는 동안 트랜잭션을 쥐지 않고, 메일 서버를 무한히 기다리지 않으며, 스케줄러의 다른 작업은 따로 돈다.
 * 시험이 트랜잭션을 열면 가려지므로 바깥 트랜잭션 없이 돌린다.
 */
class NotificationMailTransactionTest : AbstractIntegrationTest() {

    @Autowired private lateinit var scheduler: NotificationMailScheduler
    @Autowired private lateinit var mails: NotificationMailRepository
    @Autowired private lateinit var events: NotificationEventRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var transactions: TransactionTemplate
    @Autowired private lateinit var environment: Environment
    @Autowired private lateinit var tasks: ThreadPoolTaskScheduler
    @MockitoBean private lateinit var mailSender: JavaMailSender

    private val created = ArrayList<() -> Unit>()

    @AfterEach
    fun clear() { created.asReversed().forEach { it() } }

    private fun user(name: String) = users.save(User(loginId = name, name = name, email = "$name@example.com", state = UserState.ACTIVE)).also { u -> created += { users.delete(u) } }

    @Test
    fun `메일을 보내는 동안 트랜잭션을 쥐지 않고 하나가 실패해도 나머지를 보낸다`() {
        val author = user("mtauthor"); val receiver = user("mtreceiver")
        val project = projects.save(Project(owner = "mtauthor", name = "mtproject", vcs = "GIT", projectScope = ProjectScope.PUBLIC)).also { p -> created += { projects.delete(p) } }
        val issue = issues.save(Issue(project = project, number = 1, title = "제목", body = "본문", state = State.OPEN, authorId = author.id, authorLoginId = author.loginId, authorName = author.name, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
            .also { i -> created += { issues.delete(i) } }
        transactions.executeWithoutResult {
            for ((n, title) in listOf("첫째", "둘째").withIndex()) {
                val event = events.save(NotificationEvent(title = title, senderId = author.id, created = Date(System.currentTimeMillis() - 300_000 + n * 1000), resourceType = ResourceType.ISSUE_POST, resourceId = issue.id.toString(), eventType = EventType.NEW_ISSUE, newValue = "본문", receivers = mutableSetOf(receiver)))
                mails.save(NotificationMail(notificationEvent = event)); created += { events.deleteById(event.id!!) }
            }
        }
        val sent = ArrayList<Pair<String, Boolean>>()
        Mockito.doAnswer {
            val message = it.getArgument<MimeMessage>(0)
            sent += message.subject to TransactionSynchronizationManager.isActualTransactionActive()
            if (sent.size == 1) throw org.springframework.mail.MailSendException("응답이 없다")
            null
        }.`when`(mailSender).send(Mockito.any(MimeMessage::class.java))
        scheduler.sendDue()
        assertEquals(listOf("첫째" to false, "둘째" to false), sent)
        assertEquals(0, mails.count())
    }

    @Test
    fun `메일 서버의 연결과 읽기와 쓰기에 제한 시간이 있다`() {
        for (protocol in listOf("smtp", "smtps")) for (key in listOf("connectiontimeout", "timeout", "writetimeout")) {
            val value = environment.getProperty("spring.mail.properties.mail.$protocol.$key", Int::class.java)
            assertTrue(value != null && value > 0, "mail.$protocol.$key = $value")
        }
    }

    @Test
    fun `스케줄러는 작업 하나가 멈춰도 다른 작업을 돌릴 수 있다`() {
        assertTrue(tasks.scheduledThreadPoolExecutor.corePoolSize > 1, "스레드가 하나이면 멈춘 작업 뒤의 모든 작업이 멈춘다")
    }
}
