package dev.yona.web.user

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.Email
import dev.yona.domain.user.EmailRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 메일 서버를 설정하지 않은 사이트에서 확인 메일이 필요한 요청을 검증한다(D-165). 보내지 못하는데 보냈다고 안내하지 않는다. */
@AutoConfigureMockMvc
@Transactional
class MailUnavailableTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var emails: EmailRepository

    private val user by lazy {
        val salt = LegacyPasswordHasher.generateSalt()
        users.save(User(loginId = "nomail", name = "전", email = "nomail@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login() = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }

    private fun edit(name: String, email: String) = mockMvc.perform(post("/user/edit").session(login()).param("name", name).param("email", email)).andReturn()

    @Test
    fun `새 이메일은 확인할 수 없다고 거부하고 아무것도 바꾸지 않으며, 이름만 바꾸거나 인증한 주소로 바꾸는 것은 된다`() {
        val refused = edit("후", "new@example.com")
        assertEquals(400, refused.response.status); assertTrue(refused.response.contentAsString.contains("mail server is not configured"))
        users.flush(); assertEquals("전" to "nomail@example.com", users.findById(user.id!!).get().let { it.name to it.email }); assertEquals(0, emails.findByUserIdOrderById(user.id!!).size)

        assertEquals(303, edit("후", "nomail@example.com").response.status)
        emails.save(Email(user = user, email = "verified@example.com", valid = true))
        assertEquals(303, edit("후", "verified@example.com").response.status)
        users.flush(); assertEquals("후" to "verified@example.com", users.findById(user.id!!).get().let { it.name to it.email })
    }

    @Test
    fun `보조 이메일의 확인 메일도 보냈다고 안내하지 않는다`() {
        val email = emails.save(Email(user = user, email = "sub@example.com", valid = false))
        val result = mockMvc.perform(post("/user/email/sendValidationEmail/${email.id}").session(login())).andReturn()
        assertEquals("user.email.cannotConfirm", result.flashMap["warning"]); assertNull(emails.findById(email.id!!).get().token)
    }
}
