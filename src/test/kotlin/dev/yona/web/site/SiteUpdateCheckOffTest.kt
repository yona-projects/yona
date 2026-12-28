package dev.yona.web.site

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/** 업데이트 확인을 꺼 둔 사이트(`yona.update.check=false`)의 업데이트 화면을 검증한다. */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.update.check=false"])
class SiteUpdateCheckOffTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository

    @Test
    fun `확인을 꺼 두면 최신이라고 하지 않고 확인하지 않는다고 알린다`() {
        val salt = LegacyPasswordHasher.generateSalt()
        val admin = users.save(User(loginId = "upoff", name = "upoff", email = "upoff@example.com", state = UserState.ACTIVE, createdDate = Date(), passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        siteAdmins.save(SiteAdmin(admin = admin))
        val session = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", "upoff").param("password", "1234")) }
        val card = Jsoup.parse(mockMvc.perform(get("/sites/update").session(session)).andExpect(status().isOk).andReturn().response.contentAsString).selectFirst("#update-version-card")!!
        assertFalse(card.text().contains("You are using"), card.text())
        assertNotNull(card.selectFirst("p.update-check-off"))
    }
}
