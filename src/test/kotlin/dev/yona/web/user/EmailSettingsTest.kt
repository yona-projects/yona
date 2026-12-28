package dev.yona.web.user

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.notification.EmailValidationRequestedEvent
import dev.yona.domain.user.Email
import dev.yona.domain.user.EmailRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 이메일 설정 탭과 보조 이메일 관리(추가, 삭제, 대표 이메일 지정, 인증 메일, 인증 링크)를 검증한다.
 *
 * 원본: `app/controllers/UserApp.java:1035-1142`, `app/views/user/edit_emails.scala.html`, `app/models/Email.java`.
 */
@AutoConfigureMockMvc
@Transactional
@RecordApplicationEvents
@org.springframework.test.context.TestPropertySource(properties = ["yona.smtp.mock=true"])
class EmailSettingsTest : AbstractIntegrationTest() {

    @Autowired private lateinit var twoFactorService: dev.yona.domain.twofactor.TwoFactorService

    /** 2단계 인증을 켜고 비밀 값을 돌려준다(X-2). */
    private fun enableTwoFactor(user: dev.yona.domain.user.User): ByteArray {
        val secret = dev.yona.domain.twofactor.Base32.decode(twoFactorService.beginTotp(user, "Yona", user.loginId!!)!!.secret)
        val past = java.time.Instant.now().minusSeconds(300)
        twoFactorService.confirmTotp(user, dev.yona.domain.twofactor.Totp.code(secret, past.epochSecond / 30), past)
        return secret
    }

    private fun nowCode(secret: ByteArray) = dev.yona.domain.twofactor.Totp.code(secret, java.time.Instant.now().epochSecond / 30)

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var emails: EmailRepository
    @Autowired private lateinit var siteAdmins: dev.yona.domain.user.SiteAdminRepository
    @Autowired private lateinit var settings: dev.yona.domain.site.SiteSettingRepository
    @Autowired private lateinit var credentials: dev.yona.domain.user.UserCredentialRepository
    @Autowired private lateinit var signup: dev.yona.domain.user.SignupService
    @Autowired private lateinit var lookup: dev.yona.domain.user.UserLookup
    @Autowired private lateinit var events: ApplicationEvents

    private var sequence = 0

    private fun newUser(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(
            User(
                loginId = "ee$n", name = "ee$n", email = "ee$n@example.com", state = UserState.ACTIVE,
                passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)
            )
        )
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    /** 확인 메일이 만드는 토큰 모양이다: 발급 시각(에폭 초) 10자리와 난수 40자리(보안 점검 M-2). */
    private fun freshToken(ageSeconds: Long = 0): String =
        (java.time.Instant.now().epochSecond - ageSeconds).toString().padStart(10, '0') + "7".repeat(40)

    private fun sub(user: User, address: String, valid: Boolean, token: String? = null): Email =
        emails.save(Email(user = user, email = address, valid = valid, token = token))

    private fun page(session: MockHttpSession): Document =
        Jsoup.parse(mockMvc.perform(get("/user/editform/emails").session(session)).andExpect(status().isOk).andReturn().response.contentAsString)

    // --- 화면 ---

    @Test
    fun `이메일 탭의 구성`() {
        val user = newUser()
        val verified = sub(user, "verified@example.com", true)
        val pending = sub(user, "pending@example.com", false)
        val page = page(login(user))
        assertTrue(page.select("nav.shell-sidebar a.nav-link.active").single().attr("href") == "/user/editform/emails")
        val form = page.selectFirst("form[action=/user/email]")!!
        assertEquals("post", form.attr("method").lowercase())
        assertEquals("New E-mail address", form.selectFirst("input[name=email]")?.attr("placeholder"))
        assertEquals("Add", form.selectFirst("button")?.text())
        val rows = page.select("table tr")
        assertEquals(3, rows.size)
        assertEquals(user.email, rows[0].selectFirst("strong")?.text())
        assertEquals("Primary email address", rows[0].selectFirst(".label-head")?.text())
        assertEquals("verified@example.com", rows[1].selectFirst("span.ml10")?.text())
        assertEquals("/user/email/delete/${verified.id}", rows[1].selectFirst("button[data-request-method=delete]")?.attr("data-request-uri"))
        assertEquals("/user/email/setAsMain/${verified.id}", rows[1].selectFirst("button[data-request-method=put]")?.attr("href"))
        assertEquals("/user/email/sendValidationEmail/${pending.id}", rows[2].selectFirst("button[data-request-method=post]")?.attr("href"))
        assertEquals("Send a validation email.", rows[2].selectFirst("button[data-request-method=post]")?.text()?.trim())
    }

