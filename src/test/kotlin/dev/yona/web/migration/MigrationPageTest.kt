package dev.yona.web.migration

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.migration.GithubTokenClient
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 이전(Migration) 화면(`GET /migration`)을 검증한다. 화면은 설정 `yona.github.allow-migration`이 켜져 있어야 열린다.
 *
 * 원본: `app/controllers/MigrationApp.java:50-91`, `app/views/migration/home.scala.html`.
 */
@TestPropertySource(properties = ["yona.github.allow-migration=true"])
@AutoConfigureMockMvc
@Transactional
class MigrationPageTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @MockitoBean private lateinit var tokens: GithubTokenClient

    private fun login(): Pair<User, MockHttpSession> {
        val salt = LegacyPasswordHasher.generateSalt()
        val user = users.save(User(loginId = "mgpage", name = "mgpage", email = "mgpage@example.com", state = UserState.ACTIVE, createdDate = Date(), passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        val session = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", "mgpage").param("password", "1234")) }
        return user to session
    }

    @Test
    fun `원본 프로젝트 목록의 링크는 사라진 옛 서버가 아니라 yona 사이트를 가리킨다 (R-58-3)`() {
        val (_, session) = login()
        val html = mockMvc.perform(get("/migration").session(session)).andExpect(status().isOk).andReturn().response.contentAsString
        // v1.6은 `yobi.navercorp.com`으로 고정된 링크를 두었다
        assertTrue(!html.contains("yobi.navercorp.com"), "옛 서버 링크가 남아 있다")
        assertTrue(html.contains("'https://yona.dev/' + item.repo.full_name"), "yona 사이트 링크가 없다")
    }

    @Test
    fun `화면 문구는 한국어로 고정이 아니라 요청 언어를 따른다 (R-58-4, v1_6은 한국어로 고정이었다)`() {
        val (_, session) = login()
        fun html(language: String) = mockMvc.perform(get("/migration").session(session).header("Accept-Language", language)).andExpect(status().isOk).andReturn().response.contentAsString
            .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        val english = html("en")
        assertTrue(!Regex("[가-힣]").containsMatchIn(english), "영어 화면에 한국어가 남아 있다: " + Regex(".{20}[가-힣]+.{10}").find(english)?.value)
        assertTrue(english.contains("Select a source project"), "영어 문구가 없다")
        val korean = html("ko-KR")
        assertTrue(korean.contains("Source 프로젝트를 선택해 주세요") && korean.contains("마일스톤 옮기기"), "한국어 문구가 그대로여야 한다")
    }

    @Test
    fun `이전 화면의 스크립트도 문구를 메시지 번들에서 읽는다 (R-58-4)`() {
        val script = java.io.File("src/main/resources/static/assets/javascripts/esm/service/Migration.js").readLines()
            // 주석(줄 주석, 블록 주석, 줄 끝 주석)은 문구가 아니다. 화면에 나가는 한국어는 메시지 번들에서 읽어야 한다
            .filter { val line = it.trim(); !line.startsWith("//") && !line.startsWith("/*") && !line.startsWith("*") && !it.contains("logToIssue") && !it.contains("labelOfPost") }
            .map { it.replace(Regex("\\s//.*$"), "") }
        val hangul = script.filter { Regex("[가-힣]").containsMatchIn(it) }
        assertEquals(emptyList(), hangul, "스크립트에 한국어 문구가 남아 있다")
    }

    @Test
    fun `로그인하지 않으면 로그인 폼으로 보낸다`() {
        mockMvc.perform(get("/migration")).andExpect(status().isSeeOther)
    }

    @Test
    fun `전용 문서 껍데기를 쓴다 (v1_6 migrationPageLayout)`() {
        val (_, session) = login()
        val doc = Jsoup.parse(mockMvc.perform(get("/migration").session(session)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals("width=device-width, initial-scale=1.0", doc.selectFirst("meta[name=viewport]")!!.attr("content"))
        assertEquals("no-cache", doc.selectFirst("meta[http-equiv=cache-control]")!!.attr("content"))
        assertEquals(listOf("Montserrat", "Indie+Flower", "Muli"), doc.select("link[href^=https://fonts.googleapis.com]").map { it.attr("href").substringAfter("family=") })
        // head: jquery, vue.global.prod.js(AngularJS vendor.js를 대체, D-120), esm/service/Migration.js (본문 안이 아니다). v1.6은 jQuery 1.9.0이었으나 JS 라이브러리 업그레이드(D-91)로 다른 화면과 같은 3.7.1을 쓴다
        val headScripts = doc.head().select("script[src]").map { it.attr("src") }
        assertTrue("/assets/javascripts/lib/jquery/jquery-3.7.1.js" in headScripts && "/assets/javascripts/lib/vue/vue.global.prod.js" in headScripts && "/assets/javascripts/lib/vendor.js" !in headScripts && "/assets/javascripts/esm/service/Migration.js" in headScripts, headScripts.toString())
        // CSS 순서는 다른 레이아웃과 같다. usermenu.css가 뒤에 오면 좁은 폭에서 바로가기 패널의 안쪽 구역이 화면보다 넓어진다
        val css = doc.head().select("link[rel=stylesheet]").map { it.attr("href") }
        assertTrue(css.indexOf("/assets/stylesheets/usermenu.css") in 0 until css.indexOf("/assets/stylesheets/yobi.css"), css.toString())
        // 푸터가 없다
        assertTrue(doc.select("footer, #footer, .footer").isEmpty())
        // 본문 전체를 #main으로 감싼다. yobi.css의 `body { display: flex }` 아래에서 관리자 띠, 업데이트 알림, 메뉴, 본문이 가로로 나란히 놓이지 않게 하고, 사이드바 닫기 스크립트가 찾는 #main이 있게 한다
        val main = doc.selectFirst("body > div#main.main")
        assertTrue(main != null && main.selectFirst("#migration-app") != null && main.selectFirst("header.gnb-outer") != null, "#main이 본문을 감싸야 한다")
    }

    @Test
    fun `햄버거 단추가 바로가기 패널을 열도록 다른 화면과 같은 스크립트와 주소를 쓴다`() {
        val (_, session) = login()
        val html = mockMvc.perform(get("/migration").session(session)).andExpect(status().isOk).andReturn().response.contentAsString
        val doc = Jsoup.parse(html)
        assertEquals(1, doc.select("[data-shell-switcher]").size); assertEquals(1, doc.select("#mySidenav").size)
        assertEquals(1, doc.select("script[type=module][src$=/esm/Usermenu.js]").size)
        assertTrue(html.contains("var UsermenuUrl = \"\\/user\\/usermenuTabContentList\"") || html.contains("var UsermenuUrl = \"/user/usermenuTabContentList\""))
        assertEquals(0, Regex("closeSidebar|toggleProjectFavorite").findAll(html).count(), "패널 처리기를 따로 두지 않는다")
    }

    @Test
    fun `코드가 없으면 토큰 없이 화면을 연다`() {
        val (_, session) = login()
        val doc = Jsoup.parse(mockMvc.perform(get("/migration").session(session)).andExpect(status().isOk).andReturn().response.contentAsString)
        // D-120: AngularJS의 ng-app, ng-controller, ng-init 대신 Vue 3 앱이 data 속성으로 값을 받는다
        val root = doc.selectFirst("div#migration-app")!!
        assertEquals("", root.attr("data-token"))
        assertEquals("mgpage", root.attr("data-login-id"))
        assertEquals("mgpage@example.com", root.attr("data-email"))
        assertTrue(root.hasAttr("v-cloak") && root.selectFirst(".header-pannel")!!.attr("v-if") == "token")
        assertTrue(doc.select("[ng-app], [ng-controller], [ng-init], [ng-if], [ng-repeat], [ng-click]").isEmpty(), "AngularJS 속성이 남아 있다")
        assertTrue(doc.select("script[src=/assets/javascripts/esm/service/Migration.js]").isNotEmpty())
        Mockito.verifyNoInteractions(tokens)
    }

    @Test
    fun `코드가 있으면 토큰으로 바꿔 화면에 넘긴다`() {
        Mockito.`when`(tokens.exchange("abc")).thenReturn("tok123")
        val (_, session) = login()
        session.setAttribute("migration.oauth.state", "st1")
        val doc = Jsoup.parse(mockMvc.perform(get("/migration").session(session).param("code", "abc").param("state", "st1")).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals("tok123", doc.selectFirst("div#migration-app")!!.attr("data-token"))
    }

    @Test
    fun `공백 코드는 코드가 없는 것과 같다`() {
        val (_, session) = login()
        mockMvc.perform(get("/migration").session(session).param("code", "  ")).andExpect(status().isOk)
        Mockito.verifyNoInteractions(tokens)
    }

    @Test
    fun `화면은 인증 요청에 실을 state를 내려 주고 돌아올 때 같은 값이어야 한다 (R-58-2)`() {
        val (_, session) = login()
        val doc = Jsoup.parse(mockMvc.perform(get("/migration").session(session)).andExpect(status().isOk).andReturn().response.contentAsString)
        val state = doc.selectFirst("div#migration-app")!!.attr("data-oauth-state")
        assertTrue(state.length >= 16, state)
        assertEquals(state, session.getAttribute("migration.oauth.state"))
        // v1.6은 state가 없어, 공격자가 만든 code가 든 주소를 열면 공격자의 GitHub 토큰이 이 사용자의 이전 화면에 묶였다
        mockMvc.perform(get("/migration").session(session).param("code", "attacker")).andExpect(status().isForbidden)
        mockMvc.perform(get("/migration").session(session).param("code", "attacker").param("state", "other")).andExpect(status().isForbidden)
        Mockito.verifyNoInteractions(tokens)
        // 한 번 쓴 state는 다시 쓸 수 없다
        Mockito.`when`(tokens.exchange("good")).thenReturn("tok")
        mockMvc.perform(get("/migration").session(session).param("code", "good").param("state", state)).andExpect(status().isOk)
        mockMvc.perform(get("/migration").session(session).param("code", "good").param("state", state)).andExpect(status().isForbidden)
    }

    @Test
    fun `화면은 원본의 구성을 담는다`() {
        val (_, session) = login()
        val html = mockMvc.perform(get("/migration").session(session).header("Accept-Language", "ko-KR")).andReturn().response.contentAsString
        listOf("Source 프로젝트를 선택해 주세요", "마일스톤 옮기기", "이슈 옮기기", "게시글 옮기기", "기존 이슈 담당자", "Yona to Github", "{{sourceCount}}").forEach { assertTrue(html.contains(it), it) }
    }

    @Test
    fun `파비콘 주소를 가진다`() {
        val (_, session) = login()
        val html = mockMvc.perform(get("/migration").session(session)).andReturn().response.contentAsString
        assertEquals("/favicon.ico", Jsoup.parse(html).selectFirst("link[rel=shortcut icon]")!!.attr("href"))
    }
}
