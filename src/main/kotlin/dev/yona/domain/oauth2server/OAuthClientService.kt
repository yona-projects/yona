package dev.yona.domain.oauth2server

import dev.yona.domain.apitoken.ApiScopes
import dev.yona.domain.apitoken.TokenHasher
import dev.yona.domain.user.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.net.URI
import java.security.SecureRandom
import java.util.Date

/** OAuth 앱 만들기 결과이다. [Created.secret]은 기밀 앱의 비밀 값이며 **이때만** 알 수 있다. */
sealed interface ClientCreation {
    data class Created(val client: OAuthClient, val secret: String?) : ClientCreation
    data class Rejected(val messageKey: String) : ClientCreation
}

/** OAuth 앱 소유자 이전 결과이다. */
sealed interface ClientTransfer {
    data class Done(val client: OAuthClient) : ClientTransfer
    data class Rejected(val messageKey: String) : ClientTransfer
}

/** OAuth 앱 고치기 결과이다. */
sealed interface ClientEdit {
    data class Done(val client: OAuthClient) : ClientEdit
    data class Rejected(val messageKey: String) : ClientEdit
}

/**
 * OAuth 앱의 소유자이다(사용자 또는 조직, X-39 `decisions.md` D-78). [type]은 [OAuthClient.USER]나 [OAuthClient.ORGANIZATION]이고 [id]는 그 소유자의 번호이다.
 */
data class ClientOwner(val type: String, val id: Long) {

    /** 감사 기록에 담을 글자이다(`user:번호`, `organization:번호`). */
    fun label(): String = "${type.lowercase()}:$id"

    companion object {
        fun of(user: User) = ClientOwner(OAuthClient.USER, requireNotNull(user.id))
        fun of(organization: dev.yona.domain.project.Organization) = ClientOwner(OAuthClient.ORGANIZATION, requireNotNull(organization.id))
    }
}

/** OAuth 앱이 요청할 수 있는 범위이다(`decisions.md` D-71 9, 11번). */
object OAuthScopes {

    /**
     * OAuth 앱에 **주지 않는** 범위이다(선생님 결정 2026-11-02, D-71 11번). 사이트 관리자 범위(`site_admin`)는 외부 앱에 사이트 전체 권한을 위임하는 사고를 막으려고 빼고,
     * SSH 키, GPG 키, 배포 키의 모든 범위(`admin:`, `write:`, `read:`)는 앱이 자기 키를 몰래 등록해 계정에 지속적으로 접근하는 일(계정 탈취)과 키 목록 노출을 막으려고 뺀다.
     * 이 범위가 필요한 도구는 개인용 토큰(PAT)을 쓴다.
     */
    val BLOCKED: Set<String> = setOf(ApiScopes.SITE_ADMIN) + listOf("ssh_key", "gpg_key", "deploy_key").flatMap { listOf("admin:$it", "write:$it", "read:$it") }

    /** OIDC 범위이다(X-40, D-77). 사용자 식별(`openid`), 프로필(`profile`), 이메일(`email`). 서명 키를 정해 OIDC를 켠 서버에서만 앱에 줄 수 있다. */
    val OIDC: List<String> = listOf("openid", "profile", "email")

    /** 앱이 고를 수 있는 API 범위(화면에 보이는 순서)이다. 보호 자원 메타데이터의 지원 범위도 이것이다(OIDC 범위는 자원 접근 범위가 아니다). */
    fun grantable(): List<String> = ApiScopes.selectable(true).filter { it !in BLOCKED }

    /** 앱이 고를 수 있는 범위 전부이다. [oidc]가 참이면(OIDC가 켜져 있으면) OIDC 범위를 앞에 둔다. */
    fun forApps(oidc: Boolean): List<String> = (if (oidc) OIDC else emptyList()) + grantable()

    /** [scopes]가 비어 있지 않고 모두 [forApps]이면 `true`이다. */
    fun valid(scopes: Collection<String>, oidc: Boolean = false): Boolean = scopes.isNotEmpty() && scopes.all { it in forApps(oidc) }

    /** 저장된 쉼표 문자열에서 앱에 허용된 범위를 읽는다. 모르는 범위는 건너뛰고, OIDC 범위는 [oidc]가 참일 때만 받는다. */
    fun parseAllowed(raw: String?, oidc: Boolean): Set<String> =
        ApiScopes.parseOrEmpty(raw) + (if (oidc) raw.orEmpty().split(',').map { it.trim() }.filter { it in OIDC } else emptyList())
}

