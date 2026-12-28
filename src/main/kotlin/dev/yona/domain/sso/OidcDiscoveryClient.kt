package dev.yona.domain.sso

import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.net.URI

/**
 * OIDC 발견 문서(`<발급자>/.well-known/openid-configuration`)를 받아 필요한 값만 읽는다(X-16). 관리자가 설정을 저장할 때 한 번 쓰고 결과를 저장해 두므로 로그인마다 부르지 않는다.
 * 주소는 사이트 관리자만 정하며 사내 IdP를 쓰는 곳이 많아 사설 주소도 받는다. 응답의 크기와 시간 제한은 [SsoDocumentDownloader]가 지킨다.
 * 비밀 값과 토큰이 오가는 주소이므로 문서가 알린 주소도 발급자와 같이 `https`(루프백만 `http`)여야 한다.
 */
@Component
class OidcDiscoveryClient {

    /** 발견 결과이다. 성공하면 [discovery], 아니면 [error]가 있다. */
    data class Result(val discovery: OidcDiscovery? = null, val error: SsoSaveError? = null)

    private val mapper = JsonMapper.builder().build()

    /** 발급자 [issuer]의 발견 문서를 받는다. 통신이 끝날 때까지 기다리므로 데이터베이스 트랜잭션 안에서 부르지 않는다. */
    fun fetch(issuer: String): Result {
        val uri = runCatching { URI(issuer.trimEnd('/') + "/.well-known/openid-configuration") }.getOrNull() ?: return Result(error = SsoSaveError.UNREACHABLE)
        val body = when (val downloaded = SsoDocumentDownloader.fetch(uri, "application/json")) {
            is SsoDocumentDownloader.Result.Body -> downloaded.bytes
            SsoDocumentDownloader.Result.TooLarge -> return Result(error = SsoSaveError.INVALID_DISCOVERY)
            SsoDocumentDownloader.Result.Unreachable -> return Result(error = SsoSaveError.UNREACHABLE)
        }
        val node = runCatching { mapper.readTree(body) }.getOrNull()?.takeIf { it.isObject } ?: return Result(error = SsoSaveError.INVALID_DISCOVERY)
        fun text(name: String) = node.get(name)?.takeIf { it.isString }?.asString("")?.takeIf { it.isNotBlank() }
        val found = text("issuer") ?: return Result(error = SsoSaveError.INVALID_DISCOVERY)
        if (found != issuer) return Result(error = SsoSaveError.ISSUER_MISMATCH)
        val authorization = text("authorization_endpoint"); val token = text("token_endpoint"); val jwks = text("jwks_uri")
        if (authorization == null || token == null || jwks == null) return Result(error = SsoSaveError.INVALID_DISCOVERY)
        val userInfo = text("userinfo_endpoint")
        if (listOfNotNull(authorization, token, jwks, userInfo).any { SsoAddresses.problem(it, allowQuery = true) != null }) return Result(error = SsoSaveError.INVALID_DISCOVERY)
        return Result(OidcDiscovery(found, authorization, token, jwks, userInfo))
    }
}
