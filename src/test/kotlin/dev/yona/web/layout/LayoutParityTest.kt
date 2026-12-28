package dev.yona.web.layout

import dev.yona.support.CommittedRows
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import jakarta.persistence.EntityManagerFactory
import javax.sql.DataSource
import org.jsoup.Jsoup
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 공식 v1.16.0 릴리스(v1.6 기준 코드)와 같은 요청을 보내 비교하다 드러난 레이아웃 차이를 고정한다.
 * 기대값은 실행 중인 v1.16.0의 실제 응답이다.
 */
@AutoConfigureMockMvc
class LayoutParityTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var entityManagerFactory: EntityManagerFactory

    private lateinit var rows: CommittedRows

    @BeforeEach
    fun rememberRows() { rows = CommittedRows(dataSource, entityManagerFactory) }

    /** 화면을 운영처럼 트랜잭션 밖에서 그리므로 커밋한 사용자와 로그인이 남긴 행을 지운다. */
    @AfterEach
    fun deleteRows() = rows.deleteNew()

    private fun home(session: MockHttpSession? = null) =
        mockMvc.perform(get("/").apply { session?.let { session(it) } }).andReturn().response

    @Test
    fun `파비콘 링크는 역방향 라우트가 만든 루트 주소이다`() {
        val doc = Jsoup.parse(home().contentAsString)
        assertEquals("/favicon.ico", doc.selectFirst("link[rel=shortcut icon]")?.attr("href"))
    }

    @Test
    fun `넘겨 받은 요청의 og url은 처음 요청한 경로이다 (v1_6 request path는 go 같은 주소를 그대로 보인다)`() {
        val request = get("/").requestAttr(jakarta.servlet.RequestDispatcher.FORWARD_REQUEST_URI, "/someone/proj/go")
        val doc = Jsoup.parse(mockMvc.perform(request).andReturn().response.contentAsString)
        assertEquals("/someone/proj/go", doc.selectFirst("meta[property=og:url]")?.attr("content"))
        assertEquals("/someone/proj/go", doc.selectFirst("meta[name=twitter:url]")?.attr("content"))
    }

    @Test
    fun `익명 방문자에게는 사용자 드롭다운이 없고 햄버거는 방문자용으로만 있다 (옛 패널 머리의 프로필 링크는 아바타 드롭다운으로 합쳤다, D-141)`() {
        val doc = Jsoup.parse(home().contentAsString)
        assertNull(doc.selectFirst(".shell-user-dropdown"))
        assertNotNull(doc.selectFirst(".gnb-switcher.gnb-switcher-visitor [data-shell-switcher]"), "사이드바가 있는 화면에서만 보인다(A-682)")
        assertTrue(doc.select(".user-menu a").none { it.text().trim() == "Profile" })
    }

    @Test
    fun `로그인한 사용자의 상단 바에는 전환 단추가 있고 사이드바 자동 열기 스크립트는 없다 (D-141)`() {
        assertFalse(home().contentAsString.contains("shallWeOpenLeftNavigation"), "익명")
        val salt = LegacyPasswordHasher.generateSalt()
        users.save(User(loginId = "lay1", name = "lay1", email = "lay1@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        val session = MockHttpSession()
        mockMvc.perform(post("/users/login").session(session).param("loginIdOrEmail", "lay1").param("password", "1234"))
        val doc = Jsoup.parse(home(session).contentAsString)
        assertNotNull(doc.selectFirst("[data-shell-switcher]"), "로그인")
        assertFalse(doc.html().contains("shallWeOpenLeftNavigation"))
    }

    @Test
    fun `화면 응답에는 Cache-Control no-cache가 붙는다 (v1_6 Global의 기본 동작)`() {
        assertEquals("no-cache", home().getHeader("Cache-Control"))
        assertEquals("no-cache", mockMvc.perform(get("/projects")).andReturn().response.getHeader("Cache-Control"))
    }

    @Test
    fun `접근 검사가 막은 응답에는 Cache-Control이 붙지 않는다 (로그인 이동, 403)`() {
        val redirect = mockMvc.perform(get("/projectform")).andReturn().response
        assertEquals(303, redirect.status)
        assertEquals(null, redirect.getHeader("Cache-Control"))
        val forbidden = mockMvc.perform(get("/sites/userList")).andReturn().response
        assertEquals(403, forbidden.status)
        assertEquals(null, forbidden.getHeader("Cache-Control"))
    }

    @Test
    fun `JSON 응답의 내용 형식에는 문자 집합이 붙는다 (v1_6 Play의 ok(json))`() {
        val type = mockMvc.perform(get("/user/isUsed").param("name", "nobody")).andReturn().response.contentType.orEmpty()
        assertEquals("application/json;charset=utf-8", type.lowercase().replace(" ", ""))
    }

    @Test
    fun `리소스를 해석하지 못한 구독 요청은 빈 본문이 아니라 오류 화면이다 (v1_6 Global_onBadRequest)`() {
        val response = mockMvc.perform(post("/watch").queryParam("resource.type", "nothing").queryParam("resource.id", "1")).andReturn().response
        assertEquals(400, response.status)
        assertTrue(response.contentAsString.contains("<title>"), "본문이 비어 있다")
    }
}
