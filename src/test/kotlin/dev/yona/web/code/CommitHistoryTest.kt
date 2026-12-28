package dev.yona.web.code

import dev.yona.support.selectFirst
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.GitTestSupport
import dev.yona.support.GitTestSupport.TestCommit
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 커밋 이력 화면을 검증한다.
 *
 * 원본: `app/controllers/CodeHistoryApp.java`(`history`, `historyUntilHead`), `app/views/code/history.scala.html`, `app/views/common/commitMsg.scala.html`.
 */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-code-browser"])
class CommitHistoryTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var repositories: RepositoryService

    private var sequence = 0

    private fun project(): Project {
        val n = ++sequence
        val p = projects.save(Project(owner = "cho$n", name = "chp$n", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        menuSettings.save(ProjectMenuSetting(project = p, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(p)
        return p
    }

    private fun user(email: String, loginId: String): User {
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = loginId, name = "이름$loginId", email = email, state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun page(path: String): Document = Jsoup.parse(mockMvc.perform(get(java.net.URI.create(path))).andExpect(status().isOk).andReturn().response.contentAsString)

    private fun history(count: Int): Project = project().also { p ->
        val commits = (1..count).map { TestCommit("커밋 $it", mapOf("f$it.txt" to "x".toByteArray(), "common.txt" to "v$it".toByteArray())) }
        GitTestSupport.pushCommits(repositories, p, *commits.toTypedArray())
    }

    @Test
    fun `커밋 이력의 선택 목록도 브랜치와 태그 구역으로 나뉜다 (D-30)`() {
        val p = history(1)
        GitTestSupport.createRef(repositories, p, "refs/tags/v1"); GitTestSupport.createRef(repositories, p, "refs/remotes/origin/x")
        val groups = page("/${p.owner}/${p.name}/commits").select("select#branches optgroup")
        assertEquals(listOf("Branches", "Tags"), groups.map { it.attr("label") })
        assertEquals(listOf("refs/heads/master"), groups[0].select("option").map { it.text() })
        assertEquals(listOf("refs/tags/v1"), groups[1].select("option").map { it.text() })
    }

    @Test
    fun `최근 커밋이 위에 오고 커밋 보기 링크와 탭, 브랜치 선택이 나온다`() {
        val p = history(3)
        val doc = page("/${p.owner}/${p.name}/commits")
        assertEquals(listOf("커밋 3", "커밋 2", "커밋 1"), doc.select("td.messages a.commitMsg.short").map { it.text() })
        val first = doc.selectFirst("tbody tr")!!
        assertTrue(first.selectFirst("td.commit-id a")!!.attr("href").startsWith("/${p.owner}/${p.name}/commit/"))
        assertEquals(7, first.selectFirst("td.commit-id a")!!.text().length)
        assertEquals(40, first.selectFirst(".btn-copy-commitId")!!.attr("data-commitId").length)
        assertNull(doc.selectFirst(".code-browse-wrap ul.nav-tabs"), "이력 화면에는 탭 줄이 없다(A-516)")
        assertTrue(doc.selectFirst(".code-browse-wrap a.code-back-link")!!.attr("href").startsWith("/${p.owner}/${p.name}/code/"), "파일로 되돌아가는 링크")
        assertEquals("/${p.owner}/${p.name}/commits/refs%252Fheads%252Fmaster/", doc.selectFirst("select#branches option")!!.attr("value"))
        // 브랜치 선택 상자는 form-select(폭 100%)를 달아도 select2 상자 폭을 `_page.scss`가 고정해 탭이 옆으로 밀리지 않는다(BranchSelectWidthTest)
        assertNull(doc.selectFirst("#breadcrumbs"))
        assertNull(doc.selectFirst(".actrow a"))
    }

    @Test
    fun `25개씩 쪽으로 나누어 새로 돌아가기와 이전으로 가기를 보여 준다`() {
        val p = history(30)
        val first = page("/${p.owner}/${p.name}/commits")
        assertEquals(25, first.select("tbody tr").size)
        assertEquals(listOf("Older"), first.select(".actrow a").map { it.text() })
        assertEquals("/${p.owner}/${p.name}/commits?page=1", first.selectFirst(".actrow a")!!.attr("href"))
        val second = page("/${p.owner}/${p.name}/commits?page=1")
        // v1.6는 `page * size + size`개를 읽어 마지막 size개를 남겨 마지막 쪽이 가장 오래된 25개였다(앞 쪽과 겹쳤다, R-40). 남은 5개만 보인다
        assertEquals((5 downTo 1).map { "커밋 $it" }, second.select("td.messages a.commitMsg.short").map { it.text() })
        assertEquals(listOf("Newer"), second.select(".actrow a").map { it.text() })
    }

    @Test
    fun `주소의 소유자와 프로젝트 이름은 대소문자가 달라도 링크는 프로젝트의 실제 이름으로 만든다 (v1_6 project 모델의 이름)`() {
        val p = history(2)
        val doc = page("/${p.owner!!.uppercase()}/${p.name!!.uppercase()}/commits/master/")
        val links = doc.select("a[href], option[value]").map { it.attr("href").ifEmpty { it.attr("value") } }.filter { it.startsWith("/") && it.contains("/commits") }
        assertTrue(links.isNotEmpty())
        links.forEach { assertTrue(it.startsWith("/${p.owner}/${p.name}/"), it) }
    }

    @Test
    fun `끝에 개행만 있는 한 줄 메시지에는 더 보기 단추가 없다`() {
        val p = project()
        // git commit -m 이 저장하는 메시지는 "제목\n"이다. v1.6 commitMsg는 Java split이 뒤쪽 빈 문자열을 버려 단추를 내지 않는다.
        GitTestSupport.pushCommits(repositories, p,
            TestCommit("끝 개행 한 줄\n", mapOf("a.txt" to "a".toByteArray())),
            TestCommit("제목\n\n본문\n", mapOf("b.txt" to "b".toByteArray())))
        val rows = page("/${p.owner}/${p.name}/commits/master/").select("tbody tr")
        assertNotNull(rows[0].selectFirst("button.moreBtn")); assertEquals("본문", rows[0].selectFirst("pre.commitMsg.desc")!!.text().trim())
        assertNull(rows[1].selectFirst("button.moreBtn")); assertNull(rows[1].selectFirst("pre.commitMsg.desc"))
    }

    @Test
    fun `여러 줄 메시지는 더 보기 단추와 숨은 본문을, 알려진 작성자는 사용자 링크를 보여 준다`() {
        val p = project(); val dev = user("dev@example.com", "devuser")
        GitTestSupport.pushCommits(repositories, p,
            TestCommit("제목 <b>줄</b>\n\n본문 #1 입니다", mapOf("a.txt" to "a".toByteArray()), authorEmail = dev.email!!),
            TestCommit("낯선 사람", mapOf("b.txt" to "b".toByteArray()), authorName = "나그네", authorEmail = "stranger@example.com"))
        val doc = page("/${p.owner}/${p.name}/commits/master/")
        val rows = doc.select("tbody tr")
        assertNotNull(rows[1].selectFirst("button.moreBtn")); assertTrue(rows[1].selectFirst("pre.commitMsg.desc")!!.hasClass("hidden"))
        assertEquals("제목 <b>줄</b>", rows[1].selectFirst("a.commitMsg.short")!!.text())
        assertTrue(rows[1].selectFirst("pre.commitMsg.desc")!!.text().contains("본문"))
        assertEquals("/devuser", rows[1].selectFirst("td.author a.avatar-wrap")!!.attr("href"))
        assertNull(rows[0].selectFirst("button.moreBtn"))
        assertNull(rows[0].selectFirst("td.author a")); assertEquals("stranger@example.com", rows[0].selectFirst("td.author span.avatar-wrap")!!.attr("title"))
    }

    @Test
    fun `경로를 정하면 그 경로를 바꾼 커밋만 이동 경로와 코드 보기 단추와 함께 보여 준다`() {
        val p = project()
        GitTestSupport.pushCommits(repositories, p,
            TestCommit("a 만듦", mapOf("src/a.txt" to "1".toByteArray(), "other.txt" to "o".toByteArray())),
            TestCommit("other 수정", mapOf("other.txt" to "o2".toByteArray())),
            TestCommit("a 수정", mapOf("src/a.txt" to "2".toByteArray())))
        val doc = page("/${p.owner}/${p.name}/commits/master/src/a.txt")
        assertEquals(listOf("a 수정", "a 만듦"), doc.select("td.messages a.commitMsg.short").map { it.text() })
        assertEquals(listOf("src", "a.txt"), doc.select("#breadcrumbs a").drop(1).map { it.text() })
        assertNull(doc.selectFirst("select#branches")); assertNull(doc.selectFirst(".code-browse-wrap ul.nav-tabs"))
        val browse = doc.selectFirst("td.browse a.ybtn")!!
        assertTrue(browse.attr("href").endsWith("/src/a.txt"), browse.attr("href"))
        assertTrue(doc.selectFirst("td.commit-id a")!!.attr("href").contains("?branch=master&path=src/a.txt#src-a-txt"))
    }

    @Test
    fun `커밋이 없으면 일반 찾을 수 없음 화면으로 404이다`() {
        val p = project()
        // v1.6 CodeHistoryApp: 빈 저장소의 getHistory가 null이라 error.notfound 404이고, 처음 올리는 방법을 안내하는 nohead 분기에는 도달하지 않는다
        val response = mockMvc.perform(get("/${p.owner}/${p.name}/commits")).andExpect(status().isNotFound).andReturn().response
        assertTrue(!response.contentAsString.contains("alert-block"), response.contentAsString)
        mockMvc.perform(get("/${p.owner}/${p.name}/commits/HEAD/")).andExpect(status().isNotFound)
    }

    @Test
    fun `없는 브랜치와 올바르지 않은 쪽 번호는 오류이다`() {
        val p = history(1)
        mockMvc.perform(get("/${p.owner}/${p.name}/commits/nobranch/")).andExpect(status().isNotFound)
        mockMvc.perform(get("/${p.owner}/${p.name}/commits?page=abc")).andExpect(status().isBadRequest)
    }

    @Test
    fun `주소의 경로에 든 따옴표가 단축키 스크립트를 끊지 못한다`() {
        val p = history(3)
        val html = mockMvc.perform(get(java.net.URI.create("/${p.owner}/${p.name}/commits/HEAD/x%22-alert(1)-%22?page=1"))).andReturn().response.contentAsString
        assertTrue("htKeyMap.A" in html, "이전 쪽 단축키가 있어야 시험이 된다"); assertTrue("\"-alert(1)-\"" !in html, html.lines().first { "htKeyMap.A" in it })
        assertTrue("/commits/HEAD/x%22-alert%281%29-%22?page=0" in html.replace("\\/", "/"), html.lines().first { "htKeyMap.A" in it })
    }

    @Autowired private lateinit var codeThreads: dev.yona.domain.comment.CommentThreadRepository
    @Autowired private lateinit var emf: jakarta.persistence.EntityManagerFactory

    @Test
    fun `댓글 수는 커밋이 늘어도 질의가 늘지 않고 경로를 정하면 그 파일의 스레드만 센다`() {
        fun history(p: Project) = repositories.openGitRepository(p).use { r -> org.eclipse.jgit.api.Git(r).use { git -> git.log().call().map { it.name } } }
        val small = history(3); val large = history(12)
        for (p in listOf(small, large)) {
            val last = history(p).first()
            codeThreads.save(dev.yona.domain.comment.CodeCommentThread(commitId = last, path = "common.txt").also { it.project = p; it.state = dev.yona.domain.enumeration.ThreadState.OPEN; it.createdDate = java.util.Date() })
            codeThreads.save(dev.yona.domain.comment.CodeCommentThread(commitId = last, path = "other.txt").also { it.project = p; it.state = dev.yona.domain.enumeration.ThreadState.OPEN; it.createdDate = java.util.Date() })
            codeThreads.save(dev.yona.domain.comment.NonRangedCodeCommentThread(commitId = last).also { it.project = p; it.state = dev.yona.domain.enumeration.ThreadState.OPEN; it.createdDate = java.util.Date() })
        }
        fun queries(p: Project): Long { page("/${p.owner}/${p.name}/commits"); return dev.yona.support.QueryCounter.count(emf) { page("/${p.owner}/${p.name}/commits") } }
        fun count(path: String) = page(path).selectFirst("tbody tr")!!.text()
        assertTrue("3" in count("/${large.owner}/${large.name}/commits"))
        val counts = reviewThreads.counts(large, history(large), "common.txt"); assertEquals(2, counts[history(large).first()]); assertEquals(null, counts[history(large)[1]])
        val few = queries(small); val many = queries(large)
        assertTrue(many - few < 9, "커밋마다 댓글 수를 따로 센다: 3건 $few, 12건 $many")
    }

    @Autowired private lateinit var reviewThreads: dev.yona.domain.comment.ReviewThreadService

    @Test
    fun `이력의 댓글 수에 같은 커밋을 가진 다른 프로젝트의 스레드를 넣지 않는다`() {
        val origin = history(1); val fork = project()
        val commit = repositories.openGitRepository(origin).use { it.resolve("HEAD")!!.name }
        for (thread in listOf(dev.yona.domain.comment.CodeCommentThread(commitId = commit, path = "common.txt"), dev.yona.domain.comment.NonRangedCodeCommentThread(commitId = commit)))
            codeThreads.save(thread.also { it.project = fork; it.state = dev.yona.domain.enumeration.ThreadState.OPEN; it.createdDate = java.util.Date() })
        assertEquals(0, page("/${origin.owner}/${origin.name}/commits").select(".number-of-comments").size)
    }
}
