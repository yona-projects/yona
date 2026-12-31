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
    @Autowired private lateinit var markdownRenderer: dev.yona.markdown.MarkdownRenderer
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
    private fun linked(body: String): Pair<List<String>, String> = linkedHtml("<p>$body</p>")
    private fun linkedHtml(html: String): Pair<List<String>, String> = Jsoup.parse(renderer.render(html, place, null)).body().let { p -> p.select("a").map { java.net.URLDecoder.decode(it.attr("href"), Charsets.UTF_8) } to (p.selectFirst("p")?.ownText().orEmpty()) }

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
    fun `코드 안의 이름은 부르지 않고 링크도 걸지 않는다`() {
        /** 마크다운으로 쓴 글에서 부른 사람과 링크이다. */
        fun both(markdown: String) = called(markdown).toSet() to linkedHtml(markdownRenderer.render(markdown)).first.toSet()
        for (code in listOf("`@mrdesign`", "``@mrdesign ` ``", "```\n@mrdesign\n```", "~~~kotlin\n@mrdesign\nfun x() = 1\n~~~", "앞\n\n    @mrdesign", "- 항목\n\n  ```\n  @mrdesign\n  ```", "<code>@mrdesign</code>", "```\n@mrdesign 닫지 않은 코드"))
            assertEquals(emptySet<String?>() to emptySet(), both(code), code)
        for (code in listOf("`@mrdesign` @홍길동", "@홍길동\n\n```\n@mrdesign\n```"))  assertEquals(setOf(korean.loginId) to setOf("/홍길동"), both(code), code)
        for (text in listOf("닫지 않은 ` 표시 @mrdesign", "**@mrdesign**", "> @mrdesign", "- @mrdesign")) assertEquals(setOf(english.loginId) to setOf("/mrdesign"), both(text), text)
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

    @Test
    fun `밑줄로 강조한 이름도 알림과 링크가 같다 (I-85)`() {
        fun both(markdown: String) = called(markdown).toSet() to linkedHtml(markdownRenderer.render(markdown)).first.toSet()
        for ((body, name) in listOf("_@mrdesign_ 확인" to "mrdesign", "__@홍길동__" to "홍길동", "_확인 @홍길동_" to "홍길동", "_@mrdesign 확인_" to "mrdesign")) assertEquals(setOf<String?>(name) to setOf("/$name"), both(body), body)
        assertEquals(emptySet<String?>() to emptySet(), both("my_@mrdesign"))
    }

    @Test
    fun `인용과 목록 안에 들여 쓴 코드의 이름도 부르지 않는다 (I-126)`() {
        fun both(markdown: String) = called(markdown).toSet() to linkedHtml(markdownRenderer.render(markdown)).first.toSet()
        for (code in listOf(">     @mrdesign", "-     @mrdesign", "1.      @mrdesign", "> -     @mrdesign", "<pre><code>@mrdesign</code></pre>")) assertEquals(emptySet<String?>() to emptySet(), both(code), code)
        for (text in listOf("> @mrdesign", "- @mrdesign", "1. @mrdesign")) assertEquals(setOf(english.loginId) to setOf("/mrdesign"), both(text), text)
    }

    @Test
    fun `목록과 표의 칸마다, 강조나 코드 바로 뒤에 붙여 부른 이름도 알림과 링크가 같다 (I-161, I-165)`() {
        fun both(markdown: String) = called(markdown).toSet() to linkedHtml(markdownRenderer.render(markdown)).first.toSet()
        val two = setOf<String?>("홍길동", "mrdesign") to setOf("/홍길동", "/mrdesign"); val one = setOf<String?>("mrdesign") to setOf("/mrdesign")
        for (text in listOf("- @홍길동\n- @mrdesign", "1. @홍길동\n2. 둘째 @mrdesign", "| 이름 | 담당 |\n|---|---|\n| @홍길동 | @mrdesign |", "@홍길동\n@mrdesign", "@홍길동  \n@mrdesign", "@홍길동\n\n@mrdesign")) assertEquals(two, both(text), text)
        for (text in listOf("- 첫째\n- @mrdesign", "| 검토 | @mrdesign |\n|---|---|\n| 가 | 나 |", "**리뷰어**@mrdesign", "확인`git pull`@mrdesign", "<b>가</b>@mrdesign")) assertEquals(one, both(text), text)
    }

    @Test
    fun `코드나 링크 안에 다른 요소가 있어도 그 안의 이름은 부르지 않고 링크도 되지 않는다 (I-203, I-207)`() {
        fun both(markdown: String) = called(markdown).toSet() to linkedHtml(markdownRenderer.render(markdown)).first.filterNot { it.startsWith("https:") }.toSet()
        for (text in listOf("<code><b>@mrdesign</b></code>", "[**@mrdesign**](https://example.com)", "[@mrdesign](https://github.com/mrdesign)", "<a href=\"https://example.com\"><i>@mrdesign</i></a>")) assertEquals(emptySet<String?>() to emptySet(), both(text), text)
        assertEquals(setOf(english.loginId) to setOf("/mrdesign"), both("[링크](https://example.com) **@mrdesign**"))
    }

    @Test
    fun `이름 바로 뒤에 이슈 번호나 커밋이 오면 참조이므로 부르지 않는다 (I-275)`() {
        for (body in listOf("@회사/창고#12 참고", "@회사/창고@abcdef1 참고", "@mrdesign#3", "(@mracme/web#1)")) assertEquals(Pair(emptyList<String?>(), emptyList<String>()), called(body) to linked(body).first, body)
        for (body in listOf("@mrdesign #3", "@mrdesign# 제목", "@mrdesign#제목", "@mrdesign@홍길동")) assertEquals(true, english.loginId in called(body) && "/mrdesign" in linked(body).first, body)
    }

    @Test
    fun `빗금으로 이어 부른 사람을 모두 부른다 (I-287)`() {
        assertEquals(listOf(english.loginId, korean.loginId, inside.loginId), called("@mrdesign/@홍길동/@mrinside 확인")); assertEquals(listOf("/mrdesign", "/홍길동", "/mrinside"), linked("@mrdesign/@홍길동/@mrinside 확인").first)
        for (body in listOf("@mracme/디자인에게", "me@mrdesign.com/")) assertEquals(Pair(emptyList<String?>(), emptyList<String>()), called(body) to linked(body).first, body)
    }
}