    // --- 추가 ---

    private fun add(session: MockHttpSession?, address: String?) =
        mockMvc.perform(post("/user/email").apply { session?.let { session(it) } }.apply { address?.let { param("email", it) } })

    @Test
    fun `새 보조 이메일을 인증 전 상태로 추가한다`() {
        val user = newUser()
        add(login(user), "extra@example.com").andExpect(status().isSeeOther).andExpect(header().string("Location", "/user/editform"))
        val saved = emails.findAll().single()
        assertEquals("extra@example.com", saved.email)
        assertEquals(false, saved.valid)
        assertEquals(user.id, saved.user?.id)
    }

    @Test
    fun `형식이 틀리거나 비어 있으면 안내하고 추가하지 않는다`() {
        val session = login(newUser())
        add(session, "not-an-email").andExpect(status().isSeeOther).andExpect(flash().attribute("warning", "error.email"))
        add(session, "").andExpect(flash().attribute("warning", "error.required"))
        add(session, null).andExpect(flash().attribute("warning", "error.required"))
        assertTrue(emails.findAll().isEmpty())
    }

    @Test
    fun `이미 쓰는 이메일이면 안내하고 추가하지 않는다`() {
        val other = newUser()
        val user = newUser()
        sub(user, "mine@example.com", false)
        val session = login(user)
        listOf(other.email!!, user.email!!, "mine@example.com").forEach {
            add(session, it).andExpect(status().isSeeOther).andExpect(flash().attribute("warning", "Email address already exists"))
        }
        assertEquals(1, emails.findAll().size)
    }

    @Test
    fun `이메일 추가는 로그인해야 한다`() {
        add(null, "a@example.com").andExpect(status().isForbidden)
    }

    // --- 삭제 ---

    @Test
    fun `자기 보조 이메일을 지운다`() {
        val user = newUser()
        val email = sub(user, "gone@example.com", true)
        mockMvc.perform(delete("/user/email/delete/${email.id}").session(login(user))).andExpect(status().isSeeOther).andExpect(header().string("Location", "/user/editform"))
        assertTrue(emails.findAll().isEmpty())
    }

    @Test
    fun `남의 이메일은 지울 수 없고 없거나 익명이면 403이다`() {
        val owner = newUser()
        val email = sub(owner, "keep@example.com", true)
        mockMvc.perform(delete("/user/email/delete/${email.id}").session(login(newUser()))).andExpect(status().isForbidden)
        mockMvc.perform(delete("/user/email/delete/${email.id}")).andExpect(status().isForbidden)
        mockMvc.perform(delete("/user/email/delete/99999").session(login(owner))).andExpect(status().isForbidden)
        assertEquals(1, emails.findAll().size)
    }

    // --- 대표 이메일 ---

    @Test
    fun `보조 이메일을 대표 이메일로 바꾸면 확인한 적이 없는 이전 대표 이메일은 인증 전 보조 이메일이 된다 (08-8, v1_6은 인증된 것으로 넣었다)`() {
        val user = newUser()
        val oldMain = user.email!!
        val email = sub(user, "next-main@example.com", true)
        mockMvc.perform(put("/user/email/setAsMain/${email.id}").session(login(user))).andExpect(status().isSeeOther).andExpect(header().string("Location", "/user/editform"))
        users.flush()
        assertEquals("next-main@example.com", users.findById(user.id!!).get().email)
        val remaining = emails.findAll().single()
        assertEquals(oldMain, remaining.email)
        assertEquals(false, remaining.valid)
        assertEquals(false, signup.isEmailExist(oldMain), "주소의 실제 주인이 쓸 수 있어야 한다")
        assertEquals(null, lookup.findByEmail(oldMain))
    }

