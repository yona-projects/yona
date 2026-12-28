package dev.yona.mailbox

import dev.yona.config.YonaProperties
import dev.yona.domain.enumeration.PropertyName
import dev.yona.domain.misc.PropertyService
import dev.yona.domain.user.UserRepository
import jakarta.annotation.PreDestroy
import jakarta.mail.FolderClosedException
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.MessagingException
import jakarta.mail.Session
import jakarta.mail.event.MessageCountAdapter
import jakarta.mail.event.MessageCountEvent
import jakarta.mail.internet.MimeMessage
import org.eclipse.angus.mail.imap.IMAPFolder
import org.eclipse.angus.mail.imap.IMAPStore
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.Properties
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 설정한 IMAP 서버의 받은 편지함에서 새 메일을 가져와 [MailHandler]로 처리한다. v1.6 `mailbox.MailboxService`
 * (`app/mailbox/MailboxService.java`)에 해당한다.
 *
 * 시작할 때 폴더를 연다. 이전에 쓰던 폴더와 같으면(UID 유효값이 같으면) 마지막으로 본 UID 뒤의 메일을 가져와 처리한다. 처음 시작하거나
 * 폴더가 바뀌었으면 지난 메일은 처리하지 않고 UID 유효값만 기록한다. 그 뒤로는 IDLE 명령으로 새 메일을 바로 받고, 서버가 IDLE을 지원하지
 * 않으면 `yona.mailbox-polling-interval`(기본 5분)마다 가져온다. 처리한 메일의 UID가 지금까지의 마지막 UID보다 크면 속성
 * `MAILBOX_LAST_SEEN_UID`로 기록한다.
 *
 * 폴더를 열지 못하면 로그를 남기고, 서버에 연결하지 못한 경우(일시 장애일 수 있다)에는 `yona.mailbox-polling-interval`(기본 5분)마다 최대 [MAX_START_RETRIES]번
 * 다시 시도한다. v1.6은 다시 시도하지 않아 서버를 다시 시작할 때까지 수신이 멈췄다(R-61-8). 설정이 비었거나 인증에 실패한 경우는 설정 오류이거나 계정이
 * 잠길 수 있어 다시 시도하지 않는다. 서버의 응답을 기다리는 시간에는 제한이 있고, 지나면 연결이 끊긴 것으로 보고 다시 연결한다. 수신 대기 스레드가 죽으면 진단 화면이 알린다.
 */
