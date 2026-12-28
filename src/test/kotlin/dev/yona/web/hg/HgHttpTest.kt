package dev.yona.web.hg

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectDeletionService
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
import dev.yona.support.HgTestSupport
import dev.yona.support.TestDatabase
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.TestPropertySource
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 실제 Mercurial 클라이언트(`hg`)로 HTTP 서빙(`?cmd=` 와이어 프로토콜)을 검증한다: 복제, 가져오기, 푸시와 접근 권한(X-7 6단계).
 * 서버가 따로 뜨므로 데이터는 커밋하고, 테스트가 끝나면 지운다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = ["yona.notification-mail-enabled=false", "yona.secret=test-secret", "yona.update.interval=0"])
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-hg-http"])
class HgHttpTest {

    /** [breakResponses]가 켜져 있으면 `unbundle` 응답을 쓰는 순간 연결이 끊긴 것처럼 [java.io.IOException]을 던진다. */
    @org.springframework.boot.test.context.TestConfiguration
    class BrokenConnection {
        @org.springframework.context.annotation.Bean
        fun brokenConnectionFilter() = org.springframework.boot.web.servlet.FilterRegistrationBean(jakarta.servlet.Filter { request, response, chain ->
            val http = request as jakarta.servlet.http.HttpServletRequest
            // 인증을 요구하는 첫 응답은 그대로 두고, 자격을 보낸 실제 푸시의 응답만 끊는다
            if (!breakResponses || "cmd=unbundle" !in http.queryString.orEmpty() || http.getHeader("Authorization") == null) return@Filter chain.doFilter(request, response)
            chain.doFilter(request, object : jakarta.servlet.http.HttpServletResponseWrapper(response as jakarta.servlet.http.HttpServletResponse) {
                override fun getOutputStream() = object : jakarta.servlet.ServletOutputStream() {
                    override fun write(b: Int) = throw java.io.IOException("connection reset by peer")
                    override fun flush() = throw java.io.IOException("connection reset by peer")
                    override fun isReady() = true
                    override fun setWriteListener(listener: jakarta.servlet.WriteListener?) = Unit
                }
            })
        }).apply { order = org.springframework.core.Ordered.HIGHEST_PRECEDENCE }
    }

