package dev.yona.web.user

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.misc.AttachmentService
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.RecentProject
import dev.yona.domain.project.RecentProjectRepository
import dev.yona.domain.user.Email
import dev.yona.domain.user.EmailRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 계정 설정 화면을 검증한다. 프로필(`GET /user/editform`, `POST /user/edit`), 비밀번호 변경(`POST /user/resetPassword`),
 * 토큰, 방문 목록 초기화.
 *
 * 원본: `app/controllers/UserApp.java:582-626, 877-990`, `app/views/user/edit.scala.html`, `edit_password.scala.html`,
 * `edit_token.scala.html`, `partial_edit_tabmenu.scala.html`.
 */
@AutoConfigureMockMvc
@org.springframework.test.context.event.RecordApplicationEvents
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-profile", "yona.smtp.mock=true"])
class ProfileEditTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var emails: EmailRepository
    @Autowired private lateinit var credentials: dev.yona.domain.user.UserCredentialRepository
    @Autowired private lateinit var lookup: dev.yona.domain.user.UserLookup
    @Autowired private lateinit var events: org.springframework.test.context.event.ApplicationEvents
    @Autowired private lateinit var attachments: AttachmentService
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var recentProjects: RecentProjectRepository
    @Autowired private lateinit var tokens: dev.yona.domain.apitoken.ApiTokenService

    private var sequence = 0
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)

    @AfterEach
    fun clean() {
        File("build/tmp/it-profile").deleteRecursively()
    }

    private fun newUser(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(
            User(
                loginId = "pe$n", name = "이름$n", email = "pe$n@example.com", state = UserState.ACTIVE,
                passwordSalt = salt, password = LegacyPasswordHasher.hash("old-pass", salt)
            )
        )
    }

    private fun login(user: User, password: String = "old-pass"): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", password))
    }

    private fun page(path: String, session: MockHttpSession): Document =
        Jsoup.parse(mockMvc.perform(get(path).session(session)).andExpect(status().isOk).andReturn().response.contentAsString)

    // --- 프로필 화면 ---

    @Test
    fun `프로필 화면은 로그인해야 열 수 있다`() {
        mockMvc.perform(get("/user/editform"))
            .andExpect(status().isSeeOther)
            .andExpect(header().string("Location", "/users/loginform?redirectUrl=/user/editform"))
            .andExpect(flash().attribute("warning", "user.login.alert"))
    }

    @Test
    fun `프로필 화면의 구성`() {
        val user = newUser()
        val page = page("/user/editform", login(user))
        assertEquals(user.loginId, page.title())
        assertEquals("Account", page.selectFirst(".site-breadcrumb-inner h3")?.text())
        val basic = page.selectFirst("form#frmBasic")!!
        assertEquals("/user/edit", basic.attr("action"))
        assertEquals(user.loginId, basic.select("input")[0].attr("value"))
        assertTrue(basic.select("input")[0].hasAttr("readonly"))
        assertEquals(user.name, basic.selectFirst("input[name=name]")?.attr("value"))
        assertEquals(user.email, basic.selectFirst("input[name=email][type=email]")?.attr("value"))
        assertEquals("Edit profile", basic.selectFirst("button")?.text())
        val avatar = page.selectFirst("form#frmAvatar")!!
        assertEquals(user.name, avatar.selectFirst("input[type=hidden][name=name]")?.attr("value"))
        assertNotNull(avatar.selectFirst("input#avatarFile[type=file][name=filePath]"))
        assertEquals("/user/resetVisitedList", page.selectFirst(".reset-user-visited-list form")?.attr("action"))
        assertNotNull(page.selectFirst("#avatarCropWrap"))
        assertTrue(page.select("script").any { "user.Setting" in it.data() })
    }

    @Test
    fun `내 설정 사이드바는 열한 항목이고 현재 항목이 활성이다(탭 줄을 사이드바로 바꿨고 순서를 계정, 알림, 보안 순으로 정리했다, D-141)`() {
        val page = page("/user/editform", login(newUser()))
        val tabs = page.select("nav.shell-sidebar li.nav-item")
        assertEquals(listOf("Edit profile", "Change password", "Email settings", "Linked accounts", "Notification settings", "User Token", "SSH keys", "GPG keys", "Two-step verification", "Security log", "OAuth apps"), tabs.map { it.text().trim() })
        assertEquals(listOf("/user/editform", "/user/editform/password", "/user/editform/emails", "/user/editform/linked-accounts", "/user/editform/notifications", "/user/editform/token", "/user/editform/ssh", "/user/editform/gpg", "/user/editform/two-factor", "/user/editform/audit", "/user/editform/oauth-apps"), tabs.map { it.selectFirst("a")!!.attr("href") })
        assertTrue(tabs[0].selectFirst("a")!!.hasClass("active"))
    }

    // --- 프로필 저장 ---

    private fun edit(session: MockHttpSession, name: String?, email: String?, avatarId: String? = null): MvcResult =
        mockMvc.perform(
            post("/user/edit").session(session).apply { name?.let { param("name", it) } }.apply { email?.let { param("email", it) } }
                .apply { avatarId?.let { param("avatarId", it) } }
        ).andReturn()

    /** 저장된 확인 링크의 주소이다. 메일에 적힌 것과 같다. */
    private fun confirmPath(address: String): String = events.stream(dev.yona.domain.notification.EmailValidationRequestedEvent::class.java).toList().last { it.email.email == address }.confirmPath

    @Test
    fun `이름은 바로 저장하고 새 이메일은 확인 메일의 링크를 연 뒤에 대표 이메일이 된다 (08-2)`() {
        val user = newUser(); val before = user.email
        val result = edit(login(user), "새 이름", "changed@example.com")
        assertEquals(303, result.response.status)
        assertEquals("/${user.loginId}?daysAgo=14&selected=projects", result.response.getHeader("Location"))
        assertEquals("user.email.changeRequested", result.flashMap["info"])
        users.flush()
        val saved = users.findById(user.id!!).get()
        assertEquals("새 이름", saved.name); assertEquals(before, saved.email, "확인하기 전에는 대표 이메일이 그대로이다")
        assertEquals(listOf("changed@example.com" to false), emails.findByUserIdOrderById(user.id!!).map { it.email to it.valid })

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(java.net.URI(confirmPath("changed@example.com")))).andExpect(status().isSeeOther)
        users.flush(); emails.flush()
        assertEquals("changed@example.com", users.findById(user.id!!).get().email)
        assertEquals(listOf(before to false), emails.findByUserIdOrderById(user.id!!).map { it.email to it.valid }, "앞의 대표 이메일은 보조 이메일로 남는다")
    }

    @Test
    fun `확인하지 않은 이메일로는 계정을 찾지 못한다 (08-2, 남의 회사 이메일을 먼저 적어 두는 계정 선점)`() {
        val user = newUser()
        edit(login(user), "x", "victim@corp.example.com"); users.flush(); emails.flush()
        assertEquals(null, lookup.findByEmail("victim@corp.example.com"))
        assertFalse(users.existsByEmailIgnoreCase("victim@corp.example.com"))
    }

    @Test
    fun `이미 인증한 보조 이메일을 적으면 확인 메일 없이 바로 대표 이메일이 된다`() {
        val user = newUser(); val before = user.email
        emails.save(Email(user = user, email = "mine@example.com", valid = true))
        val result = edit(login(user), "x", "MINE@example.com")
        assertEquals(303, result.response.status); assertEquals(null, result.flashMap["info"])
        users.flush(); emails.flush()
        assertEquals("mine@example.com", users.findById(user.id!!).get().email)
        assertEquals(listOf(before), emails.findByUserIdOrderById(user.id!!).map { it.email })
        assertEquals(0, events.stream(dev.yona.domain.notification.EmailValidationRequestedEvent::class.java).count())
    }

    @Test
    fun `확인을 기다리는 이메일을 다시 적으면 행을 늘리지 않고 확인 메일을 다시 보낸다`() {
        val user = newUser(); val session = login(user)
        edit(session, "x", "again@example.com"); val first = confirmPath("again@example.com")
        edit(session, "x", "again@example.com"); emails.flush()
        assertEquals(1, emails.findByUserIdOrderById(user.id!!).size)
        assertEquals(2, events.stream(dev.yona.domain.notification.EmailValidationRequestedEvent::class.java).count())
        assertTrue(first != confirmPath("again@example.com"), "앞의 링크는 쓸 수 없다")
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(java.net.URI(first))).andExpect(status().isForbidden)
    }

    @Test
    fun `대소문자만 다른 자기 이메일은 바로 저장한다`() {
        val user = newUser()
        val result = edit(login(user), "x", user.email!!.uppercase()); users.flush()
        assertEquals(303, result.response.status); assertEquals(null, result.flashMap["info"])
        assertEquals("${user.loginId}@example.com".uppercase(), users.findById(user.id!!).get().email); assertEquals(0, emails.findByUserIdOrderById(user.id!!).size)
    }

    @Test
    fun `링크를 열기 전에 다른 사용자가 그 주소를 대표 이메일로 쓰게 되면 대표로 올리지 않는다`() {
        val user = newUser(); val before = user.email
        edit(login(user), "x", "taken@example.com"); val path = confirmPath("taken@example.com")
        newUser().let { it.email = "taken@example.com"; users.saveAndFlush(it) }
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(java.net.URI(path))).andExpect(status().isSeeOther)
        users.flush(); emails.flush(); assertEquals(before, users.findById(user.id!!).get().email)
        assertEquals(listOf("taken@example.com" to true), emails.findByUserIdOrderById(user.id!!).map { it.email to it.valid }, "확인한 보조 이메일로는 남는다")
        // 두 사용자의 대표 이메일이 같아지면 이메일로 사용자를 찾는 모든 곳이 실패하므로 나중에도 올릴 수 없다
        val again = edit(login(user), "x", "taken@example.com"); assertEquals(400, again.response.status); assertTrue(again.response.contentAsString.contains("Email address already exists"))
        val id = emails.findByUserIdOrderById(user.id!!).single().id
        assertEquals("user.email.duplicate", mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/user/email/setAsMain/$id").session(login(user))).andReturn().flashMap["warning"])
        users.flush(); assertEquals(before, users.findById(user.id!!).get().email)
    }

    @Test
    fun `연결된 SSO가 확인한 주소는 바로 바꾸고, 확인하지 않았거나 남의 연결이면 확인 메일을 거친다`() {
        fun link(user: User, address: String, validated: Boolean) = credentials.save(dev.yona.domain.user.UserCredential(user = user, loginId = user.loginId, email = address, active = true, emailValidated = validated))
        val user = newUser(); link(user, "sso-ok@example.com", true); link(user, "sso-no@example.com", false); link(newUser(), "sso-other@example.com", true)
        for (address in listOf("sso-no@example.com", "sso-other@example.com")) {
            assertEquals("user.email.changeRequested", edit(login(user), "x", address).flashMap["info"], address); users.flush(); assertFalse(users.findById(user.id!!).get().email == address, address)
        }
        assertEquals(null, edit(login(user), "x", "sso-ok@example.com").flashMap["info"]); users.flush(); assertEquals("sso-ok@example.com", users.findById(user.id!!).get().email)
    }

    @Test
    fun `이메일 설정에서 확인 메일을 다시 보내도 링크를 열면 대표 이메일이 된다`() {
        val user = newUser(); val session = login(user)
        edit(session, "x", "resend@example.com"); val id = emails.findByUserIdOrderById(user.id!!).single().id
        mockMvc.perform(post("/user/email/sendValidationEmail/$id").session(session)).andExpect(status().isSeeOther)
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(java.net.URI(confirmPath("resend@example.com")))).andExpect(status().isSeeOther)
        users.flush(); assertEquals("resend@example.com", users.findById(user.id!!).get().email)
    }

    @Test
    fun `다른 주소로 다시 바꾸면 앞서 보낸 링크는 쓸 수 없다`() {
        val user = newUser(); val session = login(user)
        edit(session, "x", "typo@example.com"); val typo = confirmPath("typo@example.com")
        edit(session, "x", "right@example.com")
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(java.net.URI(confirmPath("right@example.com")))).andExpect(status().isSeeOther)
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(java.net.URI(typo))).andExpect(status().isForbidden)
        users.flush(); assertEquals("right@example.com", users.findById(user.id!!).get().email)
    }

    @Test
    fun `이메일을 바꾸는 폼은 두 번 제출되지 않게 잠근다`() {
        assertTrue(page("/user/editform", login(newUser())).selectFirst("form#frmBasic")!!.hasAttr("data-submit-once"))
    }

    @Test
    fun `이름의 위험한 태그는 정화한다`() {
        val user = newUser()
        edit(login(user), "<script>x</script><i>이탤릭</i>", user.email)
        users.flush()
        assertEquals("<i>이탤릭</i>", users.findById(user.id!!).get().name)
    }

    @Test
    fun `이메일이 비었으면 거부하고 안내한다`() {
        val user = newUser()
        val result = edit(login(user), "x", "")
        assertEquals(400, result.response.status)
        assertTrue(result.response.contentAsString.contains("Wrong email address."))
        assertEquals(user.email, users.findById(user.id!!).get().email)
    }

    @Test
    fun `이메일 형식이 틀리면 거부하고 안내한다 (v1_6 Constraints_Email)`() {
        val user = newUser()
        val result = edit(login(user), "x", "not-an-email")
        assertEquals(400, result.response.status)
        assertTrue(result.response.contentAsString.contains("Wrong email address."))
        assertEquals(user.email, users.findById(user.id!!).get().email)
    }

    @Test
    fun `다른 사용자가 쓰는 이메일로 바꿀 수 없다`() {
        val other = newUser()
        val user = newUser()
        val result = edit(login(user), "x", other.email)
        assertEquals(400, result.response.status)
        assertTrue(result.response.contentAsString.contains("Email address already exists"))
    }

    @Test
    fun `자기 이메일을 그대로 두는 것은 중복이 아니다`() {
        val user = newUser()
        assertEquals(303, edit(login(user), "x", user.email).response.status)
    }

    @Test
    fun `이메일을 바꾸면 다른 사용자가 인증하지 않은 같은 주소의 보조 이메일을 지운다`() {
        val other = newUser()
        val user = newUser()
        emails.save(Email(user = other, email = "fresh@example.com", valid = false, token = "t"))
        edit(login(user), "x", "fresh@example.com"); emails.flush()
        assertEquals(listOf(user.id), emails.findAll().filter { it.email == "fresh@example.com" }.map { it.user?.id }, "다른 사용자가 적어만 둔 행은 지우고 자기 행만 남는다")
    }

    @Test
    fun `올려 둔 이미지를 아바타로 옮긴다`() {
        val user = newUser()
        val file = File.createTempFile("avatar-up", ".png").apply { writeBytes(png) }
        val temp = attachments.store(file, "me.png", ResourceType.USER, user.id!!, user.loginId).attachment
        edit(login(user), "x", user.email, temp.id.toString())
        assertEquals(listOf("me.png"), attachments.findByContainer(ResourceType.USER_AVATAR, user.id!!).map { it.name })
        assertTrue(attachments.findByContainer(ResourceType.USER, user.id!!).isEmpty())
    }

    @Test
    fun `새 아바타는 이전 아바타를 대체한다`() {
        val user = newUser()
        val session = login(user)
        listOf("first.png" to png, "second.png" to png + 9).forEach { (name, bytes) ->
            val file = File.createTempFile("avatar-up", ".png").apply { writeBytes(bytes) }
            val temp = attachments.store(file, name, ResourceType.USER, user.id!!, user.loginId).attachment
            edit(session, "x", user.email, temp.id.toString())
        }
        assertEquals(listOf("second.png"), attachments.findByContainer(ResourceType.USER_AVATAR, user.id!!).map { it.name })
    }

    @Test
    fun `이미지가 아니거나 숫자가 아니면 아바타를 바꾸지 않는다`() {
        val user = newUser()
        val session = login(user)
        val text = File.createTempFile("avatar-tx", ".txt").apply { writeText("not an image") }
        val notImage = attachments.store(text, "a.txt", ResourceType.USER, user.id!!, user.loginId).attachment
        edit(session, "x", user.email, notImage.id.toString())
        edit(session, "x", user.email, "abc")
        assertTrue(attachments.findByContainer(ResourceType.USER_AVATAR, user.id!!).isEmpty())
    }

    @Test
    fun `남이 올린 이미지 첨부는 아바타로 옮기지 않고 거부한다 (R-21, v1_6은 소유자를 검사하지 않았다)`() {
        val user = newUser()
        val other = newUser()
        val foreignFile = File.createTempFile("avatar-fo", ".png").apply { writeBytes(png + 5) }
        val foreign = attachments.store(foreignFile, "f.png", ResourceType.USER, other.id!!, other.loginId).attachment
        val result = edit(login(user), "새 이름", user.email, foreign.id.toString())
        assertEquals(400, result.response.status)
        assertTrue(result.response.contentAsString.contains("Failed to upload"))
        assertTrue(attachments.findByContainer(ResourceType.USER_AVATAR, user.id!!).isEmpty())
        assertEquals(1, attachments.findByContainer(ResourceType.USER, other.id!!).size, "올린 사람의 임시 첨부는 그대로이다")
        assertEquals(user.name, users.findById(user.id!!).get().name, "거부하면 이름도 바꾸지 않는다")
    }

    @Test
    fun `1MB를 넘는 이미지는 폼 오류로 거부한다 (R-21, v1_6은 오류만 기록하고 옮겼다)`() {
        val user = newUser()
        val big = File.createTempFile("avatar-big", ".png").apply { writeBytes(png + ByteArray(1_024_001)) }
        val temp = attachments.store(big, "big.png", ResourceType.USER, user.id!!, user.loginId).attachment
        val result = edit(login(user), "새 이름", user.email, temp.id.toString())
        assertEquals(400, result.response.status)
        assertTrue(result.response.contentAsString.contains("less than 1MB"))
        assertTrue(attachments.findByContainer(ResourceType.USER_AVATAR, user.id!!).isEmpty())
        assertEquals(user.name, users.findById(user.id!!).get().name)
    }

    @Test
    fun `제한(1,024,000바이트) 이하의 본인 이미지는 아바타로 옮긴다 (R-21)`() {
        val user = newUser()
        val edge = File.createTempFile("avatar-edge", ".png").apply { writeBytes(png + ByteArray(1_024_000 - png.size)) }
        val temp = attachments.store(edge, "edge.png", ResourceType.USER, user.id!!, user.loginId).attachment
        assertEquals(1_024_000L, temp.size)
        assertEquals(303, edit(login(user), "x", user.email, temp.id.toString()).response.status)
        assertEquals(listOf("edge.png"), attachments.findByContainer(ResourceType.USER_AVATAR, user.id!!).map { it.name })
    }

    @Test
    fun `프로필 저장은 로그인해야 한다`() {
        mockMvc.perform(post("/user/edit").param("name", "x").param("email", "x@example.com")).andExpect(status().isSeeOther)
    }

    // --- 비밀번호 ---

    private fun changePassword(session: MockHttpSession?, old: String?, new: String?): MvcResult =
        mockMvc.perform(
            post("/user/resetPassword").apply { session?.let { session(it) } }
                .apply { old?.let { param("oldPassword", it) } }.apply { new?.let { param("password", it) } }
        ).andReturn()

    @Test
    fun `비밀번호 탭의 구성`() {
        val page = page("/user/editform/password", login(newUser()))
        val form = page.selectFirst("form#frmPassword")!!
        assertEquals("/user/resetPassword", form.attr("action"))
        assertEquals(listOf("loginId", "oldPassword", "password", "retypedPassword"), form.select("input").map { it.attr("name") })
        assertEquals("/lostPassword", page.selectFirst("a.pw-reset-btn")?.attr("href"))
        assertTrue(page.select("nav.shell-sidebar a.nav-link.active").single().attr("href") == "/user/editform/password")
    }

    @Test
    fun `현재 비밀번호가 맞으면 바꾸고 로그아웃한 뒤 로그인 화면으로 보낸다`() {
        val user = newUser()
        val session = login(user)
        val result = changePassword(session, "old-pass", "new-pass")
        assertEquals(303, result.response.status)
        assertEquals("/users/loginform", result.response.getHeader("Location"))
        users.flush()
        val saved = users.findById(user.id!!).get()
        assertTrue(dev.yona.security.UserPasswordService().matches(saved, "new-pass"))
        mockMvc.perform(get("/user/editform").session(session)).andExpect(status().isSeeOther)
    }

    @Test
    fun `현재 비밀번호가 틀리면 안내와 함께 400으로 편집 화면을 보여 준다`() {
        val user = newUser()
        val result = changePassword(login(user), "wrong", "new-pass")
        assertEquals(400, result.response.status)
        assertTrue(result.response.contentAsString.contains("Wrong password!"))
        assertNotNull(Jsoup.parse(result.response.contentAsString).selectFirst("form#frmBasic"))
        users.flush()
        assertTrue(dev.yona.security.UserPasswordService().matches(users.findById(user.id!!).get(), "old-pass"), "현재 비밀번호가 틀리면 비밀번호는 그대로이다")
    }

    @Test
    fun `비밀번호 변경은 로그인해야 한다`() {
        assertEquals(303, changePassword(null, "a", "b").response.status)
    }

    // --- 토큰 ---

    @Test
    fun `설정 화면의 토큰은 웹 경로 요청을 인증하지 못한다 (X-5, D-36, 토큰은 외부 API에서만 쓴다)`() {
        val user = newUser()
        val token = (tokens.create(user, "web", setOf("user"), null) as dev.yona.domain.apitoken.TokenCreation.Created).value
        val status = mockMvc.perform(get("/user/editform").header("Yona-Token", token)).andReturn().response.status
        assertTrue(status in 300..403 && status != 200, "웹 경로는 토큰을 인정하지 않는다: $status")
    }

    @Test
    fun `알 수 없는 탭 이름은 500이 아니라 404이다 (08-26)`() {
        mockMvc.perform(get("/user/editform/nothing").session(login(newUser()))).andExpect(status().isNotFound)
    }

    @Test
    fun `탭 화면은 로그인해야 한다`() {
        mockMvc.perform(get("/user/editform/password")).andExpect(status().isSeeOther)
    }

    // --- 방문 목록 ---

    @Test
    fun `최근 방문 목록을 초기화한다`() {
        val user = newUser()
        val project = projects.save(Project(owner = "pe-o${++sequence}", name = "pp$sequence", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        recentProjects.save(RecentProject(userId = user.id, owner = project.owner, project = project, projectName = project.name))
        mockMvc.perform(post("/user/resetVisitedList").session(login(user)))
            .andExpect(status().isSeeOther)
            .andExpect(header().string("Location", "/user/editform"))
            .andExpect(flash().attribute("info", "userinfo.reset.visited.project.list.done"))
        recentProjects.flush()
        assertTrue(recentProjects.findByUserIdOrderByIdDesc(user.id!!).isEmpty())
    }

    @Test
    fun `정책을 어긴 새 비밀번호로는 바꾸지 않고 400이다 (welcome-F3)`() {
        val user = newUser()
        val session = login(user)
        for (weak in listOf("short12", "password123", user.loginId!!)) {
            val result = changePassword(session, "old-pass", weak)
            assertEquals(400, result.response.status, weak)
        }
        users.flush()
        assertTrue(dev.yona.security.UserPasswordService().matches(users.findById(user.id!!).get(), "old-pass"))
    }

    @Test
    fun `비밀번호 확인이 다르면 바꾸지 않고 400이다 (v1_6은 화면 스크립트로만 검사해 바뀌었다, 고쳤다 usersec-F2)`() {
        val user = newUser()
        val result = mockMvc.perform(
            post("/user/resetPassword").session(login(user)).param("oldPassword", "old-pass").param("password", "new-pass").param("retypedPassword", "other")
        ).andReturn()
        assertEquals(400, result.response.status)
        assertTrue(result.response.contentAsString.contains("The passwords don"))
        users.flush()
        assertTrue(dev.yona.security.UserPasswordService().matches(users.findById(user.id!!).get(), "old-pass"))
    }

    @Test
    fun `현재 비밀번호를 5번 틀리면 15분 동안 맞는 값도 받지 않고 맞히면 횟수를 지운다 (08-13)`() {
        val lucky = newUser(); val session = login(lucky)
        repeat(4) { assertEquals(400, changePassword(session, "wrong", "new-pass").response.status) }
        assertEquals(303, changePassword(session, "old-pass", "new-pass").response.status)
        val again = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", lucky.loginId!!).param("password", "new-pass")) }
        assertEquals(400, changePassword(again, "wrong", "other-pass").response.status, "맞힌 뒤에는 처음부터 센다")

        val user = newUser(); val guessing = login(user)
        repeat(5) { assertEquals(400, changePassword(guessing, "wrong", "new-pass").response.status) }
        val locked = changePassword(guessing, "old-pass", "new-pass")
        assertEquals(429, locked.response.status)
        assertTrue("The current password was wrong too many times." in locked.response.contentAsString)
        users.flush()
        assertTrue(dev.yona.security.UserPasswordService().matches(users.findById(user.id!!).get(), "old-pass"))
    }

    @Test
    fun `열의 길이를 넘는 이름은 500이 아니라 400과 안내이고 바꾸지 않는다 (08-20)`() {
        val user = newUser(); val name = user.name
        // `<`가 있는 이름은 저장할 때 HTML을 정화하며 길어지므로 저장할 값의 길이로 본다
        for (tooLong in listOf("가".repeat(256), "1 < 2 " + "&".repeat(100))) {
            val result = mockMvc.perform(post("/user/edit").session(login(user)).param("name", tooLong).param("email", user.email!!)).andReturn()
            assertEquals(400, result.response.status)
            assertTrue("The name must be 255 characters or fewer." in result.response.contentAsString)
        }
        assertEquals(name, users.findById(user.id!!).get().name)
    }

    @Test
    fun `열의 길이를 넘는 대표 이메일은 500이 아니라 거부한다`() {
        val user = newUser()
        val result = edit(login(user), "x", "a".repeat(250) + "@example.com")
        assertEquals(400, result.response.status); assertEquals(user.email, users.findById(user.id!!).get().email)
    }
}
