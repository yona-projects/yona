package dev.yona.mailbox

import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import org.junit.jupiter.api.Test
import java.util.Properties
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 받은 메일의 주소, 메시지 ID, 본문을 읽는 부분을 검증한다.
 * 원본: `mailbox.EmailAddressWithDetail`, `EmailHandler.parseMessageIds`, `IMAPMessageUtil.getIdLeftFromMessageId`,
 * `CreationViaEmail.extractContent`와 `Content`.
 */
class MailParsingTest {

    private val session = Session.getInstance(Properties())

    // --- 주소 ---

    @Test
    fun `주소의 세부 부분을 더하기 기호 뒤에서 읽는다`() {
        val address = EmailAddressWithDetail("yona+owner/project@mail.com")
        assertEquals("yona", address.user)
        assertEquals("owner/project", address.detail)
        assertEquals("mail.com", address.domain)
    }

    @Test
    fun `더하기 기호가 없으면 세부 부분은 빈 문자열이다`() {
        val address = EmailAddressWithDetail("yona@mail.com")
        assertEquals("yona", address.user)
        assertEquals("", address.detail)
    }

    @Test
    fun `이메일 형식이 아니면 예외이다`() {
        assertFailsWith<IllegalArgumentException> { EmailAddressWithDetail("not-an-address") }
    }

    @Test
    fun `세부 부분만 다르면 같은 주소로 본다`() {
        val a = EmailAddressWithDetail("yona+a/b@mail.com")
        assertTrue(a.equalsExceptDetails(EmailAddressWithDetail("yona@mail.com")))
        assertFalse(a.equalsExceptDetails(EmailAddressWithDetail("other@mail.com")))
        assertFalse(a.equalsExceptDetails(EmailAddressWithDetail("yona@other.com")))
    }

    @Test
    fun `문자열로 바꾸면 세부 부분 앞에 더하기 기호가 붙는다`() {
        assertEquals("yona+dlab/hive/issue@mail.com", EmailAddressWithDetail("yona@mail.com").also { it.detail = "dlab/hive/issue" }.toString())
        // v1.6은 세부 부분이 비어 있어도 더하기 기호를 붙인다.
        assertEquals("yona+@mail.com", EmailAddressWithDetail("yona@mail.com").toString())
    }

    // --- 메시지 ID ---

    @Test
    fun `헤더 값에서 꺾쇠로 감싼 메시지 ID를 모두 읽는다`() {
        assertEquals(listOf("<a@b>", "<c@d>"), MessageIds.parse("<a@b> <c@d>"))
        assertEquals(listOf("<a@b>", "<c@d>"), MessageIds.parse("  <a@b>\r\n\t(comment) <c@d> "))
        assertEquals(emptyList(), MessageIds.parse("no ids here"))
    }

    @Test
    fun `메시지 ID의 왼쪽 부분은 리소스 경로이다`() {
        assertEquals("issue_post/12", MessageIds.idLeft("<issue_post/12@yona.example>"))
        assertEquals("owner/p/issue_post/1", MessageIds.idLeft("</owner/p/issue_post/1@x>"))
        assertFailsWith<Exception> { MessageIds.idLeft("<no-at-sign>") }
    }

    // --- 본문 ---

    private fun message(configure: MimeMessage.() -> Unit) = MimeMessage(session).apply(configure).also { it.saveChanges() }

    private fun textPart(text: String, subtype: String = "plain") = MimeBodyPart().apply { setText(text, "utf-8", subtype) }

    private fun multipart(subtype: String, vararg parts: MimeBodyPart, parameters: String = "") = MimeMultipart(subtype).also { mp -> parts.forEach { mp.addBodyPart(it) } }

    @Test
    fun `단순 텍스트 메일은 본문과 형식을 읽는다`() {
        val content = MailContent.extract(message { setText("안녕하세요", "utf-8") })
        assertEquals("안녕하세요", content.body)
        assertTrue(content.type!!.startsWith("text/plain"))
        assertTrue(content.attachments.isEmpty())
    }

    @Test
    fun `HTML 메일은 형식을 HTML로 읽는다`() {
        val content = MailContent.extract(message { setText("<p>hi</p>", "utf-8", "html") })
        assertEquals("<p>hi</p>", content.body)
        assertTrue(content.isHtml)
    }

    @Test
    fun `대체 본문은 텍스트를 우선한다`() {
        val content = MailContent.extract(message { setContent(multipart("alternative", textPart("plain body"), textPart("<b>html body</b>", "html"))) })
        assertEquals("plain body", content.body)
        assertFalse(content.isHtml)
    }

