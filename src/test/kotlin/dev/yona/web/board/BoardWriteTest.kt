package dev.yona.web.board

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Assignee
import dev.yona.domain.issue.AssigneeRepository
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueEvent
import dev.yona.domain.issue.IssueLabel
import dev.yona.domain.issue.IssueLabelCategory
import dev.yona.domain.issue.IssueLabelCategoryRepository
import dev.yona.domain.issue.IssueLabelRepository
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.Milestone
import dev.yona.domain.issue.MilestoneRepository
import dev.yona.domain.misc.Attachment
import dev.yona.domain.misc.AttachmentRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.Organization
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.project.OrganizationUser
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
import jakarta.persistence.EntityManager
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.TreeWalk
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import dev.yona.domain.board.PostingComment
import dev.yona.repository.RepositoryService
import dev.yona.support.GitTestSupport
import dev.yona.support.HgTestSupport
import org.springframework.http.MediaType
import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostingRepository
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 게시글 작성 폼, 작성, 수정 폼, 수정, 삭제를 검증한다.
 *
 * 원본: `app/controllers/BoardApp.java:132-340`, `app/controllers/AbstractPostingApp.java:83-210`, `app/views/board/create.scala.html`, `app/views/board/edit.scala.html`.
 */
@AutoConfigureMockMvc
@Transactional
@RecordApplicationEvents
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-board"])
class BoardWriteTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var hgRepositories: dev.yona.repository.hg.HgRepositories
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var postings: PostingRepository
    @Autowired private lateinit var attachments: AttachmentRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var rulesets: dev.yona.domain.project.RulesetRepository
    @Autowired private lateinit var organizations: dev.yona.domain.project.OrganizationRepository
    @Autowired private lateinit var organizationUsers: dev.yona.domain.project.OrganizationUserRepository
    @Autowired private lateinit var labels: dev.yona.domain.issue.IssueLabelRepository
    @Autowired private lateinit var events: ApplicationEvents
    @Autowired private lateinit var entityManager: EntityManager

    private var sequence = 0

    private fun newUser(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "bw$n", name = "bw$n", email = "bw$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    private fun newProject(scope: ProjectScope = ProjectScope.PUBLIC, git: Boolean = true): Project {
        val n = ++sequence
        val project = projects.save(Project(owner = "wo$n", name = "wp$n", vcs = if (git) "GIT" else "Subversion", projectScope = scope))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        if (git) repositories.createRepository(project)
        return project
    }

    /** 프로젝트 소유자(로그인 아이디가 프로젝트의 `owner`인 사용자)를 만든다. */
    private fun ownerOf(project: Project): User {
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = project.owner, name = project.owner, email = "${project.owner}@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun join(user: User, project: Project): User {
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(RoleType.MEMBER.id).get()))
        return user
    }

    private fun post(project: Project, author: User?, title: String = "제목", body: String = "본문", number: Long = 1, readme: Boolean = false, notice: Boolean = false): Posting {
        project.lastPostingNumber = maxOf(project.lastPostingNumber ?: 0, number); projects.save(project)
        return postings.save(
            Posting(
                project = project, number = number, title = title, body = body, authorId = author?.id, authorLoginId = author?.loginId, authorName = author?.name, notice = notice, readme = readme,
                numOfComments = 0, createdDate = Date(1_700_000_000_000L), updatedDate = Date(1_700_000_000_000L)
            )
        )
    }

    private fun base(project: Project) = "/${project.owner}/${project.name}"

    private fun get(project: Project, path: String, session: MockHttpSession?) =
        mockMvc.perform(get("${base(project)}/$path").apply { session?.let { session(it) } })

    private fun submit(project: Project, path: String, session: MockHttpSession?, vararg params: Pair<String, String>) =
        mockMvc.perform(multipart("${base(project)}/$path").apply { session?.let { session(it) } }.apply { params.forEach { (k, v) -> param(k, v) } })

    private fun headFiles(project: Project): Map<String, String> = repositories.openGitRepository(project).use { repository ->
        val id = repository.resolve("HEAD^{commit}") ?: return emptyMap()
        RevWalk(repository).use { walk ->
            TreeWalk(repository).use { tree ->
                tree.addTree(walk.parseCommit(id).tree); tree.isRecursive = true
                val result = linkedMapOf<String, String>()
                while (tree.next()) result[tree.pathString] = String(repository.open(tree.getObjectId(0)).bytes)
                result
            }
        }
    }

    private fun reload(p: Posting): Posting { entityManager.flush(); entityManager.clear(); return postings.findById(p.id!!).get() }

    // --- 작성 폼 ---

    @Test
    fun `작성 폼의 입력란`() {
        val project = newProject(); val member = join(newUser(), project)
        val doc = Jsoup.parse(get(project, "postform", login(member)).andExpect(status().isOk).andReturn().response.contentAsString)
        val form = doc.selectFirst("form[action=${base(project)}/posts]")!!
        assertEquals("multipart/form-data", form.attr("enctype"))
        assertEquals("", form.selectFirst("title-input#title")!!.attr("value"))
        assertEquals("Title", form.selectFirst("title-input#title")!!.attr("placeholder"))
        assertTrue(form.select("textarea[name=body]").isNotEmpty())
        assertTrue(form.select("input#notice").isNotEmpty())
        assertEquals("", form.selectFirst("input#issueTemplate")!!.attr("value"))
        assertEquals("", form.selectFirst("input#branch")!!.attr("value"))
        assertEquals("", form.selectFirst("input#path")!!.attr("value"))
        assertEquals("UNDEFINED", form.selectFirst("input#lineEnding")!!.attr("value"))
        assertTrue(form.select("div#upload, input#upload-ID, [data-resource-type=BOARD_POST]").isNotEmpty())
        assertTrue(form.select("input#readme").isEmpty())
        assertTrue(doc.select("script").any { "board.Write" in it.data() && "\"new\"" in it.data() })
    }

    @Test
    fun `공지 선택은 구성원에게만 보인다`() {
        val project = newProject()
        val outsider = newUser()
        val doc = Jsoup.parse(get(project, "postform", login(outsider)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertTrue(doc.select("input#notice").isEmpty())
    }

    @Test
    fun `README로 열면 저장소의 README를 채우고 README 선택이 켜져 있다`() {
        val project = newProject(); val member = join(newUser(), project)
        GitTestSupport.commitFiles(repositories, project, mapOf("README.md" to "# 소개\r\n".toByteArray()))
        val doc = Jsoup.parse(get(project, "postform?readme=", login(member)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals("Update README.md", doc.selectFirst("title-input#title")!!.attr("value"))
        assertEquals("# 소개\r\n".trimEnd(), doc.selectFirst("textarea[name=body]")!!.text().trimEnd())
        assertTrue(doc.selectFirst("input#readme")!!.hasAttr("checked"))
        assertEquals("DOS", doc.selectFirst("input#lineEnding")!!.attr("value"))
    }

    @Test
    fun `README_markdown만 있으면 README로 열어도 본문을 채우지 않는다 (v1_6 project_readme 존재 확인)`() {
        val project = newProject(); val member = join(newUser(), project)
        GitTestSupport.commitFiles(repositories, project, mapOf("README.markdown" to "# 마크다운 확장자\n".toByteArray()))
        val doc = Jsoup.parse(get(project, "postform?readme=", login(member)).andExpect(status().isOk).andReturn().response.contentAsString)
        // v1.6은 존재 확인(readme())이 README.md/readme.md만 보므로 .markdown만 있으면 본문이 비어 있다
        assertEquals("", doc.selectFirst("textarea[name=body]")!!.text())
    }

    @Test
    fun `이슈 템플릿 편집 화면은 사이드바에서 프로젝트 설정이 활성이고 새 글과 README 편집은 게시판이 활성이다(A-561)`() {
        val project = newProject(); val member = login(join(newUser(), project))
        // 이슈 템플릿 편집은 설정 화면(프로젝트 관리자)에서만 들어가므로 관리자로 연다. 설정 항목은 관리자에게만 보인다.
        // 실제로는 프로젝트를 만든 소유자가 관리자 역할도 갖는다. 설정 항목은 프로젝트를 고칠 수 있는 사용자에게만 보인다
        val manager = login(ownerOf(project).also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MANAGER.id).get())) })
        GitTestSupport.commitFiles(repositories, project, mapOf("README.md" to "# 소개".toByteArray()))
        fun active(query: String, session: org.springframework.mock.web.MockHttpSession): String? =
            Jsoup.parse(get(project, query, session).andExpect(status().isOk).andReturn().response.contentAsString).selectFirst("nav.shell-sidebar a.nav-link.active")?.attr("href")
        assertEquals("${base(project)}/settingform", active("postform?issueTemplate=true", manager), "이슈 템플릿 편집은 설정에서만 들어가는 관리자 기능이다")
        assertEquals("${base(project)}/posts", active("postform", member), "새 글은 게시판이다")
        assertEquals("${base(project)}/posts", active("postform?readme=", member), "README 편집은 지금처럼 게시판으로 둔다")
    }

    @Test
    fun `이슈 템플릿으로 열면 안내가 있고 업로더가 없다`() {
        val project = newProject(); val owner = ownerOf(project)
        GitTestSupport.commitFiles(repositories, project, mapOf("ISSUE_TEMPLATE.md" to "템플릿 본문".toByteArray()))
        val doc = Jsoup.parse(get(project, "postform?issueTemplate=true", login(owner)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals("ISSUE_TEMPLATE.md: Project Issue Template", doc.selectFirst("title-input#title")!!.attr("value"))
        assertEquals("템플릿 본문", doc.selectFirst("textarea[name=body]")!!.text())
        assertEquals("Issue templates do not support attachments.", doc.selectFirst(".attach-wrap .help")!!.text())
        assertEquals("true", doc.selectFirst("input#issueTemplate")!!.attr("value"))
        assertTrue(doc.select("input#notice").isEmpty())
    }

    @Test
    fun `파일 경로로 열면 브랜치의 파일을 채우고 구성원만 열 수 있다`() {
        val project = newProject(); val member = join(newUser(), project)
        val actor = User(loginId = "x", name = "X", email = "x@example.com")
        repositories.openGitRepository(project).close()
        dev.yona.repository.OnlineCommit(repositories).commitTextFile(project, actor, "master", "docs/a.md", "파일 내용", "init")
        val doc = Jsoup.parse(get(project, "postform?branch=master&path=docs/a.md&edit=", login(member)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals("파일 내용", doc.selectFirst("textarea[name=body]")!!.text())
        assertEquals("Commit message", doc.selectFirst("title-input#title")!!.attr("placeholder"))
        assertEquals("master: /docs/a.md", doc.selectFirst(".file-path")!!.ownText().trim())
        assertTrue(doc.select("input.new-file-name").isEmpty())
        assertEquals("docs/a.md", doc.selectFirst("input#path")!!.attr("value")); assertEquals("master", doc.selectFirst("input#branch")!!.attr("value"))
        assertTrue(doc.select("[data-resource-type=BOARD_POST]").isEmpty())
        get(project, "postform?branch=master&path=docs/a.md", login(newUser())).andExpect(status().isForbidden)
        val create = Jsoup.parse(get(project, "postform?branch=master&path=docs/", login(member)).andReturn().response.contentAsString)
        assertTrue(create.select("input.new-file-name").isNotEmpty())
    }

    @Test
    fun `작성 폼은 로그인해야 열린다`() {
        val project = newProject()
        get(project, "postform", null).andExpect(status().is3xxRedirection)
        val secret = newProject(ProjectScope.PRIVATE)
        get(secret, "postform", login(newUser())).andExpect(status().isForbidden)
    }

    // --- 작성 ---

    @Test
    fun `글을 쓰면 번호를 받고 저장되며 그 글로 간다`() {
        val project = newProject(); val member = join(newUser(), project)
        submit(project, "posts", login(member), "title" to "[공지] 첫 글", "body" to "첫 본문", "notice" to "on").andExpect(status().isSeeOther).andExpect(redirectedUrl("${base(project)}/post/1"))
        entityManager.flush(); entityManager.clear()
        val saved = postings.findByProjectIdAndNumber(project.id!!, 1)!!
        assertEquals("[공지] 첫 글", saved.title); assertEquals("첫 본문", saved.body); assertEquals(true, saved.notice); assertEquals(false, saved.readme)
        assertEquals(member.loginId, saved.authorLoginId); assertEquals(0, saved.numOfComments)
        submit(project, "posts", login(member), "title" to "둘째", "body" to "b").andExpect(redirectedUrl("${base(project)}/post/2"))
        assertEquals(2L, projects.findById(project.id!!).get().lastPostingNumber)
        val heads = entityManager.createQuery("select count(t) from TitleHead t where t.project.id = :p", java.lang.Long::class.java).setParameter("p", project.id).singleResult.toLong()
        assertEquals(1L, heads)
    }

    @Test
    fun `조직 관리자는 프로젝트 구성원이 아니어도 공지를 저장하고 수정한다 (board-F4, v1_6은 화면은 보이나 저장과 수정이 무시되었다, 고쳤다)`() {
        val org = organizations.save(Organization(name = "bworg${++sequence}"))
        val project = projects.save(Project(owner = org.name!!, name = "wp${++sequence}", vcs = "GIT", projectScope = ProjectScope.PUBLIC, organization = org))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(project)
        val admin = newUser()
        organizationUsers.save(OrganizationUser(user = admin, organization = org, role = roles.findById(RoleType.ORG_ADMIN.id).get()))
        submit(project, "posts", login(admin), "title" to "공지", "body" to "b", "notice" to "on").andExpect(status().isSeeOther)
        entityManager.flush(); entityManager.clear()
        assertEquals(true, postings.findByProjectIdAndNumber(project.id!!, 1)!!.notice)
        submit(project, "post/1/edit", login(admin), "title" to "공지2", "body" to "b").andExpect(status().isSeeOther)
        entityManager.flush(); entityManager.clear()
        assertEquals(false, postings.findByProjectIdAndNumber(project.id!!, 1)!!.notice)
    }

    @Test
    fun `제목 오류 화면은 제출한 본문과 제목을 되돌려 준다 (board-F5, v1_6은 본문을 비우고 수정은 저장된 값으로 돌렸다, 고쳤다)`() {
        val project = newProject(); val member = join(newUser(), project)
        val create = Jsoup.parse(submit(project, "posts", login(member), "title" to "", "body" to "내가 쓴 본문 XYZ").andExpect(status().isBadRequest).andReturn().response.contentAsString)
        assertTrue(create.selectFirst("textarea[name=body]")!!.text().contains("내가 쓴 본문 XYZ"))
        val longTitle = "가".repeat(300)
        val tooLong = Jsoup.parse(submit(project, "posts", login(member), "title" to longTitle, "body" to "본문 B").andExpect(status().isBadRequest).andReturn().response.contentAsString)
        assertEquals(longTitle, tooLong.selectFirst("title-input#title")!!.attr("value"))
        post(project, member, "저장된 제목", "저장된 본문")
        val edit = Jsoup.parse(submit(project, "post/1/edit", login(member), "title" to "", "body" to "고치던 본문 QQQ").andExpect(status().isBadRequest).andReturn().response.contentAsString)
        assertTrue(edit.selectFirst("textarea[name=body]")!!.text().contains("고치던 본문 QQQ"))
    }

    @Test
    fun `글의 라벨은 같은 프로젝트의 라벨만 붙는다 (board-F11, v1_6은 다른 프로젝트 라벨도 붙었다, 고쳤다)`() {
        val project = newProject(); val member = join(newUser(), project); val other = newProject()
        post(project, member)
        val mine = labels.save(dev.yona.domain.issue.IssueLabel(name = "mine", color = "#fff", project = project))
        val foreign = labels.save(dev.yona.domain.issue.IssueLabel(name = "foreign", color = "#fff", project = other))
        val session = login(member)
        fun label(id: Long?) = mockMvc.perform(post("${base(project)}/post/1/label").session(session).contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).content("[\"$id\"]"))
        for (wrong in listOf(foreign.id, null, 999_999_999L)) {
            label(wrong).andExpect(status().isBadRequest).andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN)).andExpect(content().string("Wrong label id"))
        }
        label(mine.id).andExpect(status().isOk)
    }

    @Test
    fun `공지 선택은 구성원만 저장되고 비구성원이 보낸 공지 값은 무시한다 (v1_6은 권한을 확인하지 않았다, A-459)`() {
        val project = newProject()
        val outsider = newUser()
        submit(project, "posts", login(outsider), "title" to "t", "body" to "b", "notice" to "on").andExpect(status().isSeeOther)
        entityManager.flush(); entityManager.clear()
        assertEquals(false, postings.findByProjectIdAndNumber(project.id!!, 1)!!.notice)
        val member = join(newUser(), project)
        submit(project, "posts", login(member), "title" to "t2", "body" to "b", "notice" to "on").andExpect(status().isSeeOther)
        entityManager.flush(); entityManager.clear()
        assertEquals(true, postings.findByProjectIdAndNumber(project.id!!, 2)!!.notice)
    }

    @Test
    fun `공지 권한이 없는 작성자가 글을 고쳐도 공지 여부는 그대로이다 (A-459)`() {
        // 구성원이었던 작성자가 구성원에서 빠졌어도 작성자는 자기 글을 고칠 수 있다. 이때 공지 값을 바꿀 수는 없다
        val project = newProject(); val author = newUser()
        val p = post(project, author, notice = true)
        submit(project, "post/1/edit", login(author), "title" to "고침", "body" to "본문").andExpect(status().isSeeOther)
        val saved = reload(p)
        assertEquals("고침", saved.title); assertEquals(true, saved.notice)
        val q = post(project, author, number = 2, notice = false)
        submit(project, "post/2/edit", login(author), "title" to "고침2", "body" to "본문", "notice" to "on").andExpect(status().isSeeOther)
        assertEquals(false, reload(q).notice)
    }

    @Test
    fun `읽을 수 없는 글의 수정 요청은 입력 오류보다 먼저 403이다 (저장된 제목과 본문을 돌려주지 않는다, A-459)`() {
        val secret = newProject(ProjectScope.PRIVATE); post(secret, null, "극비 제목", "극비 본문")
        val response = submit(secret, "post/1/edit", login(newUser()), "title" to "", "body" to "x").andExpect(status().isForbidden).andReturn().response.contentAsString
        assertTrue(!response.contains("극비 제목") && !response.contains("극비 본문"))
    }

    @Test
    fun `제목이 없으면 400으로 폼을 다시 보여 준다`() {
        val project = newProject(); val member = join(newUser(), project)
        val doc = Jsoup.parse(submit(project, "posts", login(member), "title" to "", "body" to "b").andExpect(status().isBadRequest).andReturn().response.contentAsString)
        assertEquals("This field is required", doc.selectFirst("div.message div")!!.text())
        assertEquals(0, postings.findAll().size)
    }

    @Test
    fun `본문이 오지 않으면 413이다`() {
        val project = newProject(); val member = join(newUser(), project)
        submit(project, "posts", login(member), "title" to "t").andExpect(status().isPayloadTooLarge)
    }

    @Test
    fun `쓸 수 없는 사용자는 403이다`() {
        val secret = newProject(ProjectScope.PRIVATE)
        submit(secret, "posts", login(newUser()), "title" to "t", "body" to "b").andExpect(status().isForbidden)
        submit(newProject(), "posts", null, "title" to "t", "body" to "b").andExpect(status().isForbidden)
    }

    @Test
    fun `임시 첨부는 글로 옮겨지고 새 글 활동이 발행된다`() {
        val project = newProject(); val member = join(newUser(), project)
        val temp = attachments.save(Attachment(name = "a.txt", hash = "h-${System.nanoTime()}", containerType = ResourceType.USER, containerId = member.id!!, mimeType = "text/plain", size = 1L, createdDate = Date(), ownerLoginId = member.loginId))
        submit(project, "posts", login(member), "title" to "t", "body" to "b", "temporaryUploadFiles" to temp.id.toString()).andExpect(status().isSeeOther)
        entityManager.flush(); entityManager.clear()
        val saved = postings.findByProjectIdAndNumber(project.id!!, 1)!!
        assertEquals(saved.id, attachments.findById(temp.id!!).get().containerId)
        assertEquals(1, events.stream(dev.yona.domain.board.PostingCreatedActivity::class.java).count())
    }

    @Test
    fun `README로 쓰면 저장소에 README md를 커밋하고 프로젝트 홈으로 간다`() {
        val project = newProject(); val member = join(newUser(), project)
        submit(project, "posts", login(member), "title" to "Update README.md", "body" to "# 새 소개", "readme" to "on").andExpect(status().isSeeOther).andExpect(redirectedUrl(base(project)))
        assertEquals(mapOf("README.md" to "# 새 소개\n"), headFiles(project))
        entityManager.flush(); entityManager.clear()
        assertEquals(true, postings.findByProjectIdAndNumber(project.id!!, 1)!!.readme)
    }

    @Test
    fun `이미 README 글이 있으면 그 글을 수정한다`() {
        val project = newProject(); val member = join(newUser(), project)
        val existing = post(project, member, "README", "옛 본문", number = 1, readme = true)
        submit(project, "posts", login(member), "title" to "새 제목", "body" to "새 본문", "readme" to "on").andExpect(status().isSeeOther).andExpect(redirectedUrl("${base(project)}/post/1"))
        val saved = reload(existing)
        assertEquals("새 본문", saved.body); assertEquals("새 제목", saved.title)
        assertEquals(1, postings.findAll().size)
        assertEquals("새 본문\n", headFiles(project)["README.md"])
    }

    @Test
    fun `이슈 템플릿은 프로젝트 관리자와 사이트 관리자만 저장하고 구성원과 외부인은 막는다(R-167, A-565)`() {
        val project = newProject()
        fun save(session: MockHttpSession, text: String) = submit(project, "posts", session, "title" to "t", "body" to text, "issueTemplate" to "true")
        save(login(newUser()), "외부인").andExpect(status().isForbidden)
        save(login(join(newUser(), project)), "구성원").andExpect(status().isForbidden)
        val manager = newUser().also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MANAGER.id).get())) }
        assertEquals(emptyMap(), headFiles(project), "막힌 요청은 저장소를 바꾸지 않는다")
        save(login(manager), "프로젝트 관리자").andExpect(status().isSeeOther)
        assertEquals(mapOf("ISSUE_TEMPLATE.md" to "프로젝트 관리자\n"), headFiles(project))
        val second = newUser().also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MANAGER.id).get())) }
        save(login(second), "두 번째 프로젝트 관리자").andExpect(status().isSeeOther)
        save(login(ownerOf(project)), "소유자").andExpect(status().isSeeOther)
        assertEquals(mapOf("ISSUE_TEMPLATE.md" to "소유자\n"), headFiles(project))
        save(login(newUser().also { siteAdmins.save(SiteAdmin(admin = it)) }), "사이트 관리자").andExpect(status().isSeeOther)
        assertEquals(mapOf("ISSUE_TEMPLATE.md" to "사이트 관리자\n"), headFiles(project))
    }

    @Test
    fun `이슈 템플릿 편집 화면도 프로젝트 관리자와 사이트 관리자만 열 수 있다(A-565)`() {
        val project = newProject()
        get(project, "postform?issueTemplate=true", login(join(newUser(), project))).andExpect(status().isForbidden)
        val manager = newUser().also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MANAGER.id).get())) }
        get(project, "postform?issueTemplate=true", login(manager)).andExpect(status().isOk)
    }

    @Test
    fun `조직 프로젝트의 이슈 템플릿은 조직 관리자가 소유자로서 저장한다(A-565)`() {
        val org = organizations.save(Organization(name = "bwtpl${++sequence}"))
        val project = projects.save(Project(owner = org.name, name = "tp$sequence", vcs = "GIT", projectScope = ProjectScope.PUBLIC, organization = org))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(project)
        val admin = newUser().also { organizationUsers.save(OrganizationUser(user = it, organization = org, role = roles.findById(RoleType.ORG_ADMIN.id).get())) }
        val member = newUser().also { organizationUsers.save(OrganizationUser(user = it, organization = org, role = roles.findById(RoleType.ORG_MEMBER.id).get())) }
        submit(project, "posts", login(member), "title" to "t", "body" to "조직원", "issueTemplate" to "true").andExpect(status().isForbidden)
        submit(project, "posts", login(admin), "title" to "t", "body" to "조직 관리자", "issueTemplate" to "true").andExpect(status().isSeeOther)
        assertEquals(mapOf("ISSUE_TEMPLATE.md" to "조직 관리자\n"), headFiles(project))
    }

    @Test
    fun `이슈 템플릿이면 ISSUE_TEMPLATE md를 커밋하고 글은 저장하지 않는다`() {
        val project = newProject(); val owner = ownerOf(project)
        submit(project, "posts", login(owner), "title" to "msg", "body" to "템플릿", "issueTemplate" to "true").andExpect(status().isSeeOther).andExpect(redirectedUrl(base(project)))
        assertEquals(mapOf("ISSUE_TEMPLATE.md" to "템플릿\n"), headFiles(project))
        assertEquals(0, postings.findAll().size)
    }

    @Test
    fun `경로가 있으면 구성원은 그 경로에 커밋하고 코드 화면으로 간다`() {
        val project = newProject(); val member = join(newUser(), project)
        submit(project, "posts", login(member), "title" to "Add a.md", "body" to "a\r\nb", "path" to "docs/한글 a.md", "branch" to "master", "lineEnding" to "UNIX")
            .andExpect(status().isSeeOther).andExpect(redirectedUrl("${base(project)}/code/master/docs/%ED%95%9C%EA%B8%80%20a.md"))
        assertEquals(mapOf("docs/한글 a.md" to "a\nb"), headFiles(project))
        assertEquals(0, postings.findAll().size)
    }

    @Test
    fun `웹에서 커밋하면 푸시와 같이 풀 리퀘스트를 다시 검사하고 이슈 언급과 새 커밋 알림을 남긴다 (D-160)`() {
        val project = newProject(); val member = join(newUser(), project); val session = login(member)
        dev.yona.support.GitTestSupport.pushCommits(repositories, project, dev.yona.support.GitTestSupport.TestCommit("기반", mapOf("a.txt" to "a\n".toByteArray())))
        dev.yona.support.GitTestSupport.appendCommits(repositories, project, dev.yona.support.GitTestSupport.TestCommit("변경", mapOf("b.txt" to "b\n".toByteArray())), branch = "feature")
        val issue = dev.yona.domain.issue.Issue(project = project, number = 7, title = "i", body = "b", state = dev.yona.domain.enumeration.State.OPEN, authorId = member.id, authorLoginId = member.loginId, createdDate = Date(), updatedDate = Date()).also { entityManager.persist(it) }
        val pr = dev.yona.domain.pullrequest.PullRequest(title = "요청", number = 1, state = dev.yona.domain.enumeration.State.OPEN, contributor = member, toProject = project, fromProject = project, fromBranch = "refs/heads/feature", toBranch = "refs/heads/master").also { entityManager.persist(it); entityManager.flush() }
        fun head(ref: String) = repositories.openGitRepository(project).use { it.exactRef(ref).objectId.name }
        val before = head("refs/heads/feature")
        submit(project, "posts", session, "title" to "고침 #7", "body" to "새 내용", "path" to "b.txt", "branch" to "feature").andExpect(status().isSeeOther)
        val pushed = events.stream(dev.yona.domain.notification.CommitsPushedActivity::class.java).toList().single()
        val commit = head("refs/heads/feature"); assertTrue(commit != before)
        assertEquals(listOf("refs/heads/feature"), pushed.refNames); assertEquals(listOf(commit), pushed.commits.map { it.id }); assertEquals(member.id, pushed.sender.id)
        entityManager.flush(); entityManager.clear()
        assertEquals(commit, entityManager.find(dev.yona.domain.pullrequest.PullRequest::class.java, pr.id).checkedCommitId)
        assertEquals(listOf(commit), entityManager.createQuery("select e.newValue from IssueEvent e where e.issue.id = :id and e.eventType = dev.yona.domain.enumeration.EventType.ISSUE_REFERRED_FROM_COMMIT", String::class.java).setParameter("id", issue.id).resultList)
        assertTrue(projects.findById(project.id!!).get().lastPushedDate != null)
        // README 글과 거절된 저장
        submit(project, "posts", session, "title" to "README", "body" to "# 소개", "readme" to "on").andExpect(status().isSeeOther)
        assertEquals(listOf("refs/heads/feature", "refs/heads/master"), events.stream(dev.yona.domain.notification.CommitsPushedActivity::class.java).toList().flatMap { it.refNames })
        submit(project, "posts", session, "title" to "t", "body" to "x", "path" to "b.txt", "branch" to "feature", "baseCommit" to before).andExpect(status().isConflict)
        assertEquals(2, events.stream(dev.yona.domain.notification.CommitsPushedActivity::class.java).count(), "커밋하지 않았으면 알리지 않는다")
    }

    @Test
    fun `경로가 있으면 커밋할 수 없는 사람의 저장은 글을 만들지 않고 403이다`() {
        // v1.6은 구성원이 아니면 파일 내용을 일반 글로 올렸다
        val project = newProject()
        val outsider = newUser()
        submit(project, "posts", login(outsider), "title" to "t", "body" to "b", "path" to "docs/a.md", "branch" to "master").andExpect(status().isForbidden)
        assertEquals(0, postings.findAll().size); assertTrue(headFiles(project).isEmpty())
    }

    @Test
    fun `파일 편집 화면을 열 수 있는 조직 관리자와 사이트 관리자는 저장하면 커밋된다`() {
        // 화면은 커밋 권한으로 열고 저장은 직접 구성원만 커밋해, 나머지는 파일 내용이 게시판의 글로 올라갔다
        val org = organizations.save(Organization(name = "bworg${++sequence}"))
        val project = projects.save(Project(owner = org.name, name = "fp$sequence", vcs = "GIT", projectScope = ProjectScope.PUBLIC, organization = org))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(project)
        val orgAdmin = newUser().also { organizationUsers.save(OrganizationUser(user = it, organization = org, role = roles.findById(RoleType.ORG_ADMIN.id).get())) }
        val siteAdmin = newUser().also { siteAdmins.save(dev.yona.domain.user.SiteAdmin(admin = it)) }
        for ((user, body) in listOf(orgAdmin to "조직 관리자", siteAdmin to "사이트 관리자")) {
            val session = login(user)
            get(project, "postform?path=a.txt&branch=master", session).andExpect(status().isOk)
            submit(project, "posts", session, "title" to "t", "body" to body, "path" to "a.txt", "branch" to "master").andExpect(status().isSeeOther).andExpect(redirectedUrl("${base(project)}/code/master/a.txt"))
            assertEquals(body, headFiles(project)["a.txt"])
        }
        assertEquals(0, postings.findAll().size)
    }

    @Test
    fun `새 파일의 이름을 적지 않으면 글로 올리지 않고 이름 칸을 다시 보인다`() {
        // 저장소 최상위의 새 파일 화면은 이름을 적기 전까지 경로가 비어 있어, 저장하면 파일 내용이 게시판의 글이 되었다
        val project = newProject(); val member = join(newUser(), project)
        for (path in listOf("", "docs/")) {
            val form = Jsoup.parse(submit(project, "posts", login(member), "title" to "커밋", "body" to "파일 내용", "path" to path, "branch" to "master").andExpect(status().isBadRequest).andReturn().response.contentAsString)
            assertTrue("파일 내용" in form.html()); assertEquals(1, form.select("input.new-file-name").size); assertEquals(1, form.select(".commit-error").size)
            assertEquals(path, form.selectFirst("input#path")!!.attr("value"))
        }
        assertEquals(0, postings.findAll().size); assertTrue(headFiles(project).isEmpty())
    }

    @Test
    fun `README 편집 화면도 커밋할 수 있는 사람에게만 열린다`() {
        val project = newProject()
        get(project, "postform?readme=true", login(newUser())).andExpect(status().isForbidden)
        get(project, "postform?readme=true", login(join(newUser(), project))).andExpect(status().isOk)
    }

    @Test
    fun `HEAD로 연 파일은 기본 브랜치에서 고치고 저장한다`() {
        val project = newProject(); val member = join(newUser(), project); val session = login(member)
        val branch = repositories.defaultBranch(project).removePrefix("refs/heads/"); val online = dev.yona.repository.OnlineCommit(repositories)
        online.commitTextFile(project, member, branch, "a.txt", "처음", "init")
        val form = Jsoup.parse(get(project, "postform?path=a.txt&branch=HEAD&edit=true", session).andExpect(status().isOk).andReturn().response.contentAsString)
        // 화면을 연 뒤 기본 브랜치가 바뀌어도 처음 연 브랜치에 저장하도록 이름을 정해서 보낸다
        assertEquals(branch, form.selectFirst("input#branch")!!.attr("value")); assertEquals(online.baseOf(project), form.selectFirst("input[name=baseCommit]")!!.attr("value"))
        submit(project, "posts", session, "title" to "t", "body" to "고침", "path" to "a.txt", "branch" to "HEAD").andExpect(status().isSeeOther).andExpect(redirectedUrl("${base(project)}/code/$branch/a.txt"))
        assertEquals("고침", headFiles(project)["a.txt"])
        // 이름을 바꿔 불러도 보호 규칙은 기본 브랜치의 것이다
        protect(project) { pattern = branch; requirePullRequest = true }
        submit(project, "posts", session, "title" to "t", "body" to "우회", "path" to "a.txt", "branch" to "HEAD").andExpect(status().isForbidden)
        assertEquals("고침", headFiles(project)["a.txt"])
    }

    @Test
    fun `브랜치와 이름이 같은 태그가 있어도 편집 화면은 브랜치의 내용을 연다`() {
        val project = newProject(); val member = join(newUser(), project); val online = dev.yona.repository.OnlineCommit(repositories)
        online.commitTextFile(project, member, "master", "a.txt", "태그의 내용", "init")
        dev.yona.support.GitTestSupport.createRef(repositories, project, "refs/tags/master")
        online.commitTextFile(project, member, "master", "a.txt", "브랜치의 내용", "둘째")
        val form = Jsoup.parse(get(project, "postform?path=a.txt&branch=master&edit=true", login(member)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals("브랜치의 내용", form.selectFirst("textarea[name=body]")!!.text())
    }

    // --- 수정 폼 ---

    @Test
    fun `수정 폼의 값과 단추`() {
        val project = newProject(); val author = join(newUser(), project)
        post(project, author, "제목", "본문", notice = true)
        val doc = Jsoup.parse(get(project, "post/1/editform", login(author)).andExpect(status().isOk).andReturn().response.contentAsString)
        val form = doc.selectFirst("form[action=${base(project)}/post/1/edit]")!!
        assertEquals("제목", form.selectFirst("input#title")!!.attr("value"))
        assertEquals("본문", form.selectFirst("textarea[name=body]")!!.text())
        assertTrue(form.selectFirst("input#notice")!!.hasAttr("checked"))
        assertTrue(form.select("input#notificationMail").isNotEmpty())
        assertTrue(form.select(".actions button.ybtn-success").isNotEmpty(), "저장 단추는 테마색이다(A-573)")
        assertTrue(form.select("label[for=title]").isEmpty(), "제목 라벨은 없앴다(A-573)"); assertEquals("Title", form.selectFirst("input#title")!!.attr("aria-label"), "라벨을 없애도 화면 읽기 도구에는 이름이 남는다")
        assertTrue(form.select(".right-txt input#notificationMail").isNotEmpty() && form.select(".actions input#notificationMail").isEmpty(), "수정 알림 체크는 공지, README 체크와 같은 줄 묶음에 있다(A-573)")
        assertTrue(doc.select("script").any { "board.Write" in it.data() && "\"edit\"" in it.data() })
    }

    @Test
    fun `수정할 수 없으면 저장 단추가 없고 알림 메일 선택은 작성자만 있다`() {
        val project = newProject(); val author = join(newUser(), project); val member = join(newUser(), project)
        post(project, author)
        val reader = Jsoup.parse(get(project, "post/1/editform", login(newUser())).andExpect(status().isOk).andReturn().response.contentAsString)
        assertTrue(reader.select(".actions button.ybtn-success").isEmpty()); assertTrue(reader.select("input#notificationMail").isEmpty())
        val other = Jsoup.parse(get(project, "post/1/editform", login(member)).andReturn().response.contentAsString)
        assertTrue(other.select("input#notificationMail").isEmpty()); assertTrue(other.select(".actions button.ybtn-success").isNotEmpty())
    }

    @Test
    fun `README 글의 수정 폼은 저장소 README를 본문으로 보여 준다`() {
        val project = newProject(); val member = join(newUser(), project)
        GitTestSupport.commitFiles(repositories, project, mapOf("README.md" to "저장소 본문".toByteArray()))
        post(project, member, "README", "옛 본문", readme = true)
        val doc = Jsoup.parse(get(project, "post/1/editform", login(member)).andReturn().response.contentAsString)
        assertEquals("저장소 본문", doc.selectFirst("textarea[name=body]")!!.text())
        assertTrue(doc.selectFirst("input#readme")!!.hasAttr("checked"))
        assertTrue(doc.select("input#notificationMail").isEmpty())
    }

    @Test
    fun `수정 폼의 없는 글은 404이고 읽을 수 없으면 403이다`() {
        val project = newProject()
        get(project, "post/9/editform", login(newUser())).andExpect(status().isNotFound)
        val secret = newProject(ProjectScope.PRIVATE); post(secret, null)
        get(secret, "post/1/editform", login(newUser())).andExpect(status().isForbidden)
    }

    // --- 수정 ---

    @Test
    fun `수정하면 값과 이력이 바뀌고 글로 돌아온다`() {
        val project = newProject(); val author = join(newUser(), project)
        val p = post(project, author, "옛 제목", "옛 본문")
        submit(project, "post/1/edit", login(author), "title" to "새 제목", "body" to "새 본문").andExpect(status().isSeeOther).andExpect(redirectedUrl("${base(project)}/post/1"))
        val saved = reload(p)
        assertEquals("새 제목", saved.title); assertEquals("새 본문", saved.body); assertEquals(false, saved.notice)
        assertEquals(author.id, saved.updatedByAuthorId); assertTrue(saved.updatedDate!!.after(Date(1_700_000_000_000L)))
        assertTrue(saved.history!!.contains("history-made-by") && saved.history!!.contains("diff-added"))
        assertEquals(Date(1_700_000_000_000L), saved.createdDate); assertEquals(author.loginId, saved.authorLoginId)
    }

    @Test
    fun `공지를 해제할 수 있다`() {
        val project = newProject(); val author = join(newUser(), project)
        val p = post(project, author, notice = true)
        submit(project, "post/1/edit", login(author), "title" to "t", "body" to "본문").andExpect(status().isSeeOther)
        assertEquals(false, reload(p).notice)
    }

    @Test
    fun `본문이 같으면 이력을 쌓지 않는다`() {
        val project = newProject(); val author = join(newUser(), project)
        val p = post(project, author, "t", "본문")
        submit(project, "post/1/edit", login(author), "title" to "바뀐 제목", "body" to "본문").andExpect(status().isSeeOther)
        assertNull(reload(p).history)
    }

    @Test
    fun `알림 메일을 고르거나 작성자가 아니면 수정 활동을 발행한다`() {
        val project = newProject(); val author = join(newUser(), project); val other = join(newUser(), project)
        post(project, author)
        submit(project, "post/1/edit", login(author), "title" to "t", "body" to "b1").andExpect(status().isSeeOther)
        assertEquals(0, events.stream(dev.yona.domain.board.PostingUpdatedActivity::class.java).count())
        submit(project, "post/1/edit", login(author), "title" to "t", "body" to "b2", "notificationMail" to "yes").andExpect(status().isSeeOther)
        submit(project, "post/1/edit", login(other), "title" to "t", "body" to "b3").andExpect(status().isSeeOther)
        val updates = events.stream(dev.yona.domain.board.PostingUpdatedActivity::class.java).toList()
        assertEquals(listOf("b1", "b2"), updates.map { it.oldBody })
    }

    @Test
    fun `제목 머리말 개수를 새 제목으로 옮긴다`() {
        val project = newProject(); val author = join(newUser(), project)
        submit(project, "posts", login(author), "title" to "[a] 글", "body" to "b")
        submit(project, "post/1/edit", login(author), "title" to "[b] 글", "body" to "b").andExpect(status().isSeeOther)
        val keywords = entityManager.createQuery("select t.headKeyword from TitleHead t where t.project.id = :p", String::class.java).setParameter("p", project.id).resultList
        assertEquals(listOf("b"), keywords)
    }

    @Test
    fun `수정 오류와 권한`() {
        val project = newProject(); val author = join(newUser(), project)
        val p = post(project, author, "t", "b")
        submit(project, "post/1/edit", login(author), "title" to "", "body" to "b").andExpect(status().isBadRequest)
        submit(project, "post/1/edit", login(author), "title" to "t").andExpect(status().isPayloadTooLarge)
        submit(project, "post/1/edit", login(newUser()), "title" to "x", "body" to "y").andExpect(status().isForbidden)
        submit(project, "post/9/edit", login(author), "title" to "x", "body" to "y").andExpect(status().isNotFound)
        assertEquals("t", reload(p).title)
    }

    @Test
    fun `README로 지정해 수정하면 저장소 README도 커밋하고 다른 README 글의 표시를 푼다`() {
        val project = newProject(); val member = join(newUser(), project)
        val old = post(project, member, "README", "옛", number = 1, readme = true)
        val target = post(project, member, "다른 글", "본문", number = 2)
        submit(project, "post/2/edit", login(member), "title" to "msg", "body" to "# 새 README", "readme" to "on").andExpect(status().isSeeOther)
        assertEquals("# 새 README\n", headFiles(project)["README.md"])
        assertEquals(false, reload(old).readme); assertEquals(true, reload(target).readme)
    }

    // --- 삭제 ---

    @Test
    fun `글을 지우면 목록으로 가고 댓글과 첨부도 지운다`() {
        val project = newProject(); val member = join(newUser(), project)
        val p = post(project, member)
        mockMvc.perform(delete("${base(project)}/post/1/delete").session(login(member))).andExpect(status().isSeeOther).andExpect(header().string("Location", "${base(project)}/posts"))
        entityManager.flush(); entityManager.clear()
        assertNull(postings.findById(p.id!!).orElse(null))
        assertEquals(1, events.stream(dev.yona.domain.board.PostingDeletedActivity::class.java).count())
    }

    @Test
    fun `Ajax로 지우면 204와 목록 주소이다`() {
        val project = newProject(); val member = join(newUser(), project)
        post(project, member)
        mockMvc.perform(delete("${base(project)}/post/1/delete").session(login(member)).header("X-Requested-With", "XMLHttpRequest"))
            .andExpect(status().isNoContent).andExpect(header().string("Location", "${base(project)}/posts"))
    }

    @Test
    fun `남의 게시글은 구성원도 지울 수 없고 작성자만 지운다 (X-36, D-48)`() {
        val project = newProject(); val author = join(newUser(), project); val member = join(newUser(), project)
        post(project, author)
        mockMvc.perform(delete("${base(project)}/post/1/delete").session(login(member))).andExpect(status().isForbidden)
        assertEquals(1, postings.findAll().size)
        mockMvc.perform(delete("${base(project)}/post/1/delete").session(login(author))).andExpect(status().is3xxRedirection)
        assertEquals(0, postings.findAll().size)
    }

    @Test
    fun `삭제 권한이 없으면 403이다`() {
        val project = newProject(); val author = join(newUser(), project)
        post(project, author)
        mockMvc.perform(delete("${base(project)}/post/1/delete").session(login(newUser()))).andExpect(status().isForbidden)
        mockMvc.perform(delete("${base(project)}/post/9/delete").session(login(author))).andExpect(status().isNotFound)
        assertEquals(1, postings.findAll().size)
    }

    // --- 온라인 커밋의 권한과 브랜치 보호 (A-690, A-691) ---

    private fun protect(project: Project, change: dev.yona.domain.project.Ruleset.() -> Unit) {
        val rule = rulesets.save(dev.yona.domain.project.Ruleset(project = project, name = "규칙", pattern = "*", createdDate = Date()).apply { blockForcePushes = false }.apply(change))
        project.rulesets.add(rule)
    }

    @Test
    fun `README는 코드를 바꿀 수 있는 사람만 새 글이나 수정으로 커밋한다 (R-167)`() {
        val project = newProject(); val outsider = newUser()
        submit(project, "posts", login(outsider), "title" to "t", "body" to "외부인", "readme" to "on").andExpect(status().isForbidden)
        val own = post(project, outsider)
        submit(project, "post/1/edit", login(outsider), "title" to "t", "body" to "외부인", "readme" to "on").andExpect(status().isForbidden)
        assertTrue(headFiles(project).isEmpty()); assertEquals("본문", reload(own).body); assertEquals(1, postings.findAll().size)
    }

    @Test
    fun `풀 리퀘스트를 요구하는 브랜치에는 웹에서 바로 커밋하지 못하고 쓴 내용은 남는다`() {
        val project = newProject(); val member = join(newUser(), project)
        val branch = repositories.defaultBranch(project).removePrefix("refs/heads/")
        dev.yona.repository.OnlineCommit(repositories).commitTextFile(project, member, branch, "a.txt", "처음", "init")
        protect(project) { requirePullRequest = true; bypassAdmins = true }
        val form = Jsoup.parse(submit(project, "posts", login(member), "title" to "커밋 제목", "body" to "고친 내용", "path" to "a.txt", "branch" to branch).andExpect(status().isForbidden).andReturn().response.contentAsString)
        assertTrue("고친 내용" in form.html()); assertTrue(form.select(".commit-error").text().isNotBlank())
        // 폼이 함께 보내는 빈 숨은 값 때문에 다른 종류의 작성 화면이 되지 않는다
        val redrawn = { path: String -> Jsoup.parse(submit(project, "posts", login(member), "title" to "", "body" to "b", "path" to path, "branch" to if (path.isEmpty()) "" else branch, "issueTemplate" to "").andExpect(status().isBadRequest).andReturn().response.contentAsString) }
        assertEquals(0, redrawn("a.txt").select(".help-droppable").size); assertEquals(1, redrawn("a.txt").select(".file-path").size); assertEquals(0, redrawn("").select(".file-path").size)
        submit(project, "posts", login(member), "title" to "t", "body" to "소개", "readme" to "on").andExpect(status().isForbidden)
        assertEquals(mapOf("a.txt" to "처음"), headFiles(project)); assertEquals(0, postings.findAll().size)
        // 바이패스를 허용한 규칙은 프로젝트 관리자가 푸시와 같이 우회한다
        val manager = newUser().also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MANAGER.id).get())) }
        submit(project, "posts", login(manager), "title" to "t", "body" to "관리자", "path" to "a.txt", "branch" to branch).andExpect(status().isSeeOther)
        assertEquals("관리자", headFiles(project)["a.txt"])
    }

    @Test
    fun `서명 커밋을 요구하는 브랜치와 이슈 템플릿 경로도 구성원의 웹 커밋을 막는다`() {
        val project = newProject(); val member = join(newUser(), project)
        val branch = repositories.defaultBranch(project).removePrefix("refs/heads/")
        submit(project, "posts", login(member), "title" to "t", "body" to "x", "path" to "ISSUE_TEMPLATE.md", "branch" to branch).andExpect(status().isForbidden)
        assertTrue(headFiles(project).isEmpty())
        protect(project) { requireSignedCommits = true }
        submit(project, "posts", login(member), "title" to "t", "body" to "x", "path" to "a.txt", "branch" to branch).andExpect(status().isForbidden)
        assertTrue(headFiles(project).isEmpty())
    }

    @Test
    fun `커밋하지 못하면 글을 저장하지 않고 쓴 내용과 함께 알린다`() {
        val project = newProject(); val member = join(newUser(), project)
        val lock = repositories.openGitRepository(project).use { java.io.File(it.directory, repositories.defaultBranch(project) + ".lock") }
        lock.parentFile.mkdirs(); lock.createNewFile()
        val html = submit(project, "posts", login(member), "title" to "t", "body" to "잃으면 안 되는 글", "readme" to "on").andExpect(status().isConflict).andReturn().response.contentAsString
        lock.delete()
        assertTrue("잃으면 안 되는 글" in html); assertEquals(0, postings.findAll().size)
    }

    @Test
    fun `브랜치 이름을 돌려 써도 보호 규칙을 피하지 못한다`() {
        val project = newProject(); val member = join(newUser(), project)
        val branch = repositories.defaultBranch(project).removePrefix("refs/heads/")
        dev.yona.repository.OnlineCommit(repositories).commitTextFile(project, member, branch, "a.txt", "처음", "init")
        repositories.openGitRepository(project).use { org.eclipse.jgit.api.Git(it).packRefs().setAll(true).call() }
        protect(project) { pattern = branch; requirePullRequest = true }
        for (bad in listOf("./$branch", "/$branch", "x/../$branch")) {
            submit(project, "posts", login(member), "title" to "t", "body" to "evil", "path" to "a.txt", "branch" to bad).andExpect(status().isConflict)
        }
        assertEquals(mapOf("a.txt" to "처음"), headFiles(project))
    }

    @Test
    fun `저장하지 못해 다시 그린 화면은 줄바꿈과 경로와 선택을 유지한다`() {
        val project = newProject(); val member = join(newUser(), project); val session = login(member)
        val lock = repositories.openGitRepository(project).use { java.io.File(it.directory, repositories.defaultBranch(project) + ".lock") }
        lock.parentFile.mkdirs(); lock.createNewFile()
        val branch = repositories.defaultBranch(project).removePrefix("refs/heads/")
        val form = Jsoup.parse(submit(project, "posts", session, "title" to "t", "body" to "a\r\nb", "path" to "src/Main.kt", "branch" to branch, "lineEnding" to "UNIX").andExpect(status().isConflict).andReturn().response.contentAsString)
        assertEquals("UNIX", form.selectFirst("input#lineEnding")!!.attr("value")); assertEquals("src/Main.kt", form.selectFirst("input#path")!!.attr("value")); assertTrue(form.select(".new-file-name").isEmpty())
        post(project, member)
        val edit = Jsoup.parse(submit(project, "post/1/edit", session, "title" to "t", "body" to "b", "readme" to "on", "notice" to "on").andExpect(status().isConflict).andReturn().response.contentAsString)
        lock.delete()
        assertTrue(edit.selectFirst("input#readme")!!.hasAttr("checked")); assertTrue(edit.selectFirst("input#notice")!!.hasAttr("checked"))
    }

    @Test
    fun `편집 화면을 연 뒤 같은 파일이 바뀌었으면 저장하지 않고 쓴 내용과 기준을 유지한다`() {
        val project = newProject(); val member = join(newUser(), project); val session = login(member)
        val branch = repositories.defaultBranch(project).removePrefix("refs/heads/"); val online = dev.yona.repository.OnlineCommit(repositories)
        online.commitTextFile(project, member, branch, "README.md", "처음", "init"); online.commitTextFile(project, member, branch, "a.txt", "처음", "init")
        post(project, member, readme = true)
        fun base(path: String) = Jsoup.parse(get(project, path, session).andExpect(status().isOk).andReturn().response.contentAsString).selectFirst("input[name=baseCommit]")!!.attr("value")
        val opened = base("postform?path=a.txt&branch=$branch&edit=true"); val readme = base("postform?readme=true"); val edited = base("post/1/editform")
        assertEquals(setOf(online.baseOf(project)), setOf(opened, readme, edited))
        online.commitTextFile(project, member, branch, "a.txt", "을의 변경", "을"); online.commitTextFile(project, member, branch, "README.md", "을의 변경", "을")
        val rejected = Jsoup.parse(submit(project, "posts", session, "title" to "t", "body" to "갑의 본문", "path" to "a.txt", "branch" to branch, "baseCommit" to opened).andExpect(status().isConflict).andReturn().response.contentAsString)
        assertTrue("갑의 본문" in rejected.html()); assertEquals(opened, rejected.selectFirst("input[name=baseCommit]")!!.attr("value"))
        submit(project, "posts", session, "title" to "t", "body" to "갑의 본문", "readme" to "on", "baseCommit" to readme).andExpect(status().isConflict)
        val again = Jsoup.parse(submit(project, "post/1/edit", session, "title" to "t", "body" to "갑의 본문", "readme" to "on", "baseCommit" to edited).andExpect(status().isConflict).andReturn().response.contentAsString)
        assertEquals(edited, again.selectFirst("input[name=baseCommit]")!!.attr("value"))
        assertEquals(mapOf("README.md" to "을의 변경", "a.txt" to "을의 변경"), headFiles(project))
        // 기준을 보내지 않거나 비워 보내는 옛 요청은 전과 같이 받는다
        submit(project, "posts", session, "title" to "t", "body" to "갑", "path" to "a.txt", "branch" to branch, "baseCommit" to "").andExpect(status().isSeeOther)
        assertEquals("갑", headFiles(project)["a.txt"])
    }

    @Test
    fun `이슈 템플릿을 저장할 수 없는 저장소에서는 폼과 저장을 400으로 거절한다`() {
        val project = newProject(git = false); val session = login(ownerOf(project).also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MANAGER.id).get())) })
        get(project, "postform?issueTemplate=true", session).andExpect(status().isBadRequest)
        submit(project, "posts", session, "title" to "t", "body" to "템플릿", "issueTemplate" to "true").andExpect(status().isBadRequest)
        assertEquals(0, postings.count())
    }

    @Test
    fun `Mercurial의 옛 커밋에 단 이름표에 웹으로 커밋해 이슈 템플릿을 되돌리지 못한다`() {
        org.junit.jupiter.api.Assumptions.assumeTrue(HgTestSupport.available, "hg가 설치되어 있어야 한다")
        val n = ++sequence
        val project = projects.save(Project(owner = "wo$n", name = "wp$n", vcs = "Mercurial", projectScope = ProjectScope.PUBLIC))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(project)
        val dir = hgRepositories.directoryOf(project.owner!!, project.name!!)
        HgTestSupport.commit(dir, "처음", mapOf("README.md" to "처음\n", "ISSUE_TEMPLATE.md" to "옛 템플릿\n")); HgTestSupport.bookmark(dir, "old", "0")
        HgTestSupport.commit(dir, "관리자의 템플릿", mapOf("ISSUE_TEMPLATE.md" to "새 템플릿\n"), "2026-11-02 10:00 +0900"); HgTestSupport.bookmark(dir, "same", "tip")
        HgTestSupport.hg(dir, "phase", "-p", "-r", "all()")
        fun template() = HgTestSupport.hg(dir, "cat", "-r", "default", "ISSUE_TEMPLATE.md")
        fun save(who: User, branch: String) = submit(project, "posts", login(who), "title" to "고친다", "body" to "새 소개", "path" to "README.md", "branch" to branch)
        val member = join(newUser(), project)
        save(member, "old").andExpect(status().isForbidden); assertEquals("새 템플릿\n", template())
        // 템플릿을 버리지 않는 커밋과 템플릿을 바꿀 수 있는 사람의 커밋은 받는다
        save(member, "same").andExpect(status().isSeeOther); assertEquals("새 템플릿\n", template())
        val manager = newUser().also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MANAGER.id).get())) }
        save(manager, "old").andExpect(status().isSeeOther); assertEquals("옛 템플릿\n", template())
    }
}
