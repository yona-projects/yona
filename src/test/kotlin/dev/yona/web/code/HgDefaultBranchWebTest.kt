package dev.yona.web.code

import kotlin.test.assertNull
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
import dev.yona.repository.RepositoryService
import dev.yona.repository.hg.HgRepositories
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.HgTestSupport
import org.jsoup.Jsoup
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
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
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Mercurial 프로젝트의 기본 브랜치는 `default`로 고정이고 바꾸는 화면과 요청이 없음을 확인한다(선생님 지시 2026-12-12).
 */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-hg-default-branch"])
class HgDefaultBranchWebTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var hgRepositories: HgRepositories
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository

    private var sequence = 0
    private lateinit var project: Project
    private lateinit var dir: File
    private lateinit var manager: MockHttpSession

    @AfterEach
    fun clean() { File("build/tmp/it-hg-default-branch").deleteRecursively() }

    @BeforeEach
    fun setUp() {
        assumeTrue(HgTestSupport.available, "hg가 설치되어 있어야 한다")
        val n = ++sequence
        project = projects.save(Project(owner = "hdo$n", name = "hdp$n", vcs = "Mercurial", projectScope = ProjectScope.PUBLIC))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(project)
        dir = hgRepositories.directoryOf(project.owner!!, project.name!!)
        HgTestSupport.commit(dir, "첫 커밋", mapOf("README.md" to "# 안녕\n"), "2026-11-01 10:00 +0900", "Alice <alice@example.com>")
        HgTestSupport.bookmark(dir, "main")
        HgTestSupport.bookmark(dir, "release")
        val user = newUser("hdm$n")
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(RoleType.MANAGER.id).get()))
        manager = login(user)
    }

    private fun newUser(loginId: String): User {
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = loginId, name = loginId, email = "$loginId@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    private fun base() = "/${project.owner}/${project.name}"

    private fun page(path: String) = Jsoup.parse(
        mockMvc.perform(get(java.net.URI.create(base() + path)).session(manager)).andExpect(status().isOk).andReturn().response.contentAsString
    )

    @Test
    fun `브랜치 화면은 default를 기본으로 보이고 기본 변경과 default 삭제 단추가 없다`() {
        val html = page("/branches")

        assertTrue(html.select("tr.head").text().startsWith("default"), html.select("tr.head").text())
        assertTrue(html.select("button[data-request-uri$=/setAsDefault]").isEmpty())
        assertTrue(html.select("a[data-request-method=delete], a[href$=/code/default/]").none { "/code/default/" in it.attr("data-request-uri") + it.attr("href") })
        assertTrue(html.text().contains("release"))
    }

    @Test
    fun `기본 브랜치를 바꾸는 요청은 400이다`() {
        mockMvc.perform(post("${base()}/code/release/setAsDefault").session(manager)).andExpect(status().isBadRequest)
        assertEquals("refs/heads/default", hgRepositories.defaultBranch(project.owner!!, project.name!!))
    }

    @Test
    fun `설정 화면에 기본 브랜치 항목이 없다`() {
        assertTrue(page("/settingform").select("select[name=defaultBranch]").isEmpty())
    }

    @Test
    fun `topic 브랜치는 목록에 보이고 삭제 단추가 없으며 편집 링크가 없다`() {
        HgTestSupport.commitTopic(dir, "feature", "topic 작업", mapOf("t.txt" to "1\n"))

        val row = page("/branches").select("tr").single { "topic/default/feature" in it.text() }
        assertTrue(row.select("a[data-request-method=delete]").isEmpty(), row.html())
        val view = page("/code/topic%2Fdefault%2Ffeature/t.txt")
        assertTrue(view.select("a[href*=postform]").isEmpty(), view.select("a[href*=postform]").outerHtml())
    }

    @Test
    fun `풀 리퀘스트 화면에서 topic은 보내는 브랜치와 받는 브랜치로 고를 수 있다`() {
        HgTestSupport.commitTopic(dir, "feature", "topic 작업", mapOf("t.txt" to "1\n"))

        val form = page("/newPullRequestForm")
        assertTrue(form.select("select[name=fromBranch] option").any { it.attr("value") == "refs/heads/topic/default/feature" }, form.select("select").outerHtml())
        assertTrue(form.select("select[name=toBranch] option").any { it.attr("value") == "refs/heads/topic/default/feature" }, form.select("select[name=toBranch]").outerHtml())
    }

    @Autowired private lateinit var markdown: dev.yona.markdown.ProjectMarkdownRenderer

    private val evolution = arrayOf("--config", "experimental.evolution=all")

    private fun node(rev: String) = HgTestSupport.hg(dir, *evolution, "log", "--hidden", "-r", rev, "--template", "{node}")

    /** 활성 이름표를 끈다. 켜 두면 이름표가 새 커밋을 따라가 그 커밋이 가려지지 않는다. */
    private fun deactivateBookmark() { HgTestSupport.hg(dir, "bookmark", "--inactive") }

    /** topic 커밋 하나를 만들고 amend해 (옛 노드, 새 노드)를 돌려준다. */
    private fun amended(): Pair<String, String> {
        deactivateBookmark()
        val old = HgTestSupport.commitTopic(dir, "feature", "처음 커밋", mapOf("t.txt" to "1\n"))
        File(dir, "t.txt").writeText("2\n")
        HgTestSupport.hg(dir, *evolution, *HgTestSupport.topicArgs("feature"), "commit", "--amend", "-m", "고친 커밋")
        return old to node("tip")
    }

    private fun fetch(path: String) = mockMvc.perform(get("${base()}/$path").session(manager)).andReturn().response

    @Test
    fun `amend한 옛 커밋 화면은 다시 쓴 커밋 안내와 새 커밋 링크를 보인다`() {
        val (old, new) = amended()

        val response = fetch("commit/$old")

        assertEquals(200, response.status)
        val document = Jsoup.parse(response.contentAsString)
        assertEquals("@$old", document.selectFirst(".commitId")!!.text())
        val links = document.select(".rewritten-commit a").map { it.attr("href") }
        assertEquals(listOf("${base()}/commit/$new"), links)
        assertTrue("t.txt" in response.contentAsString)
        assertNull(Jsoup.parse(fetch("commit/$new").contentAsString).selectFirst(".rewritten-commit"))
    }

    @Test
    fun `amend한 옛 커밋의 파일을 보고 새 커밋과 비교한다`() {
        val (old, new) = amended()

        assertEquals(200, fetch("code/$old/t.txt").status)
        val compare = fetch("compare/$old..$new")
        assertEquals(200, compare.status)
        assertTrue("t.txt" in compare.contentAsString)
    }

    @Test
    fun `본문에 적은 amend한 옛 커밋 번호도 링크가 된다`() {
        val (old, _) = amended()

        val html = markdown.render("see ${old.take(12)}", project)

        assertEquals("${base()}/commit/$old", Jsoup.parse(html).selectFirst("a")?.attr("href"))
    }

    @Test
    fun `버린 커밋은 열지 않고 링크도 걸지 않는다`() {
        deactivateBookmark()
        val old = HgTestSupport.commitTopic(dir, "feature", "버릴 커밋", mapOf("secret.txt" to "password\n"))
        HgTestSupport.hg(dir, "update", "-r", "desc('첫 커밋')")
        HgTestSupport.hg(dir, *evolution, "debugobsolete", old)

        assertEquals(404, fetch("commit/$old").status)
        assertEquals(404, fetch("code/$old/secret.txt").status)
        assertNull(Jsoup.parse(markdown.render("see ${old.take(12)}", project)).selectFirst("a"))
    }

    @Test
    fun `후속 커밋이 secret이면 옛 커밋을 열지 않는다`() {
        val (old, new) = amended()
        HgTestSupport.hg(dir, "phase", "--secret", "--force", "-r", new)

        assertEquals(404, fetch("commit/$old").status)
    }

    @Test
    fun `쓰기 경로의 리비전 풀이는 amend한 옛 커밋을 찾지 않는다`() {
        val (old, _) = amended()

        hgRepositories.open(project.owner!!, project.name!!).use { hg -> assertNull(dev.yona.repository.hg.HgRevisions.resolve(hg, old)) }
    }

    @Test
    fun `amend 전에 옛 커밋에 단 댓글은 amend 뒤에도 그 커밋 화면에 보인다`() {
        deactivateBookmark()
        val old = HgTestSupport.commitTopic(dir, "feature", "처음 커밋", mapOf("t.txt" to "1\n"))
        mockMvc.perform(post("${base()}/commit/$old/comments").session(manager).param("contents", "옛 커밋의 의견")).andExpect(status().is3xxRedirection)
        File(dir, "t.txt").writeText("2\n")
        HgTestSupport.hg(dir, *evolution, *HgTestSupport.topicArgs("feature"), "commit", "--amend", "-m", "고친 커밋")

        val response = fetch("commit/$old")

        assertEquals(200, response.status)
        assertTrue("옛 커밋의 의견" in Jsoup.parse(response.contentAsString).select(".non-ranged-threads-wrap").text(), response.contentAsString)
    }

    @Test
    fun `12자 커밋 번호를 쓰는 차이 표는 번호 칸을 넓히는 표시를 단다`() {
        val document = Jsoup.parse(fetch("commit/${node("tip")}").contentAsString)

        assertTrue(document.select(".diff-partial-outer").isNotEmpty())
        assertEquals(document.select(".diff-partial-outer").size, document.select(".diff-partial-outer.long-commit-id").size)
    }

    @Test
    fun `받는 topic이 public이 되어 사라져도 열린 풀 리퀘스트 화면은 열린다`() {
        deactivateBookmark()
        HgTestSupport.hg(dir, "phase", "--public", "-r", "tip")
        val base = HgTestSupport.commitTopic(dir, "base", "base 작업", mapOf("base.txt" to "1\n"))
        HgTestSupport.hg(dir, "update", "-r", "desc('첫 커밋')")
        HgTestSupport.commitTopic(dir, "feature", "feature 작업", mapOf("feature.txt" to "1\n"))
        mockMvc.perform(
            post("${base()}/pullRequests").session(manager).param("title", "topic으로").param("body", "")
                .param("fromProjectId", "${project.id}").param("toProjectId", "${project.id}")
                .param("fromBranch", "refs/heads/topic/default/feature").param("toBranch", "refs/heads/topic/default/base")
        ).andExpect(status().is3xxRedirection)

        HgTestSupport.hg(dir, "phase", "--public", "-r", base)

        for (path in listOf("pullRequests", "pullRequest/1", "pullRequest/1/changes")) assertEquals(200, fetch(path).status, path)
        val button = Jsoup.parse(fetch("pullRequest/1").contentAsString).selectFirst("button.ybtn-disabled")
        assertTrue("topic" in button!!.attr("title"), button.outerHtml())
        val accept = mockMvc.perform(post("${base()}/pullRequest/1/accept").session(manager)).andReturn().response
        assertTrue(accept.status < 500, "${accept.status}")
    }

    @Test
    fun `비교 제목과 병합 기록의 커밋 번호도 12자로 보인다`() {
        deactivateBookmark()
        HgTestSupport.hg(dir, "phase", "--public", "-r", "tip")
        val first = node("tip")
        val source = HgTestSupport.commitTopic(dir, "feature", "feature 작업", mapOf("feature.txt" to "1\n"))

        val compare = Jsoup.parse(fetch("compare/$first..$source").contentAsString)
        assertTrue(first.take(12) in compare.text() && source.take(12) in compare.text(), compare.text())

        mockMvc.perform(
            post("${base()}/pullRequests").session(manager).param("title", "병합").param("body", "")
                .param("fromProjectId", "${project.id}").param("toProjectId", "${project.id}")
                .param("fromBranch", "refs/heads/topic/default/feature").param("toBranch", "refs/heads/default")
        ).andExpect(status().is3xxRedirection)
        mockMvc.perform(post("${base()}/pullRequest/1/accept").session(manager)).andReturn()

        val merged = node("default")
        val link = Jsoup.parse(fetch("pullRequest/1").contentAsString).select("a.link[href$=/commit/$merged]")
        assertEquals(merged.take(12), link.text(), link.outerHtml())
    }
}
