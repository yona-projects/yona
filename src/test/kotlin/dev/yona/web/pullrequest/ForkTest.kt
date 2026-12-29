package dev.yona.web.pullrequest

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.OrganizationUser
import dev.yona.domain.project.OrganizationUserRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.GitTestSupport
import dev.yona.support.GitTestSupport.TestCommit
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 포크(`newFork`, `fork`, `clone`)를 검증한다.
 *
 * 원본: `app/controllers/PullRequestApp.java`(`newFork`, `fork`, `doClone`), `app/views/git/fork.scala.html`, `clone.scala.html`,
 * `app/models/Project.java`(`copy`, `addFork`, `newProjectName`), `GitRepository.cloneLocalRepository`.
 */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-code-browser"])
class ForkTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var organizationUsers: OrganizationUserRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var hgRepositories: dev.yona.repository.hg.HgRepositories

    private var sequence = 0

    private fun user(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "fk$n", name = "fk$n", email = "fk$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }

    private fun project(scope: ProjectScope = ProjectScope.PUBLIC): Project {
        val n = ++sequence
        val p = projects.save(Project(owner = "fko$n", name = "fkp$n", overview = "원본 설명", vcs = "GIT", projectScope = scope))
        menuSettings.save(ProjectMenuSetting(project = p, code = true, issue = false, pullRequest = true, review = false, milestone = true, board = true))
        repositories.createRepository(p)
        GitTestSupport.pushCommits(repositories, p, TestCommit("첫 커밋", mapOf("a.txt" to "a".toByteArray())))
        GitTestSupport.pushCommits(repositories, p, TestCommit("기능", mapOf("b.txt" to "b".toByteArray())), branch = "feature", startTime = 1_800_000_000_000L)
        return p
    }

    private fun organization(admin: User): Organization {
        val org = organizations.save(Organization(name = "fkorg${++sequence}", created = Date()))
        organizationUsers.save(OrganizationUser(user = admin, organization = org, role = roles.findById(RoleType.ORG_ADMIN.id).get()))
        return org
    }

    @Test
    fun `포크 폼은 로그인이 필요하다`() {
        val p = project()
        mockMvc.perform(get("/${p.owner}/${p.name}/newFork")).andExpect(status().is3xxRedirection)
    }

    @Test
    fun `포크 폼은 내 이름의 소유자와 원본 이름을 기본으로 보여 준다`() {
        val p = project(); val me = user()
        val doc = Jsoup.parse(mockMvc.perform(get("/${p.owner}/${p.name}/newFork").session(login(me))).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals(p.name, doc.selectFirst("input#inputName")!!.attr("value"))
        assertEquals(listOf(me.loginId), doc.select("select#project-owner option").map { it.attr("value") })
        assertEquals("/${p.owner}/${p.name}/fork", doc.selectFirst("form.form-horizontal")!!.attr("action"))
        // A-568: 프로젝트 만들기 폼처럼 라벨이 입력란 위에 있고 입력란은 전체 폭이며 제출 단추는 테마색이다
        assertNotNull(doc.selectFirst("dl > dt > label[for=project-owner]")); assertNotNull(doc.selectFirst("dl > dt > label[for=inputName]"))
        assertTrue(doc.selectFirst("select#project-owner")!!.hasClass("w-100") && doc.selectFirst("input#inputName")!!.hasClass("w-100"))
        assertTrue(doc.selectFirst("form.form-horizontal button[type=submit]")!!.hasClass("ybtn-success"))
        assertEquals(listOf("public", "private"), doc.select("ul.project-scopes input[name=projectScope]").map { it.id() })
        assertNotNull(doc.selectFirst("p.lead"))
        assertTrue(doc.select("input[name=projectScope]").map { it.attr("value") } == listOf("PUBLIC", "PRIVATE"))
    }

    @Test
    fun `내가 관리하는 조직이 소유자 후보에 나오고 forkOwner로 고를 수 있으며 조직에는 그룹내 공개가 나온다`() {
        val p = project(); val me = user(); val org = organization(me)
        val doc = Jsoup.parse(mockMvc.perform(get("/${p.owner}/${p.name}/newFork").param("forkOwner", org.name!!).session(login(me))).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals(listOf(me.loginId, org.name), doc.select("select#project-owner option").map { it.attr("value") })
        assertEquals(org.name, doc.selectFirst("input[name=owner]")!!.attr("value"))
        assertEquals(listOf("PUBLIC", "PROTECTED", "PRIVATE"), doc.select("input[name=projectScope]").map { it.attr("value") })
    }

    @Test
    fun `관리자가 아닌 조직을 forkOwner로 주면 내 이름으로 본다`() {
        val p = project(); val me = user(); val other = user(); val org = organization(other)
        val doc = Jsoup.parse(mockMvc.perform(get("/${p.owner}/${p.name}/newFork").param("forkOwner", org.name!!).session(login(me))).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals(me.loginId, doc.selectFirst("input[name=owner]")!!.attr("value"))
    }

    @Test
    fun `이미 같은 원본을 포크한 프로젝트가 있으면 알려 주고 이름에 번호를 붙인다`() {
        val p = project(); val me = user()
        val session = login(me)
        mockMvc.perform(post("/${p.owner}/${p.name}/clone").session(session).param("owner", me.loginId!!).param("name", p.name!!).param("projectScope", "PUBLIC")).andExpect(status().isOk)
        val doc = Jsoup.parse(mockMvc.perform(get("/${p.owner}/${p.name}/newFork").session(session)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals("${p.name}-1", doc.selectFirst("input#inputName")!!.attr("value"))
        assertTrue(doc.selectFirst("#helpMessage")!!.text().contains("already exists"))
        assertEquals("/${me.loginId}/${p.name}", doc.selectFirst("#helpMessage a")!!.attr("href"))
    }

    @Test
    fun `포크를 시작하면 복제 화면이 나오고 같은 이름이 있으면 폼으로 돌아간다`() {
        val p = project(); val me = user()
        val session = login(me)
        val body = mockMvc.perform(post("/${p.owner}/${p.name}/fork").session(session).param("owner", me.loginId!!).param("name", "내포크").param("projectScope", "PRIVATE"))
            .andExpect(status().isOk).andReturn().response.contentAsString
        assertTrue(body.contains("""\/${p.owner}\/${p.name}\/clone"""), body)
        assertTrue(body.contains("\"PRIVATE\"") && body.contains("내포크"), body)
        projects.save(Project(owner = me.loginId, name = "dup-name", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        mockMvc.perform(post("/${p.owner}/${p.name}/fork").session(session).param("owner", me.loginId!!).param("name", "DUP-name").param("projectScope", "PUBLIC"))
            .andExpect(status().isSeeOther).andExpect(redirectedUrl("/${p.owner}/${p.name}/newFork?forkOwner=${me.loginId}"))
    }

    @Test
    fun `클론은 프로젝트를 만들고 저장소와 설정을 복사하며 만든 사람을 매니저로 둔다`() {
        val p = project(); val me = user()
        val json = mockMvc.perform(post("/${p.owner}/${p.name}/clone").session(login(me)).param("owner", me.loginId!!).param("name", "myfork").param("projectScope", "PRIVATE"))
            .andExpect(status().isOk).andReturn().response.contentAsString
        assertEquals("""{"status":"success","url":"/${me.loginId}/myfork"}""", json)
        val fork = projects.findByOwnerIgnoreCaseAndNameIgnoreCase(me.loginId!!, "myfork")!!
        assertEquals(p.id, fork.originalProject?.id)
        assertEquals("원본 설명", fork.overview); assertEquals("GIT", fork.vcs); assertEquals(ProjectScope.PRIVATE, fork.projectScope)
        assertNotNull(fork.createdDate); assertEquals("http://localhost:9000/myfork", fork.siteurl)
        val menu = menuSettings.findFirstByProjectId(fork.id!!)!!
        assertEquals(listOf(true, false, true, false, true, true), listOf(menu.code, menu.issue, menu.pullRequest, menu.review, menu.milestone, menu.board))
        // 옮겨 온 자료처럼 값이 없으면 꺼진 것이므로 꺼진 채로 복사한다
        menuSettings.save(menuSettings.findFirstByProjectId(p.id!!)!!.also { it.issue = null; it.board = null })
        mockMvc.perform(post("/${p.owner}/${p.name}/clone").session(login(me)).param("owner", me.loginId!!).param("name", "myfork2").param("projectScope", "PUBLIC")).andExpect(status().isOk)
        assertEquals(listOf(true, false, false), menuSettings.findFirstByProjectId(projects.findByOwnerIgnoreCaseAndNameIgnoreCase(me.loginId!!, "myfork2")!!.id!!)!!.let { listOf(it.code, it.issue, it.board) })
        assertTrue(projectUsers.existsByUserIdAndProjectIdAndRoleId(me.id!!, fork.id!!, RoleType.MANAGER.id))
        assertTrue(projectUsers.existsByUserIdAndProjectIdAndRoleId(1L, fork.id!!, RoleType.SITEMANAGER.id))
        assertEquals(repositories.refNames(p), repositories.refNames(fork))
        assertEquals("refs/heads/master", repositories.defaultBranch(fork))
    }

    @Test
    fun `포크는 원본을 가리키는 bare 복제이고 PR용 ref는 복사하지 않는다 (v1_6 실제 결과)`() {
        val p = project(); val me = user()
        // PR 가져오기용 비표준 ref를 원본에 하나 둔다. v1.6 폴백 복제는 refs/heads/*와 태그만 가져온다.
        val originDirectory = repositories.openGitRepository(p).use { origin ->
            val head = origin.resolve("HEAD")
            origin.updateRef("refs/yona/pull/1/head").apply { setNewObjectId(head); update() }
            origin.directory.canonicalPath
        }
        mockMvc.perform(post("/${p.owner}/${p.name}/clone").session(login(me)).param("owner", me.loginId!!).param("name", "barefork").param("projectScope", "PUBLIC")).andExpect(status().isOk)
        val fork = projects.findByOwnerIgnoreCaseAndNameIgnoreCase(me.loginId!!, "barefork")!!
        repositories.openGitRepository(fork).use { forked ->
            assertTrue(forked.isBare)
            assertEquals(setOf("refs/heads/master", "refs/heads/feature"), forked.refDatabase.getRefsByPrefix("refs/heads/").map { it.name }.toSet())
            assertTrue(forked.refDatabase.getRefsByPrefix("refs/yona/").isEmpty())
            val config = forked.config
            // remote.origin은 file: URI가 아니라 원본 디렉터리의 canonical 절대 경로이다
            assertEquals(originDirectory, config.getString("remote", "origin", "url"))
            assertEquals("+refs/heads/*:refs/heads/*", config.getString("remote", "origin", "fetch"))
            assertEquals("origin", config.getString("branch", "master", "remote"))
            assertEquals("refs/heads/master", config.getString("branch", "master", "merge"))
        }
    }

    @Test
    fun `조직 소유로 포크하면 조직이 프로젝트에 연결된다`() {
        val p = project(); val me = user(); val org = organization(me)
        mockMvc.perform(post("/${p.owner}/${p.name}/clone").session(login(me)).param("owner", org.name!!.uppercase()).param("name", "orgfork").param("projectScope", "PROTECTED")).andExpect(status().isOk)
        val fork = projects.findByOwnerIgnoreCaseAndNameIgnoreCase(org.name!!, "orgfork")!!
        assertEquals(org.name, fork.owner, "입력한 표기가 아니라 등록된 이름이다"); assertEquals(org.id, fork.organization?.id); assertEquals(ProjectScope.PROTECTED, fork.projectScope)
    }

    @Test
    fun `원본이 없으면 로그인한 사용자에게도 403 오류 화면이다`() {
        val me = user()
        mockMvc.perform(post("/nobody/noproject/clone").session(login(me)).param("owner", me.loginId!!).param("name", "x").param("projectScope", "PUBLIC")).andExpect(status().isForbidden)
    }

    @Test
    fun `비공개 프로젝트는 구성원이 아니면 포크할 수 없다`() {
        val p = project(ProjectScope.PRIVATE); val me = user()
        mockMvc.perform(get("/${p.owner}/${p.name}/newFork").session(login(me))).andExpect(status().isForbidden)
    }

    @Test
    fun `이름이나 공개 범위가 규칙을 어기면 포크 화면은 400이고 클론은 실패로 답한다 (v1_6은 둘 다 500이었다, 고쳤다, pullrequest-F17)`() {
        val p = project(); val me = user()
        mockMvc.perform(post("/${p.owner}/${p.name}/fork").session(login(me)).param("owner", me.loginId!!).param("name", "../evil").param("projectScope", "PUBLIC")).andExpect(status().isBadRequest)
        mockMvc.perform(post("/${p.owner}/${p.name}/fork").session(login(me)).param("owner", me.loginId!!).param("name", "").param("projectScope", "PUBLIC")).andExpect(status().isBadRequest)
        mockMvc.perform(post("/${p.owner}/${p.name}/fork").session(login(me)).param("owner", me.loginId!!).param("name", "okname").param("projectScope", "BOGUS")).andExpect(status().isBadRequest)
        val failed = """{"status":"failed","url":"/${p.owner}/${p.name}/pullRequests"}"""
        assertEquals(failed, mockMvc.perform(post("/${p.owner}/${p.name}/clone").session(login(me)).param("owner", me.loginId!!).param("name", "a b").param("projectScope", "PUBLIC")).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals(failed, mockMvc.perform(post("/${p.owner}/${p.name}/clone").session(login(me)).param("owner", me.loginId!!).param("name", "okname2").param("projectScope", "BOGUS")).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals(null, projects.findByOwnerIgnoreCaseAndNameIgnoreCase(me.loginId!!, "okname2"))
    }

    @Test
    fun `새 포크 화면의 소유자 라벨은 실제 선택 상자를 가리킨다 (v1_6은 없는 inputOwner를 가리켰다, 고쳤다, pullrequest-F18)`() {
        val p = project(); val me = user()
        val html = mockMvc.perform(get("/${p.owner}/${p.name}/newFork").session(login(me))).andExpect(status().isOk).andReturn().response.contentAsString
        val doc = org.jsoup.Jsoup.parse(html)
        assertEquals("project-owner", doc.selectFirst("select[name=owner]")!!.id())
        assertEquals(1, doc.select("label[for=project-owner]").size)
        assertEquals(0, doc.select("label[for=inputOwner]").size)
    }

    @Test
    fun `클론 때 같은 이름이 이미 있으면 저장소를 건드리지 않고 실패로 답한다`() {
        val p = project(); val me = user()
        val session = login(me)
        mockMvc.perform(post("/${p.owner}/${p.name}/clone").session(session).param("owner", me.loginId!!).param("name", "twice").param("projectScope", "PUBLIC")).andExpect(status().isOk)
        val json = mockMvc.perform(post("/${p.owner}/${p.name}/clone").session(session).param("owner", me.loginId!!).param("name", "twice").param("projectScope", "PUBLIC")).andReturn().response.contentAsString
        assertEquals("""{"status":"failed","url":"/${p.owner}/${p.name}/pullRequests"}""", json)
        assertEquals(listOf("refs/heads/feature", "refs/heads/master"), repositories.refNames(projects.findByOwnerIgnoreCaseAndNameIgnoreCase(me.loginId!!, "twice")!!))
    }

    // --- Mercurial 포크(X-7 7a) ---

    /** Mercurial 원본 프로젝트이다. 실제 `hg`로 커밋 둘, 이름표 `main`, 태그 `v1`을 만든다. */
    private fun hgProject(): Project {
        org.junit.jupiter.api.Assumptions.assumeTrue(dev.yona.support.HgTestSupport.available, "hg가 설치되어 있어야 한다")
        val n = ++sequence
        val p = projects.save(Project(owner = "fko$n", name = "fkh$n", overview = "원본 설명", vcs = "Mercurial", projectScope = ProjectScope.PUBLIC))
        menuSettings.save(ProjectMenuSetting(project = p, code = true, issue = false, pullRequest = true, review = false, milestone = true, board = true))
        repositories.createRepository(p)
        val dir = hgRepositories.directoryOf(p.owner!!, p.name!!)
        val c0 = dev.yona.support.HgTestSupport.commit(dir, "첫 커밋", mapOf("a.txt" to "a\n"))
        dev.yona.support.HgTestSupport.commit(dir, "기능", mapOf("b.txt" to "b\n"), "2026-11-02 10:00 +0900")
        dev.yona.support.HgTestSupport.bookmark(dir, "main")
        dev.yona.support.HgTestSupport.tag(dir, "v1", c0)
        return p
    }

    @Test
    fun `Mercurial 프로젝트도 포크하면 같은 종류의 프로젝트와 저장소가 생기고 이름표와 태그가 같다`() {
        val p = hgProject(); val me = user()
        // 시험 데이터 디렉터리는 실행 사이에 남는다. 앞선 실행의 포크가 있으면 지운다(번호가 실행마다 같다)
        hgRepositories.delete(me.loginId!!, "hgfork")
        val json = mockMvc.perform(post("/${p.owner}/${p.name}/clone").session(login(me)).param("owner", me.loginId!!).param("name", "hgfork").param("projectScope", "PRIVATE"))
            .andExpect(status().isOk).andReturn().response.contentAsString
        assertEquals("""{"status":"success","url":"/${me.loginId}/hgfork"}""", json)
        val fork = projects.findByOwnerIgnoreCaseAndNameIgnoreCase(me.loginId!!, "hgfork")!!
        assertEquals("Mercurial", fork.vcs); assertEquals(p.id, fork.originalProject?.id)
        assertEquals(repositories.refNames(p), repositories.refNames(fork))
        assertEquals(listOf("refs/heads/default", "refs/heads/main", "refs/tags/v1"), repositories.refNames(fork))
        assertTrue(dev.yona.support.HgTestSupport.verifies(hgRepositories.directoryOf(fork.owner!!, fork.name!!)))
    }

    @Test
    fun `Mercurial 프로젝트의 포크 폼도 열린다`() {
        val p = hgProject(); val me = user()
        mockMvc.perform(get("/${p.owner}/${p.name}/newFork").session(login(me))).andExpect(status().isOk)
    }

    @Test
    fun `코드를 구성원에게만 연 프로젝트는 비구성원이 포크할 수 없다 (보안 점검 H-6, v1_6 결함)`() {
        val p = project(); val me = user()
        p.isCodeAccessibleMemberOnly = true; projects.save(p)
        val session = login(me)
        mockMvc.perform(get("/${p.owner}/${p.name}/newFork").session(session)).andExpect(status().isForbidden)
        mockMvc.perform(post("/${p.owner}/${p.name}/fork").session(session).param("owner", me.loginId!!).param("name", "x").param("projectScope", "PUBLIC")).andExpect(status().isForbidden)
        mockMvc.perform(post("/${p.owner}/${p.name}/clone").session(session).param("owner", me.loginId!!).param("name", "x").param("projectScope", "PUBLIC")).andExpect(status().isForbidden)
        assertTrue(projects.findAll().filter { it.owner == me.loginId }.isEmpty())
    }
}