/**
 * 사용자가 만드는 OAuth 앱(클라이언트)이다(추가 개발 항목 X-1, `decisions.md` D-71). 만들기, 고치기, 비밀 값 다시 만들기, 지우기는 소유자만 하고, 관리자는 사이트 전체 목록을 보고 지울 수 있다.
 * 기밀 앱의 비밀 값은 `yona_cs_`로 시작하는 무작위 값이고 SHA-256만 저장한다(개인용 토큰과 같은 방식).
 */
@Service
class OAuthClientService(
    private val clients: OAuthClientRepository,
    private val authorizations: OAuthAuthorizationRepository,
    private val consents: OAuthConsentRepository,
    private val orgApprovals: OrganizationOAuthApprovalRepository,
    private val audit: dev.yona.domain.audit.AuditRecorder,
    private val oidc: dev.yona.oauth2server.oidc.OidcSettings
) {

    private val random = SecureRandom()

    /** 사용자가 앱을 만든다. */
    @Transactional
    fun create(
        owner: User, name: String, description: String, homeUrl: String, redirectUris: String, confidential: Boolean, scopes: Set<String>, now: Date = Date()
    ): ClientCreation = createFor(ClientOwner.of(owner), owner, name, description, homeUrl, redirectUris, confidential, scopes, now)

    /** [owner]가 소유하는 앱을 만든다. [actor]는 만든 사용자이며 감사 기록의 행위자이다. 소유자마다 [MAX_PER_OWNER]개까지이다. */
    @Transactional
    fun createFor(
        owner: ClientOwner, actor: User, name: String, description: String, homeUrl: String, redirectUris: String, confidential: Boolean, scopes: Set<String>, now: Date = Date()
    ): ClientCreation {
        invalid(name, description, homeUrl, redirectUris, scopes)?.let { return ClientCreation.Rejected(it) }
        if (clients.countByOwnerTypeAndOwnerId(owner.type, owner.id) >= MAX_PER_OWNER) return ClientCreation.Rejected("oauth.error.limit")
        val secret = if (confidential) SECRET_PREFIX + randomString(SECRET_LENGTH) else null
        val client = clients.save(
            OAuthClient(
                clientId = CLIENT_ID_PREFIX + randomString(CLIENT_ID_LENGTH), name = name.trim(), description = description.trim(), homeUrl = homeUrl.trim(),
                redirectUris = RedirectUris.format(RedirectUris.parse(redirectUris)), confidential = confidential, secretHash = secret?.let { TokenHasher.sha256Hex(it) },
                allowedScopes = ApiScopes.format(scopes), registration = OAuthClient.USER, ownerType = owner.type, ownerId = owner.id, createdDate = now
            )
        )
        audit.record(clientEvent("oauth.client_created", client, actor, mapOf("confidential" to confidential, "scopes" to scopes.sorted())))
        return ClientCreation.Created(client, secret)
    }

    /** 소유자의 앱 목록이다. 최근에 만든 순서이다. */
    @Transactional(readOnly = true)
    fun list(owner: User): List<OAuthClient> = listFor(ClientOwner.of(owner))

    /** [owner]가 소유한 앱 목록이다. 최근에 만든 순서이다. */
    @Transactional(readOnly = true)
    fun listFor(owner: ClientOwner): List<OAuthClient> = clients.findByOwnerTypeAndOwnerIdOrderByCreatedDateDescIdDesc(owner.type, owner.id)

    /** 소유자의 앱 하나이다. 남의 앱이거나 없으면 `null`이다. */
    @Transactional(readOnly = true)
    fun find(owner: User, id: Long): OAuthClient? = findFor(ClientOwner.of(owner), id)

    /** [owner]가 소유한 앱 하나이다. 다른 소유자의 앱이거나 없으면 `null`이다. */
    @Transactional(readOnly = true)
    fun findFor(owner: ClientOwner, id: Long): OAuthClient? = owned(owner, id)

    /** 앱의 이름, 설명, 홈 주소, 리디렉션 주소, 허용 범위를 고친다. 클라이언트 ID와 공개 또는 기밀 구분은 바뀌지 않는다. */
    @Transactional
    fun update(owner: User, id: Long, name: String, description: String, homeUrl: String, redirectUris: String, scopes: Set<String>, now: Date = Date()): ClientEdit =
        updateFor(ClientOwner.of(owner), owner, id, name, description, homeUrl, redirectUris, scopes, now)

    /** [owner]의 앱을 고친다. [actor]는 고친 사용자이다. */
    @Transactional
    fun updateFor(owner: ClientOwner, actor: User, id: Long, name: String, description: String, homeUrl: String, redirectUris: String, scopes: Set<String>, now: Date = Date()): ClientEdit {
        val client = owned(owner, id) ?: return ClientEdit.Rejected("oauth.error.notFound")
        invalid(name, description, homeUrl, redirectUris, scopes)?.let { return ClientEdit.Rejected(it) }
        val before = auditedFields(client)
        client.name = name.trim(); client.description = description.trim(); client.homeUrl = homeUrl.trim()
        client.redirectUris = RedirectUris.format(RedirectUris.parse(redirectUris)); client.allowedScopes = ApiScopes.format(scopes); client.updatedDate = now
        audit.record(clientEvent("oauth.client_updated", client, actor, mapOf("scopes" to scopes.sorted(), "changes" to dev.yona.domain.audit.AuditDetails.diff(before, auditedFields(client)))))
        return ClientEdit.Done(clients.save(client))
    }

    /** 앱을 고친 감사 기록에서 이전 값과 견줄 항목이다. 인가 코드를 받는 리디렉션 주소가 기록이 길어 잘려도 남도록 맨 앞에 둔다. */
    private fun auditedFields(client: OAuthClient): Map<String, Any?> = linkedMapOf(
        "redirect_uris" to RedirectUris.parse(client.redirectUris), "home_url" to client.homeUrl.orEmpty(), "name" to client.name.orEmpty(), "description" to client.description.orEmpty()
    )

    /** 기밀 앱의 비밀 값을 새로 만든다. 새 값을 돌려주고 이전 값은 쓸 수 없다. 남의 앱이거나 공개 앱이면 `null`이다. */
    @Transactional
    fun regenerateSecret(owner: User, id: Long, now: Date = Date()): String? = regenerateSecretFor(ClientOwner.of(owner), owner, id, now)

    /** [owner]의 기밀 앱의 비밀 값을 새로 만든다. [actor]는 만든 사용자이다. */
    @Transactional
    fun regenerateSecretFor(owner: ClientOwner, actor: User, id: Long, now: Date = Date()): String? {
        val client = owned(owner, id)?.takeIf { it.confidential == true } ?: return null
        val secret = SECRET_PREFIX + randomString(SECRET_LENGTH)
        client.secretHash = TokenHasher.sha256Hex(secret); client.updatedDate = now
        clients.save(client)
        audit.record(clientEvent("oauth.client_secret_regenerated", client, actor))
        return secret
    }

    /** 소유자가 앱을 지운다. 남의 앱이거나 없으면 `false`이다. */
    @Transactional
    fun delete(owner: User, id: Long): Boolean = deleteFor(ClientOwner.of(owner), owner, id)

    /** [owner]의 앱을 지운다. [actor]는 지운 사용자이다. 다른 소유자의 앱이거나 없으면 `false`이다. */
    @Transactional
    fun deleteFor(owner: ClientOwner, actor: User, id: Long): Boolean {
        val client = owned(owner, id) ?: return false
        audit.record(clientEvent("oauth.client_deleted", client, actor, mapOf("by" to "owner")))
        removeClient(client)
        return true
    }

    /**
     * [from]이 소유한 앱을 [to]에게 넘긴다(X-39, D-78 5번). 클라이언트 ID, 비밀 값, 인가(토큰), 승인은 그대로이고 소유자만 바뀐다. 앱 이름을 [confirmName]으로 다시 입력해야 한다.
     * [to]로 넘길 권한이 있는지(조직 관리자인지)는 부르는 쪽이 확인한다. 소유자가 같거나, [to]의 앱이 한도([MAX_PER_OWNER])에 이르렀거나, 이름이 맞지 않으면 거절한다.
     * 감사 기록은 조직이 낀 쪽의 조직에 속하게 하고(받는 조직 우선), 보내는 쪽과 받는 쪽을 `사용자:번호`와 `조직:번호` 꼴로 담는다.
     */
    @Transactional
    fun transfer(from: ClientOwner, actor: User, id: Long, to: ClientOwner, confirmName: String, now: Date = Date()): ClientTransfer {
        val client = owned(from, id) ?: return ClientTransfer.Rejected("oauth.error.notFound")
        if (from == to) return ClientTransfer.Rejected("oauth.transfer.error.same")
        if (confirmName.trim() != client.name) return ClientTransfer.Rejected("oauth.transfer.error.confirm")
        if (clients.countByOwnerTypeAndOwnerId(to.type, to.id) >= MAX_PER_OWNER) return ClientTransfer.Rejected("oauth.error.limit")
        client.ownerType = to.type; client.ownerId = to.id; client.updatedDate = now
        clients.save(client)
        val organizationId = listOf(to, from).firstOrNull { it.type == OAuthClient.ORGANIZATION }?.id
        audit.record(
            clientEvent("oauth.client_transferred", client, actor, mapOf("from" to from.label(), "to" to to.label())).copy(organizationId = organizationId)
        )
        return ClientTransfer.Done(client)
    }

    /** 비밀 값이 [clientId] 기밀 앱의 것이면 `true`이다. 공개 앱이거나 앱이 없으면 `false`이다. 토큰 엔드포인트의 앱 인증과 같은 비교([dev.yona.oauth2server.SecretHashEncoder])를 쓴다. */
    @Transactional(readOnly = true)
    fun verifySecret(clientId: String, secret: String): Boolean {
        val stored = clients.findByClientId(clientId)?.takeIf { it.confidential == true }?.secretHash ?: return false
        return dev.yona.oauth2server.SecretHashEncoder.matches(secret, stored)
    }

    /** 사이트 전체의 앱이다(관리자 화면). */
    @Transactional(readOnly = true)
    fun listAll(): List<OAuthClient> = clients.findAllByOrderByCreatedDateDescIdDesc()

    /** 관리자가 앱을 지운다. 없으면 `false`이다. */
    @Transactional
    fun deleteAsAdmin(id: Long): Boolean {
        val client = clients.findById(id).orElse(null) ?: return false
        audit.record(clientEvent("oauth.client_deleted", client, null, mapOf("by" to "admin", "owner_id" to client.ownerId)))
        removeClient(client)
        return true
    }

    /** 사용자가 가진 앱을 모두 지운다(사용자 삭제 처리). */
    @Transactional
    fun deleteOwnedBy(owner: User) = deleteOwnedBy(ClientOwner.of(owner))

    /** [owner]가 가진 앱을 모두 지운다. 사용자를 지울 때와 조직을 지울 때 쓴다. 앱의 인가와 승인도 함께 지운다. */
    @Transactional
    fun deleteOwnedBy(owner: ClientOwner) {
        clients.findByOwnerTypeAndOwnerIdOrderByCreatedDateDescIdDesc(owner.type, owner.id).forEach { client ->
            audit.record(clientEvent("oauth.client_deleted", client, null, mapOf("by" to "owner_deleted")))
            removeClient(client)
        }
    }

    /** 앱을 지우면 그 앱의 모든 인가(발급한 토큰)와 사용자 승인도 함께 지운다. 토큰은 즉시 쓸 수 없게 된다. */
    private fun removeClient(client: OAuthClient) {
        val rowId = requireNotNull(client.id)
        authorizations.deleteByClient(rowId); consents.deleteByClient(rowId); orgApprovals.deleteByClient(rowId)
        clients.delete(client)
    }

    /** 앱 변경의 감사 이벤트이다. 비밀 값은 담지 않는다. [actor]가 없으면 요청의 행위자(관리자)를 쓴다. */
    private fun clientEvent(action: String, client: OAuthClient, actor: User?, details: Map<String, Any?> = emptyMap()) = dev.yona.domain.audit.AuditEvent(
        action, targetType = "oauth_client", targetId = client.id?.toString(), targetLabel = client.clientId, details = details + mapOf("name" to client.name),
        organizationId = client.ownerId?.takeIf { client.ownerType == OAuthClient.ORGANIZATION },
        actor = actor?.let { dev.yona.domain.audit.AuditActor(dev.yona.domain.audit.AuditActorType.USER, it.id, it.loginId) }
    )

    private fun owned(owner: ClientOwner, id: Long): OAuthClient? =
        clients.findById(id).orElse(null)?.takeIf { it.ownerType == owner.type && it.ownerId == owner.id }

    private fun invalid(name: String, description: String, homeUrl: String, redirectUris: String, scopes: Set<String>): String? {
        if (name.trim().isEmpty() || name.trim().length > NAME_MAX) return "oauth.error.name"
        if (description.trim().length > DESCRIPTION_MAX) return "oauth.error.description"
        if (homeUrl.isNotBlank() && !validHomeUrl(homeUrl.trim())) return "oauth.error.homeUrl"
        val uris = RedirectUris.parse(redirectUris)
        if (uris.isEmpty() || uris.size > MAX_REDIRECTS || uris.any { RedirectUris.problem(it) != null }) return "oauth.error.redirect"
        if (!OAuthScopes.valid(scopes, oidc.enabled)) return "oauth.error.scope"
        return null
    }

    private fun validHomeUrl(value: String): Boolean = value.length <= HOME_URL_MAX && try {
        val uri = URI(value); uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrEmpty() && uri.userInfo == null
    } catch (e: Exception) { false }

    private fun randomString(length: Int) = buildString(length) { repeat(length) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }

    companion object {
        const val CLIENT_ID_PREFIX = "yona_app_"
        const val SECRET_PREFIX = "yona_cs_"
        private const val CLIENT_ID_LENGTH = 20
        private const val SECRET_LENGTH = 40
        const val MAX_PER_OWNER = 20
        const val MAX_REDIRECTS = 10
        const val NAME_MAX = 100
        const val DESCRIPTION_MAX = 500
        const val HOME_URL_MAX = 500
        private const val ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    }
}
