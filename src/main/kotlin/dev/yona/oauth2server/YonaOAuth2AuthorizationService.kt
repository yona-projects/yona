package dev.yona.oauth2server

import dev.yona.domain.apitoken.TokenHasher
import dev.yona.domain.oauth2server.OAuthAuthorization
import dev.yona.domain.oauth2server.OAuthAuthorizationRepository
import org.springframework.dao.DataRetrievalFailureException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.jackson.SecurityJacksonModules
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.core.OAuth2RefreshToken
import org.springframework.security.oauth2.core.OAuth2Token
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.jackson.OAuth2AuthorizationServerJacksonModule
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.json.JsonMapper
import java.security.Principal
import java.time.Instant
import java.util.Date

/**
 * OAuth 인가의 저장소이다(추가 개발 항목 X-1, `decisions.md` D-71). Spring Authorization Server의 [OAuth2AuthorizationService]를 JPA로 구현한다. **토큰 값은 저장하지 않고 SHA-256 해시만 둔다**
 * (개인용 토큰과 같다). 저장한 인가를 다시 읽을 때 토큰 값 자리에는 `h:<해시>`를 넣는다(진짜 값은 서버도 모른다). 이미 읽은 인가를 다시 저장할 때는 `h:` 값을 해시로 되돌려 다시 해시하지 않는다.
 * 인가 요청의 주인(`Principal`)은 사용자 번호만 담은 단순한 인증 객체로 바꿔 저장한다(세션 인증 객체를 직렬화하지 않는다).
 */