    @Test
    fun `관련 파트 안의 대체 본문은 HTML을 우선하고 나머지는 첨부이다`() {
        val alternative = MimeBodyPart().apply { setContent(multipart("alternative", textPart("plain body"), textPart("<img src=\"cid:pic1\">", "html"))) }
        val image = MimeBodyPart().apply {
            setContent("PNGDATA", "image/png")
            contentID = "<pic1>"
        }
        val content = MailContent.extract(message { setContent(multipart("related", alternative, image)) })
        assertEquals("<img src=\"cid:pic1\">", content.body)
        assertTrue(content.isHtml)
        assertEquals(1, content.attachments.size)
        assertEquals("<pic1>", content.attachments.single().contentID)
    }

    @Test
    fun `관련 파트에서 start도 콘텐츠 ID도 없으면 첫 파트만 본문이고 나머지는 첨부이다 (C187)`() {
        val content = MailContent.extract(message { setContent(multipart("related", textPart("본문"), textPart("둘째 파트"))) })
        assertEquals("본문", content.body)
        assertEquals(1, content.attachments.size)
    }

    @Test
    fun `파일 이름이 있는 파트는 첨부이고 본문 파트는 이어 붙인다`() {
        val file = MimeBodyPart().apply {
            setContent("data", "application/octet-stream")
            fileName = "report.txt"
        }
        val content = MailContent.extract(message { setContent(multipart("mixed", textPart("첫째 "), textPart("둘째"), file)) })
        assertEquals("첫째 둘째", content.body)
        assertEquals(listOf("report.txt"), content.attachments.map { it.fileName })
    }

    @Test
    fun `메일 전체가 글이 아니면 본문은 비고 내용은 첨부이다`() {
        val content = MailContent.extract(message { setContent("data", "application/octet-stream") })
        assertEquals("", content.body)
        assertNull(content.type)
        assertEquals(1, content.attachments.size)
    }

    @Test
    fun `보낸 사람 주소를 읽는다`() {
        val msg = message { setFrom(InternetAddress("a@b.com", "에이")) }
        assertEquals("a@b.com", (msg.from.single() as InternetAddress).address)
    }

    @Test
    fun `주소의 사용자와 도메인은 대소문자를 구별하지 않는다`() {
        assertTrue(EmailAddressWithDetail("Yona+Owner/Project@Example.COM").isToYona("yona@example.com"))
        assertEquals("Owner/Project", EmailAddressWithDetail("Yona+Owner/Project@Example.COM").detail)
    }

    @Test
    fun `본문으로 쓸 수 없는 글 형식의 파트는 첨부이고 나머지 본문은 읽는다`() {
        for (type in listOf("text/calendar; charset=utf-8", "text/csv")) {
            val part = MimeBodyPart().apply { dataHandler = jakarta.activation.DataHandler(jakarta.mail.util.ByteArrayDataSource("BEGIN".toByteArray(), type)) }
            val content = MailContent.extract(message { setContent(multipart("mixed", textPart("본문"), part)) })
            assertEquals("본문", content.body, type); assertEquals(1, content.attachments.size, type)
        }
    }

    private fun raw(vararg lines: String, body: ByteArray): MimeMessage = MimeMessage(session, java.io.ByteArrayInputStream((lines.joinToString("\r\n") + "\r\n\r\n").toByteArray() + body))

    @Test
    fun `모르는 문자 집합의 본문은 UTF-8로, 아니면 ISO-8859-1로 읽는다`() {
        assertEquals("안녕", MailContent.extract(raw("Content-Type: text/plain; charset=unknown-8bit", "Content-Transfer-Encoding: 8bit", body = "안녕".toByteArray())).body)
        assertEquals("caf\u00e9", MailContent.extract(raw("Content-Type: text/plain; charset=\"x-none\"", "Content-Transfer-Encoding: 8bit", body = "caf\u00e9".toByteArray(Charsets.ISO_8859_1))).body)
    }

    @Test
    fun `이름 없는 이미지와 전달한 원본 메일은 첨부이다`() {
        val image = MimeBodyPart().apply { dataHandler = jakarta.activation.DataHandler(jakarta.mail.util.ByteArrayDataSource(byteArrayOf(1, 2), "image/png")) }
        val forwarded = MimeBodyPart().apply { setContent(message { setText("원본") }, "message/rfc822") }
        val content = MailContent.extract(message { setContent(multipart("mixed", textPart("본문"), image, forwarded)) })
        assertEquals("본문", content.body); assertEquals(2, content.attachments.size)
    }
}
