package dev.yona.oauth2server

import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.core.OAuth2RefreshToken
import org.springframework.security.oauth2.core.OAuth2Token
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * OAuth 토큰 생성기이다(추가 개발 항목 X-1, `decisions.md` D-71). 액세스 토큰은 `yona_oat_`, 갱신 토큰은 `yona_ort_`로 시작하는 무작위 불투명 값이다(접두어가 있어 비밀 값 검색 도구와 토큰 종류 판별에 쓸 수 있다).
 * 갱신 토큰에는 인가 번호를 함께 넣는다. 돌려 쓰고 버린 토큰이 몇 번 전의 것이든 다시 오면 어느 인가의 것인지 알아내 취소하기 위해서이다([authorizationIdOf]).
 * 수명은 앱의 토큰 설정을 따른다. 인가 코드는 라이브러리의 기본 생성기가 만든다.
 */
class YonaTokenGenerator : OAuth2TokenGenerator<OAuth2Token> {

    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()

    override fun generate(context: OAuth2TokenContext): OAuth2Token? {
        val settings = context.registeredClient.tokenSettings
        val issuedAt = Instant.now()
        return when (context.tokenType.value) {
            OAuth2ParameterNames.ACCESS_TOKEN -> OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, ACCESS_PREFIX + randomValue(), issuedAt, issuedAt.plus(settings.accessTokenTimeToLive), context.authorizedScopes)
            OAuth2ParameterNames.REFRESH_TOKEN -> OAuth2RefreshToken(REFRESH_PREFIX + authorizationPart(context.authorization?.id) + randomValue(), issuedAt, issuedAt.plus(settings.refreshTokenTimeToLive))
            else -> null
        }
    }

    private fun randomValue(): String = ByteArray(RANDOM_BYTES).also { random.nextBytes(it) }.let { encoder.encodeToString(it) }

    /** 인가 번호(UUID)를 22글자로 줄인 값이다. UUID가 아니면 넣지 않는다. */
    private fun authorizationPart(id: String?): String {
        val uuid = id?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return ""
        return encoder.encodeToString(ByteBuffer.allocate(UUID_BYTES).putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits).array())
    }

    companion object {
        const val ACCESS_PREFIX = "yona_oat_"
        const val REFRESH_PREFIX = "yona_ort_"
        private const val RANDOM_BYTES = 36
        private const val UUID_BYTES = 16
        private const val AUTHORIZATION_LENGTH = 22
        private const val RANDOM_LENGTH = 48

        /** 갱신 토큰에 든 인가 번호이다. 갱신 토큰이 아니거나 번호를 넣기 전에 발급한 토큰이면 `null`이다. */
        fun authorizationIdOf(refreshToken: String): String? {
            if (!refreshToken.startsWith(REFRESH_PREFIX) || refreshToken.length != REFRESH_PREFIX.length + AUTHORIZATION_LENGTH + RANDOM_LENGTH) return null
            val bytes = runCatching { Base64.getUrlDecoder().decode(refreshToken.substring(REFRESH_PREFIX.length, REFRESH_PREFIX.length + AUTHORIZATION_LENGTH)) }.getOrNull() ?: return null
            return ByteBuffer.wrap(bytes).let { UUID(it.getLong(), it.getLong()) }.toString()
        }
    }
}
