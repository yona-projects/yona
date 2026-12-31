package dev.yona.markdown

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.GitTestSupport
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.annotation.Transactional
import java.io.File
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 렌더링한 HTML 안의 `#이슈`, 커밋 SHA, `@사용자` 참조를 링크로 바꾸는 동작을 검증한다.
 *
 * 원본: `app/utils/AutoLinkRenderer.java`.
 */
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-autolink"])
class AutoLinkRendererTest : AbstractIntegrationTest() {

    @Autowired private lateinit var renderer: AutoLinkRenderer
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var hgRepositories: dev.yona.repository.hg.HgRepositories

    @Autowired private lateinit var projectUsers: dev.yona.domain.project.ProjectUserRepository
    @Autowired private lateinit var roles: dev.yona.domain.user.RoleRepository

    private var sequence = 0

    @BeforeEach
    fun useEnglish() {
        LocaleContextHolder.setLocale(Locale.ENGLISH)
    }

    @AfterEach
    fun cleanRepositories() {
        File("build/tmp/it-autolink").deleteRecursively()
        LocaleContextHolder.resetLocaleContext()
        org.springframework.security.core.context.SecurityContextHolder.clearContext()
    }

    private fun project(owner: String = "al${++sequence}", name: String = "pj$sequence", code: Boolean = true, vcs: String = "GIT"): Project {
        val project = projects.save(Project(owner = owner, name = name, vcs = vcs, projectScope = ProjectScope.PUBLIC))
        menuSettings.save(ProjectMenuSetting(project = project, code = code, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        if (vcs == "GIT" || vcs == "Mercurial") repositories.createRepository(project)
        return project
    }

    private fun issue(project: Project, number: Long, title: String = "버그 수정", state: State = State.OPEN) =
        issues.save(Issue(project = project, number = number, title = title, state = state))

    private fun user(loginId: String, name: String = loginId, english: String? = null) =
        users.save(User(loginId = loginId, name = name, englishName = english, email = "$loginId@example.com", state = UserState.ACTIVE, lang = "ko-KR"))

    private fun render(body: String, project: Project, lang: String? = null) = renderer.render(body, project, lang)

    // --- 이슈 ---

    @Test
    fun `샵 번호를 이슈 링크로 바꾼다`() {
        val project = project()
        issue(project, 3)
        assertEquals(
            "<p><a href=\"/${project.owner}/${project.name}/issue/3\" class=\"issueLink\">#3.버그 수정<span class=\"issue-state open\">Open</span></a></p>",
            render("<p>#3</p>", project).replace("'", "\"")
        )
    }

    @Test
    fun `제목에 달러와 역슬래시가 있어도 오류 없이 그대로 보인다 (v1_6은 appendReplacement 예외, 오류는 v2가 처리)`() {
        val project = project()
        issue(project, 5, title = "Cost \$5 and C:\\dir")
        val rendered = render("<p>#5</p>", project)
        assertTrue(rendered.contains("Cost \$5 and C:\\dir"), rendered)
    }

    @Test
    fun `이슈 제목의 HTML은 이스케이프해 태그로 해석되지 않는다 (보안 점검 H-2)`() {
        val project = project()
        issue(project, 6, title = "<img src=x onerror=alert(1)>제목")
        val rendered = render("<p>#6</p>", project)
        assertFalse(rendered.contains("<img"), rendered)
        assertTrue(rendered.contains("&lt;img src=x onerror=alert(1)&gt;제목"), rendered)
    }

    @Test
    fun `Long 범위를 넘는 이슈 번호는 오류 없이 그대로 둔다 (R-15-4)`() {
        val p = project()
        val body = "참조 #99999999999999999999999 입니다"
        assertTrue(render(body, p).contains("#99999999999999999999999"))
    }

    @Test
    fun `읽을 수 없는 프로젝트의 이슈 번호는 제목 없이 글자 그대로 둔다 (C091)`() {
        val p = project()
        p.projectScope = ProjectScope.PRIVATE; projects.save(p)
        issue(p, 7, "비공개 제목")
        // 비로그인은 비공개 프로젝트를 읽을 수 없다. v1.6은 읽기 권한을 보지 않고 제목과 상태를 링크로 그렸다
        val html = render("참조 #7", p)
        assertTrue(!html.contains("비공개 제목"), html)
        assertTrue(html.contains("#7"), html)
    }

    @Test
    fun `없는 이슈 번호는 그대로 둔다`() {
        val project = project()
        assertEquals("<p>#99</p>", render("<p>#99</p>", project))
    }

    @Test
    fun `닫힌 이슈는 닫힘 상태를 보여 준다`() {
        val project = project()
        issue(project, 1, state = State.CLOSED)
        assertTrue(render("<p>#1</p>", project).contains("<span class='issue-state closed'>Closed</span>") ||
            render("<p>#1</p>", project).contains("<span class=\"issue-state closed\">Closed</span>"))
    }

    @Test
    fun `다른 프로젝트의 이슈는 소유자 이름 샵 번호로 참조하고 접두어는 한 번만 붙는다 (R-15-1)`() {
        val project = project()
        val other = project("bob${++sequence}", "tools")
        issue(other, 2, "다른 곳")
        val html = render("<p>${other.owner}/tools#2</p>", project)
        // v1.6은 링크 문구에 접두어를 두 번 붙였다(R-15-1, C088)
        assertTrue(html.contains(">${other.owner}/tools#2.다른 곳<"), html)
        assertFalse(html.contains("다른 곳${other.owner}/tools#2"), html)
        assertTrue(html.contains("href=\"/${other.owner}/tools/issue/2\"") || html.contains("href='/${other.owner}/tools/issue/2'"), html)
    }

    @Test
    fun `소유자와 같은 이름의 프로젝트는 이름을 생략할 수 있다`() {
        val project = project()
        val same = project(owner = "carol${++sequence}", name = project.name!!)
        issue(same, 5)
        assertTrue(render("<p>${same.owner}#5</p>", project).contains("/issue/5"))
    }

    @Test
    fun `코드와 링크 안의 참조는 바꾸지 않는다`() {
        val project = project()
        issue(project, 1)
        assertEquals("<p><code>#1</code></p>", render("<p><code>#1</code></p>", project))
        assertEquals("<p><a href=\"/x\">#1</a></p>", render("<p><a href=\"/x\">#1</a></p>", project))
    }

    @Test
    fun `단어 문자에 붙어 있는 참조는 바꾸지 않는다`() {
        val project = project()
        issue(project, 1)
        assertEquals("<p>abc#1 #1x</p>", render("<p>abc#1 #1x</p>", project))
    }

    // --- 커밋 ---

    @Test
    fun `커밋 SHA를 짧은 SHA 링크로 바꾼다`() {
        val project = project()
        GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "a".toByteArray()))
        val full = repositories.openGitRepository(project).use { it.resolve("HEAD").name }
        val html = render("<p>${full.substring(0, 10)}</p>", project)
        assertTrue(html.contains(">${full.substring(0, 7)}</a>"), html)
        assertTrue(html.contains("/${project.owner}/${project.name}/commit/$full"), html)
    }

