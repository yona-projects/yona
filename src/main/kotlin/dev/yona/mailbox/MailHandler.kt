package dev.yona.mailbox

import dev.yona.access.AccessControl
import dev.yona.access.ResourceLookup
import dev.yona.access.asResource
import dev.yona.config.YonaProperties
import dev.yona.security.isLockedOut
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.notification.MailDispatcher
import dev.yona.domain.notification.NotificationMailSender
import dev.yona.domain.notification.OriginalEmail
import dev.yona.domain.notification.OriginalEmailRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserLookup
import jakarta.mail.Address
import jakarta.mail.MessagingException
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import org.slf4j.LoggerFactory
import org.springframework.context.MessageSource
import org.springframework.mail.javamail.MimeMessageHelper
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.util.Date
import java.util.Locale
import java.util.Properties

/**
 * 받은 메일 한 통을 처리한다. v1.6 `mailbox.EmailHandler.handleMessage`(`app/mailbox/EmailHandler.java:140-420`)에 해당한다.
 *
 * 규칙은 v1.6 `docs/technical/mailbox.md`와 같다.
 * - 자동 응답 메일(`Auto-Submitted: auto-replied`, `X-Naver-Absent: yes`)과 이미 처리한 메일(같은 메시지 ID)은 건너뛴다.
 * - 보낸 사람은 `From` 주소로 사용자를 찾아 정한다. 사용자가 아닌 주소는 건너뛴다.
 * - 대상 프로젝트는 받는 사람 주소의 세부 부분(`yona+소유자/프로젝트@도메인`)으로 정하며 여러 곳일 수 있다. 읽을 수 없거나 없는 프로젝트는 오류이다.
 * - 이 메일이 알림 메일에 대한 답장이면(`In-Reply-To`, `References`의 메시지 ID, 또는 주소의 세부 부분 `소유자/프로젝트/종류/번호`) 그 리소스에
 *   댓글로 달고, 아니면 이슈로 만든다.
 * - 처리하지 못한 이유는 도움말과 함께 보낸 사람에게 회신한다.
 *
 * 보낸 사람은 받는 메일 서버가 남긴 `Authentication-Results` 헤더로 확인한 때만 믿는다([SenderAuthentication], `yona.mailbox-require-sender-authentication`, 기본 켬). 이 설정을 끄면
 * v1.6처럼 `From` 헤더를 그대로 믿으므로 IMAP 서버가 위조된 보낸 사람을 막아야 한다. 켜 두어도 그 헤더를 어느 서버가 썼는지는 가리지 않으므로, 받는 서버가 바깥에서 온 같은 이름의
 * 헤더를 지우지 않으면 위조할 수 있다(`decisions.md` A-666).
 */
