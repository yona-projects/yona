package dev.yona.web

import dev.yona.domain.board.Posting
import dev.yona.domain.comment.IssueComment
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueLabel
import dev.yona.domain.issue.IssueLabelCategory
import dev.yona.domain.issue.Milestone
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import jakarta.persistence.EntityManager
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import tools.jackson.databind.json.JsonMapper
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 화면 템플릿이 드문 값(따옴표와 역슬래시가 든 이름, HTML이 든 이름, 작성자가 없는 글, 다른 프로젝트의 하위 이슈)에서도 바른 마크업을 만들고,
 * 화면 읽기 도구와 키보드로 쓸 수 있는지 확인한다.
 */
@AutoConfigureMockMvc
@Transactional
class TemplateEdgesTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var entityManager: EntityManager
    @Autowired private lateinit var mappings: List<RequestMappingHandlerMapping>
    @Autowired private lateinit var repositories: dev.yona.repository.RepositoryService

    private var sequence = 0

    private fun <T : Any> save(entity: T): T = entity.also { entityManager.persist(it); entityManager.flush() }

    private fun user(name: String? = null): User {
        val n = ++sequence; val salt = LegacyPasswordHasher.generateSalt()
        return save(User(loginId = "te$n", name = name ?: "te$n", email = "te$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User) = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }

    private fun project(member: User? = null): Project {
        val n = ++sequence
        val project = save(Project(owner = "teo$n", name = "tep$n", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 9, lastPostingNumber = 9))
        save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        member?.let { save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MANAGER.id).get())) }
        return project
    }

    private fun label(project: Project, name: String = "버그", category: String = "종류"): IssueLabel =
        save(IssueLabel(project = project, category = save(IssueLabelCategory(project = project, name = category)), name = name, color = "#ffffff"))

    private fun issue(project: Project, number: Long, author: User?, parent: Issue? = null, labels: Set<IssueLabel> = emptySet(), milestone: Milestone? = null): Issue =
        save(Issue(project = project, number = number, title = "이슈 $number", body = "본문", state = State.OPEN, authorId = author?.id, authorLoginId = author?.loginId, authorName = author?.name,
            parent = parent, labels = labels.toMutableSet(), milestone = milestone, numOfComments = 0, createdDate = Date(), updatedDate = Date()))

    private fun posting(project: Project, author: User?, labels: Set<IssueLabel> = emptySet()): Posting =
        save(Posting(project = project, number = 1, title = "글", body = "본문", authorId = author?.id, authorLoginId = author?.loginId, authorName = author?.name, notice = false, readme = false, numOfComments = 0,
            labels = labels.toMutableSet(), createdDate = Date(), updatedDate = Date()))

    private fun base(project: Project) = "/${project.owner}/${project.name}"

    private fun html(path: String, session: MockHttpSession? = null, language: String = "en"): String =
        mockMvc.perform(get(path).header("Accept-Language", language).apply { session?.let { session(it) } }).andReturn().response.contentAsString

    private fun page(path: String, session: MockHttpSession? = null, language: String = "en"): Document = Jsoup.parse(html(path, session, language))

    @Test
    fun `이름에 따옴표와 역슬래시가 있어도 스크립트가 깨지지 않게 넘기고 선택자에 잇지 않는다`() {
        val me = user("O'Brien\\"); val project = project(me); val session = login(me)
        issue(project, 1, me); posting(project, me); val milestone = save(Milestone(project = project, title = "m", contents = "c", state = State.OPEN))
        for (path in listOf("/issue/1", "/post/1", "/milestone/${milestone.id}")) {
            val scripts = page(base(project) + path, session).select("script:not([src])").joinToString("\n") { it.data() }
            assertTrue(Regex("""var me = "O(\\'|\\u0027|')Brien\\\\";""").containsMatchIn(scripts), path)
            assertFalse(":contains('" in scripts, path)
        }
    }

    @Test
    fun `수정할 수 없는 사람이 보는 게시글의 라벨은 그 라벨로 거른 게시판 목록으로 간다`() {
        val author = user(); val project = project(); val bug = label(project); posting(project, author, setOf(bug))
        assertEquals("${base(project)}/posts?labelIds=${bug.id}", page("${base(project)}/post/1").selectFirst(".board-labels a.issue-label")!!.attr("href"))
    }

    @Test
    fun `작성자가 없는 게시글은 사용자 페이지로 잇지 않는다`() {
        val project = project(); posting(project, null); val doc = page("${base(project)}/post/1")
        assertEquals("No author", doc.selectFirst(".author-info .name")!!.text()); assertTrue(doc.select("a[href=/null], .author-info a.usf-group").isEmpty())
    }

    @Test
    fun `추천자의 이름에 든 HTML은 툴팁에서 글자로 보인다`() {
        val me = user(); val project = project(me); val issue = issue(project, 1, me); val evil = "<img src=https://evil.example/t.png>"
        val voters = (1..8).map { user(evil) }; issue.voters.addAll(voters)
        val comment = save(IssueComment(issue = issue, projectId = requireNotNull(project.id), contents = "댓글", authorId = me.id, authorLoginId = me.loginId, authorName = me.name, createdDate = Date())); comment.voters.addAll(voters); entityManager.flush()
        val tips = page("${base(project)}/issue/1", login(me)).select("[data-bs-html=true][title*=evil]")
        assertEquals(2, tips.size, "추천자가 많은 이슈와 댓글")
        tips.forEach { tip -> val shown = Jsoup.parseBodyFragment(tip.attr("title")); assertTrue(shown.select("img").isEmpty(), tip.attr("title")); assertTrue(evil in shown.text()) }
    }

    @Test
    fun `기본 브랜치를 찾을 수 없으면 메시지 키가 아니라 안내 문구를 보인다`() {
        val me = user(); val project = project(me); repositories.createRepository(project)
        val text = page("${base(project)}/branches", login(me)).selectFirst(".error-wrap p")!!.text()
        assertFalse("error.notfound" in text || "{0}" in text, text); assertEquals("The default branch does not exist. Check project default branch!", text)
    }

    @Test
    fun `없는 브랜치나 경로의 코드 화면은 기본 브랜치가 아니라 그 브랜치가 없다고 알린다`() {
        val me = user(); val project = project(me); val session = login(me); repositories.createRepository(project)
        dev.yona.support.GitTestSupport.pushCommits(repositories, project, dev.yona.support.GitTestSupport.TestCommit("처음", mapOf("a.txt" to "x\n".toByteArray()), authorEmail = "te@example.com", authorName = "te"))
        for ((path, branch) in listOf("/code/nobranch" to "nobranch", "/code/master/nope" to "master")) {
            assertEquals("$branch branch does not exist. Check project default branch!", page(base(project) + path, session).selectFirst(".error-wrap p")!!.text(), path)
        }
    }

    @Test
    fun `이슈와 게시글 보기의 첨부 틀은 하나뿐이고 지우기는 이름이 있는 단추이다`() {
        val me = user(); val project = project(me); val session = login(me); issue(project, 1, me); posting(project, me)
        for (path in listOf("/issue/1", "/post/1")) {
            val templates = page(base(project) + path, session).select("script#tplAttachedFile"); assertEquals(1, templates.size, path)
            templates.forEach { t ->
                val delete = Jsoup.parseBodyFragment(t.data()).selectFirst(".btn-delete")!!
                assertEquals(listOf("button", "button", "Delete"), listOf(delete.tagName(), delete.attr("type"), delete.attr("aria-label")), "$path: ${t.data()}")
            }
        }
    }

    @Test
    fun `이슈 목록에서 다른 프로젝트에 있는 하위 이슈의 라벨은 그 프로젝트의 이슈 목록으로 간다`() {
        val me = user(); val project = project(me); val other = project(me); val bug = label(other)
        val parent = issue(project, 1, me); issue(other, 1, me, parent = parent, labels = setOf(bug))
        val links = page("${base(project)}/issues").select(".child-issue-list a.list-label").eachAttr("href")
        assertTrue(links.isNotEmpty()); assertEquals(setOf("${base(other)}/issues?state=open&labelIds=${bug.id}"), links.toSet())
    }

    @Test
    fun `일괄 처리용 라벨 정보는 이름에 쉼표와 따옴표가 있어도 그대로 읽힌다`() {
        val me = user(); val project = project(me); val bug = label(project, "버그, \"긴급\"|a", "종류, 기타"); issue(project, 1, me, labels = setOf(bug))
        val data = page("${base(project)}/issues", login(me)).selectFirst("[data-toggle=issue-checkbox]")!!.attr("data-issue-labels")
        val label = JsonMapper.shared().readTree(data).single()
        assertEquals(listOf(bug.id.toString(), "버그, \"긴급\"|a", bug.category!!.id.toString(), "종류, 기타", "false"), listOf("id", "name", "categoryId", "category", "exclusive").map { label[it].asString() })
    }

    @Test
    fun `이슈 작성과 수정이 검증에 걸리면 쓰던 제목, 본문, 마감일을 되돌려 주고 마감일 오류를 보인다`() {
        val me = user(); val project = project(me); issue(project, 1, me); val session = login(me); val long = "가".repeat(256)
        for (path in listOf("/issues/latest", "/issue/1/edit")) {
            val submit = { title: String, due: String -> Jsoup.parse(mockMvc.perform(multipart(base(project) + path).session(session).param("title", title).param("body", "쓰던 본문").param("dueDate", due)).andReturn().response.contentAsString) }
            for ((title, due) in listOf(long to "2030-01-02", "제목" to "2030-99-99")) {
                val doc = submit(title, due)
                assertEquals(listOf(title, "쓰던 본문", due), listOf(doc.selectFirst("#title")!!.attr("value"), doc.selectFirst("textarea[name=body]")!!.text(), doc.selectFirst("#issueDueDate")!!.attr("value")), "$path $due")
            }
            assertTrue("Issue due date is not valid date type." in submit("제목", "2030-99-99").select(".issue-option .message").text(), path)
        }
    }

    @Test
    fun `하위 이슈가 있는 이슈의 부모 선택 상자와 게시글 보기의 창 제목은 요청한 언어로 나온다`() {
        val me = user(); val project = project(me); val session = login(me); val parent = issue(project, 1, me); issue(project, 2, me, parent = parent); posting(project, me)
        val select = page("${base(project)}/issue/1/editform", session).selectFirst("#parentId")!!
        assertEquals(listOf("This issue is already a parent issue.", "This issue is already a parent issue."), listOf(select.attr("data-placeholder"), select.selectFirst("option")!!.text()))
        val post = page("${base(project)}/post/1", session)
        assertEquals("Delete post", post.selectFirst("#deleteConfirm h3")!!.text()); assertTrue("Post details" in post.select("#helpKeys h5").eachText(), post.select("#helpKeys h5").eachText().toString())
    }

    /** 화면 읽기 도구가 읽을 이름이다. */
    private fun accessibleName(e: Element): String = listOf(e.attr("aria-label"), e.attr("title"), e.ownText(), e.children().joinToString(" ") { it.text() }).firstOrNull { it.isNotBlank() && it != "×" }.orEmpty()

    @Test
    fun `아이콘만 있는 단추와 링크, 입력란에 이름이 있다`() {
        val me = user(); val project = project(me); val session = login(me); issue(project, 1, me); posting(project, me); val b = base(project)
        val unnamed = listOf("/", "$b/issues", "$b/issue/1", "$b/issueform", "$b/issue/1/editform", "$b/posts", "$b/post/1", "$b/milestones", "/user/issues", "/user/editform/audit").associateWith { path ->
            val doc = page(path, session)
            val buttons = doc.select("button:not(.hidden), a[data-bs-toggle=dropdown]").filter { accessibleName(it).isBlank() }
            val inputs = doc.select("input[type=text], input[type=password], input[type=date], input[type=search], input:not([type]), .audit-filter select").filter { i ->
                accessibleName(i).isBlank() && (i.id().isEmpty() || doc.select("label[for=${i.id()}]").isEmpty()) && i.parents().none { it.tagName() == "label" }
            }
            (buttons + inputs).map { it.outerHtml().replace(Regex("\\s+"), " ").take(160) }
        }.filterValues { it.isNotEmpty() }
        assertTrue(unnamed.isEmpty(), unnamed.entries.joinToString("\n") { "${it.key}\n   ${it.value.joinToString("\n   ")}" })
    }

    @Test
    fun `로그인 창과 조직 구성원 추가의 입력란에 이름이 있다`() {
        val me = user(); val organization = save(dev.yona.domain.project.Organization(name = "teorg", descr = "d", created = Date()))
        save(dev.yona.domain.project.OrganizationUser(user = me, organization = organization, role = roles.findById(RoleType.ORG_ADMIN.id).get()))
        val dialog = page("/${project().let { "${it.owner}/${it.name}" }}")
        assertEquals(emptyList(), dialog.select("#loginIdOrEmailD, #passwordD, #two-factor-codeD").filter { it.attr("aria-label").isBlank() }.map { it.id() }); assertEquals(3, dialog.select("#loginIdOrEmailD, #passwordD, #two-factor-codeD").size)
        assertTrue(page("/organizations/teorg/members", login(me)).selectFirst("#loginId")!!.attr("aria-label").isNotBlank())
        for (path in listOf("/organizations/teorg/issues", "/organizations/teorg/boards", "/organizations/teorg/pullrequests")) assertEquals(emptyList(), page(path, login(me)).select("button.search-btn").filter { accessibleName(it).isBlank() }.map { it.outerHtml() }, path)
    }

    @Test
    fun `즐겨찾기 별과 사이드바의 아이콘은 단추이고 켜진 상태를 알린다`() {
        val me = user(); val project = project(me); val session = login(me); issue(project, 1, me)
        val issueStar = page("${base(project)}/issue/1", session).selectFirst(".favorite-issue")!!
        assertEquals(listOf("button", "false", "Favorite"), listOf(issueStar.tagName(), issueStar.attr("aria-pressed"), issueStar.attr("aria-label")))
        val projectStar = page(base(project), session).selectFirst(".project-breadcrumb .user-project-list")!!; assertEquals(listOf("button", "false"), listOf(projectStar.tagName(), projectStar.attr("aria-pressed")))
        val stars = page("/user/usermenuTabContentList", session).select(".star-project, .star-org[data-organization-id]"); assertTrue(stars.isNotEmpty())
        stars.forEach { assertEquals("button", it.tagName()); assertTrue(it.attr("aria-pressed") in setOf("true", "false") && it.attr("aria-label").isNotBlank(), it.outerHtml()) }
        val framed = page("/user/sidebar?hash=", session); assertEquals(listOf("button", "button"), listOf(".pin-in-sidebar", ".refresh-button").map { framed.selectFirst(it)!!.tagName() })
        listOf(".pin-in-sidebar", ".refresh-button").forEach { assertTrue(accessibleName(framed.selectFirst(it)!!).isNotBlank(), it) }
    }

    @Test
    fun `문서의 언어는 화면 문구의 언어이고 휴대폰에서 확대할 수 있다`() {
        for ((language, expected) in listOf("en" to "en", "ko-KR" to "ko", "ja-JP" to "ja")) assertEquals(expected, page("/users/loginform", language = language).selectFirst("html")!!.attr("lang"))
        val me = user(); val framed = page("/user/sidebar?hash=", login(me)); assertEquals("en", framed.selectFirst("html")!!.attr("lang")); assertEquals("en", page("/migration", login(me)).selectFirst("html")!!.attr("lang"))
        for (doc in listOf(page("/users/loginform"), framed)) doc.selectFirst("meta[name=viewport]")!!.attr("content").let { assertFalse("user-scalable" in it || "maximum-scale" in it, it) }
    }

    @Test
    fun `마일스톤 목록의 이슈 링크 안에 다른 링크를 넣지 않는다`() {
        val me = user(); val project = project(me); val milestone = save(Milestone(project = project, title = "m", contents = "c", state = State.OPEN)); issue(project, 1, me, labels = setOf(label(project)), milestone = milestone)
        val link = page("${base(project)}/milestones").selectFirst("a.issue-link")!!; assertEquals("버그", link.selectFirst(".issue-label")?.text(), "라벨이 이슈 링크 밖으로 밀려났다")
    }

    @Test
    fun `한 화면이 같은 스크립트를 두 번 싣지 않는다`() {
        val me = user(); val project = project(me); val session = login(me); val milestone = save(Milestone(project = project, title = "m", contents = "c", state = State.OPEN))
        val repeated = listOf("/user/sidebar?hash=", "/migration", "${base(project)}/newMilestoneForm", "${base(project)}/milestone/${milestone.id}/editform").associateWith { path ->
            page(path, session).select("script[src]").eachAttr("src").groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        }.filterValues { it.isNotEmpty() }
        assertTrue(repeated.isEmpty(), repeated.toString())
    }

    @Test
    fun `편집기 도움말의 예시에 빈 문단이 없다`() {
        val source = java.io.File("src/main/resources/templates/help/markdown.html").readText()
        val empty = Jsoup.parse(source).select(".markdown-wrap p").filter { it.text().isBlank() && it.children().isEmpty() }; assertEquals(emptyList(), empty.map { it.parent()!!.html().take(80) })
    }

    @Test
    fun `사용 통계의 경로 가리기는 서버의 고정 경로를 소유자 이름으로 세지 않는다`() {
        val reserved = Regex("var RESERVED = \\[(.*?)]", RegexOption.DOT_MATCHES_ALL).find(html("/users/loginform"))!!.groupValues[1].let { list -> Regex("'([^']+)'").findAll(list).map { it.groupValues[1] }.toSet() }
        val fixed = mappings.flatMap { it.handlerMethods.keys }.flatMap { it.patternValues }.map { it.removePrefix("/").substringBefore('/') }.filter { it.isNotEmpty() && !it.startsWith("__") && !it.startsWith("!") && '{' !in it && '*' !in it }.toSet() + setOf("oauth2")
        assertEquals(emptySet(), fixed - reserved)
    }
}
