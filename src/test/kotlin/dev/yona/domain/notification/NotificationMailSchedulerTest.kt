package dev.yona.domain.notification

import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.project.ProjectUser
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
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import jakarta.mail.internet.MimeMessage
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals

/**
 * 지연 시간이 지난 알림 메일 대기열을 비우며 보내는 동작을 검증한다.
 *
 * 원본: `NotificationMail.startSchedule`의 `sendMail`(`app/models/NotificationMail.java:100-170`).
 */
@Transactional
class NotificationMailSchedulerTest : AbstractIntegrationTest() {

    @Autowired private lateinit var scheduler: NotificationMailScheduler
    @Autowired private lateinit var mails: NotificationMailRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var entityManager: EntityManager
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @MockitoBean private lateinit var mailSender: JavaMailSender

    private var sequence = 0

    @BeforeEach
    fun clear() { Mockito.clearInvocations(mailSender) }

    private fun user(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "sc$n", name = "sc$n", email = "sc$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun issue(author: User): Issue {
        val p = projects.save(Project(owner = "sco${++sequence}", name = "scp$sequence", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        return issues.save(Issue(project = p, number = 1, title = "제목", body = "본문", state = State.OPEN, authorId = author.id, authorLoginId = author.loginId, authorName = author.name, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
    }

    private fun queued(sender: User, issue: Issue, receiver: User, createdAgoMillis: Long, type: EventType = EventType.NEW_ISSUE, resourceId: String = issue.id.toString()): NotificationMail {
        val event = NotificationEvent(title = "[p] 제목 (#1)", senderId = sender.id, created = Date(System.currentTimeMillis() - createdAgoMillis), resourceType = ResourceType.ISSUE_POST, resourceId = resourceId, eventType = type, newValue = "본문", receivers = mutableSetOf(receiver))
        entityManager.persist(event)
        return mails.save(NotificationMail(notificationEvent = event)).also { entityManager.flush() }
    }

    private fun sentCount() = Mockito.mockingDetails(mailSender).invocations.count { inv -> inv.method.name == "send" && inv.arguments.any { it is MimeMessage } }

    @Test
    fun `지연 시간이 지난 알림만 메일로 보내고 대기열에서 지운다`() {
        val author = user(); val receiver = user(); val i = issue(author)
        val old = queued(author, i, receiver, 200_000)
        val recent = queued(author, i, receiver, 10_000, EventType.ISSUE_STATE_CHANGED)
        scheduler.sendDue()
        assertEquals(1, sentCount())
        assertEquals(listOf(recent.id), mails.findAll().map { it.id })
        assertEquals(false, mails.existsById(old.id!!))
    }

    @Test
    fun `리소스가 지워졌으면 보내지 않지만 대기열에서는 지운다`() {
        val author = user(); val receiver = user(); val i = issue(author)
        val mail = queued(author, i, receiver, 200_000)
        issues.delete(i); entityManager.flush()
        scheduler.sendDue()
        assertEquals(0, sentCount())
        assertEquals(false, mails.existsById(mail.id!!))
    }

    @Test
    fun `알림마다 메일이 나간다`() {
        val author = user(); val receiver = user(); val i = issue(author)
        queued(author, i, receiver, 300_000); queued(author, i, receiver, 250_000, EventType.ISSUE_STATE_CHANGED)
        scheduler.sendDue()
        assertEquals(2, sentCount())
        assertEquals(0, mails.count())
    }

    @Test
    fun `보낼 것이 없어도 오류 없이 끝난다`() {
        scheduler.sendDue()
        assertEquals(0, sentCount())
    }

    @Test
    fun `밀린 대기열은 묶음으로 끊어 지우고 보낸다`() {
        val author = user(); val receiver = user(); val i = issue(author)
        queued(author, i, receiver, 900_000)
        repeat(500) { n ->
            val event = NotificationEvent(title = "t", senderId = author.id, created = Date(System.currentTimeMillis() - 300_000 + n), resourceType = ResourceType.ISSUE_POST, resourceId = i.id.toString(), eventType = EventType.NEW_ISSUE, newValue = "b")
            entityManager.persist(event); entityManager.persist(NotificationMail(notificationEvent = event))
        }
        entityManager.flush()
        var left = -1L
        Mockito.doAnswer { left = mails.count(); null }.`when`(mailSender).send(Mockito.any(MimeMessage::class.java))
        scheduler.sendDue()
        assertEquals(1L, left, "첫 묶음을 보낼 때 아직 지우지 않은 대기열이 남아 있어야 한다")
        assertEquals(0, mails.count())
    }

    @Test
    fun `보내기 전에 읽기 권한을 잃은 사람에게는 보내지 않는다`() {
        val author = user(); val member = user(); val outsider = user(); val i = issue(author)
        projectUsers.save(ProjectUser(user = member, project = i.project, role = roles.findById(RoleType.MEMBER.id).get()))
        val mail = queued(author, i, member, 200_000)
        mail.notificationEvent!!.receivers.add(outsider)
        i.project!!.projectScope = ProjectScope.PRIVATE
        entityManager.flush()
        scheduler.sendDue()
        assertEquals(listOf(member.email), bcc())
    }

    @Test
    fun `코드를 구성원에게만 연 프로젝트의 새 커밋 알림은 구성원에서 빠진 사람에게 보내지 않는다`() {
        val author = user(); val member = user(); val former = user(); val project = issue(author).project!!
        projectUsers.save(ProjectUser(user = member, project = project, role = roles.findById(RoleType.MEMBER.id).get()))
        val event = entityManager.merge(NotificationEvent(title = "푸시", senderId = author.id, created = Date(System.currentTimeMillis() - 200_000), resourceType = dev.yona.domain.enumeration.ResourceType.PROJECT, resourceId = project.id.toString(), eventType = EventType.NEW_COMMIT, newValue = "비밀 커밋", receivers = mutableSetOf(member, former)))
        entityManager.persist(NotificationMail(notificationEvent = event)); project.isCodeAccessibleMemberOnly = true; entityManager.flush()
        scheduler.sendDue()
        assertEquals(listOf(member.email), bcc())
    }

    @Test
    fun `공유를 해제한 알림과 가입 처리 알림은 권한이 없어도 보낸다`() {
        val author = user(); val outsider = user(); val i = issue(author)
        i.project!!.projectScope = ProjectScope.PRIVATE
        queued(author, i, outsider, 200_000, EventType.ISSUE_SHARER_CHANGED).notificationEvent!!.also { it.oldValue = outsider.loginId; it.newValue = null }
        queued(author, i, outsider, 190_000, EventType.MEMBER_ENROLL_ACCEPT, i.project!!.id.toString()).notificationEvent!!.also { it.resourceType = ResourceType.PROJECT; it.newValue = "ACCEPT" }
        entityManager.flush()
        scheduler.sendDue()
        assertEquals(2, sentCount())
    }

    private fun bcc() = Mockito.mockingDetails(mailSender).invocations.filter { it.method.name == "send" }.flatMap { (it.arguments[0] as MimeMessage).getRecipients(jakarta.mail.Message.RecipientType.BCC).orEmpty().map { a -> (a as jakarta.mail.internet.InternetAddress).address } }

    @Test
    fun `받는 사람이 많아도 한 질의의 인자는 천 개를 넘지 않는다`() {
        val author = user(); val i = issue(author)
        // 질의의 인자 수만 보므로 비밀번호 없는 사용자로 충분하다
        val receivers = (1..1001).map { n -> User(loginId = "scm$n", name = "scm$n", email = "scm$n@example.com", state = UserState.ACTIVE).also { entityManager.persist(it) } }
        val mail = queued(author, i, receivers.first(), 200_000)
        mail.notificationEvent!!.receivers.addAll(receivers)
        entityManager.flush(); entityManager.clear()
        val statements = dev.yona.support.QueryCounter.record { scheduler.sendDue() }
        assertEquals(1001, bcc().toSet().size)
        assertEquals(emptyList(), statements.filter { sql -> sql.count { it == '?' } > 1000 }.map { it.take(80) })
    }
}