@Service
class MailHandler(
    private val creator: MailResourceCreator,
    private val userLookup: UserLookup,
    private val projectService: ProjectService,
    private val accessControl: AccessControl,
    private val resources: ResourceLookup,
    private val originalEmails: OriginalEmailRepository,
    private val dispatcher: MailDispatcher,
    private val notificationMailSender: NotificationMailSender,
    private val properties: YonaProperties,
    private val messages: MessageSource,
    private val mailboxAddress: MailboxAddress,
    private val transactions: TransactionTemplate
) {

    private val log = LoggerFactory.getLogger(javaClass)
    private val mailIn = LoggerFactory.getLogger("mail.in")

    /**
     * 댓글 대상 후보이다. 프로젝트는 처음 쓸 때 구하며 구하지 못하면(전역 리소스 등) 그때 예외이다.
     *
     * @property addressed 받는 주소가 리소스를 직접 가리켰으면 `true`이다
     * @property addressedProjectId 그 주소에 적힌 프로젝트의 번호이다. 리소스를 다른 프로젝트로 옮겼으면 [projectId]와 다르다
     */
    private class ReplyTarget(val type: ResourceType, val id: String, val projectId: Result<Long?>) {
        var addressed = false
        var addressedProjectId: Long? = null
        val path: String get() = "${type.resource}/$id"
    }

    /**
     * 메일 한 통을 처리한다.
     *
     * @param onProcessed 처리한 메일마다 부른다. 호출한 쪽이 마지막으로 본 UID를 갱신하는 데 쓴다. 자동 응답, 중복, 알 수 없는 보낸 사람처럼
     *   건너뛴 메일에도 한 번 부른다. v1.6은 건너뛴 메일의 UID를 갱신하지 않아 다음 시작 때마다 다시 가져왔다(R-61-7)
     */
    fun handle(message: MimeMessage, onProcessed: () -> Unit = {}) {
        var notified = false
        process(message) { notified = true; onProcessed() }
        if (!notified) onProcessed()
    }

    /** [handle]의 본문이다. 보낸 사람별로 처리를 마칠 때마다 [onProcessed]를 부른다. */
    private fun process(message: MimeMessage, onProcessed: () -> Unit) {
        try {
            if (isAutoReplied(message)) return
        } catch (e: MessagingException) {
            log.warn("Failed to determine whether the email is auto-replied or not: {}", message, e)
        }
        try {
            originalEmails.findByMessageId(message.messageID.orEmpty()).firstOrNull()?.let { same ->
                // 처리한 지 한 시간이 지났으면 새 메일일 수 있어 경고한다.
                if (same.handledDate?.before(Date(System.currentTimeMillis() - 3_600_000L)) == true) {
                    log.warn("This email '{}' is ignored because an email with the same id '{}' was already handled at '{}'", message, same.messageId, same.handledDate)
                }
                return
            }
        } catch (e: MessagingException) {
            log.warn("Failed to determine whether the email is duplicated or not: {}", message, e)
        }

        val senders = try {
            message.from?.map { it as InternetAddress }
        } catch (e: Exception) {
            log.error("Failed to get senders from an email", e)
            return
        }
        if (senders.isNullOrEmpty()) {
            log.warn("This email has no sender: {}", message)
            return
        }

        val startTime = System.currentTimeMillis()
        for (sender in senders) {
            val author = userLookup.findByEmail(sender.address) ?: continue
            // 잠기거나 삭제된 사용자는 웹, API, SSH에서 막히므로 메일로도 글을 올리지 못한다. 회신하면 계정의 상태를 알려 주게 되므로 조용히 건너뛴다
            if (author.state.isLockedOut()) {
                log.warn("This email '{}' is ignored because its sender {} is locked or deleted", message, author.loginId)
                continue
            }
            // 받는 서버가 인증하지 못한 보낸 사람은 처리하지 않는다. 회신하면 위조된 주소로 되돌려 보내게 되므로 조용히 건너뛴다(R-61-10)
            if (properties.mailboxRequireSenderAuthentication && !SenderAuthentication.verified(message, sender.address)) {
                log.warn("This email '{}' is ignored because its sender {} is not authenticated (Authentication-Results)", message, sender.address)
                continue
            }
            val errors = mutableListOf<String>()
            var failure: Exception? = null
            try {
                createResources(message, author, errors)
            } catch (e: MailHandlerException) {
                failure = e
                errors += e.message.orEmpty()
            } catch (e: Exception) {
                failure = e
                log.warn("Failed to process an email: {}", describe(message), e)
                errors += "Unexpected error occurs"
            }
            if (errors.isNotEmpty()) reply(message, sender.personal, sender.address, helpMessage(locale(author), sender.personal?.takeIf { it.isNotBlank() } ?: sender.address, errors))
            logRequest(message, startTime, failure)
            onProcessed()
        }
    }

    private fun isAutoReplied(message: MimeMessage): Boolean = headerContains(message, "Auto-Submitted", "auto-replied") || headerContains(message, "X-Naver-Absent", "yes")

    /** 헤더 값에서 `;` 앞 부분이 [expected]와 같으면(대소문자 무시) `true`이다. */
    private fun headerContains(message: MimeMessage, name: String, expected: String): Boolean =
        message.getHeader(name)?.any { it.substringBefore(';').trim().equals(expected, ignoreCase = true) } ?: false

    private fun createResources(message: MimeMessage, sender: User, errors: MutableList<String>) {
        val lang = locale(sender)
        val wrongAddresses = mutableSetOf<String>()
        val threads = findThreads(message, sender, lang, errors, wrongAddresses)
        // 댓글을 달 수 없는 종류(커밋, 사용자 등)를 가리키면 v1.6은 아무것도 하지 않고 오류 회신도 없었다. 이유를 회신한다(R-61-11)
        for (thread in threads.filter { it.type !in REPLYABLE }) {
            val reason = messages.getMessage("viaEmail.error.unsupported.resource", arrayOf<Any>(thread.path), lang)
            if (reason !in errors) errors += reason
        }
        // 리소스를 가리키는 주소가 잘못되어 오류를 모았으면 새 이슈를 만들지 않는다. 답장을 달려던 메일이 엉뚱한 새 이슈가 되지 않게 한다
        val addressedWrongly = errors.isNotEmpty() || wrongAddresses.isNotEmpty()
        val replyable = threads.filter { it.type in REPLYABLE }
        // 한 메일이 여러 리소스를 만들 수 있다.
        val projects = findProjects(message, sender, errors, replyable)
        for (project in projects) {
            var commented = addressedWrongly
            for (thread in replyable) {
                if (thread.projectId.getOrThrow() == project.id) comment(message, sender, thread)
                // 주소가 리소스를 직접 가리켰지만 그 리소스가 다른 프로젝트로 옮겨졌다. 아래에서 지금 프로젝트에 달고 옛 프로젝트에 새 이슈를 만들지 않는다
                else if (!thread.addressed || thread.addressedProjectId != project.id) continue
                commented = true
            }
            // 이어 달 대상이 없으면 새 이슈로 만든다.
            if (!commented) {
                val issue = transactions.execute { creator.saveIssue(message, sender, requireNotNull(projectService.findByOwnerAndProjectName(project.owner.orEmpty(), project.name.orEmpty()))) }
                remember(message, ResourceType.ISSUE_POST, requireNotNull(issue?.id))
            }
        }
        for (thread in replyable.filter { t -> t.addressed && projects.none { it.id == t.projectId.getOrThrow() } }) {
            comment(message, sender, thread)
        }
    }

    /** [thread]에 댓글을 달고 원본 메일을 기록한다. */
    private fun comment(message: MimeMessage, sender: User, thread: ReplyTarget) {
        if (thread.type == ResourceType.COMMENT_THREAD) {
            val comment = transactions.execute { creator.saveReviewComment(message, sender, resources.get(thread.type, thread.id)) }
            remember(message, ResourceType.REVIEW_COMMENT, requireNotNull(comment?.id))
        } else {
            val comment = requireNotNull(transactions.execute { creator.saveComment(message, sender, resources.get(thread.type, thread.id)) })
            remember(message, comment.type, requireNotNull(comment.id))
        }
    }

    /**
     * 만든 리소스를 원본 메일의 메시지 ID와 함께 기록한다. 만드는 일이 끝난 뒤에 따로 기록하므로, 한 메일이 프로젝트 여러 곳에 이슈를 만들면
     * 메시지 ID의 유일 제약 때문에 두 번째부터는 이슈만 남고 이 기록이 실패한다(v1.6과 같다, R-61).
     */
    private fun remember(message: MimeMessage, type: ResourceType, id: Long) {
        originalEmails.save(OriginalEmail(messageId = message.messageID, resourceType = type, resourceId = id.toString(), handledDate = Date()))
    }

    private fun yonaAddress(): String = mailboxAddress.address().orEmpty()

    /** [addresses] 가운데 이 사이트로 온 주소이다. 그룹 주소(`undisclosed-recipients:;`)와 `@`가 없는 주소는 건너뛴다. */
    private fun toYona(addresses: Array<Address>?): List<EmailAddressWithDetail> =
        addresses.orEmpty().filterIsInstance<InternetAddress>().filter { !it.isGroup && it.address?.contains('@') == true }
            .map { EmailAddressWithDetail(it.address) }.filter { it.isToYona(yonaAddress()) }

    /** 받는 주소가 가리키는 프로젝트 가운데 [sender]가 읽을 수 있는 것이다. 읽을 수 없어도 주소가 읽을 수 있는 글([replyable])을 직접 가리켰으면 오류로 보지 않는다. 그 글에는 [createResources]가 댓글을 단다. */
    private fun findProjects(message: MimeMessage, sender: User, errors: MutableList<String>, replyable: List<ReplyTarget>): Set<Project> {
        val projects = LinkedHashSet<Project>()
        for (address in toYona(message.allRecipients)) {
            val detail = address.detail
            if (detail.isEmpty()) continue
            val lang = locale(sender)
            if (detail.equals("help", ignoreCase = true)) {
                reply(message, sender.name, requireNotNull(sender.email), helpMessage(lang, sender.name, null))
                continue
            }
            val segments = detail.split("/")
            if (segments.size < 2) {
                errors += messages.getMessage("viaEmail.error.email", arrayOf<Any>(address.toString()), lang)
                continue
            }
            val project = readableProject(sender, segments[0], segments[1])
            if (project == null && segments.size > 2 && replyable.any { it.addressed && detail.endsWith("/${it.path}") }) continue
            if (project == null) {
                errors += messages.getMessage("viaEmail.error.forbidden.or.notfound", arrayOf<Any>(address.toString()), lang)
                continue
            }
            projects += project
        }
        return projects
    }

    /** [owner]의 프로젝트 [name] 가운데 [sender]가 읽을 수 있는 것이다. */
    private fun readableProject(sender: User, owner: String, name: String): Project? =
        transactions.execute { projectService.findByOwnerAndProjectName(owner, name)?.takeIf { accessControl.isAllowed(sender, it.asResource(), Operation.READ) } }

    /**
     * 이 메일이 답하는 리소스를 찾는다. `In-Reply-To`와 `References`의 메시지 ID, 받는 주소의 세부 부분이 단서이다.
     *
     * 주소가 가리킨 리소스를 [sender]가 읽을 수 없으면 없는 리소스와 똑같이 다뤄, 회신과 만들어지는 것으로 있는지를 알 수 없게 한다. 그런 주소는 [wrongAddresses]에 담는다. 주소의
     * 프로젝트를 읽을 수 없으면 여기서 오류를 더하지 않는다. [findProjects]가 프로젝트의 오류를 한 번 알린다.
     */
    private fun findThreads(message: MimeMessage, sender: User, lang: Locale, errors: MutableList<String>, wrongAddresses: MutableSet<String>): List<ReplyTarget> {
        val messageIds = LinkedHashSet<String>()
        message.getHeader("In-Reply-To", null)?.let { messageIds += MessageIds.parse(it) }
        message.getHeader("References")?.forEach { messageIds += MessageIds.parse(it) }

        val found = LinkedHashMap<Pair<ResourceType, String>, ReplyTarget>()
        // 메일로 만들었지만 그 뒤 지워진 리소스이다
        val deleted = LinkedHashSet<Pair<ResourceType, String>>()
        fun add(type: ResourceType, id: String): ReplyTarget =
            found.getOrPut(type to id) { ReplyTarget(type, id, runCatching { transactions.execute { resources.get(type, id).project?.id } }) }
        for (messageId in messageIds) {
            for ((type, id) in resourcesByMessageId(messageId)) {
                if (transactions.execute { resources.exists(type, id) } != true) { deleted += type to id; continue }
                when (type) {
                    ResourceType.COMMENT_THREAD, ResourceType.ISSUE_POST, ResourceType.BOARD_POST -> add(type, id)
                    // 리뷰 댓글에 대한 답장은 그 댓글이 속한 스레드에 단다.
                    ResourceType.REVIEW_COMMENT -> transactions.execute { resources.get(type, id).container }?.let { add(it.type, it.id) }
                    else -> log.info("Cannot comment a resource of unknown type: {}/{}", type, id)
                }
            }
        }
        for (address in toYona(message.allRecipients)) {
            val segments = address.detail.split("/", limit = 3)
            if (segments.size < 3) continue
            val project = readableProject(sender, segments[0], segments[1])
            val target = try {
                val (type, id) = resourceFromDetail(address.detail) ?: continue
                (type to id).takeIf { (project != null || type in REPLYABLE) && transactions.execute { accessControl.isAllowed(sender, resources.get(type, id), Operation.READ) } == true }
            } catch (e: Exception) {
                log.info("Error while finding a resource by address '{}'", address.detail, e)
                null
            }
            if (target != null) {
                add(target.first, target.second).also { it.addressed = true; it.addressedProjectId = project?.id }
                continue
            }
            wrongAddresses += address.detail
            // 없는 리소스 번호는 v1.6에서 모호한 `Unexpected error occurs` 회신이었다. 어떤 리소스가 없는지 알린다(R-61-12)
            if (project != null) errors += messages.getMessage("viaEmail.error.notfound.resource", arrayOf<Any>(segments[2]), lang)
        }
        // 답할 곳이 지워진 리소스뿐이면 알린다. 그대로 두면 답장이 새 이슈가 된다
        if (found.isEmpty()) deleted.forEach { (type, id) -> errors += messages.getMessage("viaEmail.error.notfound.resource", arrayOf<Any>("${type.resource}/$id"), lang) }
        return found.values.toList()
    }

    /** 메시지 ID로 리소스를 찾는다. 원본 메일로 기록된 것이 있으면 그것이고, 없으면 메시지 ID의 왼쪽 부분을 경로로 본다. */
    private fun resourcesByMessageId(messageId: String): Set<Pair<ResourceType, String>> {
        val recorded = originalEmails.findByMessageId(messageId)
        if (recorded.isNotEmpty()) return recorded.mapNotNull { e -> e.resourceType?.let { it to e.resourceId.orEmpty() } }.toSet()
        return try {
            pathResource(MessageIds.idLeft(messageId))?.let { setOf(it) } ?: emptySet()
        } catch (e: Exception) {
            log.info("Error while finding a resource by message-id '{}'", messageId, e)
            emptySet()
        }
    }

    /** 세부 부분 `소유자/프로젝트/종류/번호`의 리소스이다. 경로가 모자라면 `null`이다. */
    private fun resourceFromDetail(detail: String): Pair<ResourceType, String>? {
        val segments = detail.split("/", limit = 3)
        if (segments.size < 3) return null
        return pathResource(commitPathWithProject(segments[0], segments[1], segments[2]))
    }

    /**
     * `commit/해시` 경로에 프로젝트 번호를 붙여 `commit/프로젝트번호:해시`로 만든다. 커밋 리소스의 번호는 `프로젝트번호:해시`인데
     * 해시만 있으면 번호를 읽다가 `NumberFormatException`이 났다(v1.6, R-124-4). 해시만 있는 주소는 주소의 프로젝트에 속한 커밋으로 본다.
     * 프로젝트를 찾지 못하면 경로를 그대로 두어, 없는 리소스를 가리킨 다른 주소처럼 오류 회신이 나간다.
     */
    private fun commitPathWithProject(owner: String, projectName: String, path: String): String {
        val segments = path.split("/")
        if (segments.size != 2 || segments[0] != ResourceType.COMMIT.resource || segments[1].contains(':')) return path
        val project = transactions.execute { projectService.findByOwnerAndProjectName(owner, projectName) } ?: return path
        return "${segments[0]}/${project.id}:${segments[1]}"
    }

    /** `종류/번호` 경로의 리소스이다 (v1.6 `Resource.findByPath`). 없는 번호이면 v1.6처럼 오류이다. */
    private fun pathResource(path: String): Pair<ResourceType, String>? {
        val segments = path.split("/")
        if (segments.size < 2) return null
        val type = ResourceType.entries.firstOrNull { it.resource == segments[0] } ?: return null
        transactions.execute { resources.get(type, segments[1]) }
        return type to segments[1]
    }

    private fun locale(user: User): Locale = Locale.forLanguageTag(user.lang ?: Locale.getDefault().language)

    /** 도움말이다. [errors]가 있으면 앞에 이유를 붙인다. */
    private fun helpMessage(locale: Locale, username: String?, errors: List<String>?): String {
        val site = properties.siteName
        val address = EmailAddressWithDetail(yonaAddress()).also { it.detail = "dlab/hive/issue" }
        fun text(key: String, vararg args: Any?) = messages.getMessage(key, args.map { it ?: "null" }.toTypedArray(), locale)
        return buildString {
            append(text("viaEmail.help.hello", username))
            if (!errors.isNullOrEmpty()) {
                append("\n\n")
                if (errors.size > 1) append(text("viaEmail.help.errorMultiLine", site, "\n* " + errors.joinToString("\n* ")))
                else append(text("viaEmail.help.errorSingleLine", site, errors[0]))
            }
            append("\n\n").append(text("viaEmail.help.intro", site))
            append("\n\n").append(text("viaEmail.help.description", "dlab/hive", address.toString()))
            append("\n\n").append(text("viaEmail.help.bye", site))
        }
    }

    /** 원본 메일에 답하는 메일을 보낸다. 보내지 못해도 경고만 남긴다. */
    private fun reply(origin: MimeMessage, username: String?, emailAddress: String, body: String) {
        try {
            val subject = origin.subject.orEmpty()
            val helper = MimeMessageHelper(MimeMessage(Session.getInstance(Properties())), false, "UTF-8")
            helper.setFrom(requireNotNull(notificationMailSender.fromAddress()), properties.siteName)
            helper.setTo(InternetAddress(emailAddress, username, "UTF-8"))
            helper.setSubject(if (subject.lowercase().startsWith("re:")) subject else "Re: $subject")
            helper.setText(body, false)
            helper.setSentDate(Date())
            helper.mimeMessage.setHeader("In-Reply-To", origin.messageID)
            helper.mimeMessage.setHeader("References", origin.messageID)
            // 받는 쪽의 부재중 응답이 이 회신에 다시 답하지 않게 자동 응답임을 표시한다(RFC 3834)
            helper.mimeMessage.setHeader("Auto-Submitted", "auto-replied")
            dispatcher.sendNow("메일 수신 오류 회신", helper.mimeMessage)
        } catch (e: Exception) {
            log.warn("Failed to send an email: {}", emailAddress, e)
        }
    }

    private fun describe(message: MimeMessage): String = try {
        "{Subject: ${message.subject}, From: ${message.from?.contentToString()}, To: ${message.allRecipients?.contentToString()}}"
    } catch (e: MessagingException) {
        message.toString()
    }

    private fun logRequest(message: MimeMessage, startTime: Long, failure: Exception?) {
        try {
            val entry = "${describe(message)} ${if (failure == null) "SUCCESS" else "FAILED"} ${System.currentTimeMillis() - startTime}ms"
            if (failure != null && failure !is MailHandlerException) mailIn.error(entry, failure) else mailIn.info(entry)
        } catch (e: MessagingException) {
            log.warn("Failed to log mail request", e)
        }
    }
}

/** 메일로 댓글을 달 수 있는 리소스 종류이다(리뷰 스레드, 이슈, 게시글). */
private val REPLYABLE = setOf(ResourceType.COMMENT_THREAD, ResourceType.ISSUE_POST, ResourceType.BOARD_POST)
