package dev.yona.domain.user

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.sso.SsoAccountService
import dev.yona.domain.sso.SsoIdentity
import dev.yona.domain.sso.SsoPolicy
import dev.yona.domain.sso.SsoProtocol
import dev.yona.domain.sso.SsoSignInResult
import dev.yona.security.YonaAuthentication
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 이름을 저장하는 모든 경로가 태그만 정화하고 나머지 글자는 적은 그대로 저장하는지, 그런 이름을 화면이 안전하게 보이는지 검증한다. */
@AutoConfigureMockMvc
@Transactional
class UserNameStorageTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository
    @Autowired private lateinit var sso: SsoAccountService
    @Autowired private lateinit var signup: SignupService
    @Autowired private lateinit var apiTokens: dev.yona.domain.apitoken.ApiTokenService
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var issues: IssueRepository

    private val plain = "O'Brien & \"Co\" = @kim"
    private var n = 0

    private fun user(name: String) = users.save(User(loginId = "uns${++n}", name = name, email = "uns$n@example.com", state = UserState.ACTIVE, createdDate = Date()))

    private fun session(user: User) = MockHttpSession().also { it.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, SecurityContextImpl(YonaAuthentication.of(user))) }

    private fun stored(loginId: String) = users.findByLoginId(loginId)!!.name

    /** 가입, SSO, 프로필, REST로 [name]을 저장한 결과이다. */
    private fun storedByEveryPath(name: String): Map<String, String?> {
        val k = ++n
        signup.create(SignupForm("unss$k", name, "unss$k@example.com", "abcd1234!"))
        val policy = SsoPolicy(nameSync = true)
        fun identity(value: String) = SsoIdentity(SsoProtocol.OIDC, "https://idp.example", "uns-$k", "unso$k@example.com", true, value, "unso$k")
        val created = (sso.signIn(identity(name), policy) as SsoSignInResult.Success).user
        val ssoCreated = created.name
        sso.signIn(identity("다른 이름"), policy); sso.signIn(identity(name), policy)
        val me = user("이전")
        mockMvc.perform(post("/user/edit").session(session(me)).param("name", name).param("email", me.email!!)).andExpect(status().isSeeOther)
        val admin = user("관리자").also { siteAdmins.save(SiteAdmin(admin = it)) }
        val token = (apiTokens.create(admin, "t", setOf("site_admin"), null, siteManager = true) as dev.yona.domain.apitoken.TokenCreation.Created).value
        val body = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(mapOf("users" to listOf(mapOf("loginId" to "unsr$k", "name" to name, "email" to "unsr$k@example.com", "password" to "abcd1234!"))))
        mockMvc.perform(post("/-_-api/v1/users").header("Authorization", "Bearer $token").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().is2xxSuccessful)
        return mapOf("가입" to stored("unss$k"), "SSO 가입" to ssoCreated, "SSO 이름 맞추기" to stored(created.loginId!!), "프로필" to stored(me.loginId!!), "REST" to stored("unsr$k"))
    }

    @Test
    fun `태그가 없는 이름은 적은 그대로 저장하고 태그는 어느 경로에서도 없앤다`() {
        for ((path, value) in storedByEveryPath(plain)) assertEquals(plain, value, path)
        for ((path, value) in storedByEveryPath("<img src=x onerror=alert(1)>Kim's")) assertFalse(value.orEmpty().contains("<") || value.orEmpty().contains("onerror"), "$path: $value")
    }

    @Test
    fun `프로필 화면의 입력란은 저장된 이름을 그대로 보인다`() {
        val me = user(plain)
        val doc = Jsoup.parse(mockMvc.perform(get("/user/editform").session(session(me))).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals(plain, doc.selectFirst("input[name=name]")!!.attr("value"))
    }

    @Test
    fun `따옴표와 문자 참조가 든 이름이 화면의 속성이나 요소를 만들지 않는다`() {
        val names = listOf("a' onmouseover='alert(1)' x='", "b\" onmouseover=\"alert(1)\" x=\"", "&lt;img src=x onerror=alert(1)&gt;", "\\'); alert(1); ('")
        for (name in names) {
            val author = user(name)
            val project = projects.save(Project(owner = author.loginId, name = "p", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date()))
            menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
            issues.save(Issue(project = project, number = 1, title = "제목", body = "@${author.loginId} 안녕", state = State.OPEN, authorId = author.id, authorLoginId = author.loginId, authorName = author.name, createdDate = Date(), updatedDate = Date()))
            val session = session(author)
            for (path in listOf("/${author.loginId}", "/${author.loginId}/p/issues", "/${author.loginId}/p/issue/1", "/${author.loginId}/p/issueform", "/search?searchType=user&keyword=${author.loginId}", "/user/editform")) {
                val html = mockMvc.perform(get(path).session(session)).andExpect(status().isOk).andReturn().response.contentAsString
                val doc = Jsoup.parse(html)
                assertEquals(0, doc.select("[onmouseover], [onerror]").size, "$path: $name")
                // 팝오버처럼 속성에 든 HTML도 한 번 더 해석해 본다
                doc.select("[data-bs-html]").flatMap { listOf(it.attr("title"), it.attr("data-bs-title"), it.attr("data-bs-content")) }.forEach { assertEquals(0, Jsoup.parse(it).select("[onmouseover], [onerror]").size, "$path: $it") }
                doc.select("script").forEach { assertFalse("'); alert(1); ('" in it.data().replace("\\'", ""), "$path: ${it.data()}") }
            }
        }
        assertTrue(names.isNotEmpty())
    }
}
