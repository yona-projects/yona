package dev.yona.web

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/**
 * 폼 본문 크기 한도(`parsers.text.maxLength`, 100KB)를 검증한다. 한도를 넘으면 폼 값을 읽지 못한 것처럼 처리한다.
 *
 * 라벨 만들기(`POST issue/labels`)로 확인한다. 값이 비면 항목별 오류 JSON으로 알려 주기 때문이다.
 */
@AutoConfigureMockMvc
@Transactional
class TextBodyLimitFilterTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository

    private fun fixture(): Pair<Project, MockHttpSession> {
        val salt = LegacyPasswordHasher.generateSalt()
        val user = users.save(User(loginId = "tb1", name = "tb1", email = "tb1@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        val project = projects.save(Project(owner = "tbo", name = "tbp", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(RoleType.MANAGER.id).get()))
        val session = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", "tb1").param("password", "1234")) }
        return project to session
    }

    @Test
    fun `한도 이내의 폼은 그대로 읽는다`() {
        val (project, session) = fixture()
        mockMvc.perform(
            post("/${project.owner}/${project.name}/issue/labels").session(session).contentType("application/x-www-form-urlencoded")
                .content("labelName=a&labelColor=%23fff&categoryName=" + "c".repeat(100))
        ).andExpect(status().isCreated)
    }

    @Test
    fun `한도를 정수의 범위보다 크게 정해도 길이를 알리지 않은 폼을 읽는다`() {
        val request = object : org.springframework.mock.web.MockHttpServletRequest("POST", "/") {
            override fun getContentLengthLong(): Long = -1
            override fun getContentLength(): Int = -1
        }.also { it.contentType = "application/x-www-form-urlencoded"; it.setContent("a=1".toByteArray()) }
        var value: String? = null
        dev.yona.web.TextBodyLimitFilter(dev.yona.config.YonaProperties(parsersTextMaxLength = 3_000_000_000))
            .doFilter(request, org.springframework.mock.web.MockHttpServletResponse()) { passed, _ -> value = passed.getParameter("a") }
        assertEquals("1", value)
    }

    @Test
    fun `한도를 넘는 폼은 값이 비어 있는 것처럼 처리한다`() {
        val (project, session) = fixture()
        mockMvc.perform(
            post("/${project.owner}/${project.name}/issue/labels").session(session).contentType("application/x-www-form-urlencoded")
                .content("labelName=a&labelColor=%23fff&categoryName=c&padding=" + "p".repeat(102_400))
        ).andExpect(status().isBadRequest).andExpect(jsonPath("$.labelName[0]").value("Name is a required field."))
    }

    @Test
    fun `쿼리 문자열의 값은 한도를 넘어도 읽는다`() {
        val (project, session) = fixture()
        mockMvc.perform(
            // 문자열로 주면 `%23`이 한 번 더 인코딩된다
            post(java.net.URI("/${project.owner}/${project.name}/issue/labels?labelName=a&labelColor=%23fff&categoryName=c")).session(session)
                .contentType("application/x-www-form-urlencoded").content("padding=" + "p".repeat(102_400))
        ).andExpect(status().isCreated)
    }

    @Test
    fun `한도를 넘은 폼의 질의도 다른 요청과 같은 규칙으로 읽는다`() {
        val (project, session) = fixture()
        fun send(query: String) = mockMvc.perform(
            post(java.net.URI("/${project.owner}/${project.name}/issue/labels?$query")).session(session).contentType("application/x-www-form-urlencoded").content("padding=" + "p".repeat(102_400))
        )
        send("readme&labelName=b&labelColor=%23fff&category%4Eame=c").andExpect(status().isCreated)
        // 틀린 퍼센트 열은 URI 객체로 만들 수 없어 질의 문자열만 바꿔 보낸다
        mockMvc.perform(
            post("/${project.owner}/${project.name}/issue/labels").session(session).contentType("application/x-www-form-urlencoded").content("padding=" + "p".repeat(102_400)).with { it.queryString = "labelName=%ZZ"; it }
        ).andExpect(status().isBadRequest)
    }

    /** 길이를 알리지 않은(`Transfer-Encoding: chunked`) 폼을 필터에 통과시키고 뒤에서 읽은 값을 돌려준다. */
    private fun throughFilter(query: String?, body: String): Map<String, List<String>> {
        val request = object : org.springframework.mock.web.MockHttpServletRequest("POST", "/a/b/posts") {
            override fun getContentLength() = -1
            override fun getContentLengthLong() = -1L
        }
        request.contentType = "application/x-www-form-urlencoded"; request.queryString = query; request.setContent(body.toByteArray())
        val chain = org.springframework.mock.web.MockFilterChain()
        TextBodyLimitFilter(dev.yona.config.YonaProperties()).doFilter(request, org.springframework.mock.web.MockHttpServletResponse(), chain)
        return (chain.request as jakarta.servlet.http.HttpServletRequest).parameterMap.mapValues { it.value.toList() }
    }

    @Test
    fun `길이를 알리지 않은 폼도 한도까지만 읽는다`() {
        assertEquals(mapOf("q" to listOf("1", "2"), "title" to listOf("제목 +")), throughFilter("q=1", "q=2&title=%EC%A0%9C%EB%AA%A9+%2B"))
        assertEquals(mapOf("q" to listOf("1")), throughFilter("q=1", "title=x&body=" + "b".repeat(102_400)))
    }

    @Test
    fun `인코딩하지 않은 이모지도 그대로 읽는다`() {
        assertEquals(mapOf("제목😀" to listOf("배포 😀 끝"), "body" to listOf("x")), throughFilter("제목😀=배포+😀%20끝", "body=x"))
        assertEquals(mapOf("title" to listOf("배포 😀🇰🇷 +")), throughFilter(null, "title=배포 😀🇰🇷+%2B"))
    }
}