    @Test
    fun `SSO가 확인한 이전 대표 이메일은 인증된 보조 이메일이 된다 (08-8)`() {
        val user = newUser()
        val oldMain = user.email!!
        credentials.save(dev.yona.domain.user.UserCredential(user = user, loginId = user.loginId, email = oldMain.uppercase(), active = true, emailValidated = true))
        val email = sub(user, "next-sso@example.com", true)
        mockMvc.perform(put("/user/email/setAsMain/${email.id}").session(login(user))).andExpect(status().isSeeOther)
        assertEquals(true, emails.findAll().single().valid)
        // 확인하지 않은 연결이나 다른 주소의 연결은 근거가 되지 않는다
        val other = newUser()
        credentials.save(dev.yona.domain.user.UserCredential(user = other, loginId = other.loginId, email = other.email, active = true, emailValidated = false))
        credentials.save(dev.yona.domain.user.UserCredential(user = other, loginId = other.loginId, email = "else@example.com", active = true, emailValidated = true))
        val next = sub(other, "next-other@example.com", true)
        mockMvc.perform(put("/user/email/setAsMain/${next.id}").session(login(other))).andExpect(status().isSeeOther)
        assertEquals(false, emails.findByUserIdOrderById(other.id!!).single().valid)
    }

    @Test
    fun `인증 전 이메일은 대표 이메일로 바꿀 수 없다 (v1_6 화면은 인증된 이메일에만 버튼을 보였고 서버는 막지 않았다, 보안 점검 M-1)`() {
        val user = newUser()
        val oldMain = user.email
        val email = sub(user, "unverified@example.com", false)
        mockMvc.perform(put("/user/email/setAsMain/${email.id}").session(login(user))).andExpect(status().isForbidden)
        users.flush()
        assertEquals(oldMain, users.findById(user.id!!).get().email)
    }

    @Test
    fun `남의 이메일은 대표로 바꿀 수 없다`() {
        val owner = newUser()
        val email = sub(owner, "foreign@example.com", true)
        mockMvc.perform(put("/user/email/setAsMain/${email.id}").session(login(newUser()))).andExpect(status().isForbidden)
        mockMvc.perform(put("/user/email/setAsMain/${email.id}")).andExpect(status().isForbidden)
    }

    // --- 인증 메일과 링크 ---

    @Test
    fun `인증 메일을 요청하면 숫자 50자 토큰을 만들고 이벤트를 알린다 (안내는 메시지 키이다 v1_6은 한국어 고정 문구였다, 고쳤다 user-F3)`() {
        val user = newUser()
        val email = sub(user, "check@example.com", false)
        mockMvc.perform(post("/user/email/sendValidationEmail/${email.id}").session(login(user)))
            .andExpect(status().isSeeOther)
            .andExpect(header().string("Location", "/user/editform"))
            .andExpect(flash().attribute("warning", "user.email.validationSent"))
        emails.flush()
        val saved = emails.findById(email.id!!).get()
        assertEquals(50, saved.token!!.length)
        assertTrue(saved.token!!.all { it.isDigit() })
        val event = events.stream(EmailValidationRequestedEvent::class.java).toList().single()
        assertEquals("check@example.com", event.email.email)
        assertEquals("/user/email/confirm/${email.id}/${saved.token}", event.confirmPath)
    }

    @Test
    fun `남의 이메일의 인증 메일은 요청할 수 없다`() {
        val owner = newUser()
        val email = sub(owner, "foreign@example.com", false)
        mockMvc.perform(post("/user/email/sendValidationEmail/${email.id}").session(login(newUser()))).andExpect(status().isForbidden)
        assertEquals(0, events.stream(EmailValidationRequestedEvent::class.java).count())
    }

