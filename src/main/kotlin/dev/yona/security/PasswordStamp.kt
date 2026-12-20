package dev.yona.security

import java.security.MessageDigest
import java.util.Base64

/**
 * 비밀번호 해시의 지문이다. 로그인한 세션에 담아 두었다가 요청마다 현재 값과 비교한다.
 *
 * 비밀번호를 바꾸거나 재설정하면 해시가 달라지므로 그 전에 열린 다른 기기의 세션이 모두 무효가 된다. v1.6은 세션이 쿠키에 담긴 로그인 ID뿐이라
 * 비밀번호를 바꿔도 이미 열린 세션이 유지되었다(보안 점검 M-3). 해시 자체를 세션에 두지 않으려고 SHA-256 지문의 앞부분만 쓴다.
 */
object PasswordStamp {
    /** [passwordHash]의 지문이다. 해시가 없으면 `null`이다. */
    fun of(passwordHash: String?): String? {
        passwordHash ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(passwordHash.toByteArray())
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest.copyOf(12))
    }
}