    @Test
    fun `골뱅이를 붙인 SHA도 링크로 바꾼다`() {
        val project = project()
        GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "a".toByteArray()))
        val full = repositories.openGitRepository(project).use { it.resolve("HEAD").name }
        assertTrue(render("<p>@${full.substring(0, 8)}</p>", project).contains(">${full.substring(0, 7)}</a>"))
    }

    @Test
    fun `없는 SHA는 그대로 두고 코드 메뉴가 꺼져 있으면 바꾸지 않는다`() {
        val project = project()
        assertEquals("<p>abcdef1234</p>", render("<p>abcdef1234</p>", project))
        val noCode = project(code = false)
        GitTestSupport.commitFiles(repositories, noCode, mapOf("a.txt" to "a".toByteArray()))
        val full = repositories.openGitRepository(noCode).use { it.resolve("HEAD").name }
        assertEquals("<p>${full.substring(0, 9)}</p>", render("<p>${full.substring(0, 9)}</p>", noCode))
        // 옮겨 온 자료처럼 값이 없어도 화면의 메뉴와 같이 꺼진 것이다
        menuSettings.save(menuSettings.findFirstByProjectId(noCode.id!!)!!.also { it.code = null })
        assertEquals("<p>${full.substring(0, 9)}</p>", render("<p>${full.substring(0, 9)}</p>", noCode))
    }

    @Test
    fun `Mercurial 커밋 번호도 12자 링크로 바꾸고 없는 번호와 북마크 이름은 건드리지 않는다`() {
        org.junit.jupiter.api.Assumptions.assumeTrue(dev.yona.support.HgTestSupport.available, "hg가 설치되어 있어야 한다")
        val project = project(vcs = "Mercurial")
        val dir = hgRepositories.directoryOf(project.owner!!, project.name!!)
        dev.yona.support.HgTestSupport.commit(dir, "첫 커밋", mapOf("a.txt" to "a\n"))
        dev.yona.support.HgTestSupport.hg(dir, "bookmark", "deadbeef")
        val full = dev.yona.support.HgTestSupport.hg(dir, "log", "-r", ".", "--template", "{node}")
        val html = render("<p>${full.substring(0, 10)} @${full.substring(0, 8)}</p>", project)
        assertTrue(html.contains(">${full.substring(0, 12)}</a>"), html)
        assertTrue(html.contains("/${project.owner}/${project.name}/commit/$full"), html)
        assertEquals("<p>abcdef123456</p>", render("<p>abcdef123456</p>", project))
        // 16진수로 읽히는 북마크 이름이라도 커밋 번호가 아니면 링크하지 않는다(접두어가 맞지 않는다)
        val bookmarkLike = render("<p>deadbeef</p>", project)
        assertTrue(!bookmarkLike.contains("/commit/"), bookmarkLike)
    }

    // --- 사용자, 조직, 프로젝트 ---

    @Test
    fun `대소문자를 다르게 적은 사용자도 알림이 가므로 링크로 바꾼다 (I-508)`() {
        user("casey", "케이시"); val html = render("<p>@Casey</p>", project())
        assertEquals("/casey", org.jsoup.Jsoup.parse(html).selectFirst("a.user-link")?.attr("href"), html)
    }

    @Test
    fun `골뱅이 사용자를 사용자 링크로 바꾼다`() {
        val project = project()
        user("dave", "데이브 (개발팀)")
        val html = render("<p>@dave</p>", project)
        assertTrue(html.contains("href='/dave'") || html.contains("href=\"/dave\""), html)
        assertTrue(html.contains("no-text-decoration user-link"), html)
        assertTrue(html.contains(">@데이브</span>"), html)
        assertTrue(html.contains("data-bs-toggle=\"popover\"") || html.contains("data-bs-toggle='popover'"), html)
    }

    @Test
    fun `부서 구분 문자가 없는 이름은 앞뒤 공백을 다듬지 않는다 (v1_6 getPureNameOnly는 자를 때만 trim)`() {
        val project = project()
        user("gwen", " 그웬 ")
        user("hank", "행크 (개발팀)")
        assertTrue(render("<p>@gwen</p>", project).contains(">@ 그웬 </span>"), render("<p>@gwen</p>", project))
        assertTrue(render("<p>@hank</p>", project).contains(">@행크</span>"), render("<p>@hank</p>", project))
    }

    @Test
    fun `영어 사용자에게는 영문 이름을 보여 준다`() {
        val project = project()
        user("erin", "에린", "Erin")
        assertTrue(render("<p>@erin</p>", project, "en-US").contains(">@Erin</span>"))
        assertTrue(render("<p>@erin</p>", project, "ko-KR").contains(">@에린</span>"))
    }

    @Test
    fun `조직 이름은 조직 링크로 바꾼다`() {
        val project = project()
        organizations.save(Organization(name = "yonaorg"))
        val html = render("<p>@yonaorg</p>", project)
        assertTrue(html.contains("/organizations/yonaorg"), html)
        assertTrue(html.contains("<span class=\"org-link\">@yonaorg</span>") || html.contains("<span class='org-link'>@yonaorg</span>"), html)
    }

    @Test
    fun `없는 사용자는 그대로 두고 이메일 주소는 건드리지 않는다`() {
        val project = project()
        assertEquals("<p>@nobody1234 a@b.com</p>", render("<p>@nobody1234 a@b.com</p>", project))
    }

    @Test
    fun `골뱅이 소유자 슬래시 프로젝트는 프로젝트 링크로 바꾼다`() {
        val project = project()
        val other = project("frank${++sequence}", "lib")
        val html = render("<p>@${other.owner}/lib</p>", project)
        assertTrue(html.contains("/${other.owner}/lib"), html)
        assertTrue(html.contains("project-link"), html)
        assertTrue(html.contains("@${other.owner}/lib</span>"), html)
    }

    @Test
    fun `이슈 상태 문구는 현재 언어를 따른다`() {
        val project = project()
        issue(project, 7, state = State.CLOSED)
        LocaleContextHolder.setLocale(Locale.KOREAN)
        assertTrue(render("<p>#7</p>", project).contains("issue-state closed"))
    }

    /**
     * 한도는 느린 CI에서도 선형이면 넉넉히 끝나고 제곱이면 끝나지 못하는 값이다(고치기 전 정규식은 개발 컴퓨터에서 46초 걸렸다).
     * 뒤의 두 입력은 참조가 하나 들어 있어 검색을 건너뛰지 못하는 경우이다.
     */
    @Test
    fun `경로 문자만 길게 이어진 입력도 제곱 시간이 걸리지 않는다 (보안 점검 M-16, v1_6도 같은 정규식이었다)`() {
        val project = project()
        val path = "a/".repeat(50_000)
        for (body in listOf("a".repeat(100_000), "a".repeat(100_000) + "#", "g".repeat(100_000), "1".repeat(100_000) + "!", path, "@".repeat(100_000), "$path #1", "$path !abcdef0")) {
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(10), { render(body, project) }, "${body.take(8)}...${body.takeLast(8)} ${body.length}자")
        }
    }

    @Test
    fun `참조에 꼭 필요한 부분이 없으면 경로 검색을 건너뛰어 빨리 끝난다`() {
        val html = "a/".repeat(50_000)
        val project = project()
        render("워밍업", project)
        val millis = kotlin.system.measureTimeMillis { assertEquals(html, render(html, project)) }
        assertTrue(millis < 1_000, "${millis}ms 걸렸다")
    }

    @Test
    fun `사용자 이름의 HTML은 링크 문구와 소개 팝오버에서 태그로 해석되지 않는다`() {
        val p = project()
        user("xssuser", name = "<img src=x onerror=alert(1)>' onmouseover='alert(2)", english = "<svg onload=alert(3)>")
        for (lang in listOf(null, "ko-KR", "en-US")) {
            val span = org.jsoup.Jsoup.parse(render("<p>@xssuser</p>", p, lang)).selectFirst("a.user-link > span")!!
            assertEquals(0, span.children().size, span.outerHtml())
            val popover = org.jsoup.Jsoup.parse(span.attr("data-bs-content"))
            assertEquals(0, popover.select("[onerror], [onmouseover], [onload], svg").size, span.attr("data-bs-content"))
            assertTrue(popover.text().contains("<img src=x onerror=alert(1)>"), popover.text())
        }
    }

    @Test
    fun `이미 엔티티로 저장된 이름은 한 번만 이스케이프한다`() {
        val p = project()
        user("ampuser", name = "R&amp;D 팀")
        val span = org.jsoup.Jsoup.parse(render("<p>@ampuser</p>", p)).selectFirst("a.user-link > span")!!
        assertEquals("@R&D 팀", span.text())
    }

    @Test
    fun `프로젝트와 조직의 이름도 이스케이프한다`() {
        val owner = "al${++sequence}"
        project(owner = owner, name = "it's")
        organizations.save(Organization(name = "o'org"))
        val p = project()
        issue(p, 1); issue(projects.findAll().single { it.name == "it's" }, 7)
        for (body in listOf("<p>@$owner/it's</p>", "<p>$owner/it's#7</p>", "<p>@o'org</p>")) {
            val doc = org.jsoup.Jsoup.parse(render(body, p))
            doc.select("a").forEach { a -> assertEquals(setOf("href", "class"), a.attributes().map { it.key }.toSet(), a.outerHtml()) }
        }
    }

    @Test
    fun `읽을 수 없는 프로젝트와 그 커밋의 참조는 글자 그대로 두어 있는지도 알리지 않는다`() {
        val project = project(); val hidden = project()
        GitTestSupport.commitFiles(repositories, hidden, mapOf("a.txt" to "x".toByteArray()))
        val sha = repositories.openGitRepository(hidden).use { it.resolve("HEAD").name }
        hidden.projectScope = ProjectScope.PRIVATE; projects.save(hidden)
        for (text in listOf("@${hidden.owner}/${hidden.name}", "${hidden.owner}/${hidden.name}@$sha")) assertEquals("<p>$text</p>", render("<p>$text</p>", project))
    }

    @Test
    fun `코드를 구성원에게만 연 프로젝트의 커밋은 구성원에게만 링크로 바꾸고 메일에서는 바꾸지 않는다`() {
        val project = project(); val other = project()
        GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "x".toByteArray()))
        val sha = repositories.openGitRepository(project).use { it.resolve("HEAD").name }
        project.isCodeAccessibleMemberOnly = true; projects.save(project)
        val outsider = user("coutsider"); val member = user("cmember")
        projectUsers.save(dev.yona.domain.project.ProjectUser(user = member, project = project, role = roles.findById(dev.yona.domain.enumeration.RoleType.MEMBER.id).get()))
        val short = sha.substring(0, 7); val path = "${project.owner}/${project.name}@$short"
        fun check(expected: Boolean, viewer: User?) {
            signIn(viewer)
            assertEquals(expected, "/commit/$sha" in render("<p>$short</p>", project), "${viewer?.loginId}: 같은 프로젝트")
            assertEquals(expected, "/commit/$sha" in render("<p>$path</p>", other), "${viewer?.loginId}: 다른 프로젝트")
        }
        check(false, null); check(false, outsider); check(true, member)
        signIn(null)
        assertFalse("/commit/$sha" in renderer.render("<p>$short</p>", project, null, forMail = true), "메일은 받는 사람이 구성원인지 알 수 없다")
    }

    private fun signIn(user: User?) {
        // 현재 사용자는 요청 하나 동안 기억되므로 다른 요청이 되게 한다
        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes()
        if (user == null) org.springframework.security.core.context.SecurityContextHolder.clearContext()
        else org.springframework.security.core.context.SecurityContextHolder.setContext(org.springframework.security.core.context.SecurityContextImpl(dev.yona.security.YonaAuthentication.of(user)))
    }
}
