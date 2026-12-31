package dev.yona.domain.notification

import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.markdown.AutoLinkRenderer
import dev.yona.security.YonaAuthentication
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import org.jsoup.Jsoup
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.context.request.RequestContextHolder
import java.util.Date
import kotlin.test.assertEquals

/** 알림과 링크가 같은 본문에서 같은 이름을 읽는지 견준다(로드맵 I-09, I-72, `architecture/team-stage-5.md` 2절). */
@Transactional
class MentionReadingTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: MentionService
    @Autowired private lateinit var renderer: AutoLinkRenderer
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository

    private lateinit var place: Project
    private lateinit var english: User
    private lateinit var korean: User
    private lateinit var inside: User

    @BeforeEach
    fun prepare() {
        fun named(login: String) = given.user().also { it.loginId = login; it.name = login; users.save(it) }
        english = named("mrdesign"); korean = named("홍길동"); inside = named("mrinside")
        val organization = organizations.save(Organization(name = "회사", created = Date())); val latin = organizations.save(Organization(name = "mracme", created = Date()))
        for (org in listOf(organization, latin)) { given.belong(inside, org); given.put(given.team(org, "디자인"), inside); given.put(given.team(org, "web"), inside) }
        given.join(inside, given.project(organization, "창고", ProjectScope.PUBLIC))
        place = given.project(owner = "mrplace", scope = ProjectScope.PUBLIC); menuSettings.save(ProjectMenuSetting(project = place, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        RequestContextHolder.resetRequestAttributes(); SecurityContextHolder.setContext(SecurityContextImpl(YonaAuthentication.of(inside)))
    }

    @AfterEach
    fun signOut() = SecurityContextHolder.clearContext()

    private fun called(body: String) = service.mentionedUsers(body).map { it.loginId }

    /** 링크가 가리키는 주소와 링크 뒤에 남은 글자이다. */
    private fun linked(body: String): Pair<List<String>, String> = Jsoup.parse(renderer.render("<p>$body</p>", place, null)).selectFirst("p")!!.let { p -> p.select("a").map { java.net.URLDecoder.decode(it.attr("href"), Charsets.UTF_8) } to p.ownText() }

    @Test
    fun `한글과 영문 이름을 알림과 링크가 똑같이 읽는다`() {
        for ((body, user, path) in listOf(
            Triple("@mrdesign 확인", english, "/mrdesign"), Triple("@mrdesign, 확인", english, "/mrdesign"), Triple("(@mrdesign)", english, "/mrdesign"), Triple("@mrdesign.", english, "/mrdesign"),
            Triple("@mrdesign님", english, "/mrdesign"), Triple("@홍길동 확인", korean, "/홍길동"), Triple("@홍길동, 확인", korean, "/홍길동"), Triple("(@홍길동)", korean, "/홍길동"), Triple("@홍길동.", korean, "/홍길동"),
            Triple("@회사 모두", inside, "/organizations/회사"), Triple("@회사/창고 확인", inside, "/회사/창고"),
            Triple("@회사/디자인 확인", inside, "/organizations/회사/teams/디자인"), Triple("@MRACME/WEB에게", inside, "/organizations/mracme/teams/web"), Triple("@mracme/디자인.", inside, "/organizations/mracme/teams/디자인")
        )) {
            assertEquals(listOf(user.loginId), called(body), "알림: $body"); assertEquals(listOf(path), linked(body).first, "링크: $body")
        }
        for (body in listOf("@홍길동에게", "@회사/디자인에게", "me@mrdesign.com", "담당@mrdesign", "@없는이름")) assertEquals(Pair(emptyList<String?>(), emptyList<String>()), called(body) to linked(body).first, body)
    }

    @Test
    fun `링크는 이름만 감싸고 뒤에 붙은 글자는 그대로 둔다`() {
        assertEquals(listOf("님 확인", ".", ") 끝"), listOf("@mrdesign님 확인", "@홍길동.", "(@mrdesign) 끝").map { linked(it).second.removePrefix("(").trim() })
    }

    @Test
    fun `뒤에 붙은 글자까지 이름인 사람이 있으면 그 사람이다`() {
        val longer = given.user().also { it.loginId = "mrdesign님"; it.name = "긴 이름"; users.save(it) }
        assertEquals(listOf(longer.loginId), called("@mrdesign님")); assertEquals(listOf("/mrdesign님"), linked("@mrdesign님").first)
    }
}
