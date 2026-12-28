package dev.yona.domain.apitoken

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 개인용 API 토큰 서비스를 검증한다(로드맵 X-5, `decisions.md` D-36). 새 토큰은 `yona_pat_` + 임의 40자이고 해시만 저장하며,
 * 만료, 사용자 상태, 개수 한도, 마지막 사용 시각의 쓰기 줄이기를 지킨다.
 */
@Transactional
class ApiTokenServiceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: ApiTokenService
    @Autowired private lateinit var tokens: ApiTokenRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var siteUsers: dev.yona.domain.site.SiteUserService
    @PersistenceContext private lateinit var em: EntityManager

    private var sequence = 0

    private fun user(state: UserState = UserState.ACTIVE) = users.save(User(loginId = "tk${++sequence}", name = "tk$sequence", email = "tk$sequence@example.com", state = state))

    private fun days(n: Int) = Date(System.currentTimeMillis() + n * 86_400_000L)

    private fun created(result: TokenCreation) = (result as TokenCreation.Created)

    @Test
    fun `새 토큰은 접두사와 임의 40자이고 값은 한 번만 돌려주며 해시만 저장한다`() {
        val u = user()
        val c = created(service.create(u, "내 노트북", setOf("repo", "user"), days(30)))
        assertTrue(Regex("yona_pat_[0-9A-Za-z]{40}").matches(c.value), c.value)
        assertEquals(c.value.take(13), c.token.tokenPrefix)
        assertEquals(TokenHasher.sha256Hex(c.value), c.token.tokenHash)
        assertEquals(64, c.token.tokenHash!!.length)
        em.flush()
        assertEquals(0L, (em.createNativeQuery("select count(*) from api_token where token_hash = :v or token_prefix = :v").setParameter("v", c.value).singleResult as Number).toLong(), "원문은 저장하지 않는다")
        assertEquals(setOf("repo", "user"), c.token.scopes.toSet()); assertEquals(false, c.token.isLegacy); assertEquals(u.id, c.token.user?.id)
        assertNotNull(c.token.createdDate); assertNull(c.token.lastUsedDate)
    }

    @Test
    fun `같은 입력으로 만들어도 값은 매번 다르다`() {
        val u = user()
        assertTrue(created(service.create(u, "a", emptySet(), null)).value != created(service.create(u, "a", emptySet(), null)).value)
    }

    @Test
    fun `이름은 필수이고 100자까지이며 만료는 오늘 이후여야 한다`() {
        val u = user()
        assertEquals(TokenCreation.Rejected("apiToken.error.name"), service.create(u, " ", emptySet(), null))
        assertEquals(TokenCreation.Rejected("apiToken.error.name"), service.create(u, "x".repeat(101), emptySet(), null))
        assertEquals(TokenCreation.Rejected("apiToken.error.expires"), service.create(u, "이름", emptySet(), days(-1)))
        assertTrue(service.create(u, "x".repeat(100), emptySet(), null) is TokenCreation.Created)
    }

    @Test
    fun `사이트 관리자가 아니면 site admin 범위를 줄 수 없다`() {
        val u = user()
        assertEquals(TokenCreation.Rejected("apiToken.error.scope"), service.create(u, "관리", setOf("site_admin"), null, siteManager = false))
        assertTrue(service.create(u, "관리", setOf("site_admin"), null, siteManager = true) is TokenCreation.Created)
    }

    @Test
    fun `사용자당 토큰은 50개까지이다`() {
        val u = user()
        repeat(ApiTokenService.MAX_TOKENS) { assertTrue(service.create(u, "t$it", emptySet(), null) is TokenCreation.Created) }
        assertEquals(TokenCreation.Rejected("apiToken.error.limit"), service.create(u, "넘침", emptySet(), null))
    }

    @Test
    fun `설정한 최대 수명을 넘는 만료일은 받지 않는다`() {
        val u = user()
        assertEquals(TokenCreation.Rejected("apiToken.error.expires"), service.create(u, "길게", emptySet(), days(400), maxDays = 365))
        assertTrue(service.create(u, "적당히", emptySet(), days(300), maxDays = 365) is TokenCreation.Created)
        assertEquals(TokenCreation.Rejected("apiToken.error.expires"), service.create(u, "없음", emptySet(), null, maxDays = 365), "최대 수명이 있으면 만료 없음은 받지 않는다")
    }

    @Test
    fun `값으로 토큰을 찾고 틀린 값과 만료된 토큰은 거절한다`() {
        val u = user(); val c = created(service.create(u, "a", setOf("repo"), days(5)))
        assertEquals(c.token.id, service.authenticate(c.value)?.id)
        assertNull(service.authenticate(c.value + "x")); assertNull(service.authenticate("yona_pat_" + "a".repeat(40))); assertNull(service.authenticate(""))
        c.token.expiresDate = Date(System.currentTimeMillis() - 1000); tokens.save(c.token)
        assertNull(service.authenticate(c.value), "만료된 토큰")
    }

    @Test
    fun `잠기거나 삭제된 사용자의 토큰은 거절한다`() {
        val locked = user(); val c = created(service.create(locked, "a", emptySet(), null))
        locked.state = UserState.LOCKED; users.save(locked)
        assertNull(service.authenticate(c.value))
        locked.state = UserState.DELETED; users.save(locked)
        assertNull(service.authenticate(c.value))
        locked.state = UserState.ACTIVE; users.save(locked)
        assertNotNull(service.authenticate(c.value))
    }

    @Test
    fun `마지막 사용 시각은 1분에 한 번만 갱신한다`() {
        val u = user(); val c = created(service.create(u, "a", emptySet(), null))
        service.authenticate(c.value)
        val first = tokens.findById(c.token.id!!).get().lastUsedDate
        assertNotNull(first)
        service.authenticate(c.value)
        assertEquals(first, tokens.findById(c.token.id!!).get().lastUsedDate, "1분 안의 사용은 쓰지 않는다")
        c.token.lastUsedDate = Date(System.currentTimeMillis() - 120_000); tokens.save(c.token)
        service.authenticate(c.value)
        assertTrue(tokens.findById(c.token.id!!).get().lastUsedDate!!.time > System.currentTimeMillis() - 60_000)
    }

    @Test
    fun `자기 토큰만 목록에 보이고 지울 수 있다`() {
        val a = user(); val b = user()
        val mine = created(service.create(a, "내것", emptySet(), null)); service.create(b, "남의것", emptySet(), null)
        assertEquals(listOf("내것"), service.list(a).map { it.name })
        assertFalse(service.delete(b, mine.token.id!!), "다른 사용자의 토큰은 지울 수 없다")
        assertTrue(service.delete(a, mine.token.id!!))
        assertNull(service.authenticate(mine.value))
    }

    @Test
    fun `1년 넘게 쓰지 않은 토큰은 지운다`() {
        val u = user()
        val stale = created(service.create(u, "오래됨", emptySet(), null)); stale.token.createdDate = days(-400); stale.token.lastUsedDate = days(-370); tokens.save(stale.token)
        val neverUsedOld = created(service.create(u, "안 쓴 옛것", emptySet(), null)); neverUsedOld.token.createdDate = days(-400); tokens.save(neverUsedOld.token)
        val fresh = created(service.create(u, "최근", emptySet(), null))
        val legacy = tokens.save(ApiToken(user = u, name = "이전 토큰", tokenHash = TokenHasher.sha256Hex("legacy-value"), tokenPrefix = "lega", scopes = mutableSetOf("repo"), isLegacy = true, createdDate = days(-800)))
        em.flush()
        assertEquals(2, service.deleteUnused())
        assertEquals(setOf("최근", "이전 토큰"), service.list(u).map { it.name }.toSet())
        assertNotNull(tokens.findById(legacy.id!!).orElse(null), "이관한 이전 토큰은 자동 삭제하지 않는다(기존 사용자 유지)")
        assertNotNull(service.authenticate(fresh.value))
    }

    @Test
    fun `사용자를 삭제 처리하면 토큰이 모두 지워진다`() {
        val gone = user(); val stay = user()
        val a = created(service.create(gone, "a", emptySet(), null)); val b = created(service.create(stay, "b", emptySet(), null))
        em.flush()
        siteUsers.deleteUser(gone)
        em.flush(); em.clear()
        assertNull(service.authenticate(a.value)); assertNotNull(service.authenticate(b.value))
        assertEquals(0L, (em.createNativeQuery("select count(*) from api_token where user_id = ${gone.id}").singleResult as Number).toLong())
    }

    // --- 편집과 다시 만들기 (GitHub Classic 방식: 이름과 범위는 값을 유지한 채 바꾸고, 만료는 다시 만들기로만 바꾼다) ---

    @Test
    fun `편집은 이름과 범위만 바꾸고 값과 만료와 마지막 사용은 그대로이다`() {
        val u = user(); val c = created(service.create(u, "처음", setOf("repo"), days(30)))
        val expires = c.token.expiresDate
        val done = service.update(u, c.token.id!!, "바꿈", setOf("user", "read:org")) as TokenEdit.Done
        assertEquals("바꿈", done.token.name); assertEquals(setOf("user", "read:org"), done.token.scopes.toSet())
        assertEquals(expires, done.token.expiresDate); assertNotNull(service.authenticate(c.value), "값은 그대로 유효하다")
    }

    @Test
    fun `편집의 입력 오류와 남의 토큰과 없는 토큰`() {
        val u = user(); val other = user(); val c = created(service.create(u, "a", setOf("repo"), null))
        assertEquals("apiToken.error.name", (service.update(u, c.token.id!!, " ", setOf("repo")) as TokenEdit.Rejected).messageKey)
        assertEquals("apiToken.error.scope", (service.update(u, c.token.id!!, "a", setOf("nothing")) as TokenEdit.Rejected).messageKey)
        assertEquals("apiToken.error.scope", (service.update(u, c.token.id!!, "a", setOf("site_admin")) as TokenEdit.Rejected).messageKey)
        assertEquals(TokenEdit.NotFound, service.update(other, c.token.id!!, "a", emptySet()))
        assertEquals(TokenEdit.NotFound, service.update(u, 999_999L, "a", emptySet()))
    }

    @Test
    fun `이미 가진 범위는 편집에서 그대로 둘 수 있다 (이관한 옛 토큰은 모든 범위를 가진다)`() {
        val u = user(); val legacy = tokens.save(ApiToken(user = u, name = "이전 토큰", tokenHash = "h1", tokenPrefix = "abcd", scopes = ApiScopes.selectable(true).toMutableSet(), isLegacy = true, createdDate = Date()))
        val done = service.update(u, legacy.id!!, "이름 붙임", ApiScopes.selectable(true).toSet()) as TokenEdit.Done
        assertEquals("이름 붙임", done.token.name)
    }

    @Test
    fun `다시 만들기는 새 값을 주고 옛 값은 즉시 무효이며 만료를 새로 정한다`() {
        val u = user(); val c = created(service.create(u, "a", setOf("repo"), days(5)))
        val again = service.regenerate(u, c.token.id!!, days(90)) as TokenCreation.Created
        assertTrue(again.value != c.value); assertEquals(c.token.id, again.token.id); assertNull(again.token.lastUsedDate)
        em.flush(); em.clear()
        assertNull(service.authenticate(c.value)); assertNotNull(service.authenticate(again.value))
        val row = tokens.findById(c.token.id!!).get()
        assertEquals(again.value.take(13), row.tokenPrefix); assertEquals(setOf("repo"), row.scopes.toSet()); assertEquals("a", row.name)
        assertTrue(row.expiresDate!!.time > System.currentTimeMillis() + 89 * 86_400_000L)
    }

    @Test
    fun `다시 만들기의 만료 검사는 만들기와 같고 옛 토큰은 일반 토큰이 된다`() {
        val u = user()
        val legacy = tokens.save(ApiToken(user = u, name = "이전 토큰", tokenHash = "h2", tokenPrefix = "abcd", scopes = mutableSetOf("repo"), isLegacy = true, createdDate = Date()))
        assertEquals("apiToken.error.expires", (service.regenerate(u, legacy.id!!, days(-1)) as TokenCreation.Rejected).messageKey)
        assertEquals("apiToken.error.expires", (service.regenerate(u, legacy.id!!, null, maxDays = 30) as TokenCreation.Rejected).messageKey)
        val again = service.regenerate(u, legacy.id!!, null) as TokenCreation.Created
        assertEquals(false, again.token.isLegacy, "다시 만들면 추측 가능한 값이 사라지므로 경고가 필요 없다")
        assertNull(service.regenerate(user(), legacy.id!!, null), "남의 토큰은 다시 만들 수 없다")
    }

    @Test
    fun `범위를 줄인 옛 토큰에서 마지막 범위를 빼면 거절해 제한 없는 토큰이 되지 않는다 (08-7)`() {
        val u = user()
        val narrowed = tokens.save(ApiToken(user = u, name = "이전 토큰", tokenHash = "h3", tokenPrefix = "abcd", scopes = mutableSetOf("read:user"), isLegacy = true, createdDate = Date()))
        assertEquals("apiToken.error.scope", (service.update(u, narrowed.id!!, "더 줄임", emptySet()) as TokenEdit.Rejected).messageKey)
        em.flush(); em.clear()
        val row = tokens.findById(narrowed.id!!).get()
        assertEquals("이전 토큰", row.name); assertEquals(setOf("read:user"), service.scopesOf(row))
        // 범위 행이 처음부터 없는 옛 토큰은 편집 화면에 체크가 없으므로 이름만 바꾸는 저장을 받고 제한 없음을 유지한다
        val unlimited = tokens.save(ApiToken(user = u, name = "이전 토큰", tokenHash = "h4", tokenPrefix = "abcd", isLegacy = true, createdDate = Date()))
        assertEquals("새 이름", (service.update(u, unlimited.id!!, "새 이름", emptySet()) as TokenEdit.Done).token.name)
        // 일반 토큰은 빈 범위가 아무 권한도 없음을 뜻하므로 그대로 받는다
        val normal = created(service.create(u, "일반", setOf("repo"), null)).token
        assertTrue(service.scopesOf((service.update(u, normal.id!!, "일반", emptySet()) as TokenEdit.Done).token).isEmpty())
    }
}
