package dev.yona.web.pullrequest

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueEventRepository
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.notification.NotificationEventRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.pullrequest.ForkService
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestEventRepository
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.ruleset
import dev.yona.support.GitTestSupport
import dev.yona.support.GitTestSupport.TestCommit
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 풀 리퀘스트 받아들이기, 닫기, 다시 열기, 수정, 보내는 브랜치 삭제와 복원을 검증한다.
 *
 * 원본: `app/controllers/PullRequestApp.java`(`accept`, `close`, `open`, `editPullRequestForm`, `editPullRequest`, `deleteFromBranch`, `restoreFromBranch`),
 * `app/models/PullRequest.java`(`merge`, `close`, `reopen`, `updateWith`), `app/actors/RelatedPullRequestMergingActor.java`.
 */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-code-browser"])
class PullRequestActionTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var tokens: dev.yona.domain.apitoken.ApiTokenService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var branchProtections: dev.yona.domain.project.RulesetRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var forks: ForkService
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var pushedBranches: dev.yona.domain.project.PushedBranchRepository
    @Autowired private lateinit var pullRequestEvents: PullRequestEventRepository
    @Autowired private lateinit var notificationEvents: NotificationEventRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var issueEvents: IssueEventRepository

    @jakarta.persistence.PersistenceContext private lateinit var entityManager: jakarta.persistence.EntityManager

    private var sequence = 0

    private fun user(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "pa$n", name = "이름pa$n", email = "pa$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }

    private class Setup(val origin: Project, val fork: Project, val contributor: User, val manager: User, val managerSession: MockHttpSession)

    private fun setup(usingReviewers: Boolean = false): Setup {
        val n = ++sequence
        val origin = projects.save(Project(owner = "pao$n", name = "pap$n", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        if (usingReviewers) branchProtections.save(ruleset(origin))
        menuSettings.save(ProjectMenuSetting(project = origin, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(origin)
        GitTestSupport.pushCommits(repositories, origin, TestCommit("기반", mapOf("a.txt" to "line1\nline2\nline3\n".toByteArray())))
        val manager = user()
        projectUsers.save(ProjectUser(user = manager, project = origin, role = roles.findById(RoleType.MANAGER.id).get()))
        val contributor = user()
        return Setup(origin, forks.fork(origin, contributor.loginId!!, "paf$n", ProjectScope.PUBLIC, contributor), contributor, manager, login(manager))
    }

    private fun open(s: Setup, fromBranch: String = "refs/heads/master", title: String = "요청", body: String = "본문"): PullRequest {
        mockMvc.perform(
            post("/${s.fork.owner}/${s.fork.name}/pullRequests").session(login(s.contributor)).param("fromProjectId", s.fork.id.toString()).param("toProjectId", s.origin.id.toString())
                .param("fromBranch", fromBranch).param("toBranch", "refs/heads/master").param("title", title).param("body", body)
        ).andExpect(status().isSeeOther)
        return pullRequests.findAll().maxByOrNull { it.id!! }!!
    }

    /** 받는 쪽의 관리자를 포크의 구성원으로도 넣는다. 보내는 브랜치는 보내는 저장소에 올릴 수 있는 사람만 바꾼다. */
    private fun joinFork(s: Setup) { projectUsers.save(ProjectUser(user = s.manager, project = s.fork, role = roles.findById(RoleType.MEMBER.id).get())) }

    private fun url(s: Setup, pr: PullRequest, tail: String) = "/${s.origin.owner}/${s.origin.name}/pullRequest/${pr.number}$tail"

    private fun reload(pr: PullRequest) = pullRequests.findById(pr.id!!).get()

    private fun masterHead(project: Project) = repositories.openGitRepository(project).use { it.resolve("refs/heads/master") }

    private fun addChange(s: Setup, message: String = "새 파일", file: String = "b.txt", content: String = "b\n", branch: String = "master") =
        GitTestSupport.appendCommits(repositories, s.fork, TestCommit(message, mapOf(file to content.toByteArray())), branch = branch)

    @Test
    fun `받아들이면 병합 커밋으로 받는 브랜치가 갱신되고 병합됨으로 바뀌며 이벤트와 알림이 남는다`() {
        val s = setup(); addChange(s)
        val mentioned = user()
        val pr = open(s, body = "@${mentioned.loginId}")
        val before = masterHead(s.origin)
        mockMvc.perform(post(url(s, pr, "/accept")).session(s.managerSession)).andExpect(status().isSeeOther).andExpect(redirectedUrl(url(s, pr, "")))
        val merged = reload(pr)
        assertEquals(State.MERGED, merged.state); assertEquals(s.manager.id, merged.receiver?.id); assertNotNull(merged.received); assertEquals(false, merged.isMerging)
        assertNotEquals(before, masterHead(s.origin)); assertEquals(masterHead(s.origin)!!.name, merged.mergedCommitIdTo); assertEquals(before!!.name, merged.mergedCommitIdFrom)
        assertTrue(pullRequestEvents.findByPullRequestIdOrderByCreatedAscIdAsc(pr.id!!).any { it.eventType == EventType.PULL_REQUEST_STATE_CHANGED && it.newValue == "merged" })
        val note = notificationEvents.findAll().single { it.eventType == EventType.PULL_REQUEST_STATE_CHANGED }
        assertEquals("open", note.oldValue); assertEquals("merged", note.newValue); assertTrue(note.receivers.any { it.id == mentioned.id })
    }

    private fun mergedFromFeature(s: Setup): PullRequest {
        addChange(s, branch = "feature")
        val pr = open(s, fromBranch = "refs/heads/feature")
        mockMvc.perform(post(url(s, pr, "/accept")).session(s.managerSession)).andExpect(status().isSeeOther)
        return pr
    }

    private fun forkBranches(s: Setup) = repositories.refNames(s.fork).toSet()

    @Test
    fun `병합한 뒤 보내는 브랜치를 지울 수 있다`() {
        val s = setup(); val pr = mergedFromFeature(s)
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(url(s, pr, "/deletefrombranch")).session(s.managerSession)).andExpect(status().isSeeOther)
        assertTrue("refs/heads/feature" !in forkBranches(s))
    }

    @Test
    fun `보내는 브랜치를 지우거나 되살리지 못하면 이유를 알린다`() {
        val s = setup(); val pr = mergedFromFeature(s)
        fun remove() = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(url(s, pr, "/deletefrombranch")).session(s.managerSession)).andExpect(status().isSeeOther).andReturn().flashMap["warning"]
        fun restore() = mockMvc.perform(post(url(s, pr, "/restorefrombranch")).session(s.managerSession)).andExpect(status().isSeeOther).andReturn().flashMap["warning"]
        assertEquals("pullRequest.fromBranch.notRestored", restore()); assertNull(remove())
        assertEquals("pullRequest.fromBranch.notDeleted", remove()); assertNull(restore())
    }

    @Test
    fun `보낸 사람은 받는 프로젝트의 구성원이 아니어도 자기 포크의 브랜치를 지우고 되살릴 수 있다 (v1_6은 단추를 보이고도 403이었다, 고쳤다, pullrequest-F5)`() {
        val s = setup(); val pr = mergedFromFeature(s)
        val contributor = login(s.contributor)
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(url(s, pr, "/deletefrombranch")).session(contributor)).andExpect(status().isSeeOther)
        assertTrue("refs/heads/feature" !in forkBranches(s))
        mockMvc.perform(post(url(s, pr, "/restorefrombranch")).session(contributor)).andExpect(status().isSeeOther)
        assertTrue("refs/heads/feature" in forkBranches(s))
    }

    @Test
    fun `읽기만 할 수 있는 남의 저장소의 브랜치는 자기 포크로 보내 병합해도 화면과 REST로 지우지 못한다`() {
        val s = setup(); GitTestSupport.appendCommits(repositories, s.origin, TestCommit("출시", mapOf("release.txt" to "r".toByteArray())), branch = "release")
        val mine = login(s.contributor); val base = "/${s.fork.owner}/${s.fork.name}"
        mockMvc.perform(post("$base/pullRequests").session(mine).param("fromProjectId", s.origin.id.toString()).param("toProjectId", s.fork.id.toString()).param("fromBranch", "refs/heads/release").param("toBranch", "refs/heads/master").param("title", "가져오기").param("body", "")).andExpect(status().isSeeOther)
        val pr = pullRequests.findAll().maxByOrNull { it.id!! }!!
        mockMvc.perform(post("$base/pullRequest/${pr.number}/accept").session(mine)).andExpect(status().isSeeOther); assertEquals(State.MERGED, reload(pr).state)
        val token = (tokens.create(s.contributor, "t", setOf("repo"), null) as dev.yona.domain.apitoken.TokenCreation.Created).value; val rest = "/-_-api/v1/owners/${s.fork.owner}/projects/${s.fork.name}/pullrequests/${pr.number}/fromBranch"
        fun remove(path: String) = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(path)
        val answers = listOf(remove("$base/pullRequest/${pr.number}/deletefrombranch").session(mine), post("$base/pullRequest/${pr.number}/restorefrombranch").session(mine), remove(rest).header("Authorization", "token $token"), post("$rest/restore").header("Authorization", "token $token")).map { mockMvc.perform(it).andReturn().response.status }
        assertTrue("deletefrombranch" !in mockMvc.perform(get("$base/pullRequest/${pr.number}").session(mine)).andReturn().response.contentAsString, "할 수 없는 일의 단추는 보이지 않는다")
        assertEquals(listOf(403, 403, 403, 403), answers); assertTrue("refs/heads/release" in repositories.refNames(s.origin))
    }

    @Test
    fun `받는 쪽의 관리자는 남의 포크가 보내는 브랜치를 화면의 요청과 REST로 바꾸지 못하고 제목은 고친다`() {
        val s = setup(); addChange(s, branch = "feature"); addChange(s, branch = "private-work"); val pr = open(s, "refs/heads/feature")
        val token = (tokens.create(s.manager, "t", setOf("repo"), null) as dev.yona.domain.apitoken.TokenCreation.Created).value; val rest = "/-_-api/v1/owners/${s.origin.owner}/projects/${s.origin.name}/pullrequests/${pr.number}"
        fun web(branch: String) = mockMvc.perform(post(url(s, pr, "/edit")).session(s.managerSession).param("title", "고친 제목").param("body", "b").param("fromBranch", "refs/heads/$branch").param("toBranch", "refs/heads/master")).andReturn().response.status
        fun rest(body: String) = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(rest).header("Authorization", "token $token").contentType("application/json").content(body)).andReturn().response.status
        assertEquals(listOf(403, 403, 303, 200), listOf(web("private-work"), rest("""{"fromBranch":"private-work"}"""), web("feature"), rest("""{"title":"또 고친 제목"}""")))
        assertEquals("refs/heads/feature", reload(pr).fromBranch)
    }

    @Test
    fun `보낸 사람이 아닌 일반 사용자는 브랜치를 지우거나 되살릴 수 없다 (pullrequest-F5)`() {
        val s = setup(); val pr = mergedFromFeature(s)
        val stranger = login(user())
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(url(s, pr, "/deletefrombranch")).session(stranger)).andExpect(status().isForbidden)
        mockMvc.perform(post(url(s, pr, "/restorefrombranch")).session(stranger)).andExpect(status().isForbidden)
        assertTrue("refs/heads/feature" in forkBranches(s))
    }

    @Test
    fun `보호 규칙이 삭제를 막는 보내는 브랜치는 지우지 않는다 (X-33, D-45)`() {
        val s = setup(); val pr = mergedFromFeature(s)
        branchProtections.save(ruleset(s.fork, "feature", approvals = 0, noChangesRequested = false))
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(url(s, pr, "/deletefrombranch")).session(s.managerSession)).andExpect(status().isSeeOther)
        assertTrue("refs/heads/feature" in forkBranches(s), "보호된 브랜치는 그대로이다")
    }

    private fun issue(project: Project, number: Long, state: State = State.OPEN) =
        issues.save(Issue(project = project, number = number, title = "이슈$number", state = state, authorLoginId = "x"))

    @Test
    fun `병합하면 제목 본문 커밋 메시지에서 닫는 말로 가리킨 같은 프로젝트의 이슈가 닫히고 이벤트가 남는다 (X-11)`() {
        val s = setup(); addChange(s, message = "fixes #3 in a commit")
        val byTitle = issue(s.origin, 1); val byBody = issue(s.origin, 2); val byCommit = issue(s.origin, 3); val mentionOnly = issue(s.origin, 4)
        val pr = open(s, title = "closes #1", body = "Resolved #2 and see #4")
        mockMvc.perform(post(url(s, pr, "/accept")).session(s.managerSession)).andExpect(status().isSeeOther)
        listOf(byTitle, byBody, byCommit).forEach {
            assertEquals(State.CLOSED, issues.findById(it.id!!).get().state, "#${it.number}")
            val event = issueEvents.findByIssueIdOrderByCreatedAscIdAsc(it.id!!).single { e -> e.eventType == EventType.ISSUE_STATE_CHANGED }
            assertEquals(s.manager.loginId, event.senderLoginId); assertEquals("open", event.oldValue); assertEquals("closed", event.newValue)
        }
        assertEquals(State.OPEN, issues.findById(mentionOnly.id!!).get().state)
    }

    @Test
    fun `이미 닫힌 이슈와 없는 번호와 다른 프로젝트의 이슈는 건드리지 않고 병합은 성공한다 (X-11)`() {
        val s = setup(); addChange(s)
        val closed = issue(s.origin, 1, State.CLOSED); val other = issue(s.fork, 1)
        val pr = open(s, title = "fixes #1, closes #99")
        mockMvc.perform(post(url(s, pr, "/accept")).session(s.managerSession)).andExpect(status().isSeeOther)
        assertEquals(State.MERGED, reload(pr).state)
        assertEquals(State.CLOSED, issues.findById(closed.id!!).get().state)
        assertEquals(0, issueEvents.findByIssueIdOrderByCreatedAscIdAsc(closed.id!!).count { it.eventType == EventType.ISSUE_STATE_CHANGED })
        assertEquals(State.OPEN, issues.findById(other.id!!).get().state)
    }

    @Test
    fun `충돌로 병합하지 못하면 이슈를 닫지 않는다 (X-11)`() {
        val s = setup()
        GitTestSupport.appendCommits(repositories, s.origin, TestCommit("원본 수정", mapOf("a.txt" to "line1\nORIGIN\nline3\n".toByteArray())))
        GitTestSupport.appendCommits(repositories, s.fork, TestCommit("포크 수정", mapOf("a.txt" to "line1\nFORK\nline3\n".toByteArray())))
        val target = issue(s.origin, 1)
        val pr = open(s, title = "closes #1")
        mockMvc.perform(post(url(s, pr, "/accept")).session(s.managerSession)).andExpect(status().isSeeOther)
        assertEquals(State.OPEN, reload(pr).state)
        assertEquals(State.OPEN, issues.findById(target.id!!).get().state)
    }

    @Test
    fun `리뷰어는 트랜잭션 밖에서도 읽을 수 있도록 요청과 함께 불러온다 (v1_6 accept의 병합은 트랜잭션 밖이다)`() {
        val s = setup(); addChange(s)
        val pr = open(s)
        entityManager.flush(); entityManager.clear()
        val loaded = pullRequests.findById(pr.id!!).orElseThrow()
        assertTrue(org.hibernate.Hibernate.isInitialized(loaded.reviewers), "reviewers가 지연 로딩이라 병합 커밋 메시지를 만들 때 LazyInitializationException이 난다")
    }

    @Test
    fun `충돌하면 받아들여도 병합하지 않고 병합 중 표시도 남지 않는다`() {
        val s = setup()
        GitTestSupport.appendCommits(repositories, s.origin, TestCommit("원본 수정", mapOf("a.txt" to "line1\nORIGIN\nline3\n".toByteArray())))
        GitTestSupport.appendCommits(repositories, s.fork, TestCommit("포크 수정", mapOf("a.txt" to "line1\nFORK\nline3\n".toByteArray())))
        val pr = open(s); val before = masterHead(s.origin)
        mockMvc.perform(post(url(s, pr, "/accept")).session(s.managerSession)).andExpect(status().isSeeOther)
        assertEquals(State.OPEN, reload(pr).state); assertEquals(false, reload(pr).isMerging); assertEquals(before, masterHead(s.origin))
    }

    @Test
    fun `리뷰어가 모자라도 프로젝트 관리자는 리뷰 조건을 우회해 받아들일 수 있다 (X-12, D-35 11번)`() {
        // v1.6은 리뷰어가 모자라면 관리자도 400이었다. 일반 구성원이 막히는 경우는 PullRequestReviewWebTest가 검증한다
        val s = setup(usingReviewers = true); addChange(s)
        val pr = open(s)
        mockMvc.perform(post(url(s, pr, "/accept")).session(s.managerSession)).andExpect(status().isSeeOther)
        assertEquals(State.MERGED, reload(pr).state)
    }

    @Test
    fun `받아들이면 같은 브랜치와 관련된 다른 요청의 충돌을 다시 검사한다`() {
        val s = setup()
        GitTestSupport.appendCommits(repositories, s.fork, TestCommit("다른 수정", mapOf("a.txt" to "line1\nY\nline3\n".toByteArray())), branch = "other")
        GitTestSupport.appendCommits(repositories, s.fork, TestCommit("첫 수정", mapOf("a.txt" to "line1\nX\nline3\n".toByteArray())))
        val first = open(s, title = "첫째"); val second = open(s, fromBranch = "refs/heads/other", title = "둘째")
        assertEquals(false, reload(second).isConflict)
        mockMvc.perform(post(url(s, first, "/accept")).session(s.managerSession)).andExpect(status().isSeeOther)
        assertEquals(true, reload(second).isConflict); assertEquals(false, reload(second).isMerging)
        assertTrue(pullRequestEvents.findByPullRequestIdOrderByCreatedAscIdAsc(second.id!!).any { it.eventType == EventType.PULL_REQUEST_MERGED && it.newValue == "conflict" })
    }

    @Test
    fun `로그인하지 않은 요청은 권한 검사보다 먼저 로그인 폼으로 303 이동한다 (v1_6 메서드 수준 AnonymousCheck가 IsAllowed 앞이다)`() {
        val s = setup(); addChange(s); val pr = open(s)
        val loginForm = { path: String -> "/users/loginform?redirectUrl=${url(s, pr, path)}" }
        listOf("/accept", "/close", "/open", "/edit", "/restorefrombranch").forEach { tail ->
            mockMvc.perform(post(url(s, pr, tail))).andExpect(status().isSeeOther).andExpect(redirectedUrl(loginForm(tail)))
        }
        mockMvc.perform(get(url(s, pr, "/editform"))).andExpect(status().isSeeOther).andExpect(redirectedUrl(loginForm("/editform")))
        mockMvc.perform(delete(url(s, pr, "/deletefrombranch"))).andExpect(status().isSeeOther).andExpect(redirectedUrl(loginForm("/deletefrombranch")))
    }

    @Test
    fun `받아들일 권한이 없으면 403이다`() {
        val s = setup(); addChange(s); val pr = open(s)
        mockMvc.perform(post(url(s, pr, "/accept")).session(login(user()))).andExpect(status().isForbidden)
        assertEquals(State.OPEN, reload(pr).state)
    }

    @Test
    fun `닫으면 닫힘으로 바뀌고 다시 열면 열림으로 돌아오며 병합된 요청은 다시 열 수 없다`() {
        val s = setup(); addChange(s); val pr = open(s)
        mockMvc.perform(post(url(s, pr, "/close")).session(s.managerSession)).andExpect(status().isSeeOther).andExpect(redirectedUrl(url(s, pr, "")))
        val closed = reload(pr)
        assertEquals(State.CLOSED, closed.state); assertEquals(s.manager.id, closed.receiver?.id); assertNotNull(closed.received)
        assertTrue(pullRequestEvents.findByPullRequestIdOrderByCreatedAscIdAsc(pr.id!!).any { it.eventType == EventType.PULL_REQUEST_STATE_CHANGED && it.oldValue == "open" && it.newValue == "closed" })
        mockMvc.perform(post(url(s, pr, "/open")).session(s.managerSession)).andExpect(status().isSeeOther)
        assertEquals(State.OPEN, reload(pr).state); assertEquals(false, reload(pr).isMerging)
        mockMvc.perform(post(url(s, pr, "/open")).session(s.managerSession)).andExpect(status().isBadRequest)
        pr.state = State.MERGED; pullRequests.save(pr)
        mockMvc.perform(post(url(s, pr, "/open")).session(s.managerSession)).andExpect(status().isBadRequest)
    }

    @Test
    fun `열려 있지 않은 요청은 다시 받아들이거나 닫을 수 없다 (v1_6은 병합된 요청의 재병합 요청이 303이고 병합된 요청을 닫으면 닫힘이 되었다, 고쳤다, pullrequest-F6)`() {
        val s = setup(); addChange(s); val pr = open(s)
        pr.state = State.MERGED; pullRequests.save(pr)
        mockMvc.perform(post(url(s, pr, "/accept")).session(s.managerSession)).andExpect(status().isBadRequest)
        mockMvc.perform(post(url(s, pr, "/close")).session(s.managerSession)).andExpect(status().isBadRequest)
        assertEquals(State.MERGED, reload(pr).state)
        pr.state = State.CLOSED; pullRequests.save(pr)
        mockMvc.perform(post(url(s, pr, "/accept")).session(s.managerSession)).andExpect(status().isBadRequest)
        mockMvc.perform(post(url(s, pr, "/close")).session(s.managerSession)).andExpect(status().isBadRequest)
        assertEquals(State.CLOSED, reload(pr).state)
    }

    @Test
    fun `다시 열면 보내는 프로젝트의 같은 이름 최근 푸시 브랜치 기록을 지운다`() {
        val s = setup(); addChange(s); val pr = open(s)
        mockMvc.perform(post(url(s, pr, "/close")).session(s.managerSession)).andExpect(status().isSeeOther)
        // 닫은 뒤 같은 브랜치에 다시 푸시하면 최근 푸시 브랜치 기록이 생긴다
        pushedBranches.save(dev.yona.domain.project.PushedBranch(pushedDate = java.util.Date(), name = pr.fromBranch, project = pr.fromProject))
        mockMvc.perform(post(url(s, pr, "/open")).session(s.managerSession)).andExpect(status().isSeeOther)
        // v1.6 PullRequest.reopen은 PushedBranch.removeByPullRequestFrom을 부른다
        assertNull(pushedBranches.findFirstByProjectIdAndName(pr.fromProject!!.id!!, pr.fromBranch!!))
    }

    @Test
    fun `다시 열면 이전 승인 리뷰어를 비운다 (C183)`() {
        val s = setup(); addChange(s); val pr = open(s)
        reload(pr).also { it.reviewers.add(s.manager); pullRequests.save(it) }
        mockMvc.perform(post(url(s, pr, "/close")).session(s.managerSession)).andExpect(status().isSeeOther)
        assertEquals(1, reload(pr).reviewers.size, "닫아도 리뷰어는 그대로이다")
        mockMvc.perform(post(url(s, pr, "/open")).session(s.managerSession)).andExpect(status().isSeeOther)
        assertTrue(reload(pr).reviewers.isEmpty())
    }

    @Test
    fun `오래된 승인 해제를 끈 프로젝트는 다시 열어도 리뷰어를 그대로 둔다 (C183, X-12)`() {
        val s = setup(); addChange(s); val pr = open(s)
        s.origin.isDismissingStaleApprovals = false; projects.save(s.origin)
        reload(pr).also { it.reviewers.add(s.manager); pullRequests.save(it) }
        mockMvc.perform(post(url(s, pr, "/close")).session(s.managerSession)).andExpect(status().isSeeOther)
        mockMvc.perform(post(url(s, pr, "/open")).session(s.managerSession)).andExpect(status().isSeeOther)
        assertEquals(1, reload(pr).reviewers.size)
    }

    @Test
    fun `수정 폼은 제목과 본문, 고정된 브랜치를 보여 준다`() {
        val s = setup(); addChange(s); val pr = open(s, title = "원래 제목", body = "원래 본문")
        val doc = org.jsoup.Jsoup.parse(mockMvc.perform(get(url(s, pr, "/editform")).session(s.managerSession)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals("원래 제목", doc.selectFirst("input#title")!!.attr("value"))
        assertTrue(doc.selectFirst("input#title")!!.hasClass("w-100") && doc.selectFirst("input#title")!!.hasClass("pr-title"), "제목 입력란은 편집기와 같은 전체 폭이다(A-568)")
        assertEquals("원래 본문", doc.selectFirst("textarea[name=body]")!!.text())
        assertEquals("refs/heads/master", doc.selectFirst("input[type=hidden][name=fromBranch]")!!.attr("value"))
        assertEquals(url(s, pr, "/edit"), doc.selectFirst("form[enctype]")!!.attr("action"))
    }

    @Test
    fun `수정 폼의 병합 결과, 멘션, 마크다운 미리보기 주소는 받는 프로젝트(원본) 기준이다 (R-43-4, v1_6은 포크 기준이었다)`() {
        val s = setup(); addChange(s); val pr = open(s)
        // 스크립트 안의 문자열은 슬래시를 `\/`로 쓴다
        val html = mockMvc.perform(get(url(s, pr, "/editform")).session(s.managerSession)).andExpect(status().isOk).andReturn().response.contentAsString.replace("\\/", "/")
        val origin = "/${s.origin.owner}/${s.origin.name}"; val fork = "/${s.fork.owner}/${s.fork.name}"
        assertTrue(html.contains("$origin/newPullRequest/mergeResult"), "병합 결과 주소")
        assertTrue(html.contains("$origin/mentionList"), "멘션 목록 주소")
        assertTrue(html.contains("/markdown$origin"), "마크다운 미리보기 주소")
        assertFalse(html.contains("$fork/newPullRequest/mergeResult") || html.contains("$fork/mentionList") || html.contains("/markdown$fork"), "포크 기준 주소가 남지 않아야 한다")
    }

    @Test
    fun `수정하면 제목과 본문이 바뀌고 이슈 언급 이벤트가 새 내용으로 다시 남는다`() {
        val s = setup(); addChange(s)
        val first = issues.save(Issue(project = s.origin, number = 1, title = "첫 이슈")); val second = issues.save(Issue(project = s.origin, number = 2, title = "둘째 이슈"))
        val pr = open(s, title = "고침 #1")
        assertEquals(1, issueEvents.findByIssueIdOrderByCreatedAscIdAsc(first.id!!).size)
        reload(pr).also { it.updated = java.util.Date(0); pullRequests.save(it) }
        mockMvc.perform(
            post(url(s, pr, "/edit")).session(s.managerSession).param("title", "새 제목 #2").param("body", "새 본문")
                .param("fromBranch", "refs/heads/master").param("toBranch", "refs/heads/master")
        ).andExpect(status().isSeeOther).andExpect(redirectedUrl(url(s, pr, "")))
        assertEquals("새 제목 #2", reload(pr).title); assertEquals("새 본문", reload(pr).body)
        assertTrue(reload(pr).updated!!.time > 0, "수정하면 갱신 시각이 바뀐다 (R-42-3)")
        assertEquals(0, issueEvents.findByIssueIdOrderByCreatedAscIdAsc(first.id!!).size); assertEquals(1, issueEvents.findByIssueIdOrderByCreatedAscIdAsc(second.id!!).size)
    }

    @Test
    fun `브랜치가 바뀌면 병합 검사를 다시 시작하고 제목만 바뀌면 하지 않는다 (R-43-3, v1_6은 하지 않았다)`() {
        val s = setup(); addChange(s); val pr = open(s)
        joinFork(s)
        GitTestSupport.appendCommits(repositories, s.fork, TestCommit("다른", mapOf("d.txt" to "d\n".toByteArray())), branch = "other")
        reload(pr).also { it.isMerging = true; pullRequests.save(it) }
        fun edit(title: String, fromBranch: String) = mockMvc.perform(
            post(url(s, pr, "/edit")).session(s.managerSession).param("title", title).param("body", "본문").param("fromBranch", fromBranch).param("toBranch", "refs/heads/master")
        ).andExpect(status().isSeeOther)
        edit("제목만 변경", "refs/heads/master")
        assertEquals(true, reload(pr).isMerging, "브랜치가 같으면 병합 검사를 다시 하지 않는다")
        edit("브랜치 변경", "refs/heads/other")
        assertEquals(false, reload(pr).isMerging, "브랜치가 바뀌면 병합 검사를 다시 한다")
    }

    @Test
    fun `브랜치를 바꿔 다른 열린 요청과 겹치면 받는 프로젝트(원본) 주소의 수정 폼으로 되돌려 보낸다 (R-43-2, v1_6은 포크 주소였다)`() {
        val s = setup(); addChange(s)
        joinFork(s)
        GitTestSupport.appendCommits(repositories, s.fork, TestCommit("다른", mapOf("c.txt" to "c\n".toByteArray())), branch = "other")
        val master = open(s); open(s, fromBranch = "refs/heads/other")
        mockMvc.perform(
            post(url(s, master, "/edit")).session(s.managerSession).param("title", "t").param("body", "b").param("fromBranch", "refs/heads/other").param("toBranch", "refs/heads/master")
        ).andExpect(status().isSeeOther).andExpect(redirectedUrl("/${s.origin.owner}/${s.origin.name}/pullRequest/${master.number}/editform"))
        assertEquals("refs/heads/master", reload(master).fromBranch)
    }

    @Test
    fun `병합된 요청의 보낸 브랜치를 지우고 되살릴 수 있다`() {
        val s = setup(); addChange(s, branch = "feature"); val pr = open(s, fromBranch = "refs/heads/feature")
        pr.state = State.MERGED; pr.receiver = s.manager; pullRequests.save(pr)
        val forkBranches = { repositories.openGitRepository(s.fork).use { r -> r.refDatabase.getRefsByPrefix("refs/heads/").map { it.name } } }
        assertTrue("refs/heads/feature" in forkBranches())
        mockMvc.perform(delete(url(s, pr, "/deletefrombranch")).session(login(s.manager))).andExpect(status().isSeeOther)
        assertNull(reload(pr).lastCommitId.takeIf { "refs/heads/feature" in forkBranches() })
        assertNotNull(reload(pr).lastCommitId); assertTrue("refs/heads/feature" !in forkBranches())
        mockMvc.perform(post(url(s, pr, "/restorefrombranch")).session(login(s.manager))).andExpect(status().isSeeOther)
        assertTrue("refs/heads/feature" in forkBranches())
    }

    @Autowired private lateinit var workflow: dev.yona.domain.pullrequest.PullRequestWorkflow

    @Test
    fun `같은 요청을 거의 함께 두 번 받아들여도 한 번만 병합한다`() {
        val s = setup(); addChange(s)
        val pr = open(s)
        // 두 번째 요청이 첫 병합이 끝나기 전에 온 경우와, 열려 있다고 읽어 둔 뒤 첫 병합이 끝난 경우이다
        var during: dev.yona.domain.pullrequest.AcceptResult? = null
        // 우회 권한을 묻는 때는 첫 요청이 병합하기 직전이다
        s.origin.rulesets.add(branchProtections.save(ruleset(s.origin)))
        assertEquals(dev.yona.domain.pullrequest.AcceptResult.MERGED, workflow.accept(pr, s.manager, canBypass = { during = workflow.accept(pr, s.manager); true }))
        assertEquals(dev.yona.domain.pullrequest.AcceptResult.IN_PROGRESS, during)
        entityManager.flush(); entityManager.clear()
        val head = masterHead(s.origin)
        val stale = org.mockito.Mockito.spy(reload(pr)); org.mockito.Mockito.doReturn(State.OPEN).`when`(stale).state
        assertEquals(dev.yona.domain.pullrequest.AcceptResult.NOT_OPEN, workflow.accept(stale, s.manager))
        assertEquals(head, masterHead(s.origin))
        assertEquals(1, pullRequestEvents.findByPullRequestIdOrderByCreatedAscIdAsc(pr.id!!).count { it.newValue == "merged" })
    }

    @Test
    fun `받는 브랜치를 HEAD로 적어 병합 규칙을 피하지 못한다`() {
        val s = setup(); addChange(s); addChange(s, file = "c.txt", branch = "feature")
        val rule = branchProtections.save(ruleset(s.origin)); s.origin.rulesets.add(rule)
        fun send(to: String) = mockMvc.perform(
            post("/${s.fork.owner}/${s.fork.name}/pullRequests").session(login(s.contributor)).param("fromProjectId", s.fork.id.toString()).param("toProjectId", s.origin.id.toString())
                .param("fromBranch", "refs/heads/feature").param("toBranch", to).param("title", "t").param("body", "b")
        )
        // `HEAD`라는 이름의 브랜치가 있어도 기본 브랜치가 아니라 그 브랜치로 저장한다
        repositories.openGitRepository(s.origin).use { r -> r.updateRef("refs/heads/HEAD").apply { setNewObjectId(r.resolve("refs/heads/master")) }.update() }
        send("HEAD").andExpect(status().isSeeOther)
        val aliased = pullRequests.findAll().maxByOrNull { it.id!! }!!; assertEquals("refs/heads/HEAD", aliased.toBranch)
        val master = masterHead(s.origin)
        workflow.accept(aliased, s.manager); assertEquals(master, masterHead(s.origin))
        repositories.openGitRepository(s.origin).use { r -> r.updateRef("refs/heads/HEAD").apply { isForceUpdate = true }.delete() }
        for (bad in listOf("HEAD", "refs/heads/none", "refs/heads/./master", "refs/heads/../heads/master")) send(bad).andExpect(status().isBadRequest)
        val pr = open(s); val before = masterHead(s.origin)
        mockMvc.perform(post(url(s, pr, "/edit")).session(s.managerSession).param("title", "t").param("body", "b").param("fromBranch", pr.fromBranch!!).param("toBranch", "HEAD")).andExpect(status().isBadRequest)
        // 이미 그렇게 저장된 요청도 받아들이지 않는다
        pr.toBranch = "HEAD"; pullRequests.save(pr); entityManager.flush()
        assertEquals(dev.yona.domain.pullrequest.AcceptResult.CONFLICT, workflow.accept(pr, s.manager))
        assertEquals(before, masterHead(s.origin))
    }

    @Test
    fun `병합 검사보다 먼저 받아들여도 함께 병합한 커밋이 목록에 남는다 (A-717)`() {
        val s = setup(); addChange(s); val pr = open(s)
        addChange(s, message = "검사하기 전의 커밋", file = "late.txt")
        assertEquals(dev.yona.domain.pullrequest.AcceptResult.MERGED, workflow.accept(pr, s.manager, method = dev.yona.domain.pullrequest.MergeMethod.MERGE))
        entityManager.flush()
        assertTrue(pullRequestCommitRows.findByPullRequestId(pr.id!!).any { it.commitMessage.orEmpty().startsWith("검사하기 전의 커밋") && it.state == dev.yona.domain.enumeration.PullRequestCommitState.CURRENT })
    }

    @Autowired private lateinit var pullRequestCommitRows: dev.yona.domain.pullrequest.PullRequestCommitRepository

    @Test
    fun `병합 검사가 돌고 있어 병합하지 못하면 이유를 알린다 (A-717)`() {
        val s = setup(); addChange(s); val pr = open(s)
        s.origin.rulesets.add(branchProtections.save(ruleset(s.origin)))
        addChange(s, file = "unchecked.txt")
        val response = mockMvc.perform(post(url(s, pr, "/accept")).session(s.managerSession)).andExpect(status().isSeeOther).andReturn()
        assertTrue("pullRequest.merge.busy" in response.request.session!!.let { session -> session.attributeNames.toList().joinToString { "${session.getAttribute(it)}" } } + response.flashMap.toString() + response.response.cookies.joinToString { it.value.orEmpty() })
    }

    @Test
    fun `병합된 요청의 브랜치를 바꾸려 하면 바꾸지 않고 알린다 (A-717)`() {
        val s = setup(); addChange(s); addChange(s, file = "c.txt", branch = "feature"); val pr = open(s)
        joinFork(s)
        assertEquals(dev.yona.domain.pullrequest.AcceptResult.MERGED, workflow.accept(pr, s.manager)); entityManager.flush()
        fun edit(from: String) = mockMvc.perform(post(url(s, pr, "/edit")).session(s.managerSession).param("title", "새 제목").param("body", "b").param("fromBranch", from).param("toBranch", pr.toBranch!!)).andExpect(status().isSeeOther).andReturn()
        assertEquals("pullRequest.merged.branches.fixed", edit("refs/heads/feature").flashMap["warning"]); assertTrue(reload(pr).title != "새 제목")
        edit(pr.fromBranch!!); assertEquals("새 제목", reload(pr).title)
    }

    @Test
    fun `강제 푸시로 사라진 커밋이 가리킨 이슈는 병합해도 닫지 않는다`() {
        val s = setup(); val issue = issues.save(Issue(project = s.origin, number = 77, title = "남아야 할 이슈", state = State.OPEN, authorId = s.manager.id, authorLoginId = s.manager.loginId, authorName = s.manager.name, createdDate = java.util.Date(), updatedDate = java.util.Date()))
        addChange(s); val kept = repositories.openGitRepository(s.fork).use { it.resolve("refs/heads/master") }
        addChange(s, message = "closes #77", file = "dropped.txt"); val pr = open(s)
        repositories.openGitRepository(s.fork).use { r -> r.updateRef("refs/heads/master").apply { setNewObjectId(kept); isForceUpdate = true }.update() }
        checks.check(pr.id!!, s.contributor.id!!)
        assertEquals(dev.yona.domain.pullrequest.AcceptResult.MERGED, workflow.accept(pr, s.manager)); entityManager.flush(); entityManager.clear()
        assertEquals(State.OPEN, issues.findById(issue.id!!).get().state)
    }

    @Test
    fun `서버가 멈춰 남은 병합 중 표시는 병합을 막지 않고 보내는 브랜치가 없으면 그렇게 알린다 (A-717)`() {
        val s = setup(); addChange(s); val pr = open(s); s.origin.rulesets.add(branchProtections.save(ruleset(s.origin)))
        pr.isMerging = true; pullRequests.save(pr); entityManager.flush()
        val tip = repositories.openGitRepository(s.fork).use { r -> r.resolve("refs/heads/master").also { r.updateRef("refs/heads/keep").apply { setNewObjectId(it) }.update(); r.updateRef("refs/heads/master").apply { isForceUpdate = true }.delete() } }
        assertEquals(dev.yona.domain.pullrequest.AcceptResult.SOURCE_MISSING, workflow.accept(pr, s.manager, canBypass = { true }))
        repositories.openGitRepository(s.fork).use { r -> r.updateRef("refs/heads/master").apply { setNewObjectId(tip) }.update() }
        assertEquals(dev.yona.domain.pullrequest.AcceptResult.MERGED, workflow.accept(pr, s.manager, canBypass = { true }))
    }

    @Autowired private lateinit var checks: dev.yona.domain.pullrequest.PullRequestCheckRunner

    @Test
    fun `병합하지 않은 요청의 보내는 브랜치는 화면의 주소로도 지우지 않는다`() {
        val s = setup(); addChange(s, branch = "feature"); val pr = open(s, fromBranch = "refs/heads/feature")
        // 받는 저장소가 머리 커밋을 이미 가지고 있어도(같은 저장소의 요청이 늘 그렇다) 병합하지 않았으면 지우지 않는다
        repositories.openGitRepository(s.origin).use { r -> org.eclipse.jgit.api.Git(r).fetch().setRemote(repositories.openGitRepository(s.fork).use { it.directory.absolutePath }).setRefSpecs("refs/heads/feature:refs/heads/copied").call() }
        mockMvc.perform(delete(url(s, pr, "/deletefrombranch")).session(login(s.manager))).andExpect(status().isSeeOther)
        assertTrue("refs/heads/feature" in forkBranches(s))
    }

    @Test
    fun `보내는 프로젝트의 코드를 볼 수 없으면 브랜치 이름을 숨기고 보내는 브랜치를 바꾸지 못한다 (A-459)`() {
        val s = setup(); addChange(s); addChange(s, file = "s.txt", branch = "secret-plan"); val pr = open(s)
        fun edit(from: String, title: String) = mockMvc.perform(post(url(s, pr, "/edit")).session(s.managerSession).param("title", title).param("body", "b").param("fromBranch", from).param("toBranch", "refs/heads/master"))
        fun form() = mockMvc.perform(get(url(s, pr, "/editform")).session(s.managerSession)).andExpect(status().isOk).andReturn().response.contentAsString
        assertTrue("secret-plan" in form(), "볼 수 있는 포크의 브랜치는 그대로 보인다")
        fun hidden(change: (Project) -> Unit) {
            change(s.fork); projects.save(s.fork); entityManager.flush()
            assertTrue("secret-plan" !in form()); assertTrue("refs/heads/master" in form())
            edit("refs/heads/secret-plan", "t").andExpect(status().isForbidden)
            edit("refs/heads/no-such", "t").andExpect(status().isForbidden) // 없는 이름과 있는 이름을 구별할 수 없다
            assertEquals("refs/heads/master", reload(pr).fromBranch)
            edit("refs/heads/master", "제목만 ${s.fork.projectScope}").andExpect(status().isSeeOther)
            assertEquals("제목만 ${s.fork.projectScope}", reload(pr).title)
        }
        hidden { it.projectScope = ProjectScope.PRIVATE }
        hidden { it.projectScope = ProjectScope.PUBLIC; it.isCodeAccessibleMemberOnly = true }
    }
}