@Service
class MailboxService(
    private val properties: YonaProperties,
    private val propertyService: PropertyService,
    private val handler: MailHandler,
    private val users: UserRepository
) {

    private val log = LoggerFactory.getLogger(javaClass)

    private val imap get() = properties.imap

    @Volatile private var store: IMAPStore? = null
    @Volatile private var folder: IMAPFolder? = null
    @Volatile private var idleThread: Thread? = null
    @Volatile private var polling: ScheduledExecutorService? = null
    @Volatile private var stopping = false

    @Volatile private var started = false
    @Volatile private var retry: ScheduledExecutorService? = null
    @Volatile private var retries = 0

    /** 시작을 다시 시도할 남은 횟수이다. 시험에서 다시 시도하는지 확인하는 데 쓴다. */
    val pendingRetries: Int get() = if (retry == null) 0 else MAX_START_RETRIES - retries

    /** 시작에 성공했으면 `true`이다. 한 번 시작하면 멈춰도 유지한다(진단은 멈춘 뒤에도 알려야 한다). */
    val running: Boolean get() = started

    /** 서버가 IDLE을 지원해도 쓰지 않고 폴링한다. 테스트가 폴링 경로를 확인하는 데 쓴다. */
    @Volatile var useIdle: Boolean = true

    /** 서버의 응답을 기다리는 최대 시간(밀리초)이다. IDLE로 새 메일을 기다리는 동안에도 적용되어, 이 시간 동안 조용하면 다시 연결한다. 시험이 줄여 쓴다. */
    @Volatile internal var readTimeoutMillis: Int = READ_TIMEOUT_MILLIS

    /**
     * IMAP 세션의 설정이다. Jakarta Mail은 제한 시간을 주지 않으면 끝없이 기다려, 서버가 멈추거나 방화벽이 연결을 조용히 버리면 수신이 알림 없이 멈춘다. 속성의 접두어는 프로토콜을 따른다.
     */
    internal fun sessionProperties(ssl: Boolean): Properties {
        val protocol = if (ssl) "imaps" else "imap"
        return Properties().apply {
            setProperty("mail.store.protocol", protocol)
            setProperty("mail.$protocol.connectiontimeout", CONNECT_TIMEOUT_MILLIS.toString())
            setProperty("mail.$protocol.timeout", readTimeoutMillis.toString())
            setProperty("mail.$protocol.writetimeout", WRITE_TIMEOUT_MILLIS.toString())
        }
    }

    /** 설정한 서버에 연결한다. 호스트, 사용자, 비밀번호가 하나라도 없으면 연결하지 못한다. */
    private fun connect(): IMAPStore {
        val missing = listOf("imap.host" to imap.host, "imap.user" to imap.user, "imap.password" to imap.password).filter { it.second.isEmpty() }.map { it.first }
        check(missing.isEmpty()) { "Cannot connect to the IMAP server because these are not configured: $missing" }
        val session = Session.getInstance(sessionProperties(imap.ssl))
        val connected = session.getStore() as IMAPStore
        val port = imap.port
        if (port != null) connected.connect(imap.host, port, imap.user, imap.password) else connected.connect(imap.host, imap.user, imap.password)
        store = connected
        return connected
    }

    /** 폴더를 읽기 전용으로 연다. */
    private fun openFolder(connected: IMAPStore): IMAPFolder = (connected.getFolder(imap.folder) as IMAPFolder).also { it.open(Folder.READ_ONLY) }

    /** 서버에 연결해 폴더를 열고 새 메일 처리를 시작한다. 설정이 없거나 꺼져 있거나 열지 못하면 아무것도 하지 않는다. */
    fun start() {
        if (imap.host.isEmpty()) {
            log.info("Mailbox Service doesn't start because IMAP server is not configured.")
            return
        }
        if (!imap.use) return

        // `<imap 사용자>+...`로 시작하는 이메일을 가진 사용자는 메일 수신으로 프로젝트에 글을 올릴 수 있는 주소와 겹친다.
        val dangerous = users.findByEmailStartingWithIgnoreCase(imap.user + "+")
        if (dangerous.size == 1) log.warn("There is a user whose email is danger: {}", dangerous)
        if (dangerous.size > 1) log.warn("There are some users whose email is danger: {}", dangerous)

        stopping = false
        try {
            folder = openFolder(connect())
        } catch (e: Exception) {
            log.error("Failed to open IMAP folder", e)
            // 연결한 뒤 폴더를 열지 못했으면 연결을 닫는다. 남기면 다시 시도할 때마다 쌓여 계정의 동시 연결 수를 넘는다
            runCatching { store?.close() }
            store = null
            if (isTransient(e)) scheduleRetry()
            return
        }
        retry?.shutdownNow()
        retry = null
        val begin = { handleNewMessagesAndListen() }
        if (properties.backgroundAsync) Executors.newSingleThreadExecutor { Thread(it, "mailbox-start").apply { isDaemon = true } }.also { it.execute(begin); it.shutdown() } else begin()
        started = true
        retries = 0
    }

    /** 서버에 닿지 못한 일시 장애이면 `true`이다. 인증 실패와 없는 폴더 같은 설정 오류는 다시 시도해도 같으므로 아니다. */
    private fun isTransient(e: Exception): Boolean =
        e is MessagingException && e !is jakarta.mail.AuthenticationFailedException && e !is jakarta.mail.NoSuchProviderException && e !is jakarta.mail.FolderNotFoundException

    /** 설정한 간격 뒤에 [start]를 다시 시도한다. 최대 [MAX_START_RETRIES]번이다. */
    private fun scheduleRetry() {
        if (stopping) return
        if (retries >= MAX_START_RETRIES) {
            log.error("Giving up starting the mailbox service after {} retries", retries)
            return
        }
        retries++
        val executor = retry ?: Executors.newSingleThreadScheduledExecutor { Thread(it, "mailbox-start-retry").apply { isDaemon = true } }.also { retry = it }
        log.warn("Retrying to start the mailbox service in {} ({}/{})", properties.mailboxPollingInterval, retries, MAX_START_RETRIES)
        executor.schedule({ start() }, properties.mailboxPollingInterval.toMillis(), TimeUnit.MILLISECONDS)
    }

    /** 새 메일 알림을 받을 준비를 먼저 하고 밀린 메일을 처리한다. 순서가 반대이면 밀린 메일을 처리하는 동안 온 메일의 알림을 놓쳐 그 메일이 다음 메일이 올 때까지 남는다. */
    private fun handleNewMessagesAndListen() {
        val target = requireNotNull(folder)
        val idle = try {
            supportsIdle(target).also { if (it) listen(target) }
        } catch (e: Exception) {
            log.warn("Failed to listen to new messages; polling instead", e)
            false
        }
        try {
            handleNewMessages(target)
        } catch (e: Exception) {
            log.error("Failed to handle new messages", e)
        }
        if (idle) startIdle() else startPolling()
    }

    private fun supportsIdle(target: IMAPFolder): Boolean = useIdle && (target.store as IMAPStore).hasCapability("IDLE")

    /** 이전에 쓰던 폴더와 같으면 마지막으로 본 UID 뒤의 메일을 처리하고, UID 유효값을 기록한다. */
    @Synchronized
    private fun handleNewMessages(target: IMAPFolder) {
        val lastValidity = propertyService.getLong(PropertyName.MAILBOX_LAST_UID_VALIDITY)
        val lastSeen = propertyService.getLong(PropertyName.MAILBOX_LAST_SEEN_UID)
        val validity = target.uidValidity
        if (lastValidity != null && lastValidity == validity && lastSeen != null) {
            // `uidNext`는 폴더를 열 때 받은 값이라 그 뒤에 온 메일을 빠뜨린다. 끝을 정하지 않으면 새 메일이 없어도 마지막 메일이 오지만 [handleMessages]가 이미 본 것을 거른다
            handleMessages(target, target.getMessagesByUID(lastSeen + 1, jakarta.mail.UIDFolder.LASTUID).filterNotNull())
        } else {
            // 처음 연결했거나 폴더가 바뀌었으면 지난 메일은 처리하지 않고 지금까지의 마지막 UID를 기록한다. v1.6은 마지막 UID를 기록하지 않아, 기록이 있어야
            // 처리하는 폴링은 기록이 메일을 처리해야 생기는 탓에 영원히 하나도 처리하지 못했다(R-61-5)
            propertyService.set(PropertyName.MAILBOX_LAST_SEEN_UID, lastUid(target))
        }
        propertyService.set(PropertyName.MAILBOX_LAST_UID_VALIDITY, validity)
    }

    /** 폴더의 마지막 메일의 UID이다. 메일이 없으면 0이다. 다음 UID(`UIDNEXT`)를 알려 주지 않는 서버에서는 -1이 오므로 마지막 메일에서 읽는다. */
    internal fun lastUid(target: IMAPFolder): Long {
        val next = target.uidNext
        if (next > 0) return next - 1
        val count = target.messageCount
        return if (count > 0) target.getUID(target.getMessage(count)) else 0L
    }

    /**
     * 메일을 UID 순서로 처리한다. 순서대로 처리하지 않으면 UID 1, 3, 2를 받아 3까지 처리한 뒤 비정상 종료했을 때 2를 영영 처리하지 못한다.
     * 다시 연결한 직후에는 밀린 메일을 가져오는 일과 새 메일 알림이 같은 메일을 함께 넘길 수 있어, 하나씩 처리하고 이미 본 UID는 건너뛴다.
     */
    @Synchronized
    private fun handleMessages(target: IMAPFolder, messages: List<Message>) {
        val sorted = messages.sortedBy {
            try {
                target.getUID(it)
            } catch (e: MessagingException) {
                log.warn("Failed to compare uids of {} while sorting messages by the uid; There is some remote chance of loss of mail requests.", it)
                0L
            }
        }
        for (message in sorted) {
            val uid = target.getUID(message)
            if (uid <= (propertyService.getLong(PropertyName.MAILBOX_LAST_SEEN_UID) ?: 0L)) continue
            handler.handle(message as MimeMessage) { updateLastSeenUid(uid) }
        }
    }

    /** 처리한 메일의 UID가 지금까지의 마지막 UID보다 클 때만 기록한다. */
    @Synchronized
    internal fun updateLastSeenUid(uid: Long) {
        val last = try {
            propertyService.getLong(PropertyName.MAILBOX_LAST_SEEN_UID)
        } catch (ignored: Exception) {
            null
        }
        if (last != null && uid <= last) return
        propertyService.set(PropertyName.MAILBOX_LAST_SEEN_UID, uid)
    }

    /** IDLE 명령으로 새 메일을 기다린다. */
    private fun startIdle() {
        idleThread = Thread({
            log.info("Start the Email Receiving Thread")
            while (!stopping) {
                try {
                    // 폴더의 EXISTS 응답이 실제 개수보다 크면 메시지 수 리스너가 불린다.
                    requireNotNull(folder).idle()
                } catch (e: FolderClosedException) {
                    if (stopping) break
                    log.info("Reopen the imap folder")
                    if (!resume()) break
                } catch (e: Exception) {
                    log.warn("Failed to run IDLE command; abort", e)
                    break
                }
            }
            log.info("Stop the Email Receiving Thread")
        }, "mailbox-idle").apply { isDaemon = true; start() }
    }

    /**
     * [target]에 새 메일이 오면 처리한다. 알림에 실린 메일만 처리하지 않고 마지막으로 본 UID 뒤를 모두 가져온다. 알림의 것만 처리하면, 아직 처리하지 못한 앞의 메일을
     * 본 것으로 넘겨 잃는다. 리스너는 폴더 객체에 붙으므로 폴더를 다시 열 때마다 새로 붙여야 한다.
     */
    private fun listen(target: IMAPFolder) = target.addMessageCountListener(object : MessageCountAdapter() {
        override fun messagesAdded(e: MessageCountEvent) {
            try {
                handleNewMessages(target)
            } catch (e1: Exception) {
                log.error("Unexpected error occurs while handling messages", e1)
            }
        }
    })

    /**
     * 끊긴 폴더를 다시 열어 리스너를 붙이고 끊긴 사이에 온 메일을 처리한다. v1.6은 리스너를 붙이지 않아 한 번 끊기면 서버를 다시 시작할 때까지 메일을 받지 못했다(A-694).
     * 서버가 잠시 내려가 있으면 폴링 간격으로 최대 [MAX_START_RETRIES]번 다시 시도한다. 끝내 열지 못하거나 멈추는 중이면 `false`이다.
     */
    private fun resume(): Boolean {
        for (attempt in 1..MAX_START_RETRIES) {
            var opened: IMAPFolder? = null
            try {
                val reopened = reopenFolder().also { opened = it }
                listen(reopened)
                handleNewMessages(reopened)
                folder = reopened
                return true
            } catch (e: Exception) {
                // 폴더를 열었어도 밀린 메일을 처리하지 못했으면 다시 시도한다. 그대로 기다리면 다음 메일이 올 때까지 처리되지 않는다
                log.warn("Failed to resume receiving emails ({}/{})", attempt, MAX_START_RETRIES, e)
                runCatching { opened?.takeIf { it.isOpen }?.close(false) }
            }
            try {
                Thread.sleep(properties.mailboxPollingInterval.toMillis())
            } catch (e: InterruptedException) {
                return false
            }
            if (stopping) return false
        }
        return false
    }

    private fun reopenFolder(): IMAPFolder {
        val current = store
        val connected = if (current == null || !current.isConnected) connect() else current
        return openFolder(connected)
    }

    /** IDLE을 쓸 수 없을 때 일정 간격으로 새 메일을 가져온다. */
    private fun startPolling() {
        polling = Executors.newSingleThreadScheduledExecutor { Thread(it, "mailbox-polling").apply { isDaemon = true } }.also {
            it.scheduleWithFixedDelay({ pollOnce() }, 0, properties.mailboxPollingInterval.toMillis(), TimeUnit.MILLISECONDS)
        }
    }

    /** 폴더를 (닫혀 있으면 다시 열어) 새 메일을 처리하고 닫는다. */
    @Synchronized
    fun pollOnce() {
        try {
            var target = folder
            if (target == null || !target.isOpen) {
                target = reopenFolder()
                folder = target
            }
            handleNewMessages(target)
        } catch (e: Exception) {
            // 예약 실행기는 예외가 나온 일을 다시 실행하지 않는다. 데이터베이스가 잠시 끊긴 것만으로 수신이 멈추지 않게 모두 잡는다(A-694)
            log.error("Failed to poll emails", e)
            return
        }
        try {
            folder?.close(true)
        } catch (e: Exception) {
            log.error("Failed to close the IMAP folder", e)
        }
    }

    /** 수신을 멈추고 폴더와 연결을 닫는다. 시작하지 않았으면 아무것도 하지 않는다. */
    @PreDestroy
    fun stop() {
        stopping = true
        retry?.shutdownNow()
        if (folder == null && store == null && polling == null) return
        // 이미 닫힌 폴더를 닫으면 IllegalStateException이다. 폴더와 연결을 따로 닫아 하나가 실패해도 나머지를 닫는다.
        try {
            folder?.close(true)
        } catch (e: Exception) {
            log.error("Error occurred while stop the email receiver", e)
        }
        try {
            store?.close()
        } catch (e: Exception) {
            log.error("Error occurred while stop the email receiver", e)
        }
        polling?.shutdownNow()
        idleThread?.interrupt()
        idleThread?.join(3000)
    }

    /**
     * 수신 상태를 점검한다 (v1.6 `MailboxService.start`가 등록하는 진단). 시작하지 않았으면 점검하지 않는다. 폴링으로 받는 경우에는
     * 수신 대기 스레드가 없어도 정상으로 본다(v1.6은 "초기화되지 않았다"고 알렸다, R-55-5, R-61-6).
     */
    fun diagnose(): List<String> {
        if (!running) return emptyList()
        val thread = idleThread
        return when {
            thread == null && polling != null -> emptyList()
            thread == null -> listOf("The Email Receiver is not initialized")
            !thread.isAlive -> listOf("The Email Receiver is not running")
            else -> emptyList()
        }
    }

    companion object {
        /** 서버에 연결하지 못했을 때 시작을 다시 시도하는 최대 횟수이다(기본 간격 5분이면 한 시간). */
        const val MAX_START_RETRIES = 12

        private const val CONNECT_TIMEOUT_MILLIS = 10_000
        private const val WRITE_TIMEOUT_MILLIS = 60_000

        /** 5분이다. 끊긴 것을 모르는 채 메일을 받지 못하는 시간이 폴링 간격의 기본값을 넘지 않는다. */
        private const val READ_TIMEOUT_MILLIS = 300_000
    }
}
