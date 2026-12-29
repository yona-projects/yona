package dev.yona.web

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.enumeration.State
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
import java.io.File
import org.jsoup.Jsoup
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertTrue

/**
 * Yona를 `https://서버/yona/`처럼 하위 경로에 올렸을 때(`yona.application-context`, v1.6에도 있던 기능) 화면의 링크가 접두어를 잃지 않는지 검증한다
 * (shell-F16, 선생님 결정 2026-11-11). 컨텍스트 경로 `/yona`로 여러 화면을 그려서, 접두어가 없는 루트 절대 경로(`href="/..."`, `src="/..."`, `action="/..."`,
 * `data-request-uri="/..."`)가 하나도 없어야 한다. 속성 이름을 정해 두면 새 `data-*` 주소를 놓치므로 모든 속성의 값을 본다.
 */
@AutoConfigureMockMvc
@Transactional
@org.springframework.test.context.TestPropertySource(properties = ["yona.application-context=yona", "yona.data-dir=build/tmp/it-context-path"])
class ContextPathLinksTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var postings: dev.yona.domain.board.PostingRepository
    @Autowired private lateinit var entityManager: jakarta.persistence.EntityManager
    @Autowired private lateinit var events: dev.yona.domain.issue.IssueEventRepository
    @Autowired private lateinit var siteAdmins: dev.yona.domain.user.SiteAdminRepository

    @Autowired private lateinit var repositories: dev.yona.repository.RepositoryService

    private val context = "/yona"

    @AfterEach
    fun clean() { File("build/tmp/it-context-path").deleteRecursively() }

    private fun fixture(): Pair<Project, MockHttpSession> {
        val salt = LegacyPasswordHasher.generateSalt()
        val user = users.save(User(loginId = "cp1", name = "cp1", email = "cp1@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        val project = projects.save(Project(owner = "cpo", name = "cpp", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 1))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true))
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(RoleType.MANAGER.id).get()))
        issues.save(Issue(project = project, number = 1, title = "이슈", state = State.OPEN, authorId = user.id, authorLoginId = user.loginId, authorName = user.name))
        events.save(dev.yona.domain.issue.IssueEvent(issue = issues.findAll().last(), senderLoginId = "cp1", eventType = dev.yona.domain.enumeration.EventType.ISSUE_ASSIGNEE_CHANGED, newValue = "cp1", created = java.util.Date()))
        project.lastPostingNumber = 2; projects.save(project)
        // 정렬 링크는 글이 둘 이상일 때만 그려지므로 글을 둘 둔다
        postings.save(dev.yona.domain.board.Posting(project = project, number = 2, title = "글 둘", body = "본문", authorId = user.id, authorLoginId = user.loginId, authorName = user.name, notice = false, readme = false, numOfComments = 0, createdDate = java.util.Date(), updatedDate = java.util.Date()))
        postings.save(dev.yona.domain.board.Posting(project = project, number = 1, title = "글", body = "본문", authorId = user.id, authorLoginId = user.loginId, authorName = user.name, notice = false, readme = false, numOfComments = 0, createdDate = java.util.Date(), updatedDate = java.util.Date()))
        // 정렬 링크는 마일스톤이 둘 이상일 때만 그려진다
        repeat(2) { entityManager.persist(dev.yona.domain.issue.Milestone(project = project, title = "마일스톤 $it", contents = "내용", state = State.OPEN)) }
        val org = dev.yona.domain.project.Organization(name = "cporg", descr = "d", created = java.util.Date()).also { entityManager.persist(it) }
        entityManager.persist(dev.yona.domain.project.OrganizationUser(user = user, organization = org, role = roles.findById(RoleType.ORG_ADMIN.id).get()))
        entityManager.flush()
        val session = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", "cp1").param("password", "1234")) }
        return project to session
    }

    /** 접두어 없이 `/`로 시작하는 내부 주소를 모은다(`//`로 시작하는 프로토콜 상대 주소와 `#`, 빈 값은 제외). */
    private fun unprefixed(html: String): List<String> {
        val doc = Jsoup.parse(html)
        val scriptUrls = doc.select("script:not([src])").flatMap { script ->
            Regex("""["'](/[A-Za-z0-9_][^"'\s<>]*)["']""").findAll(script.data().replace("\\/", "/")).map { it.groupValues[1] }.toList()
        }.filter { bad(it) && it != "/verify" && !it.startsWith("/\\") }.map { "script-string=$it" }
        // 인라인 스타일의 background-image:url(...)도 접두어가 있어야 한다(브라우저 확인에서 드러난 빈틈이다)
        val styleUrls = doc.select("[style]").flatMap { el -> Regex("""url\(['"]?(/[^'")]+)""").findAll(el.attr("style")).map { it.groupValues[1] }.toList() }
            .filter { bad(it) }.map { "style-url=$it" }
        return scriptUrls + styleUrls + doc.allElements.flatMap { el -> el.attributes().filter { bad(it.value) }.map { "${it.key}=${it.value}  <${el.tagName()} class=${el.className().take(40)}>" } }
            .distinct()
    }

    @Test
    fun `이슈 이벤트 줄의 외부 아바타 주소에는 접두어를 붙이지 않는다`() {
        val (project, session) = fixture()
        val html = render("/${project.owner}/${project.name}/issue/1", session)
        assertTrue(!html.contains("$context/https:") && !html.contains("$context//"), "외부 주소에 접두어가 붙었다")
    }

    // 접두어가 없거나(루트 주소) 두 번 붙은(`/yona/yona/...`) 주소를 잘못된 것으로 본다
    private fun bad(value: String) = value.startsWith("/") && !value.startsWith("//") && ((!value.startsWith("$context/") && value != context) || value.startsWith("$context$context/"))

    private fun render(path: String, session: MockHttpSession?): String =
        mockMvc.perform(get("$context$path").contextPath(context).apply { session?.let { session(it) } }).andReturn().response.contentAsString

    @Test
    fun `하위 경로에 올려도 주요 화면의 링크가 접두어를 잃지 않는다`() {
        val (project, session) = fixture()
        val base = "/${project.owner}/${project.name}"
        siteAdmins.save(dev.yona.domain.user.SiteAdmin(admin = users.findByLoginIdIgnoreCase("cp1")!!))
        val pages = listOf(
            "/", base, "$base/issues", "$base/issue/1", "$base/issueform", "$base/posts", "$base/postform", "$base/milestones", "$base/newMilestoneForm", "$base/members", "$base/settings",
            "$base/issue/labelsform", "$base/code", "$base/pullRequests", "$base/webhooks", "/cp1", "/notifications", "/help", "/projects", "/projectform", "/users/loginform", "/users/signupform",
            "/search?query=cp", "/user/editform", "/user/token", "/user/issues", "/organizations/new", "/organizations/cporg/members", "/organizations/cporg/boards", "/organizations/cporg", "/organizations/cporg/issues", "/organizations/cporg/oauth-apps", "/organizations/cporg/search?keyword=a&searchType=issue", "$base/search?keyword=a&searchType=issue", "$base/settingform", "/orgs", "/user/files", "/user/editform/ssh", "/user/editform/two-factor", "/organizations/cporg/deleteForm", "$base/post/1", "$base/wiki", "/user/editform/emails", "/sites/audit", "/sites/userList", "/sites/projectList", "/sites/setting", "/sites/security"
        )
        val violations = pages.associateWith { unprefixed(render(it, session)) }.filterValues { it.isNotEmpty() }
        assertTrue(violations.isEmpty(), "접두어 없는 주소가 있다: $violations")
    }

    private fun check(pages: List<String>, session: MockHttpSession?) {
        val violations = pages.associateWith { path ->
            val response = mockMvc.perform(get(java.net.URI.create("$context$path")).contextPath(context).apply { session?.let { session(it) } }).andReturn().response
            // 다른 곳으로 보내거나 오류가 난 화면은 링크가 없어 통과한 것처럼 보인다
            if (response.status != 200) listOf("HTTP ${response.status}") else unprefixed(response.contentAsString)
        }.filterValues { it.isNotEmpty() }
        assertTrue(violations.isEmpty(), "접두어 없는 주소가 있다:\n${violations.entries.joinToString("\n") { (page, bad) -> "$page\n    ${bad.joinToString("\n    ")}" }}")
    }

    @Test
    fun `로그인하지 않은 화면의 링크도 접두어를 잃지 않는다`() {
        val (project, _) = fixture()
        val issue = issues.findAll().single { it.project?.id == project.id }; issue.body = "- [ ] 할 일"; issue.history = "<b>이력</b>"; issues.save(issue)
        val base = "/${project.owner}/${project.name}"
        // 로그인하면 다른 화면으로 보내는 것(로그인, 가입)이 들어 있어 세션 없이 연다
        check(listOf("/", "/users/loginform", "/users/signupform", "/lostPassword", base, "$base/issues", "$base/issue/1", "$base/posts", "$base/post/1", "$base/milestones", "/cp1", "/organizations/cporg"), null)
    }

    @Test
    fun `저장소와 설정이 채워진 프로젝트의 화면도 접두어를 잃지 않는다`() {
        val (project, session) = fixture()
        val base = "/${project.owner}/${project.name}"; val user = users.findByLoginIdIgnoreCase("cp1")!!; val now = java.util.Date()
        repositories.createRepository(project)
        val commit = { message: String, file: String -> dev.yona.support.GitTestSupport.TestCommit(message, mapOf(file to "x\n".toByteArray()), authorEmail = "cp1@example.com", authorName = "cp1") }
        dev.yona.support.GitTestSupport.pushCommits(repositories, project, commit("처음", "src/a.txt"), commit("소개", "README.md"))
        dev.yona.support.GitTestSupport.appendCommits(repositories, project, commit("둘째", "b.txt"), branch = "topic")
        dev.yona.support.GitTestSupport.createRef(repositories, project, "refs/tags/v1")
        val issue = issues.findAll().single { it.project?.id == project.id }; issue.body = "- [ ] 할 일"; issue.history = "<b>이력</b>"
        issue.voters.add(user)
        // 댓글 수와 추천 수의 링크는 하나 이상일 때만 그려지고, 하위 이슈의 줄은 따로 만든 템플릿이다
        val child = issues.save(Issue(project = project, number = 2, title = "하위", state = State.OPEN, parent = issue, authorId = user.id, authorLoginId = user.loginId, authorName = user.name, numOfComments = 1, createdDate = now, updatedDate = now)); child.voters.add(user)
        issue.numOfComments = 1; postings.findAll().filter { it.project?.id == project.id }.forEach { it.numOfComments = 1 }
        val category = dev.yona.domain.issue.IssueLabelCategory(project = project, name = "분류").also { entityManager.persist(it) }
        val label = dev.yona.domain.issue.IssueLabel(project = project, category = category, name = "라벨", color = "#fff").also { entityManager.persist(it) }
        issue.labels = mutableSetOf(label); issues.save(issue)
        val milestone = dev.yona.domain.issue.Milestone(title = "마일스톤", contents = "내용", state = State.OPEN, project = project, dueDate = now).also { entityManager.persist(it) }
        val rule = dev.yona.domain.project.Ruleset(project = project, name = "규칙", pattern = "*", createdDate = now).also { entityManager.persist(it); project.rulesets.add(it) }
        entityManager.persist(dev.yona.domain.project.Webhook(project = project, payloadUrl = "https://example.com/hook", createdAt = now))
        entityManager.persist(dev.yona.domain.sshkey.DeployKey(project = project, name = "배포", fingerprint = "SHA256:cp", keyType = "ssh-ed25519", publicKey = "ssh-ed25519 AAAA", createdById = user.id, createdDate = now))
        entityManager.persist(dev.yona.domain.comment.IssueComment(contents = "댓글", createdDate = now, authorId = user.id, authorLoginId = user.loginId, authorName = user.name, issue = issue, projectId = project.id!!))
        entityManager.persist(dev.yona.domain.pullrequest.PullRequest(title = "요청", body = "- [ ] 할 일", toProject = project, fromProject = project, toBranch = "refs/heads/master", fromBranch = "refs/heads/topic", contributor = user, created = now, updated = now, state = State.OPEN, number = 1).also { it.reviewers.add(users.findByLoginIdIgnoreCase("admin")!!); entityManager.persist(it) }
            .let { dev.yona.domain.pullrequest.PullRequestEvent(pullRequest = it, senderLoginId = "cp1", eventType = dev.yona.domain.enumeration.EventType.PULL_REQUEST_REVIEW_REQUESTED, newValue = "cp1", created = now) })
        entityManager.flush()
        val head = repositories.openGitRepository(project).use { it.resolve("HEAD").name }
        check(listOf(
            base, "$base/issues", "$base/issue/1", "$base/issue/1/editform", "$base/issue/1/timeline", "$base/issue/labelsform", "$base/issueform", "$base/post/1", "$base/post/1/editform", "$base/postform?readme=true", "$base/postform?path=src/a.txt&branch=master&edit=true",
            "$base/milestones", "$base/milestone/${milestone.id}", "$base/milestone/${milestone.id}/editform", "$base/code/master", "$base/code/master/src/a.txt", "$base/code/HEAD", "$base/branches", "$base/tags", "$base/commits", "$base/commits/master", "$base/commit/$head",
            "$base/pullRequests", "$base/closedPullRequests", "$base/sentPullRequests", "$base/pullRequest/1", "$base/pullRequest/1/changes", "$base/pullRequest/1/editform", "$base/newPullRequestForm", "$base/newFork", "$base/reviews", "$base/statistics", "$base/watchers", "$base/members",
            "$base/settingform", "$base/setting/danger", "$base/setting/rulesets", "$base/setting/rulesets/new", "$base/setting/rulesets/${rule.id}", "$base/setting/deploykeys", "$base/setting/deploykeys/new", "$base/setting/lfs", "$base/webhooks", "$base/webhooks/new", "$base/wiki", "$base/wiki/_new",
            "/", "/cp1", "/projects", "/user/issues", "/user/usermenuTabContentList", "/user/sidebar?hash=", "/organizations/cporg/issues", "/organizations/cporg/boards", "/_import", "/notifications", "/organizations/cporg/pullrequests", "/organizations/cporg/closedPullrequests", "/organizations/cporg/settingform", "/organizations/cporg/oauth-policy", "/organizations/cporg/oauth-apps/new", "/organizations/cporg/audit"
        ), session)
    }

    @Test
    fun `고칠 권한이 없는 사람이 보는 라벨의 링크도 접두어를 잃지 않는다`() {
        val (project, _) = fixture(); val base = "/${project.owner}/${project.name}"; val user = users.findByLoginIdIgnoreCase("cp1")!!; val now = java.util.Date()
        val category = dev.yona.domain.issue.IssueLabelCategory(project = project, name = "분류").also { entityManager.persist(it) }
        val label = dev.yona.domain.issue.IssueLabel(project = project, category = category, name = "라벨", color = "#fff").also { entityManager.persist(it) }
        val issue = issues.findAll().single { it.project?.id == project.id }; issue.labels = mutableSetOf(label); issues.save(issue)
        val post = postings.findAll().first { it.project?.id == project.id && it.number == 1L }; post.labels = mutableSetOf(label); postings.save(post)
        repositories.createRepository(project)
        val commit = { message: String, file: String -> dev.yona.support.GitTestSupport.TestCommit(message, mapOf(file to "x\n".toByteArray()), authorEmail = "cp1@example.com", authorName = "cp1") }
        dev.yona.support.GitTestSupport.pushCommits(repositories, project, commit("처음", "a.txt")); dev.yona.support.GitTestSupport.appendCommits(repositories, project, commit("둘째", "b.txt"), branch = "topic")
        entityManager.persist(dev.yona.domain.pullrequest.PullRequest(title = "요청", body = "본문", toProject = project, fromProject = project, toBranch = "refs/heads/master", fromBranch = "refs/heads/topic", contributor = user, created = now, updated = now, state = State.OPEN, number = 1).also { it.labels.add(label); it.assignees.add(user) })
        entityManager.flush()
        val paths = listOf("$base/issue/1", "$base/post/1", "$base/pullRequest/1")
        for (path in paths) assertTrue(Jsoup.parse(render(path, null)).select("a.issue-label.static[href]").isNotEmpty(), "$path 에 라벨 링크가 없어 확인하지 못했다")
        check(paths, null)
    }

    @Test
    fun `계정과 사이트 관리 화면도 접두어를 잃지 않는다`() {
        val (_, session) = fixture(); val user = users.findByLoginIdIgnoreCase("cp1")!!; val now = java.util.Date()
        siteAdmins.save(dev.yona.domain.user.SiteAdmin(admin = user))
        entityManager.persist(dev.yona.domain.sshkey.SshKey(user = user, name = "노트북", fingerprint = "SHA256:cpu", keyType = "ssh-ed25519", publicKey = "ssh-ed25519 AAAA", createdDate = now))
        entityManager.persist(dev.yona.domain.gpgkey.GpgKey(user = user, name = "서명", fingerprint = "ABCD", keyId = "ABCD", publicKey = "x", emails = "cp1@example.com", createdDate = now))
        val token = dev.yona.domain.apitoken.ApiToken(user = user, name = "토큰", tokenHash = "h", tokenPrefix = "p", createdDate = now).also { entityManager.persist(it) }
        val app = dev.yona.domain.oauth2server.OAuthClient(clientId = "cid", name = "앱", redirectUris = "https://example.com/cb", ownerId = user.id, createdDate = now).also { entityManager.persist(it) }
        entityManager.flush()
        check(listOf(
            "/user/editform", "/user/editform/emails", "/user/editform/notifications", "/user/editform/audit", "/user/editform/gpg", "/user/editform/gpg/new", "/user/editform/ssh", "/user/editform/ssh/new", "/user/editform/linked-accounts",
            "/user/editform/oauth-apps", "/user/editform/oauth-apps/new", "/user/editform/oauth-apps/${app.id}", "/user/editform/token", "/user/editform/token/new", "/user/editform/token/${token.id}", "/user/editform/two-factor", "/user/files", "/users/device",
            "/sites/audit", "/sites/data", "/sites/diagnostic", "/sites/issueList", "/sites/lfs", "/sites/mail", "/sites/massmail", "/sites/oauth-apps", "/sites/postList", "/sites/projectList", "/sites/security", "/sites/sso", "/sites/update", "/sites/userList"
        ), session)
    }

    @Test
    fun `소유자 이름이 하위 경로와 같아도 이동 주소에 접두어를 붙인다`() {
        val (_, session) = fixture()
        val user = users.findByLoginIdIgnoreCase("cp1")!!
        users.save(User(loginId = "yona", name = "yona", email = "yona-owner@example.com", state = UserState.ACTIVE))
        val project = projects.save(Project(owner = "yona", name = "proj", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 0))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true))
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(RoleType.MANAGER.id).get())); repositories.createRepository(project)
        entityManager.flush()
        fun location(request: org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder) = mockMvc.perform(request.contextPath(context).session(session)).andReturn().response.getHeader("Location")
        val posted = location(post("$context/yona/proj/posts").param("title", "글").param("body", "본문"))
        assertTrue(posted!!.startsWith("/yona/yona/proj/post/"), posted)
        // 이미 접두어가 붙은 주소(로그인 뒤 돌아갈 곳, 로그아웃 전 화면)에는 다시 붙이지 않는다
        kotlin.test.assertEquals("/yona/yona/proj", location(post("$context/users/login").param("loginIdOrEmail", "cp1").param("password", "1234").param("redirectUrl", "/yona/yona/proj")))
    }

    @Test
    fun `사이드바의 활성 표시와 기본 페이지 단추와 이어 올리기도 하위 경로를 안다`() {
        val (_, session) = fixture(); val user = users.findByLoginIdIgnoreCase("cp1")!!; siteAdmins.save(dev.yona.domain.user.SiteAdmin(admin = user)); entityManager.flush()
        kotlin.test.assertEquals(listOf("/yona/sites/userList"), Jsoup.parse(render("/sites/userList", session)).select(".shell-sidebar a.nav-link.active").map { it.attr("href") })
        kotlin.test.assertEquals(listOf("notifications", "user/issues"), listOf("/notifications", "/user/issues").map { Jsoup.parse(render(it, session)).selectFirst("#setDefaultLoginPage")!!.attr("data-url") })
        kotlin.test.assertNull(Jsoup.parse(render("/", session)).selectFirst("#setDefaultLoginPage"))
        fun tus(request: org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder) = mockMvc.perform(request.contextPath(context).session(session).header("Tus-Resumable", "1.0.0")).andReturn().response
        val created = tus(post("$context/sites/tus").header("Upload-Length", "3")); kotlin.test.assertEquals(201, created.status)
        val location = created.getHeader("Location")!!; assertTrue(location.startsWith("$context/sites/tus/"), location)
        kotlin.test.assertEquals(204, tus(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head(location)).status)
    }

    @Test
    fun `하위 경로의 홈을 가리키는 기본 페이지로 끝없이 이동하지 않는다`() {
        val (_, session) = fixture(); val user = users.findByLoginIdIgnoreCase("cp1")!!
        val setting = dev.yona.domain.user.UserSetting(user = user).also { entityManager.persist(it) }
        for (page in listOf("../yona/", "../yona/users/login", ".")) { setting.loginDefaultPage = page; entityManager.flush(); kotlin.test.assertTrue((1..2).any { mockMvc.perform(get("$context/").contextPath(context).session(session)).andReturn().response.status == 200 }, page) }
        mockMvc.perform(get("$context/user/issues").contextPath(context).session(session))
        setting.loginDefaultPage = "user/issues"; entityManager.flush(); kotlin.test.assertEquals(303, mockMvc.perform(get("$context/").contextPath(context).session(session)).andReturn().response.status)
    }
}