@Component
class YonaOAuth2AuthorizationService(
    private val authorizations: OAuthAuthorizationRepository,
    private val registeredClients: RegisteredClientRepository,
    private val users: dev.yona.domain.user.UserRepository,
    private val audit: dev.yona.domain.audit.AuditRecorder,
    private val meters: io.micrometer.core.instrument.MeterRegistry
) : OAuth2AuthorizationService {

    private val mapper: JsonMapper = JsonMapper.builder().addModules(SecurityJacksonModules.getModules(YonaOAuth2AuthorizationService::class.java.classLoader)).addModule(OAuth2AuthorizationServerJacksonModule()).build()
    private val mapType = object : TypeReference<Map<String, Any?>>() {}

    /**
     * 인가를 저장한다. 읽어 온 인가이면 행을 잠그고 읽은 뒤에 바뀌지 않았는지 확인한다.
     *
     * - 새 액세스 토큰을 발급하는 저장: 그 사이 인가가 지워졌거나(접근 취소, 재사용 감지) 바뀌었으면(다른 요청의 갱신, 폐기) `invalid_grant`로 거절한다.
     *   그대로 저장하면 취소한 인가가 되살아나거나 같은 토큰으로 두 번 발급된다.
     * - 발급하지 않는 저장(폐기 등): 이미 지워졌으면 할 일이 없으므로 조용히 끝낸다. 그 사이 갱신되었으면 덮어써 새 토큰도 쓸 수 없게 한다.
     */
    @Transactional
    override fun save(authorization: OAuth2Authorization) {
        val before = authorizations.findForUpdate(authorization.id)
        val loaded = authorization.getAttribute<String>(LOADED)
        if (loaded != null) {
            val issued = authorization.accessToken?.token?.tokenValue?.let(::hashOf)
            val issuing = issued != null && issued != loaded.substringBefore(':')
            if (issuing && (before == null || snapshotOf(before) != loaded)) throw OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT)
            if (before == null) return
        }
        val oldAccess = before?.accessTokenHash; val oldRefresh = before?.refreshTokenHash
        val entity = toEntity(authorization)
        // 갱신 토큰이 바뀌면 바로 앞 토큰의 해시를 남긴다. 이 값이 다시 오면 이미 쓴 토큰의 재사용이다
        if (oldRefresh != null && entity.refreshTokenHash != oldRefresh) entity.previousRefreshTokenHash = oldRefresh
        authorizations.save(entity)
        if (entity.accessTokenHash != null && entity.accessTokenHash != oldAccess) recordIssued(entity, grant = if (oldAccess == null) "authorization_code" else "refresh_token")
    }

    /** 토큰을 새로 발급했음을 감사 기록과 지표에 남긴다. 토큰 값은 남기지 않는다. */
    private fun recordIssued(entity: OAuthAuthorization, grant: String) {
        val user = entity.userId?.let { users.findById(it).orElse(null) }
        val client = registeredClients.findById(entity.clientRowId.toString())
        audit.record(
            dev.yona.domain.audit.AuditEvent(
                "oauth.token_issued", targetType = "oauth_client", targetId = entity.clientRowId?.toString(), targetLabel = client?.clientId,
                details = mapOf("grant" to grant, "scopes" to entity.accessTokenScopes.orEmpty().split(',').filter { it.isNotEmpty() }, "refresh_token" to (entity.refreshTokenHash != null)),
                actor = user?.let { dev.yona.domain.audit.AuditActor(dev.yona.domain.audit.AuditActorType.USER, it.id, it.loginId) }
            )
        )
        meters.counter("yona.oauth.tokens", "grant", grant, "client_type", if (client?.clientAuthenticationMethods?.any { it.value == "none" } == true) "public" else "confidential").increment()
    }

    @Transactional
    override fun remove(authorization: OAuth2Authorization) {
        authorizations.deleteRow(authorization.id)
    }

    @Transactional(readOnly = true)
    override fun findById(id: String): OAuth2Authorization? = authorizations.findById(id).orElse(null)?.let(::toObject)

    @Transactional
    override fun findByToken(token: String, tokenType: OAuth2TokenType?): OAuth2Authorization? {
        val hash = TokenHasher.sha256Hex(token)
        if (tokenType?.value == OAuth2ParameterNames.REFRESH_TOKEN || tokenType == null) {
            // 이미 쓴(바뀐) 갱신 토큰이 다시 오면 탈취를 의심해 그 인가 전체를 취소한다
            reusedBy(token, hash)?.let { reused ->
                // 같은 토큰이 동시에 여러 번 올 수 있다. 실제로 지운 요청만 기록한다
                if (authorizations.deleteRow(requireNotNull(reused.id)) > 0) recordReuse(reused)
                return null
            }
        }
        val found = when (tokenType?.value) {
            OAuth2ParameterNames.STATE -> authorizations.findByState(token)
            OAuth2ParameterNames.CODE -> authorizations.findByCodeHash(hash)
            OAuth2ParameterNames.ACCESS_TOKEN -> authorizations.findByAccessTokenHash(hash)
            OAuth2ParameterNames.REFRESH_TOKEN -> authorizations.findByRefreshTokenHash(hash)
            null -> authorizations.findByState(token) ?: authorizations.findByCodeHash(hash) ?: authorizations.findByAccessTokenHash(hash) ?: authorizations.findByRefreshTokenHash(hash)
            else -> null
        }
        return found?.let { toObject(it, token) }
    }

    /**
     * [token]이 이미 쓴 갱신 토큰이면 그 인가이다. 토큰에 든 인가 번호로 찾아 지금 토큰과 다르면 몇 번 전의 것이든 재사용이다. 번호를 넣기 전에 발급한 토큰은 바로 앞 토큰의 해시로만 알아본다.
     */
    private fun reusedBy(token: String, hash: String): OAuthAuthorization? =
        authorizations.findByPreviousRefreshTokenHash(hash)
            ?: YonaTokenGenerator.authorizationIdOf(token)?.let { authorizations.findById(it).orElse(null) }?.takeIf { it.refreshTokenHash != null && it.refreshTokenHash != hash }

    private fun recordReuse(entity: OAuthAuthorization) {
        val user = entity.userId?.let { users.findById(it).orElse(null) }
        audit.record(
            dev.yona.domain.audit.AuditEvent(
                "oauth.refresh_reuse_detected", dev.yona.domain.audit.AuditOutcome.DENIED, targetType = "oauth_client", targetId = entity.clientRowId?.toString(),
                targetLabel = registeredClients.findById(entity.clientRowId.toString())?.clientId, details = mapOf("revoked" to "authorization"),
                actor = user?.let { dev.yona.domain.audit.AuditActor(dev.yona.domain.audit.AuditActorType.USER, it.id, it.loginId) }
            )
        )
    }

    private fun toEntity(source: OAuth2Authorization): OAuthAuthorization {
        val entity = authorizations.findById(source.id).orElse(null) ?: OAuthAuthorization(id = source.id, createdDate = Date())
        entity.clientRowId = source.registeredClientId.toLong()
        entity.userId = source.principalName.toLong()
        entity.grantType = source.authorizationGrantType.value
        entity.authorizedScopes = source.authorizedScopes.joinToString(",")
        entity.state = source.getAttribute<String>(OAuth2ParameterNames.STATE)
        val attributes = LinkedHashMap(source.attributes)
        attributes.remove(LOADED)
        attributes[Principal::class.java.name] = UsernamePasswordAuthenticationToken.authenticated(source.principalName, null, emptyList())
        entity.attributes = mapper.writeValueAsString(attributes)

        source.getToken(OAuth2AuthorizationCode::class.java).let { t ->
            entity.codeHash = t?.token?.tokenValue?.let(::hashOf); entity.codeIssuedDate = t?.token?.issuedAt?.let(Date::from); entity.codeExpiresDate = t?.token?.expiresAt?.let(Date::from); entity.codeMetadata = t?.let { mapper.writeValueAsString(it.metadata) }
        }
        source.getToken(OAuth2AccessToken::class.java).let { t ->
            entity.accessTokenHash = t?.token?.tokenValue?.let(::hashOf); entity.accessTokenIssuedDate = t?.token?.issuedAt?.let(Date::from); entity.accessTokenExpiresDate = t?.token?.expiresAt?.let(Date::from)
            entity.accessTokenMetadata = t?.let { mapper.writeValueAsString(it.metadata) }; entity.accessTokenScopes = t?.token?.scopes?.joinToString(",")
        }
        source.getToken(OAuth2RefreshToken::class.java).let { t ->
            entity.refreshTokenHash = t?.token?.tokenValue?.let(::hashOf); entity.refreshTokenIssuedDate = t?.token?.issuedAt?.let(Date::from); entity.refreshTokenExpiresDate = t?.token?.expiresAt?.let(Date::from)
            entity.refreshTokenMetadata = t?.let { mapper.writeValueAsString(it.metadata) }
        }
        return entity
    }

    /**
     * 저장한 행을 인가 객체로 바꾼다. 토큰 값 자리에는 `h:<해시>`를 넣되, 조회에 쓴 진짜 값([presented])의 해시와 같은 토큰은 그 진짜 값을 넣는다
     * (라이브러리가 취소할 때 값으로 토큰을 찾기 때문이다).
     */
    private fun toObject(entity: OAuthAuthorization, presented: String? = null): OAuth2Authorization {
        val presentedHash = presented?.let { TokenHasher.sha256Hex(it) }
        fun valueOf(hash: String) = if (presented != null && hash == presentedHash) presented else "$MARK$hash"
        val client = registeredClients.findById(entity.clientRowId.toString()) ?: throw DataRetrievalFailureException("앱이 없다: ${entity.clientRowId}")
        val builder = OAuth2Authorization.withRegisteredClient(client).id(requireNotNull(entity.id)).principalName(entity.userId.toString())
            .authorizationGrantType(AuthorizationGrantType(requireNotNull(entity.grantType))).authorizedScopes(entity.authorizedScopes.orEmpty().split(',').filter { it.isNotEmpty() }.toSet())
            .attributes { it.putAll(read(entity.attributes)); it[LOADED] = snapshotOf(entity) }
        entity.codeHash?.let { builder.token(OAuth2AuthorizationCode(valueOf(it), requireNotNull(entity.codeIssuedDate).toInstant(), requireNotNull(entity.codeExpiresDate).toInstant())) { m -> m.putAll(read(entity.codeMetadata)) } }
        entity.accessTokenHash?.let {
            builder.token(OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, valueOf(it), requireNotNull(entity.accessTokenIssuedDate).toInstant(), requireNotNull(entity.accessTokenExpiresDate).toInstant(), entity.accessTokenScopes.orEmpty().split(',').filter { s -> s.isNotEmpty() }.toSet())) { m -> m.putAll(read(entity.accessTokenMetadata)) }
        }
        entity.refreshTokenHash?.let { builder.token(OAuth2RefreshToken(valueOf(it), requireNotNull(entity.refreshTokenIssuedDate).toInstant(), requireNotNull(entity.refreshTokenExpiresDate).toInstant())) { m -> m.putAll(read(entity.refreshTokenMetadata)) } }
        return builder.build()
    }

    /** 읽은 시점의 토큰 상태를 나타내는 값이다. `<액세스 토큰 해시>:<토큰 열 전체의 해시>` 형태이며, 저장할 때 그 사이 바뀌었는지 견준다. */
    private fun snapshotOf(entity: OAuthAuthorization): String = entity.accessTokenHash.orEmpty() + ":" + TokenHasher.sha256Hex(
        listOf(entity.codeHash, entity.codeMetadata, entity.accessTokenHash, entity.accessTokenMetadata, entity.refreshTokenHash, entity.refreshTokenMetadata).joinToString("\n") { it.orEmpty() }
    )

    private fun read(json: String?): Map<String, Any> = if (json.isNullOrBlank()) emptyMap() else mapper.readValue(json, mapType).filterValues { it != null }.mapValues { requireNotNull(it.value) }

    private fun hashOf(value: String): String = if (value.startsWith(MARK)) value.substring(MARK.length) else TokenHasher.sha256Hex(value)

    private companion object {
        const val MARK = "h:"

        /** 읽은 시점의 상태([snapshotOf])를 담는 속성 이름이다. 메모리에서만 쓰고 저장하지 않는다. */
        const val LOADED = "dev.yona.oauth2server.loaded"
    }
}
