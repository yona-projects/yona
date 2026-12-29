package dev.yona.domain.site

import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.notification.MailDispatcher
import dev.yona.domain.notification.NotificationMailSender
import dev.yona.domain.project.ProjectService
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.UserRepository
import jakarta.mail.Session
import jakarta.mail.internet.AddressException
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import org.springframework.core.env.Environment
import org.springframework.mail.javamail.MimeMessageHelper
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Properties

/**
 * 사이트 관리자가 쓰는 메일이다. v1.6 `SiteApp.writeMail`, `sendMail`, `mailList`(`app/controllers/SiteApp.java:87-123, 277-313`)에 해당한다.
 *
 * 메일은 일반 텍스트 한 통이며 문자 집합은 UTF-8이다. 보내는 일은 [MailDispatcher.sendNow]에 맡긴다. 메일 서버가 없거나 보내지 못하면
 * [send]가 `false`를 돌려주어 화면이 실패를 알린다(v1.6은 알리지 않았다, R-54-2).
 */
@Service
class SiteMailService(
    private val dispatcher: MailDispatcher,
    private val notificationMailSender: NotificationMailSender,
    private val environment: Environment,
    private val users: UserRepository,
    private val projects: ProjectService,
    private val projectUsers: ProjectUserRepository
) {

    /**
     * 설정되지 않은 메일 서버 항목의 이름이다 (v1.6은 `smtp.host`, `smtp.user`, `smtp.password`를 확인한다. v2는 `spring.mail.*`이다, A-90).
     */
    fun notConfiguredItems(): List<String> = listOf("spring.mail.host", "spring.mail.username", "spring.mail.password").filter { environment.getProperty(it) == null }

    /** 메일 쓰기 화면에 미리 채울 보내는 주소이다. 설정하지 않았으면 `null`이다 (v1.6 `Config.getEmailFromSmtp`). */
    fun defaultSender(): String? = notificationMailSender.fromAddress()

    /**
     * 메일을 보낸다.
     *
     * @return 보냈으면 `true`. 메일 서버가 없거나 거절했으면 `false`이다(v1.6은 보내지 못해도 성공으로 알렸다, R-54-2)
     * @throws IllegalArgumentException 보내는 주소나 받는 주소가 올바르지 않거나 본문이 비었을 때(v1.6은 commons-email의 `EmailException`으로 500이다)
     */
    fun send(from: String, to: String, subject: String, body: String): Boolean {
        require(body.isNotEmpty()) { "본문이 비었습니다." }
        val message = MimeMessage(Session.getInstance(Properties()))
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(address(from))
        helper.setTo(address(to))
        helper.setSubject(subject)
        helper.setText(body, false)
        return dispatcher.sendNow("사이트 관리자 메일", message)
    }

    private fun address(text: String): InternetAddress = try {
        requireNotNull(InternetAddress.parse(text, true).singleOrNull()) { "메일 주소는 하나여야 합니다: $text" }
    } catch (e: AddressException) {
        throw IllegalArgumentException("메일 주소가 올바르지 않습니다: $text", e)
    }

    /**
     * 활성 사용자의 이메일이다. v1.6은 삭제된 사용자(가짜 주소)와 잠긴 사용자도 담았다(R-54-5). 순서는 v1.6 `HashSet`과 같다.
     */
    @Transactional(readOnly = true)
    fun allEmails(): Set<String> = users.findEmailsByState(UserState.ACTIVE).toCollection(HashSet())

    /**
     * `소유자/이름` 형식의 프로젝트들의 구성원 이메일이다. 사이트 관리자 역할 행과 활성 상태가 아닌 구성원은 뺀다([allEmails]와 같다).
     *
     * @throws IllegalArgumentException 형식이 다르거나 프로젝트가 없을 때(v1.6은 배열 범위 오류와 `NullPointerException`으로 500이다)
     */
    @Transactional(readOnly = true)
    fun projectEmails(names: Collection<String>): Set<String> {
        // v1.6는 `HashSet<String>`에 하나씩 넣는다. 반복 순서는 해시와 넣은 순서가 정하므로 같은 컬렉션을 같은 방식으로 채운다
        val emails = HashSet<String>()
        for (name in names) {
            val parts = name.split("/")
            require(parts.size >= 2) { "프로젝트 이름의 형식이 올바르지 않습니다: $name" }
            val project = requireNotNull(projects.findByOwnerAndProjectName(parts[0], parts[1])) { "프로젝트가 없습니다: $name" }
            projectUsers.findMembers(requireNotNull(project.id), RoleType.SITEMANAGER.id).mapNotNullTo(emails) { member -> member.user?.takeIf { it.state == UserState.ACTIVE }?.email }
        }
        return emails
    }
}
