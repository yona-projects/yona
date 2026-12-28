package dev.yona.bootstrap

import java.security.SecureRandom

/**
 * 최초 기동 때 초기 관리자(`admin`)의 비밀번호를 정하는 규칙이다.
 *
 * v1.6은 `conf/initial-data.yml`의 고정 해시(비밀번호 `admin00`)로 계정을 만들고, 사이트 비밀 키가 기본값일 때 뜨는 설정 화면이 이 비밀번호를 바꾸게 했다.
 * 그러나 비밀 키를 설정 파일이나 환경 변수로 미리 준 배포에서는 이 화면이 뜨지 않아 공개된 초기 비밀번호가 그대로 남았다. v2는 이 경우에만
 * 지정한 비밀번호(`yona.initial-admin-password`)를 쓰고, 없으면 무작위 비밀번호를 만들어 기동 로그에 한 번 알린다(보안 점검 H-7).
 * 비밀 키 없이 한 번 기동한 뒤에 비밀 키를 준 배포도 같다. 다음 기동에서 관리자가 아직 공개된 초기 비밀번호를 쓰면 같은 규칙으로 바꾼다([InitialDataLoader]).
 */
object InitialAdminPassword {
    /** 정해진 비밀번호이다. [generated]가 `true`이면 운영자가 모르므로 로그로 알려야 한다. */
    data class Plan(val raw: String, val generated: Boolean)

    private val random = SecureRandom()
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
    private const val LENGTH = 24

    /**
     * @param secretInvalid 사이트 비밀 키가 아직 기본값이면 `true`이다. 이때는 설정 화면이 정하므로 `null`을 돌려 고정 해시를 그대로 둔다.
     * @param configured `yona.initial-admin-password` 값이다. 비어 있으면 무작위 값을 만든다.
     */
    fun plan(secretInvalid: Boolean, configured: String, random: () -> String = ::randomPassword): Plan? = when {
        secretInvalid -> null
        configured.isNotBlank() -> Plan(configured, generated = false)
        else -> Plan(random(), generated = true)
    }

    /** 혼동하기 쉬운 문자를 뺀 24자 무작위 비밀번호이다. */
    fun randomPassword(): String = buildString { repeat(LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }
}
