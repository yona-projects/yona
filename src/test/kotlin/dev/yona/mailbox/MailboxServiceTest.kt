package dev.yona.mailbox

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.PropertyName
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.misc.PropertyService
import dev.yona.domain.notification.MailDispatcher
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import jakarta.mail.Folder
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.util.Date
import java.util.Properties
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * IMAP 서버에 연결해 새 메일을 가져와 처리하는 서비스를 인메모리 IMAP 서버(GreenMail)로 검증한다.
 * 원본: `mailbox.MailboxService`(`app/mailbox/MailboxService.java`). 트랜잭션 없이 실제로 커밋하며 확인한다.
 */
@SpringBootTest(properties = ["spring.jpa.hibernate.ddl-auto=create-drop", "yona.notification-mail-enabled=false", "yona.background-async=false", "yona.update.interval=0", "yona.mailbox-require-sender-authentication=false", "yona.secret=test-secret", "yona.smtp.user=yona@mail.test", "yona.imap.user=yona@mail.test", "yona.imap.password=pw", "yona.imap.host=127.0.0.1", "yona.imap.use=true", "yona.imap.ssl=false"])
class MailboxServiceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var boot: MailboxService
    @Autowired private lateinit var handler: MailHandler
    @Autowired private lateinit var diagnostics: dev.yona.domain.site.DiagnosticService
    @Autowired private lateinit var propertyRepository: dev.yona.domain.misc.PropertyRepository
    private lateinit var mailbox: MailboxService
    @Autowired private lateinit var properties: PropertyService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var issues: IssueRepository
    @MockitoBean private lateinit var dispatcher: MailDispatcher

    companion object {
        private val greenMail = GreenMail(ServerSetup(0, "127.0.0.1", "imap")).also {
            it.setUser("yona@mail.test", "yona@mail.test", "pw")
            it.start()
        }

        @JvmStatic
        @DynamicPropertySource
        fun imap(registry: DynamicPropertyRegistry) {
            registry.add("yona.imap.port") { greenMail.imap.port }
        }

        @JvmStatic
        @AfterAll
        fun shutdown() = greenMail.stop()
    }

    private lateinit var sender: User
    private lateinit var project: Project

    @BeforeEach
    fun setUp() {
        // 서버가 준비되면 자동으로 시작한 서비스는 멈추고, 테스트마다 새 서비스를 쓴다.
        boot.stop()
        propertyRepository.deleteAll()
        mailbox = MailboxService(
            dev.yona.config.YonaProperties(
                backgroundAsync = false, mailboxPollingInterval = java.time.Duration.ofHours(1),
                imap = dev.yona.config.YonaProperties.Imap(use = true, host = "127.0.0.1", user = "yona@mail.test", password = "pw", port = greenMail.imap.port, ssl = false)
            ),
            properties, handler, users
        )
        greenMail.purgeEmailFromAllMailboxes()
        val tag = UUID.randomUUID().toString().take(8)
        val salt = LegacyPasswordHasher.generateSalt()
        sender = users.save(User(loginId = "mb$tag", name = "수신$tag", email = "mb$tag@corp.test", state = UserState.ACTIVE, createdDate = Date(), passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        project = projects.save(Project(owner = sender.loginId, name = "mailbox-$tag", vcs = "GIT", projectScope = ProjectScope.PRIVATE, createdDate = Date()))
        projectUsers.save(ProjectUser(user = sender, project = project, role = roles.findById(RoleType.MEMBER.id).get()))
    }

    @AfterEach
    fun tearDown() = mailbox.stop()

    private fun deliver(id: String, subject: String) {
        val mail = MailFixtures.mail("<$id@m>", sender.email!!, listOf("yona+${project.owner}/${project.name}@mail.test"), subject, "내용 $subject")
        greenMail.setUser("yona@mail.test", "yona@mail.test", "pw").deliver(mail)
    }

    private fun titles() = issues.findAll().filter { it.project?.id == project.id }.mapNotNull { it.title }.sorted()

    private fun awaitTitles(expected: List<String>) {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            if (titles() == expected) return
            Thread.sleep(100)
        }
        assertEquals(expected, titles())
    }

    private fun uidOfFirstFolderState(): Pair<Long, Long> {
        val store = Session.getInstance(Properties()).getStore("imap")
        store.connect("127.0.0.1", greenMail.imap.port, "yona@mail.test", "pw")
        try {
            val folder = store.getFolder("inbox") as org.eclipse.angus.mail.imap.IMAPFolder
            folder.open(Folder.READ_ONLY)
            return folder.uidValidity to folder.uidNext
        } finally {
            store.close()
        }
    }

    // --- 시작 ---

    @Test
    fun `호스트를 설정하지 않으면 시작하지 않는다`() {
        val unconfigured = MailboxService(
            dev.yona.config.YonaProperties(), properties, org.mockito.Mockito.mock(MailHandler::class.java), users
        )
        unconfigured.start()
        assertFalse(unconfigured.running)
    }

    @Test
    fun `꺼 두면 시작하지 않는다`() {
        val off = MailboxService(
            dev.yona.config.YonaProperties(imap = dev.yona.config.YonaProperties.Imap(use = false, host = "127.0.0.1", user = "a", password = "b")),
            properties, org.mockito.Mockito.mock(MailHandler::class.java), users
        )
        off.start()
        assertFalse(off.running)
    }

    @Test
    fun `사용자나 비밀번호가 없으면 연결하지 못하고 시작하지 않는다`() {
        val missing = MailboxService(
            dev.yona.config.YonaProperties(imap = dev.yona.config.YonaProperties.Imap(host = "127.0.0.1")),
            properties, org.mockito.Mockito.mock(MailHandler::class.java), users
        )
        missing.start()
        assertFalse(missing.running)
    }

    @Test
    fun `서버에 연결하지 못하면 일정 간격으로 다시 시도해 서버가 살아나면 시작한다 (R-61-8, v1_6은 다시 시도하지 않았다)`() {
        val port = java.net.ServerSocket(0).use { it.localPort }
        val retrying = MailboxService(
            dev.yona.config.YonaProperties(
                backgroundAsync = false, mailboxPollingInterval = java.time.Duration.ofMillis(200),
                imap = dev.yona.config.YonaProperties.Imap(use = true, host = "127.0.0.1", user = "late@mail.test", password = "pw", port = port, ssl = false)
            ),
            properties, handler, users
        )
        retrying.start()
        assertFalse(retrying.running, "서버가 없으면 처음에는 시작하지 못한다")
        val late = GreenMail(ServerSetup(port, "127.0.0.1", "imap")).also { it.setUser("late@mail.test", "late@mail.test", "pw"); it.start() }
        try {
            val deadline = System.currentTimeMillis() + 15_000
            while (!retrying.running && System.currentTimeMillis() < deadline) Thread.sleep(100)
            assertTrue(retrying.running, "서버가 살아난 뒤 다시 시도해 시작해야 한다")
        } finally {
            retrying.stop(); late.stop()
        }
    }

    @Test
    fun `설정이 틀려 인증에 실패하면 다시 시도하지 않는다 (R-61-8)`() {
        val wrong = MailboxService(
            dev.yona.config.YonaProperties(
                backgroundAsync = false, mailboxPollingInterval = java.time.Duration.ofMillis(100),
                imap = dev.yona.config.YonaProperties.Imap(use = true, host = "127.0.0.1", user = "yona@mail.test", password = "wrong", port = greenMail.imap.port, ssl = false)
            ),
            properties, handler, users
        )
        wrong.start()
        Thread.sleep(600)
        assertFalse(wrong.running)
        assertEquals(0, wrong.pendingRetries, "계정이 잠기지 않도록 인증 실패는 다시 시도하지 않는다")
        wrong.stop()
    }

    @Test
    fun `처음 시작하면 UID 유효값과 지금까지의 마지막 UID를 기록하고 이미 있던 메일은 처리하지 않는다 (R-61-5)`() {
        deliver("old1", "예전 메일")
        mailbox.start()
        assertTrue(mailbox.running)
        val (validity, next) = uidOfFirstFolderState()
        assertEquals(validity, properties.getLong(PropertyName.MAILBOX_LAST_UID_VALIDITY))
        assertEquals(next - 1, properties.getLong(PropertyName.MAILBOX_LAST_SEEN_UID), "v1.6은 마지막 UID를 기록하지 않아 폴링이 영원히 메일을 처리하지 못했다")
        assertEquals(emptyList(), titles())
    }

    // --- 새 메일 ---

    @Test
    fun `시작한 뒤 도착한 메일은 바로 처리하고 마지막으로 본 UID를 갱신한다`() {
        mailbox.start()
        deliver("new1", "새 메일")
        awaitTitles(listOf("새 메일"))
        val (_, next) = uidOfFirstFolderState()
        val deadline = System.currentTimeMillis() + 5_000
        while (properties.getLong(PropertyName.MAILBOX_LAST_SEEN_UID) != next - 1 && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertEquals(next - 1, properties.getLong(PropertyName.MAILBOX_LAST_SEEN_UID))
    }

    @Test
    fun `멈춘 사이 도착한 메일은 다시 시작할 때 UID 순서대로 처리한다`() {
        deliver("seed", "먼저 본 메일")
        val (validity, next) = uidOfFirstFolderState()
        properties.set(PropertyName.MAILBOX_LAST_UID_VALIDITY, validity)
        properties.set(PropertyName.MAILBOX_LAST_SEEN_UID, next - 1)
        deliver("gap1", "사이 첫째")
        deliver("gap2", "사이 둘째")
        mailbox.start()
        awaitTitles(listOf("사이 둘째", "사이 첫째"))
        assertEquals(next + 1, properties.getLong(PropertyName.MAILBOX_LAST_SEEN_UID))
    }

    @Test
    fun `UID 유효값이 달라졌으면 지난 메일을 처리하지 않고 새 값을 기록한다`() {
        deliver("v1", "무시할 메일")
        properties.set(PropertyName.MAILBOX_LAST_UID_VALIDITY, 12345L)
        properties.set(PropertyName.MAILBOX_LAST_SEEN_UID, 0L)
        mailbox.start()
        assertEquals(emptyList(), titles())
        val (validity, next) = uidOfFirstFolderState()
        assertEquals(validity, properties.getLong(PropertyName.MAILBOX_LAST_UID_VALIDITY))
        assertEquals(next - 1, properties.getLong(PropertyName.MAILBOX_LAST_SEEN_UID), "다른 편지함의 옛 UID가 아니라 지금 편지함의 마지막 UID로 다시 기록한다")
    }

    @Test
    fun `마지막으로 본 UID는 줄어들지 않는다`() {
        properties.set(PropertyName.MAILBOX_LAST_SEEN_UID, 10L)
        mailbox.updateLastSeenUid(7)
        assertEquals(10L, properties.getLong(PropertyName.MAILBOX_LAST_SEEN_UID))
        mailbox.updateLastSeenUid(12)
        assertEquals(12L, properties.getLong(PropertyName.MAILBOX_LAST_SEEN_UID))
    }

    // --- 폴링 ---

    @Test
    fun `폴링은 새 메일을 가져와 처리하고 폴더를 닫는다`() {
        // 마지막으로 본 UID 기록이 없으면 폴링은 아무것도 처리하지 않는다(v1.6과 같다, R-61). 이미 쓰던 편지함으로 시작한다.
        val (validity, next) = uidOfFirstFolderState()
        properties.set(PropertyName.MAILBOX_LAST_UID_VALIDITY, validity)
        properties.set(PropertyName.MAILBOX_LAST_SEEN_UID, next - 1)
        mailbox.useIdle = false
        mailbox.start()
        deliver("poll1", "폴링 메일")
        mailbox.pollOnce()
        awaitTitles(listOf("폴링 메일"))
        // 폴링으로 받을 때는 수신 대기 스레드가 없어도 진단이 이상을 알리지 않는다. v1.6은 "초기화되지 않았다"고 잘못 알렸다(R-55-5, R-61-6)
        assertEquals(emptyList(), mailbox.diagnose())
    }

    // --- 진단 ---

    @Test
    fun `기록이 없는 새 설치에서도 폴링은 시작한 뒤 도착한 메일을 처리한다 (R-61-5, v1_6은 영원히 처리하지 못했다)`() {
        deliver("before", "시작 전 메일")
        mailbox.useIdle = false
        mailbox.start()
        deliver("poll0", "시작 뒤 메일")
        mailbox.pollOnce()
        awaitTitles(listOf("시작 뒤 메일"))
    }

    @Test
    fun `수신 대기 중이면 문제가 없고 멈추면 알린다`() {
        assertEquals(emptyList(), mailbox.diagnose())
        mailbox.start()
        assertEquals(emptyList(), mailbox.diagnose())
        mailbox.stop()
        assertEquals(listOf("The Email Receiver is not running"), mailbox.diagnose())
    }

    @Test
    fun `수신 서버를 설정하지 않았으면 진단 점검이 없다`() {
        val unconfigured = MailboxService(dev.yona.config.YonaProperties(), properties, org.mockito.Mockito.mock(MailHandler::class.java), users)
        assertEquals(emptyList(), unconfigured.diagnose())
    }

    @Test
    fun `진단 화면의 점검에 수신 상태가 들어간다`() {
        // 서버가 준비될 때 자동으로 시작한 서비스를 setUp에서 멈췄다.
        assertTrue(diagnostics.checkAll().contains("The Email Receiver is not running"), diagnostics.checkAll().toString())
    }

    // --- 끊김과 일시 오류 ---

    /** 받은 연결을 메일 서버로 이어 주다가 [drop]으로 한꺼번에 끊는 중계기이다. */
    private class Relay(private val target: Int) : AutoCloseable {
        private val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        private val sockets = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()
        val port: Int = server.localPort

        /** 아직 열려 있는 연결의 수이다. */
        val open: Int get() = sockets.count { !it.isClosed }

        init {
            Thread.ofVirtual().start {
                runCatching {
                    while (true) {
                        val client = server.accept(); val upstream = java.net.Socket("127.0.0.1", target)
                        sockets += client; sockets += upstream
                        for ((from, to) in listOf(client to upstream, upstream to client)) Thread.ofVirtual().start { runCatching { from.getInputStream().transferTo(to.getOutputStream()) }; from.close(); to.close() }
                    }
                }
            }
        }

        fun drop() { sockets.forEach { it.close() }; sockets.clear() }

        override fun close() { server.close(); drop() }
    }

    @Test
    fun `연결이 끊겼다 이어져도 그사이와 그 뒤에 온 메일을 처리한다`() {
        Relay(greenMail.imap.port).use { relay ->
            val dropped = MailboxService(
                dev.yona.config.YonaProperties(
                    backgroundAsync = false, mailboxPollingInterval = java.time.Duration.ofMillis(200),
                    imap = dev.yona.config.YonaProperties.Imap(use = true, host = "127.0.0.1", user = "yona@mail.test", password = "pw", port = relay.port, ssl = false)
                ),
                properties, handler, users
            )
            try {
                dropped.start()
                deliver("d1", "끊기기 전"); awaitTitles(listOf("끊기기 전"))
                relay.drop(); deliver("d2", "끊긴 사이")
                awaitTitles(listOf("끊기기 전", "끊긴 사이").sorted())
                deliver("d3", "이어진 뒤")
                awaitTitles(listOf("끊기기 전", "끊긴 사이", "이어진 뒤").sorted())
            } finally {
                dropped.stop()
            }
        }
    }

    @Test
    fun `폴링 중 데이터베이스 오류가 나도 다음 폴링을 이어 간다`() {
        val failing = org.mockito.Mockito.mock(PropertyService::class.java) { throw org.springframework.dao.TransientDataAccessResourceException("잠깐 끊김") }
        val service = MailboxService(
            dev.yona.config.YonaProperties(
                backgroundAsync = false,
                imap = dev.yona.config.YonaProperties.Imap(use = true, host = "127.0.0.1", user = "yona@mail.test", password = "pw", port = greenMail.imap.port, ssl = false)
            ),
            failing, handler, users
        )
        // 예외가 밖으로 나가면 예약 실행기가 이 일을 다시 실행하지 않는다
        try { service.pollOnce() } finally { service.stop() }
    }

    @Test
    fun `앞의 메일을 처리하지 못했으면 다음 메일이 올 때 함께 처리한다`() {
        val real = org.springframework.test.util.AopTestUtils.getUltimateTargetObject<MailHandler>(handler)
        var failures = 0
        val flaky = org.mockito.Mockito.mock(MailHandler::class.java) { call ->
            val message = call.arguments[0] as jakarta.mail.internet.MimeMessage
            if (message.subject == "실패할 메일" && failures++ == 0) throw org.springframework.dao.TransientDataAccessResourceException("잠깐 끊김")
            @Suppress("UNCHECKED_CAST") real.handle(message, call.arguments[1] as () -> Unit)
            null
        }
        val service = MailboxService(
            dev.yona.config.YonaProperties(backgroundAsync = false, imap = dev.yona.config.YonaProperties.Imap(use = true, host = "127.0.0.1", user = "yona@mail.test", password = "pw", port = greenMail.imap.port, ssl = false)),
            properties, flaky, users
        )
        try {
            service.start()
            deliver("f1", "실패할 메일")
            val end = System.currentTimeMillis() + 10_000; while (failures == 0 && System.currentTimeMillis() < end) Thread.sleep(50)
            deliver("f2", "다음 메일")
            awaitTitles(listOf("다음 메일", "실패할 메일"))
        } finally { service.stop() }
    }

    private fun service(port: Int, readTimeoutMillis: Int) = MailboxService(
        dev.yona.config.YonaProperties(
            backgroundAsync = false, mailboxPollingInterval = java.time.Duration.ofHours(1),
            imap = dev.yona.config.YonaProperties.Imap(use = true, host = "127.0.0.1", user = "yona@mail.test", password = "pw", port = port, ssl = false)
        ),
        properties, handler, users
    ).also { it.readTimeoutMillis = readTimeoutMillis }

    @Test
    fun `응답하지 않는 서버를 끝없이 기다리지 않고 다시 시도한다`() {
        java.net.ServerSocket(0).use { silent ->
            val service = service(silent.localPort, readTimeoutMillis = 300)
            val starting = Thread.ofVirtual().start { service.start() }
            starting.join(5_000)
            val finished = !starting.isAlive
            try { assertTrue(finished, "서버가 연결만 받고 응답하지 않으면 시작하는 스레드가 영원히 멈춘다"); assertTrue(service.pendingRetries > 0) } finally { starting.interrupt(); service.stop() }
        }
    }

    @Test
    fun `IDLE로 기다리다 제한 시간이 지나면 다시 연결해 계속 받는다`() {
        mailbox = service(greenMail.imap.port, readTimeoutMillis = 700)
        mailbox.start()
        Thread.sleep(2_500)
        assertEquals(emptyList(), mailbox.diagnose(), "조용한 동안에도 수신 스레드가 살아 있어야 한다")
        deliver("after-timeout", "조용한 뒤의 메일")
        awaitTitles(listOf("조용한 뒤의 메일"))
    }

    @Test
    fun `연결과 읽기와 쓰기의 제한 시간을 쓰는 프로토콜의 이름으로 준다`() {
        for ((ssl, protocol) in listOf(true to "imaps", false to "imap")) {
            val settings = service(1, readTimeoutMillis = 1234).sessionProperties(ssl)
            assertEquals(protocol, settings.getProperty("mail.store.protocol"))
            assertEquals("1234", settings.getProperty("mail.$protocol.timeout"))
            for (key in listOf("connectiontimeout", "writetimeout")) assertTrue(settings.getProperty("mail.$protocol.$key").toInt() > 0, "$protocol.$key")
        }
    }

    @Test
    fun `밀린 메일을 처리하는 동안 온 메일도 바로 처리한다`() {
        deliver("backlog0", "본 메일"); val (validity, next) = uidOfFirstFolderState()
        properties.set(PropertyName.MAILBOX_LAST_UID_VALIDITY, validity); properties.set(PropertyName.MAILBOX_LAST_SEEN_UID, next - 1)
        deliver("backlog1", "밀린 메일")
        val subjects = java.util.Collections.synchronizedList(ArrayList<String>())
        val handling = org.mockito.Mockito.mock(MailHandler::class.java) { call ->
            val message = call.arguments[0] as jakarta.mail.internet.MimeMessage
            // 처리하는 동안 새 메일이 오고, 이어지는 명령의 응답으로 서버가 그것을 알린다
            if (message.subject == "밀린 메일") { deliver("backlog2", "그사이 온 메일"); (message.folder as org.eclipse.angus.mail.imap.IMAPFolder).doCommand { it.noop(); null } }
            subjects += message.subject
            @Suppress("UNCHECKED_CAST") (call.arguments[1] as () -> Unit)()
            null
        }
        val service = MailboxService(
            dev.yona.config.YonaProperties(backgroundAsync = false, imap = dev.yona.config.YonaProperties.Imap(use = true, host = "127.0.0.1", user = "yona@mail.test", password = "pw", port = greenMail.imap.port, ssl = false)),
            properties, handling, users
        )
        try {
            service.start()
            val end = System.currentTimeMillis() + 5_000; while (subjects.size < 2 && System.currentTimeMillis() < end) Thread.sleep(50)
            assertEquals(listOf("밀린 메일", "그사이 온 메일"), subjects.toList())
        } finally { service.stop() }
    }

    @Test
    fun `폴더 이름이 틀리면 연결을 닫고 다시 시도하지 않는다`() {
        Relay(greenMail.imap.port).use { relay ->
            val service = MailboxService(
                dev.yona.config.YonaProperties(
                    backgroundAsync = false, mailboxPollingInterval = java.time.Duration.ofHours(1),
                    imap = dev.yona.config.YonaProperties.Imap(use = true, host = "127.0.0.1", user = "yona@mail.test", password = "pw", port = relay.port, ssl = false, folder = "nope")
                ),
                properties, handler, users
            )
            try {
                service.start()
                assertFalse(service.running); assertEquals(0, service.pendingRetries, "설정 오류는 다시 시도해도 같다")
                val end = System.currentTimeMillis() + 3_000; while (relay.open > 0 && System.currentTimeMillis() < end) Thread.sleep(50)
                assertEquals(0, relay.open, "열지 못한 폴더의 연결을 남기지 않는다")
            } finally { service.stop() }
        }
    }

    @Test
    fun `다음 UID를 알려 주지 않는 서버에서는 마지막 메일의 UID를 기록한다`() {
        val folder = org.mockito.Mockito.mock(org.eclipse.angus.mail.imap.IMAPFolder::class.java); val last = org.mockito.Mockito.mock(jakarta.mail.Message::class.java)
        org.mockito.Mockito.`when`(folder.uidNext).thenReturn(-1L); org.mockito.Mockito.`when`(folder.messageCount).thenReturn(3)
        org.mockito.Mockito.`when`(folder.getMessage(3)).thenReturn(last); org.mockito.Mockito.`when`(folder.getUID(last)).thenReturn(77L)
        assertEquals(77L, mailbox.lastUid(folder))
        org.mockito.Mockito.`when`(folder.messageCount).thenReturn(0); assertEquals(0L, mailbox.lastUid(folder))
        org.mockito.Mockito.`when`(folder.uidNext).thenReturn(12L); assertEquals(11L, mailbox.lastUid(folder))
    }
}
