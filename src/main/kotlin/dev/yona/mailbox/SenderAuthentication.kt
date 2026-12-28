package dev.yona.mailbox

import jakarta.mail.internet.MimeMessage

/**
 * 받은 메일의 보낸 사람이 받는 서버에서 인증되었는지 본다. 받는 서버가 붙인 `Authentication-Results` 헤더(RFC 8601)에서
 * 보낸 사람 주소의 도메인과 맞는 DKIM, SPF, DMARC 통과가 하나라도 있어야 한다.
 * v1.6은 `From` 헤더를 그대로 믿어 IMAP 서버가 위조를 막아 주기를 바랄 뿐이었다(R-61-10).
 */
object SenderAuthentication {

    fun verified(message: MimeMessage, address: String): Boolean {
        val domain = address.substringAfterLast('@', "").lowercase()
        if (domain.isEmpty()) return false
        // 이름이 정확히 같은 헤더만 본다. 받는 서버는 이 이름만 지우므로 접미사가 붙은 이름까지 읽으면 보낸 사람이 결과를 지어낼 수 있다(A-693)
        val headers = message.getHeader("Authentication-Results")?.toList().orEmpty()
        return headers.any { value -> withoutQuoted(value).split(';').drop(1).any { method -> passes(method.trim().lowercase(), domain) } }
    }

    /**
     * 따옴표로 묶은 글과 괄호 주석을 뺀 값이다. 봉투의 보낸 사람(`smtp.mailfrom`)처럼 보낸 쪽이 정하는 글이 따옴표나 주석 안에 그대로 실리므로, 거기에 적힌
     * `; dkim=pass`를 결과로 읽으면 안 된다(A-693).
     */
    private fun withoutQuoted(value: String): String {
        val kept = StringBuilder()
        var quoted = false
        var depth = 0
        var index = 0
        while (index < value.length) {
            val c = value[index]
            when {
                c == '\\' && (quoted || depth > 0) -> index++
                c == '"' && depth == 0 -> { quoted = !quoted; if (!quoted) kept.append('_') }
                quoted -> Unit
                c == '(' -> depth++
                c == ')' && depth > 0 -> depth--
                depth == 0 -> kept.append(c)
            }
            index++
        }
        return kept.toString()
    }

    private fun passes(method: String, domain: String): Boolean {
        fun aligned(candidate: String?) = candidate != null && (candidate == domain || candidate.endsWith(".$domain") || domain.endsWith(".$candidate"))
        fun property(name: String) = Regex("""(?:^|\s)$name=([^\s;]+)""").find(method)?.groupValues?.get(1)
        return when {
            method.startsWith("dkim=pass") -> aligned(property("header\\.d"))
            method.startsWith("spf=pass") -> aligned(property("smtp\\.mailfrom")?.substringAfterLast('@'))
            method.startsWith("dmarc=pass") -> aligned(property("header\\.from")?.substringAfterLast('@'))
            else -> false
        }
    }
}
