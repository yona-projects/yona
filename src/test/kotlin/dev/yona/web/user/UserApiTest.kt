package dev.yona.web.user

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/**
 * 구성원 추가 입력란의 자동 완성이 쓰는 사용자 검색(`GET /users`)을 검증한다.
 *
 * 원본: `app/controllers/UserApp.java:86-123`.
 */
@AutoConfigureMockMvc
@Transactional
class UserApiTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository

    private var sequence = 0

    private fun newUser(loginId: String, name: String = loginId, state: UserState = UserState.ACTIVE): User {
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = loginId, name = name, email = "${loginId}${++sequence}@example.com", state = state, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private val viewerSession: org.springframework.mock.web.MockHttpSession by lazy {
        val viewer = newUser("viewer-${System.nanoTime() % 100000}")
        org.springframework.mock.web.MockHttpSession().also {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/users/login").session(it).param("loginIdOrEmail", viewer.loginId!!).param("password", "1234"))
        }
    }

    /** 로그인한 사용자로 검색한다. 구성원 추가 화면은 로그인한 사용자만 쓴다. */
    private fun search(query: String?, referer: String? = "http://localhost/o/p/members", accept: String? = "application/json") =
        mockMvc.perform(
            get("/users").session(viewerSession).apply { query?.let { param("query", it) } }
                .apply { referer?.let { header(HttpHeaders.REFERER, it) } }.apply { accept?.let { accept(it) } }
        )

    // --- 사용자 검색 ---

    @Test
    fun `이름이나 아이디에 검색어가 들어 있는 사용자를 돌려준다`() {
        newUser("searchable-one", "철수")
        newUser("other", "Searchable Two")
        newUser("unrelated", "영희")
        search("searchable")
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(2))
        search("철수").andExpect(jsonPath("$[0].loginId").value("searchable-one"))
    }

    @Test
    fun `각 항목은 아바타와 이름과 아이디를 담은 HTML 조각과 아이디이다`() {
        newUser("mention-me", "멘션")
        val body = search("mention-me").andReturn().response.contentAsString
        assertEquals(true, body.contains("\"loginId\":\"mention-me\""))
        assertEquals(true, body.contains("<img class='mention_image'"))
        assertEquals(true, body.contains("<b class='mention_name'>멘션</b>"))
        assertEquals(true, body.contains("<span class='mention_username'> @mention-me</span>"))
    }

    @Test
    fun `이름에 태그가 들어 있어도 HTML 조각에는 이스케이프해서 담는다 (v1_6은 그대로 담았다, 고쳤다, project-F22)`() {
        newUser("tagname-user", "<i>zzbold</i>")
        val body = search("zzbold").andReturn().response.contentAsString
        assertEquals(false, body.contains("<i>zzbold</i>"), body)
        assertEquals(true, body.contains("<b class='mention_name'>&lt;i&gt;zzbold&lt;/i&gt;</b>"), body)
    }

    @Test
    fun `삭제된 사용자는 제외한다`() {
        newUser("gone-user", state = UserState.DELETED)
        search("gone-user").andExpect(jsonPath("$.length()").value(0))
    }

    @Test
    fun `검색어가 비었으면 빈 목록이다`() {
        search("").andExpect(status().isOk).andExpect(jsonPath("$.length()").value(0))
        search(null).andExpect(jsonPath("$.length()").value(0))
    }

    @Test
    fun `열 개를 넘으면 열 개만 돌려주고 전체 개수를 알린다`() {
        (1..12).forEach { newUser("bulk-user-$it") }
        search("bulk-user")
            .andExpect(jsonPath("$.length()").value(10))
            .andExpect(header().string("Content-Range", "items 10/12"))
    }

    @Test
    fun `구성원 화면에서 JSON으로 부르지 않으면 406이다`() {
        search("a", referer = "http://localhost/o/p/other").andExpect(status().isNotAcceptable)
        search("a", referer = null).andExpect(status().isNotAcceptable)
        search("a", accept = "text/html").andExpect(status().isNotAcceptable)
    }

    @Test
    fun `구성원 화면 주소에 쿼리나 해시가 붙어도 자동 완성이 동작한다 (v1_6은 406이었다, 고쳤다 organization-F3)`() {
        newUser("qs-user")
        search("qs-user", referer = "http://localhost/organizations/o/members?x=1").andExpect(status().isOk)
        search("qs-user", referer = "http://localhost/organizations/o/members#top").andExpect(status().isOk)
        search("qs-user", referer = "http://localhost/o/p/other?next=members").andExpect(status().isNotAcceptable)
    }

    @Test
    fun `이름의 HTML 글자는 이스케이프해서 담는다 (v1_6은 그대로 담아 굵은 글씨로 보였다, 고쳤다 organization-F12)`() {
        newUser("esc-user", "q<b>i</b>")
        val body = search("esc-user").andReturn().response.contentAsString
        assertEquals(false, body.contains("<b>i</b>"))
        assertEquals(true, body.contains("q&lt;b&gt;i&lt;/b&gt;"))
    }

    @Test
    fun `로그인하지 않은 요청은 Referer를 흉내 내도 사용자를 열거하지 못한다 (보안 점검 M-7, v1_6 결함)`() {
        newUser("hidden-person")
        val anonymous = mockMvc.perform(get("/users").param("query", "hidden").header(HttpHeaders.REFERER, "http://localhost/o/p/members").accept("application/json")).andReturn().response
        assertEquals(true, anonymous.status == 302 || anonymous.status == 303 || anonymous.status == 403, "status=${anonymous.status}")
        assertEquals(false, anonymous.contentAsString.contains("hidden-person"))
    }

    @Test
    fun `게스트 사용자도 사용자를 검색하지 못한다 (보안 점검 M-7)`() {
        newUser("hidden-person2")
        val guest = newUser("guest-viewer").also { it.isGuest = true; users.save(it) }
        val session = org.springframework.mock.web.MockHttpSession().also {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/users/login").session(it).param("loginIdOrEmail", guest.loginId!!).param("password", "1234"))
        }
        val response = mockMvc.perform(get("/users").session(session).param("query", "hidden").header(HttpHeaders.REFERER, "http://localhost/o/p/members").accept("application/json")).andReturn().response
        assertEquals(403, response.status)
    }
}
