package dev.yona.domain.oauth2server

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.oauth2server.SecretHashEncoder
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 사용자가 만드는 OAuth 앱(클라이언트) 서비스(X-1 1단계, `decisions.md` D-71)를 검증한다: 공개와 기밀 앱 만들기, 비밀 값은 만든 직후에만 보이고 해시만 저장, 리디렉션 주소와 범위 검증,
 * 사용자당 한도, 소유자만 고치고 지우기, 비밀 값 다시 만들기, 관리자의 전체 목록과 삭제.
 */
@Transactional
class OAuthClientServiceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: OAuthClientService
    @Autowired private lateinit var clients: OAuthClientRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var siteUsers: dev.yona.domain.site.SiteUserService
    @Autowired private lateinit var em: jakarta.persistence.EntityManager
    @Autowired private lateinit var organizationService: dev.yona.domain.project.OrganizationService
    @Autowired private lateinit var management: dev.yona.domain.project.OrganizationManagementService
    @Autowired private lateinit var consents: OAuthConsentRepository
    @Autowired private lateinit var logs: dev.yona.domain.audit.AuditLogRepository

    private var n = 0

    private fun user() = users.save(User(loginId = "oc${++n}-${System.nanoTime()}", name = "oc$n", email = "oc$n-${System.nanoTime()}@example.com", state = UserState.ACTIVE))

    private fun create(owner: User, name: String = "내 앱", redirect: String = "https://app.example.com/callback", confidential: Boolean = true, scopes: Set<String> = setOf("read:user"), description: String = "", home: String = "") =
        service.create(owner, name, description, home, redirect, confidential, scopes)

    @Test
    fun `기밀 앱을 만들면 클라이언트 ID와 비밀 값을 한 번 돌려주고 비밀 값은 해시로만 저장한다`() {
        val u = user(); val created = assertIs<ClientCreation.Created>(create(u))
        val secret = assertNotNull(created.secret)
        assertTrue(created.client.clientId!!.startsWith("yona_app_") && secret.startsWith("yona_cs_"))
        val stored = clients.findByClientId(created.client.clientId!!)!!
        assertNotEquals(secret, stored.secretHash); assertEquals(64, stored.secretHash!!.length)
        assertEquals(true, stored.confidential); assertEquals("USER", stored.ownerType); assertEquals(u.id, stored.ownerId); assertEquals("USER", stored.registration)
    }

    @Test
    fun `공개 앱은 비밀 값이 없다`() {
        val created = assertIs<ClientCreation.Created>(create(user(), confidential = false))
        assertNull(created.secret); assertNull(created.client.secretHash); assertEquals(false, created.client.confidential)
    }

    @Test
    fun `클라이언트 ID는 앱마다 다르다`() {
        val u = user()
        val a = assertIs<ClientCreation.Created>(create(u)).client.clientId; val b = assertIs<ClientCreation.Created>(create(u)).client.clientId
        assertNotEquals(a, b)
    }

    @Test
    fun `이름과 설명과 홈 주소와 리디렉션 주소와 범위를 검증한다`() {
        val u = user()
        assertEquals("oauth.error.name", assertIs<ClientCreation.Rejected>(create(u, name = "  ")).messageKey)
        assertEquals("oauth.error.name", assertIs<ClientCreation.Rejected>(create(u, name = "a".repeat(101))).messageKey)
        assertEquals("oauth.error.description", assertIs<ClientCreation.Rejected>(create(u, description = "a".repeat(501))).messageKey)
        assertEquals("oauth.error.homeUrl", assertIs<ClientCreation.Rejected>(create(u, home = "javascript:alert(1)")).messageKey)
        assertEquals("oauth.error.redirect", assertIs<ClientCreation.Rejected>(create(u, redirect = "")).messageKey)
        assertEquals("oauth.error.redirect", assertIs<ClientCreation.Rejected>(create(u, redirect = "http://example.com/cb")).messageKey)
        assertEquals("oauth.error.redirect", assertIs<ClientCreation.Rejected>(create(u, redirect = (1..11).joinToString("\n") { "https://a$it.example/cb" })).messageKey, "주소는 10개까지")
        assertEquals("oauth.error.scope", assertIs<ClientCreation.Rejected>(create(u, scopes = emptySet())).messageKey)
        assertEquals("oauth.error.scope", assertIs<ClientCreation.Rejected>(create(u, scopes = setOf("nope"))).messageKey)
        assertEquals("oauth.error.scope", assertIs<ClientCreation.Rejected>(create(u, scopes = setOf("site_admin"))).messageKey, "사이트 관리자 범위는 OAuth 앱에 주지 않는다")
        assertEquals(0, clients.count())
    }

    @Test
    fun `SSH 키와 GPG 키와 배포 키의 모든 범위는 OAuth 앱에 주지 않는다`() {
        val u = user()
        for (scope in listOf("admin", "write", "read").flatMap { p -> listOf("ssh_key", "gpg_key", "deploy_key").map { "$p:$it" } }) {
            assertEquals("oauth.error.scope", assertIs<ClientCreation.Rejected>(create(u, scopes = setOf("read:user", scope))).messageKey, scope)
        }
        assertTrue(OAuthScopes.grantable().none { it.endsWith("_key") || it == "site_admin" })
        assertTrue(OAuthScopes.grantable().containsAll(listOf("repo", "read:user", "read:org", "user:email")))
        assertEquals(0, clients.count())
    }

    @Test
    fun `여러 줄 리디렉션 주소는 정리해 저장한다`() {
        val c = assertIs<ClientCreation.Created>(create(user(), redirect = " https://a.example/cb \n\nhttp://localhost/cb\nhttps://a.example/cb")).client
        assertEquals(listOf("https://a.example/cb", "http://localhost/cb"), RedirectUris.parse(c.redirectUris))
    }

    @Test
    fun `사용자당 앱은 20개까지이다`() {
        val u = user(); repeat(20) { assertIs<ClientCreation.Created>(create(u, name = "앱$it")) }
        assertEquals("oauth.error.limit", assertIs<ClientCreation.Rejected>(create(u)).messageKey)
        assertIs<ClientCreation.Created>(create(user()))
    }

    @Test
    fun `목록은 소유자의 앱만 최근 순으로 보인다`() {
        val a = user(); val b = user()
        val first = assertIs<ClientCreation.Created>(create(a, name = "첫째")).client; val second = assertIs<ClientCreation.Created>(create(a, name = "둘째")).client; create(b, name = "남의 앱")
        assertEquals(listOf(second.id, first.id), service.list(a).map { it.id })
    }

    @Test
    fun `소유자만 고치고 비밀 값을 다시 만들고 지운다`() {
        val owner = user(); val other = user(); val c = assertIs<ClientCreation.Created>(create(owner)).client; val id = c.id!!
        assertIs<ClientEdit.Rejected>(service.update(other, id, "해킹", "", "", "https://evil.example/cb", setOf("read:user")))
        assertEquals("내 앱", service.find(owner, id)!!.name); assertNull(service.find(other, id))
        val done = assertIs<ClientEdit.Done>(service.update(owner, id, "새 이름", "설명", "https://home.example", "https://new.example/cb", setOf("read:user", "read:org")))
        assertEquals("새 이름", done.client.name); assertEquals("https://new.example/cb", done.client.redirectUris); assertEquals("read:user,read:org", done.client.allowedScopes)
        assertEquals(c.clientId, done.client.clientId, "클라이언트 ID는 바뀌지 않는다")
        assertNull(service.regenerateSecret(other, id)); assertFalse(service.delete(other, id)); assertNotNull(clients.findById(id).orElse(null))
        assertTrue(service.delete(owner, id)); assertNull(clients.findById(id).orElse(null))
    }

    @Test
    fun `비밀 값을 다시 만들면 새 값이 나오고 이전 값은 쓸 수 없고 공개 앱은 다시 만들 수 없다`() {
        val u = user(); val created = assertIs<ClientCreation.Created>(create(u)); val oldHash = created.client.secretHash
        val fresh = assertNotNull(service.regenerateSecret(u, created.client.id!!))
        assertNotEquals(created.secret, fresh); assertNotEquals(oldHash, clients.findById(created.client.id!!).get().secretHash)
        val stored = clients.findById(created.client.id!!).get().secretHash
        assertTrue(SecretHashEncoder.matches(fresh, stored)); assertFalse(SecretHashEncoder.matches(created.secret, stored))
        val publicApp = assertIs<ClientCreation.Created>(create(u, confidential = false)).client
        assertNull(service.regenerateSecret(u, publicApp.id!!)); assertNull(publicApp.secretHash); assertFalse(SecretHashEncoder.matches("x", publicApp.secretHash))
    }

    @Test
    fun `관리자는 사이트 전체 앱을 보고 지울 수 있다`() {
        val a = user(); val b = user(); val c1 = assertIs<ClientCreation.Created>(create(a)).client; assertIs<ClientCreation.Created>(create(b))
        assertTrue(service.listAll().map { it.id }.containsAll(listOf(c1.id)) && service.listAll().size >= 2)
        assertTrue(service.deleteAsAdmin(c1.id!!)); assertFalse(service.deleteAsAdmin(c1.id!!))
    }

    @Test
    fun `사용자를 지우면 그 사용자의 앱도 지워진다`() {
        val u = user(); val other = user(); create(u); val keep = assertIs<ClientCreation.Created>(create(other)).client
        service.deleteOwnedBy(u)
        assertTrue(service.list(u).isEmpty()); assertNotNull(clients.findById(keep.id!!).orElse(null))
    }

    @Test
    fun `사이트 관리의 사용자 삭제 처리도 그 사용자의 앱을 지운다`() {
        val gone = user(); val stay = user(); create(gone); val keep = assertIs<ClientCreation.Created>(create(stay)).client
        em.flush(); siteUsers.deleteUser(gone); em.flush(); em.clear()
        assertTrue(service.list(gone).isEmpty()); assertNotNull(clients.findById(keep.id!!).orElse(null))
    }

    // --- 조직 소유 앱(X-39, D-78) ---

    private fun organization(admin: User) = organizationService.create("oo${++n}${System.nanoTime() % 100000}", null, admin)

    private fun createFor(org: dev.yona.domain.project.Organization, actor: User, name: String = "조직 앱") =
        service.createFor(ClientOwner.of(org), actor, name, "", "", "https://app.example.com/callback", true, setOf("read:user"))

    @Test
    fun `조직이 앱을 소유하고 감사 기록은 조직에 속하며 행위자는 만든 사용자이다`() {
        val admin = user(); val org = organization(admin)
        val client = assertIs<ClientCreation.Created>(createFor(org, admin)).client
        assertEquals("ORGANIZATION", client.ownerType); assertEquals(org.id, client.ownerId); assertEquals("USER", client.registration)
        val event = logs.findAll().single { it.action == "oauth.client_created" }
        assertEquals(org.id, event.organizationId); assertEquals(admin.id, event.actorId)
    }

    @Test
    fun `사용자의 앱 목록과 조직의 앱 목록은 서로 섞이지 않고 남의 소유로는 찾을 수 없다`() {
        val admin = user(); val org = organization(admin)
        val mine = assertIs<ClientCreation.Created>(create(admin)).client; val theirs = assertIs<ClientCreation.Created>(createFor(org, admin)).client
        assertEquals(listOf(mine.id), service.list(admin).map { it.id }); assertEquals(listOf(theirs.id), service.listFor(ClientOwner.of(org)).map { it.id })
        assertNull(service.find(admin, theirs.id!!)); assertNull(service.findFor(ClientOwner.of(org), mine.id!!))
        assertNotNull(service.findFor(ClientOwner.of(org), theirs.id!!))
    }

    @Test
    fun `조직 앱의 한도는 사용자와 따로 세어 20개이다`() {
        val admin = user(); val org = organization(admin)
        repeat(20) { assertIs<ClientCreation.Created>(createFor(org, admin)) }
        assertEquals("oauth.error.limit", assertIs<ClientCreation.Rejected>(createFor(org, admin)).messageKey)
        assertIs<ClientCreation.Created>(create(admin))
    }

    @Test
    fun `조직 앱도 소유 조직만 고치고 비밀 값을 다시 만들고 지운다`() {
        val admin = user(); val org = organization(admin); val other = organization(admin)
        val client = assertIs<ClientCreation.Created>(createFor(org, admin)).client; val id = client.id!!
        assertIs<ClientEdit.Rejected>(service.updateFor(ClientOwner.of(other), admin, id, "x", "", "", "https://a.example.com/cb", setOf("read:user")))
        assertIs<ClientEdit.Done>(service.updateFor(ClientOwner.of(org), admin, id, "바뀐 이름", "", "", "https://a.example.com/cb", setOf("read:user")))
        assertNull(service.regenerateSecretFor(ClientOwner.of(other), admin, id)); assertNotNull(service.regenerateSecretFor(ClientOwner.of(org), admin, id))
        assertFalse(service.deleteFor(ClientOwner.of(other), admin, id)); assertTrue(service.deleteFor(ClientOwner.of(org), admin, id))
        assertNull(clients.findById(id).orElse(null))
    }

    @Test
    fun `조직을 지우면 그 조직의 앱과 인가와 승인도 지워지고 다른 조직의 앱은 남는다`() {
        val admin = user(); val org = organization(admin); val other = organization(admin)
        val gone = assertIs<ClientCreation.Created>(createFor(org, admin)).client; val keep = assertIs<ClientCreation.Created>(createFor(other, admin)).client
        consents.save(OAuthConsent(clientRowId = gone.id, userId = user().id, scopes = "read:user", createdDate = Date())); em.flush()
        management.delete(org); em.flush(); em.clear()
        assertNull(clients.findById(gone.id!!).orElse(null)); assertEquals(0, consents.countByClientRowId(gone.id!!)); assertNotNull(clients.findById(keep.id!!).orElse(null))
    }

    // --- 소유자 이전(X-39, D-78 5번) ---

    @Test
    fun `사용자의 앱을 조직으로 이전하면 소유자만 바뀌고 클라이언트 ID와 비밀 값과 승인은 그대로이다`() {
        val admin = user(); val org = organization(admin)
        val created = assertIs<ClientCreation.Created>(create(admin)); val client = created.client; val clientId = client.clientId; val secretHash = client.secretHash
        consents.save(OAuthConsent(clientRowId = client.id, userId = user().id, scopes = "read:user", createdDate = Date())); em.flush()
        val done = assertIs<ClientTransfer.Done>(service.transfer(ClientOwner.of(admin), admin, client.id!!, ClientOwner.of(org), client.name!!))
        assertEquals("ORGANIZATION", done.client.ownerType); assertEquals(org.id, done.client.ownerId)
        assertEquals(clientId, done.client.clientId); assertEquals(secretHash, done.client.secretHash); assertEquals(1, consents.countByClientRowId(client.id!!))
        assertTrue(service.list(admin).isEmpty()); assertEquals(listOf(client.id), service.listFor(ClientOwner.of(org)).map { it.id })
        val event = logs.findAll().single { it.action == "oauth.client_transferred" }
        assertEquals(org.id, event.organizationId); assertEquals(admin.id, event.actorId)
        assertTrue(event.details!!.contains("\"from\":\"user:${admin.id}\"") && event.details!!.contains("\"to\":\"organization:${org.id}\""), event.details)
    }

    @Test
    fun `조직의 앱을 다른 조직이나 사용자에게 이전할 수 있다`() {
        val admin = user(); val a = organization(admin); val b = organization(admin)
        val client = assertIs<ClientCreation.Created>(createFor(a, admin)).client
        assertIs<ClientTransfer.Done>(service.transfer(ClientOwner.of(a), admin, client.id!!, ClientOwner.of(b), client.name!!))
        assertEquals(listOf(client.id), service.listFor(ClientOwner.of(b)).map { it.id }); assertTrue(service.listFor(ClientOwner.of(a)).isEmpty())
        assertIs<ClientTransfer.Done>(service.transfer(ClientOwner.of(b), admin, client.id!!, ClientOwner.of(admin), client.name!!))
        assertEquals(listOf(client.id), service.list(admin).map { it.id })
    }

    @Test
    fun `이전은 앱 이름을 다시 입력해야 하고 같은 소유자나 남의 앱이나 한도를 넘으면 거절한다`() {
        val admin = user(); val org = organization(admin); val other = organization(admin)
        val client = assertIs<ClientCreation.Created>(create(admin)).client; val id = client.id!!
        assertEquals("oauth.transfer.error.confirm", assertIs<ClientTransfer.Rejected>(service.transfer(ClientOwner.of(admin), admin, id, ClientOwner.of(org), "틀린 이름")).messageKey)
        assertEquals("oauth.transfer.error.same", assertIs<ClientTransfer.Rejected>(service.transfer(ClientOwner.of(admin), admin, id, ClientOwner.of(admin), client.name!!)).messageKey)
        assertEquals("oauth.error.notFound", assertIs<ClientTransfer.Rejected>(service.transfer(ClientOwner.of(other), admin, id, ClientOwner.of(org), client.name!!)).messageKey)
        repeat(20) { createFor(org, admin) }
        assertEquals("oauth.error.limit", assertIs<ClientTransfer.Rejected>(service.transfer(ClientOwner.of(admin), admin, id, ClientOwner.of(org), client.name!!)).messageKey)
        assertEquals(admin.id, clients.findById(id).get().ownerId); assertTrue(logs.findAll().none { it.action == "oauth.client_transferred" })
    }

    @Test
    fun `앱을 고치면 바뀐 항목과 리디렉션 주소의 이전 값과 새 값을 감사 기록에 남긴다`() {
        val owner = user(); val client = assertIs<ClientCreation.Created>(create(owner)).client
        assertIs<ClientEdit.Done>(service.update(owner, client.id!!, "내 앱", "", "https://home.example", "https://evil.example/cb", setOf("read:user")))
        val details = logs.findAll().single { it.action == "oauth.client_updated" }.details!!
        assertTrue(details.contains("https://app.example.com/callback") && details.contains("https://evil.example/cb"), details)
        assertTrue(details.contains("home_url") && details.contains("redirect_uris"), details)
        assertFalse(details.contains("\"description\""), "바뀌지 않은 항목은 적지 않는다: $details")
    }
}