    @Test
    fun `인증 링크를 열기만 해서는 아무것도 바뀌지 않고 확인 화면이 나온다 (D-166, 메일 보안 장비가 링크를 미리 연다)`() {
        val user = newUser(); val plain = freshToken(); val main = (5_000_000_000L + plain.take(10).toLong()).toString() + plain.drop(10)
        for ((address, token, text) in listOf(Triple("open-sub@example.com", plain, "will be added to the account ${user.loginId}"), Triple("open-main@example.com", main, "primary email address of the account ${user.loginId} will change"))) {
            val email = sub(user, address, false, token = token); val session = MockHttpSession(); val path = "/user/email/confirm/${email.id}/$token"
            repeat(2) {
                val page = Jsoup.parse(mockMvc.perform(get(path).session(session)).andExpect(status().isOk).andReturn().response.contentAsString)
                assertEquals(path, page.selectFirst("form.device-card[method=post]")?.attr("action")); assertNotNull(page.selectFirst("form.device-card button[type=submit]"))
                assertTrue(page.text().contains(address) && page.text().contains(text), page.selectFirst(".device-card")?.text())
            }
            emails.flush()
            assertFalse(emails.findById(email.id!!).get().valid == true)
            mockMvc.perform(get("/user/editform").session(session)).andExpect(status().is3xxRedirection)
        }
    }

    @Test
    fun `그 사이 다른 사용자가 대표 이메일로 쓰게 된 주소는 대표로 바꾼다고 안내하지 않는다`() {
        val user = newUser(); val plain = freshToken(); val token = (5_000_000_000L + plain.take(10).toLong()).toString() + plain.drop(10)
        val email = sub(user, "raced@example.com", false, token = token)
        newUser().also { it.email = "raced@example.com"; users.saveAndFlush(it) }
        val text = Jsoup.parse(mockMvc.perform(get("/user/email/confirm/${email.id}/$token")).andExpect(status().isOk).andReturn().response.contentAsString).selectFirst(".device-card")!!.text()
        assertTrue(text.contains("will be added to the account ${user.loginId}") && !text.contains("primary"), text)
    }

    @Test
    fun `쓸 수 없는 인증 링크는 확인 화면도 403이다`() {
        val user = newUser(); val old = freshToken(ageSeconds = 25 * 3600); val used = freshToken(); val good = freshToken()
        val expired = sub(user, "page-old@example.com", false, token = old); val verified = sub(user, "page-used@example.com", true, token = used); val open = sub(user, "page-open@example.com", false, token = good)
        for (path in listOf("${expired.id}/$old", "${verified.id}/$used", "${open.id}/wrong", "99999/12345")) mockMvc.perform(get("/user/email/confirm/$path")).andExpect(status().isForbidden)
        // 다른 사용자가 그 사이 같은 주소를 확인했으면 이 링크도 쓸 수 없다
        sub(newUser(), "page-open@example.com", true)
        mockMvc.perform(get("/user/email/confirm/${open.id}/$good")).andExpect(status().isForbidden)
    }

    @Test
    fun `확인 단추를 누르면 인증되고 그 사용자로 로그인된다`() {
        val user = newUser()
        val token = freshToken()
        val email = sub(user, "confirm@example.com", false, token = token)
        val session = MockHttpSession()
        mockMvc.perform(post("/user/email/confirm/${email.id}/$token").session(session))
            .andExpect(status().isSeeOther).andExpect(header().string("Location", "/user/editform"))
        emails.flush()
        assertEquals(true, emails.findById(email.id!!).get().valid)
        mockMvc.perform(get("/user/editform").session(session)).andExpect(status().isOk)
    }

    @Test
    fun `확인 단추를 누른 사용자가 2단계 인증을 켰으면 코드를 확인한 뒤에 로그인된다 (X-2)`() {
        val user = newUser()
        val secret = enableTwoFactor(user)
        val token = freshToken()
        val email = sub(user, "tfconfirm@example.com", false, token = token)
        val session = MockHttpSession()
        mockMvc.perform(post("/user/email/confirm/${email.id}/$token").session(session)).andExpect(status().isSeeOther).andExpect(header().string("Location", "/users/login/2fa"))
        emails.flush()
        assertEquals(true, emails.findById(email.id!!).get().valid, "이메일 확인 자체는 끝난다")
        mockMvc.perform(get("/user/editform").session(session)).andExpect(status().is3xxRedirection)
        mockMvc.perform(post("/users/login/2fa").session(session).param("code", nowCode(secret))).andExpect(header().string("Location", "/user/editform"))
        mockMvc.perform(get("/user/editform").session(session)).andExpect(status().isOk)
    }

