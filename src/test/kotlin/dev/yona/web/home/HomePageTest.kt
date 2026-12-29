package dev.yona.web.home

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.domain.user.UserSetting
import dev.yona.domain.user.UserSettingRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 홈 화면(`GET /`, `GET /notifications`)을 검증한다.
 *
 * 원본: `app/controllers/Application.java:45-60`, `app/views/index/{index,notifications,partial_intro}.scala.html`,
 * `app/views/common/mySeriesMenuTab.scala.html`, `app/controllers/UserApp.java`의 `setDefaultLoginPage`.
 * 알림 항목 자체(`partial_notifications`)는 알림 서브시스템을 옮길 때 검증한다.
 */
@AutoConfigureMockMvc
@Transactional
class HomePageTest : AbstractIntegrationTest() {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var users: UserRepository

    @Autowired
    private lateinit var settings: UserSettingRepository

    private fun login(loginId: String = "home1"): Pair<MockHttpSession, User> {
        val salt = LegacyPasswordHasher.generateSalt()
        val user = users.save(
            User(
                loginId = loginId, name = loginId, email = "$loginId@example.com", state = UserState.ACTIVE,
                passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)
            )
        )
        val session = MockHttpSession()
        mockMvc.perform(post("/users/login").session(session).param("loginIdOrEmail", loginId).param("password", "1234"))
        return session to user
    }

    private fun page(path: String = "/", session: MockHttpSession? = null): Document {
        val request = get(path)
        session?.let { request.session(it) }
        return Jsoup.parse(mockMvc.perform(request).andExpect(status().isOk).andReturn().response.contentAsString)
    }

    // --- 익명 사용자: 소개 ---

    @Test
    fun `익명 사용자에게는 사이트 이름을 제목으로 한 소개 화면을 보여 준다`() {
        val doc = page()
        assertEquals("Yona", doc.title())
        assertEquals("21st Century Software Development Platform", doc.selectFirst(".siteintro h1.site-heading")?.text())
        assertEquals("Just focus on what you have to do", doc.selectFirst(".siteintro ul.site-features li")?.text())
    }

    @Test
    fun `소개 화면에 가입 버튼과 기능 여섯 가지가 있다`() {
        val doc = page()
        val signup = doc.selectFirst(".siteintro .signup-btn a.ybtn-success")
        assertEquals("/users/signupform", signup?.attr("href"))
        assertEquals("Sign up for Yona", signup?.text())

        val features = doc.select(".feature ul.feature-wrap > li")
        assertEquals(6, features.size)
        assertEquals(
            listOf("yobicon-cgicenter", "yobicon-code", "yobicon-articles", "yobicon-lock", "yobicon-preview", "yobicon-friends"),
            features.map { it.selectFirst(".feature-image i")!!.className() }
        )
        assertEquals("Project / Organization", features.first()!!.selectFirst(".feature-title")?.text())
        assertEquals("Key features", doc.selectFirst(".feature h2 span")?.text())
    }

    @Test
    fun `익명 사용자 화면에는 알림 영역이 없다`() {
        val doc = page()
        assertNull(doc.selectFirst("ul.notification-wrap"))
        assertNull(doc.selectFirst(".site-guide-outer"))
    }

    @Test
    fun `홈 화면도 공통 레이아웃과 푸터를 가진다`() {
        val doc = page()
        assertNotNull(doc.selectFirst("header.gnb-outer"))
        assertNotNull(doc.selectFirst("footer.page-footer-outer"))
    }

    // --- 로그인 사용자: 알림 ---

    @Test
    fun `로그인 사용자에게는 환영 표와 알림 영역을 보여 준다`() {
        val (session, _) = login()
        val doc = page("/", session)
        assertNull(doc.selectFirst(".siteintro"))

        val guide = doc.selectFirst(".site-guide-outer.hide")
        assertNotNull(guide)
        assertEquals("Tada! Welcome to Yona! - Web-based platform for collaborative software development", guide.selectFirst("h3 span")?.text())
        val links = guide.select("table.welcome-table tr").map { it.selectFirst("a")!!.attr("href") }
        assertEquals(listOf("/projectform", "/organizations/new", "/projects"), links)
        assertEquals(
            listOf("Create your own project", "If you want to make a group and work with other members, then create a group", "Find a project in which you are interested"),
            guide.select("table.welcome-table tr td:nth-child(2)").map { it.text() }
        )
        assertNotNull(doc.selectFirst(".guide-toggle button#toggleIntro"))
    }

    @Test
    fun `알림이 없으면 없다는 안내를 보여 준다`() {
        val (session, _) = login()
        val doc = page("/", session)
        val list = doc.selectFirst("ul.activity-streams.notification-wrap")
        assertNotNull(list)
        assertNotNull(list.selectFirst(".warning-none i.yobicon-danger"))
        assertEquals(0, list.select("li.notification-stream").size)
        assertNull(doc.selectFirst("#notification-more"), "알림이 없으면 More 버튼도 없다")
    }

    @Test
    fun `내 활동 메뉴는 탭 대신 사이드바이고 알림 항목이 활성이다(D-141)`() {
        val (session, _) = login()
        val items = page("/", session).select("nav.shell-sidebar a.nav-link")
        assertEquals(listOf("/projects?tab=mine", "/orgs", "/user/issues", "/", "/user/files"), items.map { it.attr("href") })
        assertEquals(listOf("My Issues", "Notification", "My Files"), items.drop(2).map { it.text().trim() })
        assertEquals(listOf("/"), items.filter { it.hasClass("active") }.map { it.attr("href") })
        assertTrue(page("/", session).select(".main-stream ul.nav-tabs a[href=\"/user/files\"]").isEmpty(), "본문 위의 옛 탭 줄이 없어야 한다")
    }

    @Test
    fun `알림 주소로도 같은 화면을 볼 수 있다`() {
        val (session, _) = login("home2")
        assertNotNull(page("/notifications", session).selectFirst("ul.notification-wrap"))
        assertNotNull(page("/notifications").selectFirst(".siteintro"))
    }

    // --- 기본 로그인 페이지 ---

    @Test
    fun `기본 로그인 페이지가 있으면 홈에서 그곳으로 이동한다`() {
        val (session, user) = login("home3")
        settings.save(UserSetting(user = user, loginDefaultPage = "notifications"))
        mockMvc.perform(get("/").session(session))
            .andExpect(status().isSeeOther)
            .andExpect(header().string("Location", "notifications"))
    }

    @Test
    fun `기본 로그인 페이지가 비어 있으면 이동하지 않는다`() {
        val (session, user) = login("home4")
        settings.save(UserSetting(user = user, loginDefaultPage = " "))
        mockMvc.perform(get("/").session(session)).andExpect(status().isOk)
    }

    @Test
    fun `기본 로그인 페이지 설정 버튼은 홈이 아닌 알림 화면에서만 나온다`() {
        val (session, _) = login("home5")
        assertNull(page("/", session).selectFirst("#setDefaultLoginPage"))
        val button = page("/notifications", session).selectFirst("#setDefaultLoginPage")
        assertNotNull(button)
        assertEquals("notifications", button.attr("data-url"))
        assertEquals("Set to default page", button.text())
        assertEquals("Make current page the index page when logged in", button.attr("data-bs-content"))
    }

    @Test
    fun `홈의 다른 주소에는 설정 단추가 없고 그 주소를 기본 페이지로 저장했어도 끝없이 이동하지 않는다`() {
        val (session, user) = login("home5b")
        assertNull(page("/users/login", session).selectFirst("#setDefaultLoginPage"))
        settings.save(UserSetting(user = user, loginDefaultPage = "users/login"))
        for (saved in listOf("users/login", "users/login?a=1", "users/login/#x", "./", "./users/login", "x/../users/./login", "..", "../users/login", "x/../..", "../../?a=1", "users/login;x", "%75sers/login", "users;a=1/login", "users/login?q=100%", "users/login#a#b", "x/%2e%2e/users/login", "%2e/users/login")) {
            settings.save(settings.findByUserId(user.id!!)!!.apply { loginDefaultPage = saved })
            // 한 번은 이동해도, 그 이동으로 다시 홈에 오면 홈을 보인다
            val first = mockMvc.perform(get("/").session(session)).andReturn().response
            if (first.status != 200) mockMvc.perform(get("/users/login").session(session)).andExpect(status().isOk)
        }
        // 상대 주소로 저장한 값은 홈이 아닌 주소에서 `/users/` 아래로 풀리지 않는다
        settings.save(settings.findByUserId(user.id!!)!!.apply { loginDefaultPage = "user/issues" })
        mockMvc.perform(get("/users/login").session(session)).andExpect(status().isSeeOther).andExpect(header().string("Location", "/user/issues"))
        // 이동한 화면을 연 뒤에 홈을 다시 열면 또 이동한다
        page("/user/issues", session); mockMvc.perform(get("/").session(session)).andExpect(status().isSeeOther)
        // 이동 표지가 화면의 알림으로 보이지 않는다
        val shown = mockMvc.perform(get("/user/issues").session(session)).andExpect(status().isOk).andReturn().modelAndView!!.model["flashMessages"] as dev.yona.web.layout.FlashMessages
        assertEquals(emptyList(), shown.notices)
        // 홈의 다른 주소를 그대로 저장했으면 이동하지 않는다. `/-_-api`로 가면 세션을 보지 않아 로그인하지 않은 홈이 나온다
        for (saved in listOf("-_-api", "/-_-api/v1/", "users/login", "/")) {
            settings.save(settings.findByUserId(user.id!!)!!.apply { loginDefaultPage = saved }); assertEquals(200, mockMvc.perform(get("/").session(session)).andReturn().response.status, saved)
        }
    }

    @Test
    fun `이미 기본 페이지로 정한 화면에서는 설정 버튼이 사라진다`() {
        val (session, user) = login("home6")
        settings.save(UserSetting(user = user, loginDefaultPage = "notifications"))
        // 홈은 기본 페이지로 이동시키지만 알림 화면 자체는 그대로 열린다.
        assertNull(page("/notifications", session).selectFirst("#setDefaultLoginPage"))
    }

    @Test
    fun `기본 로그인 페이지를 저장하면 JSON으로 알려 준다`() {
        val (session, user) = login("home7")
        mockMvc.perform(post("/user/defultLoginPage").session(session).queryParam("path", "user/issues"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.defaultLoginPage").value("user/issues"))
        assertEquals("user/issues", settings.findByUserId(user.id!!)?.loginDefaultPage)
    }

    @Test
    fun `답할 수 없는 형식만 받겠다고 하면 서버 오류가 아니라 406이다`() {
        mockMvc.perform(post("/user/defultLoginPage").header("Accept", "text/html").queryParam("path", "issues")).andExpect(status().isNotAcceptable)
    }

    @Test
    fun `외부로 가는 기본 로그인 페이지는 저장하지 않는다 (C013)`() {
        val (session, user) = login("home7c")
        for (bad in listOf("//evil.example.com", "https://evil.example.com", "/abs")) {
            mockMvc.perform(post("/user/defultLoginPage").session(session).queryParam("path", bad)).andExpect(status().isBadRequest)
        }
        assertNull(settings.findByUserId(user.id!!)?.loginDefaultPage)
    }

    @Test
    fun `폼 본문의 path는 무시한다 (v1_6은 쿼리 문자열만 읽는다)`() {
        val (session, user) = login("home7b")
        mockMvc.perform(post("/user/defultLoginPage").session(session).param("path", "user/issues"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.defaultLoginPage").doesNotExist())
        assertNull(settings.findByUserId(user.id!!)?.loginDefaultPage)
    }

    @Test
    fun `로그인하지 않아도 200 JSON으로 알려 주고 저장은 하지 않는다 (공식 v1_16_0 실행 확인)`() {
        val before = settings.findAll().size
        mockMvc.perform(post("/user/defultLoginPage").queryParam("path", "issues"))
            .andExpect(status().isOk).andExpect(jsonPath("$.defaultLoginPage").value("issues"))
        mockMvc.perform(post("/user/defultLoginPage"))
            .andExpect(status().isOk).andExpect(jsonPath("$.defaultLoginPage").value(org.hamcrest.Matchers.nullValue()))
        assertEquals(before, settings.findAll().size)
    }

    @Test
    fun `이미 설정이 있으면 값을 갱신한다`() {
        val (session, user) = login("home8")
        settings.save(UserSetting(user = user, loginDefaultPage = "old"))
        mockMvc.perform(post("/user/defultLoginPage").session(session).queryParam("path", "new"))
        assertEquals("new", settings.findByUserId(user.id!!)?.loginDefaultPage)
        assertEquals(1, settings.findAll().count { it.user?.id == user.id })
    }

    // --- 홈 화면의 다른 주소 ---

    @Test
    fun `users login과 api 루트 주소의 GET은 홈 화면과 같다`() {
        // v1.6 routes: `GET /users/login`, `GET /-_-api`, `GET /-_-api/v1/`이 모두 `Application.index()`이다.
        val home = page().selectFirst(".siteintro")!!.outerHtml()
        listOf("/users/login", "/-_-api", "/-_-api/v1/").forEach { path ->
            assertEquals("Yona", page(path).title(), path)
            assertEquals(home, page(path).selectFirst(".siteintro")!!.outerHtml(), path)
        }
    }

    @Test
    fun `다른 주소로 들어와도 기본 로그인 페이지가 있으면 그리로 보낸다`() {
        val (session, user) = login("homealias")
        settings.save(UserSetting(user = user, loginDefaultPage = "/notifications"))
        mockMvc.perform(get("/users/login").session(session)).andExpect(status().isSeeOther).andExpect(header().string("Location", "/notifications"))
        // 홈의 별칭 `/-_-api`, `/-_-api/v1/`은 토큰 전용 이름 공간이라 세션을 보지 않는다(X-5, D-36). 로그인 전의 홈을 그린다
        listOf("/-_-api", "/-_-api/v1/").forEach { path -> mockMvc.perform(get(path).session(session)).andExpect(status().isOk) }
    }

    @Test
    fun `설정 행이 둘이어도 홈이 열리고 저장하면 먼저 만든 행을 고친다`() {
        val (session, user) = login("homedup")
        val first = settings.save(UserSetting(user = user, loginDefaultPage = "/notifications")); val second = settings.save(UserSetting(user = user, loginDefaultPage = "/projects"))
        settings.flush()
        mockMvc.perform(get("/").session(session)).andExpect(status().isSeeOther).andExpect(header().string("Location", "/notifications"))
        mockMvc.perform(post("/user/defultLoginPage").queryParam("path", "issues").session(session)).andExpect(status().isOk)
        assertEquals("issues", settings.findById(first.id!!).get().loginDefaultPage); assertEquals("/projects", settings.findById(second.id!!).get().loginDefaultPage)
    }

    @Test
    fun `알림 더 보기는 범위를 벗어난 시작 위치와 개수를 400으로 거절한다`() {
        val (session, _) = login("homemore")
        for ((from, limit) in listOf("-1" to "20", "0" to "0", "0" to "-1", "0" to "101", "0" to "1000000"))
            mockMvc.perform(get("/notification").queryParam("from", from).queryParam("limit", limit).session(session)).andExpect(status().isBadRequest)
        for (limit in listOf("1", "20", "100")) mockMvc.perform(get("/notification").queryParam("from", "0").queryParam("limit", limit).session(session)).andExpect(status().isOk)
    }
}