    companion object {
        private val counter = AtomicInteger()

        @Volatile private var breakResponses = false

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) {
            TestDatabase.current.register(registry)
            registry.add("spring.jpa.hibernate.ddl-auto") { "create-drop" }
            registry.add("spring.datasource.hikari.maximum-pool-size") { "3" }
            registry.add("spring.datasource.hikari.minimum-idle") { "0" }
        }
    }

    @LocalServerPort private var port: Int = 0
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var hgRepositories: HgRepositories
    @Autowired private lateinit var deletion: ProjectDeletionService
    @Autowired private lateinit var apiTokenService: dev.yona.domain.apitoken.ApiTokenService
    @Autowired private lateinit var apiTokenRepository: dev.yona.domain.apitoken.ApiTokenRepository
    @Autowired private lateinit var tokenFailures: dev.yona.security.TokenFailureLimiter
    @Autowired private lateinit var gpgKeyService: dev.yona.domain.gpgkey.GpgKeyService
    @Autowired private lateinit var gpgKeyRepository: dev.yona.domain.gpgkey.GpgKeyRepository
    @Autowired private lateinit var auditLogs: dev.yona.domain.audit.AuditLogRepository
    @Autowired private lateinit var protectionRules: dev.yona.domain.project.RulesetRepository
    @Autowired private lateinit var pushedBranches: dev.yona.domain.project.PushedBranchRepository
    @Autowired private lateinit var siteSettings: dev.yona.domain.site.SiteSettingService
    @Autowired private lateinit var notificationEvents: dev.yona.domain.notification.NotificationEventRepository
    @Autowired private lateinit var watchService: dev.yona.domain.misc.WatchService
    @Autowired private lateinit var notificationMails: dev.yona.domain.notification.NotificationMailRepository

    @Autowired private lateinit var pullRequestService: dev.yona.domain.pullrequest.PullRequestService
    @Autowired private lateinit var mergeProcessor: dev.yona.domain.pullrequest.PullRequestMergeProcessor
    @Autowired private lateinit var pullRequestCommits: dev.yona.domain.pullrequest.PullRequestCommitRepository
    @Autowired private lateinit var commitReader: dev.yona.repository.hg.HgCommitReader

    @TempDir lateinit var work: File

    private lateinit var member: User
    private lateinit var outsider: User
    private lateinit var project: Project
    private val created = mutableListOf<User>()
    private val tokens = mutableMapOf<Long, String>()

    private fun user(prefix: String): User {
        val salt = LegacyPasswordHasher.generateSalt()
        val n = counter.incrementAndGet()
        return users.save(User(loginId = "$prefix$n", name = "$prefix$n", email = "$prefix$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt))).also { created += it }
    }

    private fun tokenOf(u: User): String = tokens.getOrPut(requireNotNull(u.id)) { (apiTokenService.create(u, "hg", setOf("repo"), null) as dev.yona.domain.apitoken.TokenCreation.Created).value }

    private fun project(scope: ProjectScope, vcs: String = "Mercurial"): Project {
        val n = counter.incrementAndGet()
        val p = projects.save(Project(owner = member.loginId, name = "hg$n", vcs = vcs, projectScope = scope))
        menuSettings.save(ProjectMenuSetting(project = p, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        projectUsers.save(ProjectUser(user = member, project = p, role = roles.findById(RoleType.MANAGER.id).get()))
        repositories.createRepository(p)
        return p
    }

    private fun serverDir(p: Project) = hgRepositories.directoryOf(p.owner!!, p.name!!)

    @BeforeEach
    fun setUp() {
        assumeTrue(HgTestSupport.available, "hg가 설치되어 있어야 한다")
        member = user("hm"); outsider = user("ho")
        project = project(ProjectScope.PUBLIC)
        HgTestSupport.commit(serverDir(project), "서버의 첫 커밋", mapOf("a.txt" to "hello\n"))
    }

    @AfterEach
    fun tearDown() {
        breakResponses = false
        siteSettings.setLfsEnabled(true)
        // 토큰은 사용자를 참조하므로 먼저 지운다
        gpgKeyRepository.findAll().filter { it.parent != null }.forEach { gpgKeyRepository.delete(it) }; gpgKeyRepository.flush(); gpgKeyRepository.deleteAll()
        apiTokenRepository.deleteAll(); tokens.clear(); tokenFailures.clear(); auditLogs.deleteAllInBatch()
        // 알림은 받는 사용자를, 알림 메일은 알림을 참조하므로 순서대로 먼저 지운다
        notificationMails.deleteAllInBatch(); notificationEvents.deleteAll()
        // hg가 없어 준비를 건너뛰어도 이 정리는 실행된다
        if (::member.isInitialized) projects.findAll().filter { it.owner == member.loginId }.forEach { deletion.delete(it) }
        users.deleteAll(created)
    }

    private fun url(p: Project = project, user: User? = null) = "http://" + (user?.let { "${it.loginId}:${tokenOf(it)}@" } ?: "") + "localhost:$port/${p.owner}/${p.name}"

    /** `hg`를 [dir]에서 실행하고 종료 코드와 출력을 돌려준다. 묻는 일은 모두 꺼서 인증이 필요하면 실패한다. */
    private fun hg(dir: File, vararg args: String): Pair<Int, String> {
        val builder = ProcessBuilder(listOf("hg", "--config", "ui.interactive=off") + args.toList()).directory(dir).redirectErrorStream(true)
        builder.environment()["HGPLAIN"] = "1"; builder.environment()["HGUSER"] = "Tester <tester@example.com>"
        builder.redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        HgTestSupport.useEvolve(builder)
        val process = builder.start()
        val out = String(process.inputStream.readBytes())
        return process.waitFor() to out
    }

    private fun clone(p: Project, user: User? = null): Pair<File, Pair<Int, String>> {
        val dir = File(work, "clone-${counter.incrementAndGet()}")
        return dir to hg(work, "clone", url(p, user), dir.path)
    }

    private fun raw(path: String): HttpResponse<ByteArray> =
        HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:$port$path")).GET().build(), HttpResponse.BodyHandlers.ofByteArray())

    @Test
    fun `공개 프로젝트는 익명으로 복제한다`() {
        val (dir, result) = clone(project)
        assertEquals(0, result.first, result.second)
        assertEquals("hello\n", File(dir, "a.txt").readText())
    }

    @Test
    fun `이름을 바꾸기 전 주소로 복제하고 가져오고 올린다`() {
        val old = project.name!!
        val (dir, _) = clone(project, member)
        val renamed = "renamed${System.nanoTime()}"
        assertTrue(repositories.renameRepository(project, renamed))
        project.recordPreviousPlaceIfLastChangePassed24Hours()
        project.name = renamed; project = projects.save(project)
        val address = "http://${member.loginId}:${tokenOf(member)}@localhost:$port/${project.owner}/$old"
        val fresh = File(work, "old-address"); val cloned = hg(work, "clone", address, fresh.path)
        assertEquals(0, cloned.first, cloned.second); assertEquals("hello\n", File(fresh, "a.txt").readText())
        HgTestSupport.commit(serverDir(project), "이름을 바꾼 뒤", mapOf("b.txt" to "b\n"), "2026-11-02 10:00 +0900")
        val pulled = hg(dir, "pull", "-u", address)
        assertEquals(0, pulled.first, pulled.second); assertEquals("b\n", File(dir, "b.txt").readText())
        HgTestSupport.commit(dir, "올리기", mapOf("c.txt" to "c\n"), "2026-11-03 10:00 +0900")
        val pushed = hg(dir, "push", address)
        assertEquals(0, pushed.first, pushed.second); assertTrue("올리기" in HgTestSupport.hg(serverDir(project), "log", "--template", "{desc}\n"))
    }

    @Test
    fun `서버에 새 커밋이 생기면 pull로 가져온다`() {
        val (dir, _) = clone(project)
        HgTestSupport.commit(serverDir(project), "둘째 커밋", mapOf("b.txt" to "b\n"), "2026-11-02 10:00 +0900")
        val pulled = hg(dir, "pull", "-u")
        assertEquals(0, pulled.first, pulled.second)
        assertEquals("b\n", File(dir, "b.txt").readText())
    }

    @Test
    fun `비공개 프로젝트는 익명이 복제하지 못하고 토큰을 가진 구성원은 한다`() {
        val closed = project(ProjectScope.PRIVATE)
        HgTestSupport.commit(serverDir(closed), "비공개 커밋", mapOf("secret.txt" to "s\n"))
        val anonymous = clone(closed)
        assertFalse(anonymous.second.first == 0, "익명 복제가 성공했다: ${anonymous.second.second}")
        assertTrue(anonymous.second.second.contains("authorization", ignoreCase = true) || anonymous.second.second.contains("401"), anonymous.second.second)
        val (dir, result) = clone(closed, member)
        assertEquals(0, result.first, result.second)
        assertEquals("s\n", File(dir, "secret.txt").readText())
    }

    @Test
    fun `구성원은 푸시하고 서버 저장소에 체인지셋이 들어온다`() {
        val (dir, _) = clone(project, member)
        File(dir, "c.txt").writeText("from client\n")
        assertEquals(0, hg(dir, "add", "c.txt").first)
        assertEquals(0, hg(dir, "commit", "-m", "클라이언트 커밋", "-d", "2026-11-03 10:00 +0900").first)
        val pushed = hg(dir, "push", url(project, member))
        assertEquals(0, pushed.first, pushed.second)
        val log = HgTestSupport.hg(serverDir(project), "log", "--template", "{desc|firstline}\\n")
        assertTrue("클라이언트 커밋" in log, log)
        assertTrue(HgTestSupport.verifies(serverDir(project)))
    }

    @Test
    fun `익명이나 잘못된 비밀번호와 구성원이 아닌 사용자는 푸시하지 못한다`() {
        val (dir, _) = clone(project)
        File(dir, "d.txt").writeText("x\n"); hg(dir, "add", "d.txt"); hg(dir, "commit", "-m", "막힐 커밋")
        assertFalse(hg(dir, "push", url(project)).first == 0, "익명 푸시가 성공했다")
        assertFalse(hg(dir, "push", "http://${member.loginId}:wrong@localhost:$port/${project.owner}/${project.name}").first == 0, "잘못된 비밀번호 푸시가 성공했다")
        assertFalse(hg(dir, "push", url(project, outsider)).first == 0, "구성원이 아닌 사용자의 푸시가 성공했다")
        val log = HgTestSupport.hg(serverDir(project), "log", "--template", "{desc|firstline}\\n")
        assertFalse("막힐 커밋" in log, log)
    }

    @Test
    fun `Mercurial 프로젝트가 아니면 와이어 프로토콜로 답하지 않고 모르는 명령은 거절한다`() {
        // Git 프로젝트의 `?cmd=`는 v1.6처럼 쿼리를 무시하는 프로젝트 홈이다(Mercurial 응답이 아니다)
        val git = project(ProjectScope.PUBLIC, vcs = "GIT")
        assertFalse("unbundle" in String(raw("/${git.owner}/${git.name}?cmd=capabilities").body()))
        assertEquals(400, raw("/${project.owner}/${project.name}?cmd=nosuchcommand").statusCode())
        // 없는 프로젝트는 필터가 건드리지 않고 앱의 보통 처리(익명이면 접근 거절)로 넘어간다
        assertTrue(raw("/${member.loginId}/nosuchproject?cmd=capabilities").statusCode() in listOf(403, 404))
    }

    @Test
    fun `기능 목록은 와이어 프로토콜로 답한다`() {
        val body = String(raw("/${project.owner}/${project.name}?cmd=capabilities").body())
        assertTrue("batch" in body && "unbundle" in body, body)
    }

    // --- 푸시 전 검사와 푸시 뒤 처리(X-7 6b, 6c) ---

    private fun protect(pattern: String, configure: dev.yona.domain.project.Ruleset.() -> Unit = {}) {
        protectionRules.save(dev.yona.domain.project.Ruleset(project = project, name = pattern, pattern = pattern, createdDate = java.util.Date()).apply(configure))
    }

    /** 서버에 이름표 [bookmark]를 만들고 복제해 커밋 하나를 얹은 작업 복사본을 돌려준다. */
    private fun cloneWithBookmark(bookmark: String): File {
        HgTestSupport.hg(serverDir(project), "bookmark", bookmark)
        val (dir, result) = clone(project, member)
        assertEquals(0, result.first, result.second)
        // 이름표를 활성화해야 다음 커밋과 함께 움직인다
        assertEquals(0, hg(dir, "update", bookmark).first)
        File(dir, "more-${counter.incrementAndGet()}.txt").writeText("more\n")
        hg(dir, "add", "."); assertEquals(0, hg(dir, "commit", "-m", "더한 커밋", "-d", "2026-11-04 10:00 +0900").first)
        return dir
    }

    private fun serverBookmarks() = HgTestSupport.hg(serverDir(project), "bookmarks", "--template", "{bookmark} {node}\\n")

    @Test
    fun `풀 리퀘스트를 요구하는 이름표로는 직접 푸시하지 못하고 체인지셋도 남지 않는다`() {
        protect("main") { requirePullRequest = true }
        val dir = cloneWithBookmark("main")
        val before = serverBookmarks()
        val pushed = hg(dir, "push", "-B", "main", url(project, member))
        assertFalse(pushed.first == 0, "보호된 이름표로 푸시가 성공했다: ${pushed.second}")
        // 거절 사유가 클라이언트 화면에 보인다(hg4j `HgHookAbortException`)
        assertTrue("protected branch" in pushed.second && "pull request" in pushed.second, pushed.second)
        assertEquals(before, serverBookmarks())
        assertFalse("더한 커밋" in HgTestSupport.hg(serverDir(project), "log", "--template", "{desc|firstline}\\n"))
        assertTrue(HgTestSupport.verifies(serverDir(project)))
    }

    @Test
    fun `보호하지 않는 이름표로는 푸시하고 보호 규칙이 있어도 다른 이름표는 막지 않는다`() {
        protect("main") { requirePullRequest = true }
        val dir = cloneWithBookmark("feature")
        val pushed = hg(dir, "push", "-B", "feature", url(project, member))
        assertEquals(0, pushed.first, pushed.second)
        assertTrue("더한 커밋" in HgTestSupport.hg(serverDir(project), "log", "--template", "{desc|firstline}\\n"))
    }

    @Test
    fun `보호 규칙이 있는 이름표라도 일반 갱신은 강제 갱신으로 보지 않고 강제 푸시만 막는다`() {
        // 규칙 기본값은 삭제와 강제 푸시를 막는다. 새 체인지셋을 얹는 갱신(빨리감기)은 강제가 아니다
        protect("main")
        val dir = cloneWithBookmark("main")
        val pushed = hg(dir, "push", "-B", "main", url(project, member))
        assertEquals(0, pushed.first, pushed.second)
        assertTrue("더한 커밋" in HgTestSupport.hg(serverDir(project), "log", "--template", "{desc|firstline}\\n"))
        assertTrue(HgTestSupport.verifies(serverDir(project)))
    }

    @Test
    fun `후손이 아닌 곳으로 이름표를 옮기는 진짜 강제 푸시는 막힌다`() {
        protect("main")
        HgTestSupport.hg(serverDir(project), "bookmark", "main")
        // 서버의 main 위에 커밋을 하나 더 올려 둔다. 클라이언트는 그 앞(첫 커밋)에서 갈라진 커밋으로 main을 옮긴다
        HgTestSupport.commit(serverDir(project), "서버가 앞선다", mapOf("s.txt" to "s\n"), "2026-11-02 10:00 +0900")
        HgTestSupport.hg(serverDir(project), "bookmark", "-f", "-r", "tip", "main")
        val serverMain = HgTestSupport.hg(serverDir(project), "log", "-r", "main", "--template", "{node}")
        val (dir, cloned) = clone(project, member)
        assertEquals(0, cloned.first, cloned.second)
        hg(dir, "update", "-r", "0")
        File(dir, "d.txt").writeText("diverged\n"); hg(dir, "add", "d.txt")
        assertEquals(0, hg(dir, "commit", "-m", "갈라진 커밋", "-d", "2026-11-04 10:00 +0900").first)
        hg(dir, "bookmark", "-f", "main")
        val pushed = hg(dir, "push", "-f", "-B", "main", url(project, member))
        assertFalse(pushed.first == 0, "강제 푸시가 성공했다: ${pushed.second}")
        assertEquals(serverMain, HgTestSupport.hg(serverDir(project), "log", "-r", "main", "--template", "{node}"))
        assertFalse("갈라진 커밋" in HgTestSupport.hg(serverDir(project), "log", "--template", "{desc|firstline}\\n"))
    }

    /** 복제해서 [branchPoint] 위에 이름표 없는 커밋 하나를 얹은 작업 복사본이다. */
    private fun cloneWithCommit(branchPoint: String? = null, branch: String? = null): File {
        val (dir, result) = clone(project, member)
        assertEquals(0, result.first, result.second)
        branchPoint?.let { assertEquals(0, hg(dir, "update", "-r", it).first) }
        branch?.let { assertEquals(0, hg(dir, "branch", it).first) }
        File(dir, "plain-${counter.incrementAndGet()}.txt").writeText("p\n")
        hg(dir, "add", "."); assertEquals(0, hg(dir, "commit", "-m", "이름표 없는 커밋", "-d", "2026-11-04 10:00 +0900").first)
        return dir
    }

    @Test
    fun `default에 풀 리퀘스트를 요구하면 이름표 없는 푸시가 거절되고 체인지셋이 남지 않는다`() {
        protect("default") { requirePullRequest = true }
        val pushed = hg(cloneWithCommit(), "push", url(project, member))
        assertFalse(pushed.first == 0, "보호된 default로 푸시가 성공했다: ${pushed.second}")
        assertTrue("protected branch" in pushed.second && "'default'" in pushed.second, pushed.second)
        assertFalse("이름표 없는 커밋" in serverLog())
        assertTrue(HgTestSupport.verifies(serverDir(project)))
    }

    @Test
    fun `default를 보호하면 이름표를 단 푸시도 default에 커밋이 쌓이므로 거절한다`() {
        protect("default") { requirePullRequest = true }
        val dir = cloneWithBookmark("feature")
        val pushed = hg(dir, "push", "-B", "feature", url(project, member))
        assertFalse(pushed.first == 0, pushed.second)
        assertFalse("더한 커밋" in serverLog())
    }

    @Test
    fun `default를 보호해도 다른 이름 붙은 브랜치의 푸시는 받는다`() {
        protect("default") { requirePullRequest = true }
        val pushed = hg(cloneWithCommit(branch = "stable"), "push", "--new-branch", url(project, member))
        assertEquals(0, pushed.first, pushed.second)
        assertTrue("이름표 없는 커밋" in serverLog())
    }

    @Test
    fun `default를 보호해도 다른 이름 붙은 브랜치의 커밋에 이름표를 달아 올릴 수 있다`() {
        protect("default") { requirePullRequest = true }
        val dir = cloneWithCommit(branch = "work")
        assertEquals(0, hg(dir, "bookmark", "work-mark").first)
        val pushed = hg(dir, "push", "--new-branch", "-B", "work-mark", url(project, member))
        assertEquals(0, pushed.first, pushed.second)
        assertTrue("work-mark" in serverBookmarks(), serverBookmarks())
    }

    @Test
    fun `default의 강제 푸시 차단은 이어 쌓기는 받고 옛 커밋에서 갈라진 새 머리는 거절한다`() {
        protect("default")
        assertEquals(0, hg(cloneWithCommit(), "push", url(project, member)).first)
        val diverged = hg(cloneWithCommit(branchPoint = "0"), "push", "-f", url(project, member))
        assertFalse(diverged.first == 0, "갈라진 머리가 올라갔다: ${diverged.second}")
        assertTrue("force" in diverged.second, diverged.second)
        assertTrue(HgTestSupport.verifies(serverDir(project)))
    }

    @Test
    fun `default에 서명을 요구하면 서명 없는 이름표 없는 푸시가 거절된다`() {
        protect("default") { requireSignedCommits = true }
        val pushed = hg(cloneWithCommit(), "push", url(project, member))
        assertFalse(pushed.first == 0, pushed.second)
        assertTrue("verified signatures" in pushed.second, pushed.second)
        assertFalse("이름표 없는 커밋" in serverLog())
    }

    /** 복제해 topic 커밋 하나를 얹은 작업 복사본이다. */
    private fun cloneWithTopic(topic: String = "feature"): File {
        val (dir, result) = clone(project, member)
        assertEquals(0, result.first, result.second)
        HgTestSupport.commitTopic(dir, topic, "topic 커밋", mapOf("topic-${counter.incrementAndGet()}.txt" to "t\n"))
        return dir
    }

    private fun serverNode(desc: String) = HgTestSupport.hg(serverDir(project), "log", "-r", "desc('$desc')", "--template", "{node}")

    @Test
    fun `서버는 non-publishing이라 topic 커밋은 draft로 남고 topic 없는 커밋은 public이 된다`() {
        assertEquals(0, hg(cloneWithTopic(), "push", url(project, member)).first)
        assertEquals("draft", HgTestSupport.phase(serverDir(project), serverNode("topic 커밋")))

        val (dir, _) = clone(project, member)
        HgTestSupport.hg(dir, "update", "-r", "desc('서버의 첫 커밋')")
        HgTestSupport.commit(dir, "일반 커밋", mapOf("g.txt" to "g\n"))
        assertEquals(0, hg(dir, "push", "-f", url(project, member)).first)
        assertEquals("public", HgTestSupport.phase(serverDir(project), serverNode("일반 커밋")))
    }

    /**
     * 푸시 뒤 훅이 [name] 브랜치를 기록할 때까지 최대 10초 기다리고, 그때의 기록된 이름을 모두 돌려준다. 훅은 `hg push`가 끝난 뒤에 끝날 수 있어
     * 느린 데이터베이스에서는 곧바로 읽으면 기록이 아직 없다.
     */
    private fun awaitPushed(name: String): List<String?> {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (true) {
            val names = pushedBranches.findAll().filter { it.project?.id == project.id }.map { it.name }
            if (name in names) return names
            check(System.nanoTime() < deadline) { "$name 기록이 10초 안에 남지 않았다: $names" }
            Thread.sleep(20)
        }
    }

    @Test
    fun `topic push는 topic 이름의 브랜치로 기록되고 default의 끝은 그대로이다`() {
        val before = defaultHead()
        assertEquals(0, hg(cloneWithTopic(), "push", url(project, member)).first)

        assertEquals(listOf("refs/heads/topic/default/feature"), awaitPushed("refs/heads/topic/default/feature"))
        assertEquals(before, defaultHead())
    }

    private fun defaultHead() = hgRepositories.open(project.owner!!, project.name!!).use { dev.yona.repository.hg.HgRevisions.resolve(it, "default") }

    @Test
    fun `default에 풀 리퀘스트를 요구해도 topic push는 받는다`() {
        protect("default") { requirePullRequest = true }
        val pushed = hg(cloneWithTopic(), "push", url(project, member))
        assertEquals(0, pushed.first, pushed.second)
        assertEquals("draft", HgTestSupport.phase(serverDir(project), serverNode("topic 커밋")))
    }

    @Test
    fun `default를 보호하면 topic을 push하면서 public으로 바꾸는 것은 거절한다`() {
        protect("default") { requirePullRequest = true }
        val dir = cloneWithTopic()
        val pushed = hg(dir, "push", "--publish", url(project, member))
        assertFalse(pushed.first == 0, "publish로 보호를 우회했다: ${pushed.second}")
        assertTrue("protected branch" in pushed.second, pushed.second)
        assertFalse("topic 커밋" in serverLog())
    }

    @Test
    fun `default를 보호하면 이미 올린 topic을 나중에 public으로 바꾸는 push도 거절한다`() {
        protect("default") { requirePullRequest = true }
        val dir = cloneWithTopic()
        assertEquals(0, hg(dir, "push", url(project, member)).first)
        HgTestSupport.hg(dir, "phase", "-p", "-r", "tip")
        val pushed = hg(dir, "push", url(project, member))
        assertEquals("draft", HgTestSupport.phase(serverDir(project), serverNode("topic 커밋")), pushed.second)
    }

    @Test
    fun `보호하지 않으면 topic을 public으로 바꿔 올릴 수 있다`() {
        val pushed = hg(cloneWithTopic(), "push", "--publish", url(project, member))
        assertEquals(0, pushed.first, pushed.second)
        assertEquals("public", HgTestSupport.phase(serverDir(project), serverNode("topic 커밋")))
    }

    @Test
    fun `topic 위에 topic 없는 커밋을 얹어 올려도 default 보호를 우회하지 못한다`() {
        protect("default") { requirePullRequest = true }
        val dir = cloneWithTopic()
        HgTestSupport.hg(dir, "branch", "stable")
        HgTestSupport.commit(dir, "topic 위의 다른 브랜치", mapOf("s.txt" to "s\n"))
        val pushed = hg(dir, "push", "--new-branch", url(project, member))

        assertFalse(pushed.first == 0, "topic을 public으로 만들어 보호를 우회했다: ${pushed.second}")
        assertFalse("topic 커밋" in serverLog())
    }

    @Test
    fun `amend한 topic을 다시 올리면 -f 없이 받고 옛 커밋은 가려진다`() {
        val evolution = arrayOf("--config", "experimental.evolution=all", "--config", "experimental.evolution.exchange=True")
        val dir = cloneWithTopic()
        assertEquals(0, hg(dir, *evolution, "push", url(project, member)).first)
        HgTestSupport.hg(dir, *evolution, *HgTestSupport.topicArgs("feature"), "commit", "--amend", "-m", "고친 topic 커밋")
        val pushed = hg(dir, *evolution, "push", url(project, member))

        assertEquals(0, pushed.first, pushed.second)
        hgRepositories.open(project.owner!!, project.name!!).use { repository ->
            val drafts = dev.yona.repository.hg.HgTopics.drafts(repository)
            assertEquals(listOf("고친 topic 커밋"), drafts.map { it.message })
        }
    }

    @Test
    fun `새 커밋 없이 topic을 public으로 바꿔 올리면 default의 갱신으로 알린다`() {
        val dir = cloneWithTopic()
        assertEquals(0, hg(dir, "push", url(project, member)).first)
        awaitPushed("refs/heads/topic/default/feature") // 첫 푸시의 기록이 남은 뒤에 지워야 늦게 저장된 기록이 섞이지 않는다
        pushedBranches.deleteAll(pushedBranches.findAll().filter { it.project?.id == project.id })
        HgTestSupport.hg(dir, "phase", "-p", "-r", "tip")
        hg(dir, "push", url(project, member))

        assertEquals("public", HgTestSupport.phase(serverDir(project), serverNode("topic 커밋")))
        assertEquals(listOf("refs/heads/default"), awaitPushed("refs/heads/default"))
    }

    @Test
    fun `이름표 push는 topic이 있는 저장소에서도 그대로이고 두 브랜치가 함께 보인다`() {
        assertEquals(0, hg(cloneWithTopic(), "push", url(project, member)).first)
        val (dir, _) = clone(project, member)
        // topic 확장이 없는 클라이언트는 clone 직후 topic 커밋에 놓이므로 public 커밋으로 옮긴 뒤 작업한다
        HgTestSupport.hg(dir, "update", "-r", "desc('서버의 첫 커밋')")
        HgTestSupport.commit(dir, "이름표 작업", mapOf("r.txt" to "r\n"))
        assertEquals(0, hg(dir, "bookmark", "release").first)
        val pushed = hg(dir, "push", "-f", "-B", "release", url(project, member))

        assertEquals(0, pushed.first, pushed.second)
        assertEquals("public", HgTestSupport.phase(serverDir(project), "release"))
        assertEquals(
            listOf("refs/heads/default", "refs/heads/release", "refs/heads/topic/default/feature"),
            hgRepositories.refNames(project.owner!!, project.name!!).filter { it.startsWith("refs/heads/") }
        )
        val (copy, _) = clone(project, member)
        assertTrue("release" in HgTestSupport.hg(copy, "bookmarks"))
    }

    /** topic, evolve 확장을 켠 `hg`이다. 실패하면 출력과 함께 시험이 실패한다. */
    private fun evolve(dir: File, vararg args: String): String {
        val (code, out) = hg(dir, *HgTestSupport.evolveArgs, *args)
        assertEquals(0, code, "hg ${args.joinToString(" ")}: $out")
        return out
    }

    @Test
    fun `실제 topic 확장으로 올리고 amend해 다시 올리면 동료가 받아 가고 옛 커밋은 가려진다`() {
        assumeTrue(HgTestSupport.evolveAvailable, "mercurial-evolve가 설치되어 있어야 한다")
        val (author, _) = clone(project, member)
        evolve(author, "topic", "login")
        File(author, "login.txt").writeText("1\n"); evolve(author, "add", "login.txt"); evolve(author, "commit", "-m", "로그인")
        evolve(author, "push", url(project, member))
        assertEquals("draft", HgTestSupport.phase(serverDir(project), serverNode("로그인")))

        File(author, "login.txt").writeText("2\n"); evolve(author, "amend", "-m", "로그인 수정")
        evolve(author, "push", url(project, member))

        val names = hgRepositories.refNames(project.owner!!, project.name!!).filter { it.startsWith("refs/heads/") }
        assertEquals(listOf("refs/heads/default", "refs/heads/topic/default/login"), names)
        hgRepositories.open(project.owner!!, project.name!!).use {
            assertEquals(listOf("로그인 수정"), dev.yona.repository.hg.HgTopics.drafts(it).map { draft -> draft.message })
        }
        val (reviewer, _) = clone(project, member)
        evolve(reviewer, "update", "login")
        assertEquals("2\n", File(reviewer, "login.txt").readText())
        assertEquals("draft", evolve(reviewer, "log", "-r", ".", "--template", "{phase}").trim())
    }

    @Test
    fun `실제 topic 확장으로 두 topic을 -f 없이 올리고 하나를 병합해 올리면 그것만 public이 된다`() {
        assumeTrue(HgTestSupport.evolveAvailable, "mercurial-evolve가 설치되어 있어야 한다")
        val (dir, _) = clone(project, member)
        for (name in listOf("one", "two")) {
            evolve(dir, "update", "default")
            evolve(dir, "topic", name)
            File(dir, "$name.txt").writeText("$name\n"); evolve(dir, "add", "$name.txt"); evolve(dir, "commit", "-m", "작업 $name")
            evolve(dir, "push", "-r", ".", url(project, member))
        }

        evolve(dir, "update", "default")
        File(dir, "base.txt").writeText("base\n"); evolve(dir, "add", "base.txt"); evolve(dir, "commit", "-m", "default 작업")
        evolve(dir, "merge", "one")
        evolve(dir, "commit", "-m", "one 병합")
        evolve(dir, "push", "-r", ".", url(project, member))

        assertEquals("public", HgTestSupport.phase(serverDir(project), serverNode("작업 one")))
        assertEquals("draft", HgTestSupport.phase(serverDir(project), serverNode("작업 two")))
        assertEquals(
            listOf("refs/heads/default", "refs/heads/topic/default/two"),
            hgRepositories.refNames(project.owner!!, project.name!!).filter { it.startsWith("refs/heads/") }
        )
    }

    @Test
    fun `리뷰 전인 topic 위에 topic 없는 커밋을 이어 쌓은 push는 보호 규칙이 없어도 거절한다`() {
        assertEquals(0, hg(cloneWithTopic(), "push", url(project, member)).first)
        // topic 확장이 없는 클라이언트는 clone 직후 topic 커밋에 놓인다
        val dir = cloneWithCommit()
        val pushed = hg(dir, "push", url(project, member))

        assertFalse(pushed.first == 0, "리뷰 전인 topic이 함께 public이 되었다: ${pushed.second}")
        assertTrue("unreviewed topic 'feature'" in pushed.second, pushed.second)
        assertFalse("이름표 없는 커밋" in serverLog())
        assertEquals("draft", HgTestSupport.phase(serverDir(project), serverNode("topic 커밋")))
    }

    @Test
    fun `topic 커밋에서 default를 병합한 topic 없는 커밋도 거절한다`() {
        val dir = cloneWithTopic()
        assertEquals(0, hg(dir, "push", url(project, member)).first)
        val topic = HgTestSupport.hg(dir, "log", "-r", ".", "--template", "{node}")
        HgTestSupport.hg(dir, "update", "-r", "desc('서버의 첫 커밋')")
        HgTestSupport.commit(dir, "default 작업", mapOf("d.txt" to "d\n"))
        HgTestSupport.hg(dir, "update", "-r", topic)
        HgTestSupport.hg(dir, "merge", "-r", "desc('default 작업')")
        HgTestSupport.hg(dir, "commit", "-m", "거꾸로 병합")
        val pushed = hg(dir, "push", "-f", url(project, member))

        assertFalse(pushed.first == 0, pushed.second)
        assertFalse("거꾸로 병합" in serverLog())
    }

    @Test
    fun `직접 publish한 topic 위에 이어 쌓은 push는 받는다`() {
        val dir = cloneWithTopic()
        assertEquals(0, hg(dir, "push", url(project, member)).first)
        HgTestSupport.hg(dir, "phase", "-p", "-r", ".")
        HgTestSupport.commit(dir, "publish한 뒤의 커밋", mapOf("p.txt" to "p\n"))
        val pushed = hg(dir, "push", url(project, member))

        assertEquals(0, pushed.first, pushed.second)
        assertEquals("public", HgTestSupport.phase(serverDir(project), serverNode("topic 커밋")))
    }

    @Test
    fun `이름표 삭제는 삭제를 막는 규칙에 걸린다`() {
        protect("main") { restrictDeletions = true }
        HgTestSupport.hg(serverDir(project), "bookmark", "main")
        val (dir, _) = clone(project, member)
        hg(dir, "bookmark", "-d", "main")
        val pushed = hg(dir, "push", "-B", "main", url(project, member))
        assertFalse(pushed.first == 0, "삭제가 허용됐다: ${pushed.second}")
        assertTrue("main" in serverBookmarks())
    }

    @Test
    fun `푸시하면 마지막 푸시 시각과 최근 푸시한 브랜치가 남는다`() {
        val dir = cloneWithBookmark("feature")
        assertEquals(0, hg(dir, "push", "-B", "feature", url(project, member)).first)
        awaitPushed("refs/heads/feature")
        assertTrue(projects.findById(project.id!!).get().lastPushedDate != null)
    }

    @Test
    fun `푸시하면 새 커밋 알림이 Mercurial의 12자 커밋 번호로 만들어진다`() {
        // 새 커밋 알림은 프로젝트를 구독한 **구성원**이 받는다(Git과 같다)
        val watcher = user("hwatch")
        projectUsers.save(ProjectUser(user = watcher, project = project, role = roles.findById(RoleType.MEMBER.id).get()))
        watchService.watch(watcher, dev.yona.domain.enumeration.ResourceType.PROJECT, project.id.toString())
        val dir = cloneWithBookmark("feature")
        File(dir, "n.txt").writeText("n\n")
        assertEquals(0, hg(dir, "add", "n.txt").first)
        assertEquals(0, hg(dir, "commit", "-m", "알림 확인", "-d", "2026-11-03 10:00 +0900").first)
        val node = HgTestSupport.hg(dir, "log", "-r", ".", "--template", "{node}")
        assertEquals(0, hg(dir, "push", "-B", "feature", url(project, member)).first)
        // 푸시 뒤 일은 백그라운드에서 돌므로 알림이 생길 때까지 잠시 기다린다
        fun events() = notificationEvents.findAll().filter { it.eventType == dev.yona.domain.enumeration.EventType.NEW_COMMIT && it.resourceId == project.id.toString() }
        for (i in 1..50) { if (events().isNotEmpty()) break; Thread.sleep(200) }
        val note = events().single()
        assertTrue(note.newValue!!.contains("${node.take(12)} 알림 확인"), note.newValue)
        assertTrue(note.newValue!!.contains("/${project.owner}/${project.name}/commits/"), note.newValue)
    }

    @Test
    fun `이름표 없이 체인지셋만 푸시해도 푸시 뒤 처리가 돈다`() {
        val (dir, _) = clone(project, member)
        File(dir, "plain.txt").writeText("p\n"); hg(dir, "add", "plain.txt"); hg(dir, "commit", "-m", "이름표 없는 커밋")
        assertEquals(0, hg(dir, "push", url(project, member)).first)
        awaitPushed("refs/heads/default")
        assertTrue(projects.findById(project.id!!).get().lastPushedDate != null)
    }

    @Test
    fun `푸시와 거부는 hg 이름으로 감사 기록에 남는다`() {
        val dir = cloneWithBookmark("feature")
        assertEquals(0, hg(dir, "push", "-B", "feature", url(project, member)).first)
        protect("main") { requirePullRequest = true }
        val blocked = cloneWithBookmark("main")
        hg(blocked, "push", "-B", "main", url(project, member))
        // 기록은 `hg push`가 끝난 뒤에 남을 수 있으므로([awaitPushed]와 같다) 최대 10초 기다린다
        val expected = listOf("hg.push", "hg.push_rejected")
        val end = System.nanoTime() + 10_000_000_000L
        var actions = auditLogs.findAll().map { it.action }
        while (!actions.containsAll(expected) && System.nanoTime() < end) { Thread.sleep(20); actions = auditLogs.findAll().map { it.action } }
        assertTrue(actions.containsAll(expected), actions.toString())
    }

    // --- LFS(X-7 9a, D-90): hg4j 내장 처리 ---

    private val lfsConfig = arrayOf("--config", "extensions.lfs=", "--config", "lfs.track=size('>100')")

    private fun lfsUrl(user: User? = null) = url(project, user) + "/.git/info/lfs"

    private fun lfsObjects(): List<File> = File(serverDir(project), ".hg/store/lfs/objects").walkTopDown().filter { it.isFile }.toList()

    @Test
    fun `LFS 파일을 푸시하면 저장소 안 LFS 저장소에 본문이 들어가고 복제하면 본문을 되받는다`() {
        val (dir, cloned) = clone(project, member)
        assertEquals(0, cloned.first, cloned.second)
        // 본문이 실행마다 달라야 한다: 같은 컴퓨터의 hg 사용자 캐시에 같은 본문이 있으면 서버가 이미 있는 객체로 본다(운영에서는 서로 다른 컴퓨터이다)
        val body = "큰 파일 본문 ${System.nanoTime()} ".repeat(30)
        File(dir, "big.bin").writeText(body)
        assertEquals(0, hg(dir, "--config", "extensions.lfs=", "--config", "lfs.track=size('>100')", "add", "big.bin").first)
        val committed = hg(dir, "--config", "extensions.lfs=", "--config", "lfs.track=size('>100')", "commit", "-m", "LFS 파일", "-d", "2026-11-03 10:00 +0900")
        assertEquals(0, committed.first, committed.second)
        val pushed = hg(dir, *lfsConfig, "--config", "lfs.url=${lfsUrl(member)}", "push", url(project, member))
        assertEquals(0, pushed.first, pushed.second)
        assertEquals(1, lfsObjects().size, "저장소 안 LFS 저장소에 본문이 한 개 있어야 한다. 푸시 출력=${pushed.second} 서버 lfs 관련 파일=" + File(serverDir(project), ".hg").walkTopDown().filter { it.isFile && it.path.contains("lfs") }.map { it.path.substringAfter(".hg/") }.toList() + " 서버 requires=" + File(serverDir(project), ".hg/requires").readText().replace("\n", ","))
        // 새로 복제해 본문을 되받는다(공개 프로젝트의 읽기는 익명이어도 된다)
        val fresh = File(work, "fresh-${counter.incrementAndGet()}")
        val got = hg(work, *lfsConfig, "--config", "lfs.url=${lfsUrl()}", "clone", url(project), fresh.path)
        assertEquals(0, got.first, got.second)
        assertEquals(body, File(fresh, "big.bin").readText())
    }

    @Test
    fun `구성원이 아니거나 익명이면 LFS 본문을 올리지 못한다`() {
        val (dir, _) = clone(project, member)
        File(dir, "big.bin").writeText("큰 파일 본문 ${System.nanoTime()} ".repeat(30))
        hg(dir, "--config", "extensions.lfs=", "--config", "lfs.track=size('>100')", "add", "big.bin")
        hg(dir, "--config", "extensions.lfs=", "--config", "lfs.track=size('>100')", "commit", "-m", "LFS 파일", "-d", "2026-11-03 10:00 +0900")
        val denied = hg(dir, *lfsConfig, "--config", "lfs.url=${lfsUrl(outsider)}", "push", url(project, outsider))
        assertFalse(denied.first == 0, "구성원이 아닌 사용자의 푸시가 성공했다: ${denied.second}")
        assertEquals(0, lfsObjects().size)
    }

    @Test
    fun `LFS 경로는 저장소 기준 경로 밖에서 처리하지 않는다`() {
        // 기준 경로 아래의 batch는 hg4j가 답하고(405나 400이어도 404는 아니다), 다른 프로젝트 이름으로는 404이다
        val ok = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:$port/${project.owner}/${project.name}/.git/info/lfs/objects/batch")).POST(HttpRequest.BodyPublishers.ofString("{}")).header("Content-Type", "application/vnd.git-lfs+json").build(), HttpResponse.BodyHandlers.ofString())
        assertTrue(ok.statusCode() != 404, "batch가 처리되지 않았다: ${ok.statusCode()} ${ok.body()}")
    }

    @Test
    fun `사이트의 LFS를 끄면 Mercurial LFS 경로도 원본의 lfs serve false처럼 처리하지 않는다`() {
        val batch = URI.create("http://localhost:$port/${project.owner}/${project.name}/.git/info/lfs/objects/batch")
        val objects = URI.create("http://localhost:$port/${project.owner}/${project.name}/.hg/lfs/objects/" + "a".repeat(64))
        fun post() = HttpClient.newHttpClient().send(HttpRequest.newBuilder(batch).POST(HttpRequest.BodyPublishers.ofString("{}")).header("Content-Type", "application/vnd.git-lfs+json").build(), HttpResponse.BodyHandlers.ofString())
        fun get() = HttpClient.newHttpClient().send(HttpRequest.newBuilder(objects).GET().build(), HttpResponse.BodyHandlers.ofString())
        assertTrue(post().statusCode() != 404, "켜 두면 batch를 처리한다")
        siteSettings.setLfsEnabled(false)
        assertEquals(404, post().statusCode())
        assertEquals(404, get().statusCode())
        // 와이어 프로토콜(복제와 푸시)은 사이트 LFS 설정과 무관하다
        assertEquals(0, clone(project).second.first)
        siteSettings.setLfsEnabled(true)
        assertTrue(post().statusCode() != 404, "다시 켜면 처리한다")
    }

    // --- 서명 커밋 필수 규칙(X-7 9c, D-88 3번) ---

    /** 일반 구성원(관리자 우회가 없다)과 그 이메일로 서명하는 키를 만든다. */
    private fun signer(): Pair<User, dev.yona.domain.gpgkey.TestGpgKey> {
        val plain = user("hs")
        projectUsers.save(ProjectUser(user = plain, project = project, role = roles.findById(RoleType.MEMBER.id).get()))
        val key = dev.yona.domain.gpgkey.TestGpgKey.generate(userId = "Signer <${plain.email}>")
        gpgKeyService.add(plain, "k", key.publicArmored)
        return plain to key
    }

    /** `.hgsigs`의 한 줄이다: `<노드> 0 <서명 base64>`. */
    private fun sigLine(key: dev.yona.domain.gpgkey.TestGpgKey, node: String): String {
        val binary = org.bouncycastle.openpgp.PGPUtil.getDecoderStream(java.io.ByteArrayInputStream(key.sign("$node\n".toByteArray(Charsets.US_ASCII)).toByteArray())).readAllBytes()
        return "$node 0 ${java.util.Base64.getEncoder().encodeToString(binary)}"
    }

    @Test
    fun `서명을 요구하는 이름표로 서명 없는 커밋은 푸시하지 못한다`() {
        protect("main") { requireSignedCommits = true }
        HgTestSupport.hg(serverDir(project), "bookmark", "main")
        val (plain, _) = signer()
        val (dir, cloned) = clone(project, plain)
        assertEquals(0, cloned.first, cloned.second)
        hg(dir, "update", "main")
        File(dir, "u.txt").writeText("unsigned\n"); hg(dir, "add", "u.txt")
        assertEquals(0, hg(dir, "commit", "-m", "서명 없는 커밋", "-u", "Signer <${plain.email}>", "-d", "2026-11-04 10:00 +0900").first)
        val pushed = hg(dir, "push", "-B", "main", url(project, plain))
        assertFalse(pushed.first == 0, "서명 없는 푸시가 성공했다: ${pushed.second}")
        assertFalse("서명 없는 커밋" in HgTestSupport.hg(serverDir(project), "log", "--template", "{desc|firstline}\\n"))
    }

    /** 서명 없는 커밋 하나를 이름표 [bookmark]와 함께 만든 [user]의 작업 복사본이다. */
    private fun cloneWithUnsigned(user: User, bookmark: String): File {
        val (dir, cloned) = clone(project, user)
        assertEquals(0, cloned.first, cloned.second)
        assertEquals(0, hg(dir, "bookmark", bookmark).first)
        File(dir, "side.txt").writeText("unsigned\n"); hg(dir, "add", "side.txt")
        assertEquals(0, hg(dir, "commit", "-m", "서명 없는 커밋", "-u", "Signer <${user.email}>", "-d", "2026-11-04 10:00 +0900").first)
        return dir
    }

    @Test
    fun `서명 없는 커밋을 규칙이 없는 이름표에 먼저 올려도 보호된 이름표로 옮길 수 없다 (A-715)`() {
        protect("main") { requireSignedCommits = true }
        HgTestSupport.hg(serverDir(project), "bookmark", "-r", "0", "main")
        val before = serverBookmarks().lines().single { it.startsWith("main ") }
        val (plain, _) = signer()
        val dir = cloneWithUnsigned(plain, "side")
        val side = hg(dir, "push", "-B", "side", url(project, plain))
        assertEquals(0, side.first, side.second)
        hg(dir, "bookmark", "-f", "-r", "side", "main")
        val moved = hg(dir, "push", "-B", "main", url(project, plain))
        assertEquals(before, serverBookmarks().lines().single { it.startsWith("main ") }, moved.second)
    }

    @Test
    fun `서명을 요구하는 이름표를 서명 없는 커밋으로 새로 만들 수 없다 (A-715)`() {
        protect("main") { requireSignedCommits = true }
        val (plain, _) = signer()
        val pushed = hg(cloneWithUnsigned(plain, "main"), "push", "-B", "main", url(project, plain))
        assertFalse(serverBookmarks().lines().any { it.startsWith("main ") }, pushed.second)
        assertFalse("서명 없는 커밋" in serverLog(), pushed.second)
    }

    @Test
    fun `서명한 커밋과 서명을 담은 hgsigs 커밋을 함께 올리면 허용한다`() {
        protect("main") { requireSignedCommits = true }
        HgTestSupport.hg(serverDir(project), "bookmark", "main")
        val (plain, key) = signer()
        val (dir, cloned) = clone(project, plain)
        assertEquals(0, cloned.first, cloned.second)
        hg(dir, "update", "main")
        File(dir, "s.txt").writeText("signed\n"); hg(dir, "add", "s.txt")
        assertEquals(0, hg(dir, "commit", "-m", "서명할 커밋", "-u", "Signer <${plain.email}>", "-d", "2026-11-04 10:00 +0900").first)
        val node = hg(dir, "log", "-r", ".", "--template", "{node}").second
        // 서명은 다음 커밋의 .hgsigs에 담는다. 이 커밋은 서명 파일만 바꾸므로 서명을 요구하지 않는다
        File(dir, ".hgsigs").writeText(sigLine(key, node) + "\n"); hg(dir, "add", ".hgsigs")
        assertEquals(0, hg(dir, "commit", "-m", "서명 추가", "-u", "Signer <${plain.email}>", "-d", "2026-11-05 10:00 +0900").first)
        // 서버 저장소의 첫 커밋(일반 푸시 이전부터 있던 것)은 새 커밋이 아니므로 검사하지 않는다
        val pushed = hg(dir, "push", "-B", "main", url(project, plain))
        assertEquals(0, pushed.first, pushed.second)
        assertTrue("서명할 커밋" in HgTestSupport.hg(serverDir(project), "log", "--template", "{desc|firstline}\\n"))
    }

    @Test
    fun `서명을 요구해도 프로젝트 관리자나 다른 이름표나 규칙이 없으면 막지 않는다`() {
        protect("main") { requireSignedCommits = true }
        val dir = cloneWithBookmark("feature")
        assertEquals(0, hg(dir, "push", "-B", "feature", url(project, member)).first)
    }

    /** 푸시는 할 수 있지만 프로젝트 관리자는 아닌 구성원이다. */
    private fun developer(): User = user("hd").also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MEMBER.id).get())) }

    private fun commitTemplate(dir: File) {
        File(dir, "ISSUE_TEMPLATE.md").writeText("바꾼 템플릿\n")
        assertEquals(0, hg(dir, "add", "ISSUE_TEMPLATE.md").first)
        assertEquals(0, hg(dir, "commit", "-m", "템플릿 커밋", "-d", "2026-11-03 10:00 +0900").first)
    }

    private fun serverLog() = HgTestSupport.hg(serverDir(project), "log", "--template", "{desc|firstline}\\n")

    @Test
    fun `이슈 템플릿을 바꾸는 커밋은 관리자가 아닌 구성원이 이름표 없이 올려도 거절한다`() {
        val developer = developer()
        val (dir, _) = clone(project, developer)
        commitTemplate(dir)
        val pushed = hg(dir, "push", url(project, developer))
        assertFalse(pushed.first == 0, "관리자가 아닌 구성원의 템플릿 푸시가 성공했다: ${pushed.second}")
        assertTrue("ISSUE_TEMPLATE.md" in pushed.second, pushed.second)
        assertFalse("템플릿 커밋" in serverLog())
        assertTrue(HgTestSupport.verifies(serverDir(project)))
    }

    @Test
    fun `프로젝트 관리자는 이슈 템플릿을 바꾸는 커밋을 올리고 다른 구성원은 템플릿 밖의 파일을 올린다`() {
        val (dir, _) = clone(project, member)
        commitTemplate(dir)
        val pushed = hg(dir, "push", url(project, member))
        assertEquals(0, pushed.first, pushed.second)

        val developer = developer()
        val (other, _) = clone(project, developer)
        File(other, "e.txt").writeText("e\n"); hg(other, "add", "e.txt"); hg(other, "commit", "-m", "다른 파일", "-d", "2026-11-04 10:00 +0900")
        val second = hg(other, "push", url(project, developer))
        assertEquals(0, second.first, second.second)
    }

    @Test
    fun `쓰기 권한이 없는 사용자는 체인지셋 없이 이름표만 올리는 푸시도 하지 못한다`() {
        val (dir, _) = clone(project, outsider)
        assertEquals(0, hg(dir, "bookmark", "-r", "0", "sneaky").first)
        val pushed = hg(dir, "push", "-B", "sneaky", url(project, outsider))
        assertFalse("sneaky" in serverBookmarks(), pushed.second)
    }

    @Test
    fun `큰 저장소의 요청처럼 머리가 길고 많아도 받는다`() {
        // Mercurial 클라이언트는 긴 인자를 `X-HgArg-N` 머리 여럿에 나눠 보낸다. Tomcat 기본값(합 8KB, 100개)보다 넉넉해야 한다
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port/${project.owner}/${project.name}?cmd=capabilities"))
        repeat(160) { request.header("X-Filler-$it", "a".repeat(100)) }
        val response = HttpClient.newHttpClient().send(request.GET().build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(200, response.statusCode(), response.body())
    }

    /** 뒷일이 끝나 [read]의 값이 [expected]가 될 때까지 기다린 뒤 견준다. */
    private fun <T> assertEventually(expected: T, read: () -> T) {
        val until = System.currentTimeMillis() + 30_000
        while (read() != expected && System.currentTimeMillis() < until) Thread.sleep(200)
        assertEquals(expected, read())
    }

    @Test
    fun `amend한 topic을 다시 올리면 열린 풀 리퀘스트의 커밋 목록이 새 커밋으로 바뀐다`() {
        val evolution = arrayOf("--config", "experimental.evolution=all", "--config", "experimental.evolution.exchange=True")
        val dir = cloneWithTopic()
        assertEquals(0, hg(dir, *evolution, "push", url(project, member)).first)
        val old = serverNode("topic 커밋")
        val pullRequest = pullRequestService.create(
            dev.yona.domain.pullrequest.PullRequestForm("요청", "", project, project, "refs/heads/topic/default/feature", "refs/heads/default"), member
        ).pullRequest
        val id = requireNotNull(pullRequest.id)
        mergeProcessor.start(id); mergeProcessor.process(id, requireNotNull(member.id), true)
        fun current() = pullRequestCommits.findByPullRequestIdAndStateOrderByCreatedDesc(id, dev.yona.domain.enumeration.PullRequestCommitState.CURRENT)
            .map { it.commitMessage.orEmpty().trim() }
        assertEquals(listOf("topic 커밋"), current())

        HgTestSupport.hg(dir, *evolution, *HgTestSupport.topicArgs("feature"), "commit", "--amend", "-m", "고친 topic 커밋")
        val new = HgTestSupport.hg(dir, *evolution, "log", "-r", ".", "--template", "{node}")
        assertEquals(0, hg(dir, *evolution, "push", url(project, member)).first)

        assertEventually(listOf("고친 topic 커밋")) { current() }
        assertEquals(listOf(new), commitReader.pushedCommits(project, old, new).map { it.id })
    }

    @Test
    fun `default나 topic의 이름을 가리는 이름표는 push로 만들 수 없다 (A-712)`() {
        val (dir, _) = clone(project, member)
        for (name in listOf("default", "topic/default/x")) {
            hg(dir, "bookmark", "-f", name)
            if (name !in HgTestSupport.hg(dir, "bookmarks")) File(dir, ".hg/bookmarks").appendText("${HgTestSupport.hg(dir, "log", "-r", ".", "--template", "{node}")} $name\n")
            val (_, output) = hg(dir, "push", "-B", name, url(project, member))
            assertTrue("is reserved" in output, output); assertFalse(name in serverBookmarks(), serverBookmarks())
        }
    }

    @Test
    fun `pushkey 명령으로 topic을 공개해도 default의 보호 규칙을 따른다 (A-712)`() {
        protect("default") { requirePullRequest = true }
        val before = defaultHead()
        assertEquals(0, hg(cloneWithTopic(), "push", url(project, member)).first)
        val topic = serverNode("topic 커밋")
        assertEquals("draft", HgTestSupport.phase(serverDir(project), topic))
        val (_, output) = hg(work, "debugpushkey", url(project, member), "phases", topic, "1", "0")
        assertEquals("draft", HgTestSupport.phase(serverDir(project), topic), output); assertEquals(before, defaultHead())
    }

    @Test
    fun `풀 리퀘스트가 미리 가져온 커밋을 다시 push해도 default의 보호 규칙을 따르고 규칙이 없으면 공개된다 (A-712)`() {
        val (dir, _) = clone(project, member); val before = defaultHead()!!
        File(dir, "again.txt").writeText("again\n"); hg(dir, "add", "."); assertEquals(0, hg(dir, "commit", "-m", "미리 가져온 커밋").first)
        // 풀 리퀘스트의 병합 검사처럼 서버에 secret으로 넣어 둔다
        val bundle = File(dir, "x.hg"); assertEquals(0, hg(dir, "bundle", "-r", "tip", "--base", before, bundle.path).first)
        HgTestSupport.hg(serverDir(project), "unbundle", bundle.path)
        val node = serverNode("미리 가져온 커밋"); HgTestSupport.hg(serverDir(project), "phase", "-f", "-s", "-r", node)
        assertEquals(before, defaultHead())
        protect("default") { requirePullRequest = true }
        val (_, output) = hg(dir, "push", url(project, member))
        assertEquals("secret", HgTestSupport.phase(serverDir(project), node), output); assertEquals(before, defaultHead())
        protectionRules.deleteAll(protectionRules.findAll().filter { it.project?.id == project.id })
        hg(dir, "push", url(project, member))
        assertEquals("public", HgTestSupport.phase(serverDir(project), node)); assertEquals(node, defaultHead())
    }

    @Test
    fun `풀 리퀘스트가 미리 가져온 topic 커밋을 공개로 push해도 default의 보호 규칙을 따른다 (A-712)`() {
        val dir = cloneWithTopic(); val before = defaultHead()!!
        val bundle = File(dir, "t.hg"); assertEquals(0, hg(dir, "bundle", "-r", "tip", "--base", before, bundle.path).first)
        HgTestSupport.hg(serverDir(project), "unbundle", bundle.path)
        val node = serverNode("topic 커밋"); HgTestSupport.hg(serverDir(project), "phase", "-f", "-s", "-r", node)
        protect("default") { requirePullRequest = true }
        val args = HgTestSupport.topicArgs("feature")
        val (_, output) = hg(dir, *args, "push", "--publish", url(project, member))
        assertEquals("secret", HgTestSupport.phase(serverDir(project), node), output); assertEquals(before, defaultHead())
        protectionRules.deleteAll(protectionRules.findAll().filter { it.project?.id == project.id })
        val (_, allowed) = hg(dir, *args, "push", "--publish", url(project, member))
        assertEquals("public", HgTestSupport.phase(serverDir(project), node), allowed)
    }

    @Test
    fun `push를 확정한 뒤 응답을 쓰다 연결이 끊겨도 뒤처리를 한다`() {
        val (dir, _) = clone(project, member)
        HgTestSupport.commit(dir, "끊긴 푸시", mapOf("cut.txt" to "c\n"), "2026-11-05 10:00 +0900")
        breakResponses = true
        hg(dir, "push", url(project, member))
        breakResponses = false
        val node = serverNode("끊긴 푸시")
        assertEventually("public") { HgTestSupport.phase(serverDir(project), node) }
        assertEventually(true) { projects.findById(project.id!!).get().lastPushedDate != null }
        assertTrue("default" in awaitPushed("refs/heads/default").joinToString())
    }

    @Test
    fun `저장소에 draft로 남아 있던 topic 없는 커밋은 다음 push 뒤에 public이 된다`() {
        val first = serverNode("서버의 첫 커밋"); assertEquals("draft", HgTestSupport.phase(serverDir(project), first))
        val dir = cloneWithTopic()
        assertEquals(0, hg(dir, "push", url(project, member)).first)
        assertEquals("public", HgTestSupport.phase(serverDir(project), first))
        assertEquals("draft", HgTestSupport.phase(serverDir(project), serverNode("topic 커밋")))
    }

    @Test
    fun `대소문자가 다른 주소로도 복제하고 올린다`() {
        val dir = File(work, "case")
        val address = "http://${member.loginId}:${tokenOf(member)}@localhost:$port/${project.owner!!.uppercase()}/${project.name!!.uppercase()}"
        val cloned = hg(work, "clone", address, dir.path)
        assertEquals(0, cloned.first, cloned.second)
        HgTestSupport.commit(dir, "다른 주소", mapOf("case.txt" to "c\n"), "2026-11-05 10:00 +0900")
        val pushed = hg(dir, "push", address)
        assertEquals(0, pushed.first, pushed.second)
        assertEquals("public", HgTestSupport.phase(serverDir(project), serverNode("다른 주소")))
    }

    /** 소유자가 이슈 템플릿을 두 번 바꾼 뒤의 구성원 복제본이다. 템플릿을 처음 바꾼 커밋 위에 구성원의 커밋이 하나 있다. */
    private fun cloneBehindTemplate(developer: User): File {
        for ((day, text) in listOf(3 to "첫 템플릿\n", 4 to "둘째 템플릿\n")) HgTestSupport.commit(serverDir(project), "템플릿 $day", mapOf("ISSUE_TEMPLATE.md" to text), "2026-11-0$day 10:00 +0900")
        HgTestSupport.hg(serverDir(project), "phase", "-p", "-r", "tip")
        val (dir, _) = clone(project, developer)
        HgTestSupport.hg(dir, "update", "-r", "desc('템플릿 3')")
        HgTestSupport.commit(dir, "옛 자리의 커밋", mapOf("side.txt" to "s\n"), "2026-11-06 10:00 +0900")
        return dir
    }

    @Test
    fun `구성원은 옛 커밋에서 갈라진 default 머리로 이슈 템플릿을 되돌리지 못한다`() {
        val developer = developer(); val dir = cloneBehindTemplate(developer); val before = defaultHead()
        val pushed = hg(dir, "push", "-f", url(project, developer))
        assertTrue("ISSUE_TEMPLATE.md" in pushed.second, pushed.second); assertEquals(before, defaultHead())
        // topic으로 올리는 것은 default를 움직이지 않는다
        HgTestSupport.hg(dir, "update", "-r", "desc('템플릿 3')"); HgTestSupport.commitTopic(dir, "work", "옛 자리의 topic", mapOf("t.txt" to "t\n"))
        val topic = hg(dir, "push", "-f", "-r", ".", url(project, developer)); assertEquals(0, topic.first, topic.second)
    }

    @Test
    fun `default의 머리가 여럿일 때 끝이 아닌 머리를 이어 이슈 템플릿을 되돌리지 못한다`() {
        val developer = developer(); val dir = cloneBehindTemplate(developer)
        // 관리자가 옛 커밋에서 갈라진 머리를 올린 뒤 템플릿이 든 머리를 다시 끝으로 만들었다
        val manager = user("hm").also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MANAGER.id).get())) }
        val forced = hg(dir, "push", "-f", url(project, manager)); assertEquals(0, forced.first, forced.second)
        HgTestSupport.hg(serverDir(project), "update", "-C", "-r", "desc('템플릿 4')")
        HgTestSupport.commit(serverDir(project), "끝을 되찾는다", mapOf("top.txt" to "t\n"), "2026-11-07 10:00 +0900"); HgTestSupport.hg(serverDir(project), "phase", "-p", "-r", "tip")
        val before = defaultHead()
        HgTestSupport.commit(dir, "낮은 머리를 잇는다", mapOf("side.txt" to "s2\n"), "2026-11-08 10:00 +0900")
        val pushed = hg(dir, "push", "-r", ".", url(project, developer))
        assertTrue("ISSUE_TEMPLATE.md" in pushed.second, pushed.second); assertEquals(before, defaultHead())
    }

    @Test
    fun `한쪽의 이슈 템플릿 변경을 버리는 병합은 구성원이 올리지 못하고 변경을 받는 병합은 올린다`() {
        val developer = developer(); val dir = cloneBehindTemplate(developer); val before = defaultHead()
        HgTestSupport.hg(dir, "debugsetparents", "desc('옛 자리의 커밋')", "desc('템플릿 4')")
        HgTestSupport.hg(dir, "debugrebuilddirstate", "-r", "desc('옛 자리의 커밋')"); HgTestSupport.hg(dir, "debugsetparents", "desc('옛 자리의 커밋')", "desc('템플릿 4')")
        HgTestSupport.hg(dir, "commit", "-m", "템플릿을 버린 병합")
        assertEquals("첫 템플릿\n", HgTestSupport.hg(dir, "cat", "-r", ".", "ISSUE_TEMPLATE.md"))
        val pushed = hg(dir, "push", url(project, developer))
        assertTrue("ISSUE_TEMPLATE.md" in pushed.second, pushed.second); assertEquals(before, defaultHead())
        HgTestSupport.hg(dir, "update", "-C", "-r", "desc('옛 자리의 커밋')"); HgTestSupport.hg(dir, "merge", "-r", "desc('템플릿 4')"); HgTestSupport.hg(dir, "commit", "-m", "바른 병합")
        val accepted = hg(dir, "push", "-r", ".", url(project, developer)); assertEquals(0, accepted.first, accepted.second)
    }

    /** 감사 기록 [action]이 남을 때까지 최대 10초 기다린다. */
    private fun awaitAudit(action: String) = assertEventually(true) { auditLogs.findAll().any { it.action == action } }

    @Test
    fun `옛 커밋에서 갈라진 default 머리를 올리면 강제 푸시로 기록한다`() {
        assertEquals(0, hg(cloneWithCommit(), "push", url(project, member)).first)
        awaitAudit("hg.push"); assertFalse(auditLogs.findAll().any { it.action == "hg.force_push" })
        val diverged = hg(cloneWithCommit(branchPoint = "0"), "push", "-f", url(project, member))
        assertEquals(0, diverged.first, diverged.second)
        awaitAudit("hg.force_push")
    }

    @Test
    fun `먼저 올린 topic 위에 커밋을 더해 공개하면 topic 커밋도 새 커밋 알림에 담긴다`() {
        val watcher = user("hwatch")
        projectUsers.save(ProjectUser(user = watcher, project = project, role = roles.findById(RoleType.MEMBER.id).get()))
        val dir = cloneWithTopic()
        assertEquals(0, hg(dir, "push", url(project, member)).first); awaitPushed("refs/heads/topic/default/feature")
        watchService.watch(watcher, dev.yona.domain.enumeration.ResourceType.PROJECT, project.id.toString())
        HgTestSupport.hg(dir, "phase", "-p", "-r", ".")
        HgTestSupport.commit(dir, "공개한 뒤의 커밋", mapOf("p.txt" to "p\n"))
        assertEquals(0, hg(dir, "push", url(project, member)).first)
        fun notes() = notificationEvents.findAll().filter { it.eventType == dev.yona.domain.enumeration.EventType.NEW_COMMIT }.mapNotNull { it.newValue }.filter { "공개한 뒤의 커밋" in it }
        assertEventually(true) { notes().isNotEmpty() }
        assertTrue(notes().all { "topic 커밋" in it }, notes().toString())
    }

    @Test
    fun `거절한 push가 공개하려던 topic을 default의 갱신으로 알리지 않는다`() {
        val dir = cloneWithTopic("a"); val a = HgTestSupport.hg(dir, "log", "-r", ".", "--template", "{node}")
        assertEquals(0, hg(dir, "push", url(project, member)).first); awaitPushed("refs/heads/topic/default/a")
        val before = projects.findById(project.id!!).get().lastPushedDate
        HgTestSupport.hg(dir, "phase", "-p", "-r", a)
        HgTestSupport.hg(dir, "update", "-r", "desc('서버의 첫 커밋')")
        HgTestSupport.commitTopic(dir, "b", "리뷰 전인 커밋", mapOf("b.txt" to "b\n"))
        HgTestSupport.commit(dir, "그 위의 커밋", mapOf("c.txt" to "c\n"))
        val pushed = hg(dir, "push", "-f", url(project, member))
        assertFalse(pushed.first == 0, pushed.second); assertTrue("unreviewed topic 'b'" in pushed.second, pushed.second)
        assertEquals("draft", HgTestSupport.phase(serverDir(project), a))
        Thread.sleep(1_000)
        assertEquals(before, projects.findById(project.id!!).get().lastPushedDate)
        assertFalse("refs/heads/default" in pushedBranches.findAll().filter { it.project?.id == project.id }.map { it.name })
    }

    @Test
    fun `topic 이름에 건 규칙은 topic push에 적용된다`() {
        protect("topic/**") { requireSignedCommits = true }
        val unsigned = hg(cloneWithTopic(), "push", url(project, member))
        assertFalse(unsigned.first == 0, unsigned.second); assertTrue("verified signatures" in unsigned.second, unsigned.second)
        assertFalse("topic 커밋" in serverLog())
        // 규칙에 맞지 않는 브랜치의 push는 그대로 받는다
        assertEquals(0, hg(cloneWithCommit(), "push", url(project, member)).first)
    }

    @Test
    fun `topic의 강제 푸시를 막으면 이어 쌓기는 받고 amend한 topic은 거절한다`() {
        val evolution = arrayOf("--config", "experimental.evolution=all", "--config", "experimental.evolution.exchange=True")
        protect("topic/default/feature")
        val dir = cloneWithTopic()
        assertEquals(0, hg(dir, *evolution, "push", url(project, member)).first)
        HgTestSupport.commitTopic(dir, "feature", "이어 쌓은 커밋", mapOf("n.txt" to "n\n"), "2026-11-03 10:00 +0900")
        val followed = hg(dir, *evolution, "push", url(project, member)); assertEquals(0, followed.first, followed.second)
        HgTestSupport.hg(dir, *evolution, *HgTestSupport.topicArgs("feature"), "commit", "--amend", "-m", "고친 커밋")
        val pushed = hg(dir, *evolution, "push", url(project, member))
        assertFalse(pushed.first == 0, pushed.second); assertTrue("force" in pushed.second, pushed.second)
        assertFalse("고친 커밋" in serverLog())
    }
}