    @Test
    fun `이미 쓴 인증 링크는 다시 열 수 없다 (보안 점검 M-2, v1_6은 계속 유효했다)`() {
        val user = newUser()
        val token = freshToken()
        val email = sub(user, "reuse@example.com", false, token = token)
        mockMvc.perform(post("/user/email/confirm/${email.id}/$token")).andExpect(status().isSeeOther)
        emails.flush()
        val second = MockHttpSession()
        mockMvc.perform(post("/user/email/confirm/${email.id}/$token").session(second)).andExpect(status().isForbidden)
        mockMvc.perform(get("/user/editform").session(second)).andExpect(status().is3xxRedirection)
    }

    @Test
    fun `발급한 지 24시간이 지난 인증 링크는 열 수 없다 (보안 점검 M-2)`() {
        val user = newUser()
        val old = freshToken(ageSeconds = 25 * 3600)
        val email = sub(user, "old@example.com", false, token = old)
        mockMvc.perform(post("/user/email/confirm/${email.id}/$old")).andExpect(status().isForbidden)
        emails.flush()
        assertFalse(emails.findById(email.id!!).get().valid == true)
        // 23시간이 지난 링크는 아직 유효하다
        val recent = freshToken(ageSeconds = 23 * 3600)
        val other = sub(user, "recent@example.com", false, token = recent)
        mockMvc.perform(post("/user/email/confirm/${other.id}/$recent")).andExpect(status().isSeeOther)
    }

    @Test
    fun `확인 메일을 다시 요청하면 새 시각이 담긴 토큰이 만들어진다 (보안 점검 M-2)`() {
        val user = newUser()
        val email = sub(user, "reissue@example.com", false, token = freshToken(ageSeconds = 30 * 3600))
        mockMvc.perform(post("/user/email/sendValidationEmail/${email.id}").session(login(user)))
        emails.flush()
        val token = emails.findById(email.id!!).get().token!!
        assertEquals(50, token.length)
        assertTrue(kotlin.math.abs(java.time.Instant.now().epochSecond - token.take(10).toLong()) < 60)
        mockMvc.perform(post("/user/email/confirm/${email.id}/$token")).andExpect(status().isSeeOther)
    }

    @Test
    fun `토큰이 틀리거나 없는 이메일이면 403이다`() {
        val user = newUser()
        val email = sub(user, "no@example.com", false, token = "12345")
        mockMvc.perform(post("/user/email/confirm/${email.id}/wrong")).andExpect(status().isForbidden)
        mockMvc.perform(post("/user/email/confirm/99999/12345")).andExpect(status().isForbidden)
        emails.flush()
        assertFalse(emails.findById(email.id!!).get().valid == true)
        assertNotNull(user.id)
    }

    @Test
    fun `남이 인증하지 않고 추가해 둔 주소도 추가할 수 있고 본인 비교는 대소문자를 가리지 않는다 (08-10)`() {
        val squatter = newUser(); val owner = newUser()
        val address = "kim-${owner.id}@corp.example.com"
        sub(squatter, address, false)
        val session = login(owner)
        add(session, address); emails.flush()
        assertEquals(listOf(owner.id), emails.findByEmailIgnoreCaseAndValid(address, false).map { it.user?.id })
        add(session, address.uppercase()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash().attributeExists("warning"))
        emails.flush()
        assertEquals(1, emails.findByUserIdOrderById(owner.id!!).size)
    }

    @Test
    fun `사이트 관리자가 남의 이메일 번호로 대표 이메일을 바꾸어도 아무 계정도 바뀌지 않는다 (08-11)`() {
        val admin = newUser().also { siteAdmins.save(dev.yona.domain.user.SiteAdmin(admin = it)) }; val other = newUser()
        val verified = sub(other, "theirs-${other.id}@example.com", true)
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/user/email/setAsMain/${verified.id}").session(login(admin))).andExpect(status().isForbidden)
        assertEquals(admin.email to other.email, users.findById(admin.id!!).get().email to users.findById(other.id!!).get().email)
        assertNotNull(emails.findById(verified.id!!).orElse(null))
    }

    @Test
    fun `SSO 전용 모드에서는 확인 링크가 이메일만 확인하고 사이트 관리자만 로그인시킨다 (08-14)`() {
        settings.save(dev.yona.domain.site.SiteSetting(dev.yona.domain.site.SiteSettingService.SSO_ONLY, "true"))
        val user = newUser(); val admin = newUser().also { siteAdmins.save(dev.yona.domain.user.SiteAdmin(admin = it)) }
        fun open(u: User): Pair<String?, Boolean> {
            val email = sub(u, "sso-${u.id}@example.com", false, freshToken()); val session = MockHttpSession()
            val location = mockMvc.perform(post("/user/email/confirm/${email.id}/${email.token}").session(session)).andExpect(status().isSeeOther).andReturn().response.getHeader("Location")
            assertEquals(true, emails.findById(email.id!!).get().valid)
            return location to (mockMvc.perform(get("/user/editform").session(session)).andReturn().response.status == 200)
        }
        assertEquals("/users/loginform" to false, open(user))
        assertEquals("/user/editform" to true, open(admin))
    }

    @Test
    fun `남이 인증하지 않고 추가해 둔 주소가 이전 대표 이메일이어도 대표를 바꿀 수 있다`() {
        for ((n, spelled) in listOf<(String) -> String>({ it }, { it.uppercase() }).withIndex()) {
            val user = newUser(); val other = newUser(); val oldMain = user.email!!
            sub(other, spelled(oldMain), false)
            val email = sub(user, "moved-main$n@example.com", true)
            mockMvc.perform(put("/user/email/setAsMain/${email.id}").session(login(user))).andExpect(status().isSeeOther)
            users.flush()
            assertEquals("moved-main$n@example.com", users.findById(user.id!!).get().email)
            assertEquals(listOf(oldMain), emails.findByUserIdOrderById(user.id!!).map { it.email }); assertTrue(emails.findByUserIdOrderById(other.id!!).isEmpty())
        }
    }

    @Test
    fun `이전 대표 이메일을 남이 먼저 인증했으면 인증 전 보조 이메일로 둔다`() {
        val user = newUser(); val other = newUser(); val oldMain = user.email!!
        credentials.save(dev.yona.domain.user.UserCredential(user = user, loginId = user.loginId, email = oldMain, active = true, emailValidated = true))
        sub(other, oldMain, true)
        val email = sub(user, "moved-other@example.com", true)
        mockMvc.perform(put("/user/email/setAsMain/${email.id}").session(login(user))).andExpect(status().isSeeOther)
        users.flush(); assertEquals(false, emails.findByUserIdOrderById(user.id!!).single().valid)
    }

    @Test
    fun `대표 이메일이 비어 있던 사용자가 대표를 정하면 빈 보조 이메일을 만들지 않는다`() {
        for (empty in listOf("", "", null)) {
            val user = newUser().also { it.email = empty; users.save(it) }
            val email = sub(user, "first-main-${user.id}@example.com", true)
            mockMvc.perform(put("/user/email/setAsMain/${email.id}").session(login(user))).andExpect(status().isSeeOther)
            users.flush()
            assertEquals("first-main-${user.id}@example.com", users.findById(user.id!!).get().email); assertTrue(emails.findByUserIdOrderById(user.id!!).isEmpty())
        }
    }

    @Test
    fun `열의 길이를 넘는 보조 이메일은 500이 아니라 거부한다`() {
        val user = newUser()
        add(login(user), "a".repeat(250) + "@example.com").andExpect(status().isSeeOther).andExpect(flash().attribute("warning", "Valid email required"))
        assertTrue(emails.findByUserIdOrderById(user.id!!).isEmpty())
    }

    @Test
    fun `다른 사용자가 이미 인증한 주소의 확인 링크를 열면 오류가 아니라 거절이고 인증되지 않는다`() {
        val token = freshToken(); val mine = sub(newUser(), "taken@example.com", false, token = token); val theirs = sub(newUser(), "Taken@example.com", true)
        mockMvc.perform(post("/user/email/confirm/${mine.id}/$token")).andExpect(status().isForbidden)
        emails.flush(); assertEquals(false, emails.findById(mine.id!!).get().valid); assertEquals(true, emails.findById(theirs.id!!).get().valid)
    }
}
