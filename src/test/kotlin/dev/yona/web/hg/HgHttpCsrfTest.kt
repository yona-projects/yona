package dev.yona.web.hg

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectDeletionService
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
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 요청 위조 방지(CSRF)를 켠 실제 설정에서 `hg` 클라이언트의 HTTP push가 되는지 확인한다. 다른 시험은 CSRF를 끄고 돌아 이 경로를 보지 못한다.
 * `hg`는 `401`을 받기 전에는 `Authorization` 헤더를 보내지 않으므로, wire 요청이 CSRF 검사에 걸리면 `403`이 되어 인증을 다시 시도하지 못한다.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["yona.csrf-protection=true", "yona.notification-mail-enabled=false", "yona.secret=test-secret", "yona.update.interval=0", "yona.data-dir=build/tmp/it-hg-csrf"]
)
class HgHttpCsrfTest {

    companion object {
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
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var hgRepositories: HgRepositories
    @Autowired private lateinit var deletion: ProjectDeletionService
    @Autowired private lateinit var apiTokenService: dev.yona.domain.apitoken.ApiTokenService
    @Autowired private lateinit var apiTokenRepository: dev.yona.domain.apitoken.ApiTokenRepository
    @Autowired private lateinit var auditLogs: dev.yona.domain.audit.AuditLogRepository

    @TempDir lateinit var work: File

    private lateinit var member: User
    private lateinit var project: Project

    @BeforeEach
    fun setUp() {
        assumeTrue(HgTestSupport.available, "hg가 설치되어 있어야 한다")
        val salt = LegacyPasswordHasher.generateSalt()
        member = users.save(User(loginId = "hgcsrf", name = "hgcsrf", email = "hgcsrf@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        project = projects.save(Project(owner = "hgcsrf", name = "csrf", vcs = "Mercurial", projectScope = ProjectScope.PUBLIC))
        projectUsers.save(ProjectUser(user = member, project = project, role = roles.findById(RoleType.MANAGER.id).get()))
        repositories.createRepository(project)
    }

    @AfterEach
    fun tearDown() {
        apiTokenRepository.deleteAll(); auditLogs.deleteAllInBatch()
        // hg가 없어 준비를 건너뛰어도 이 정리는 실행된다
        if (::project.isInitialized) deletion.delete(project)
        if (::member.isInitialized) users.delete(member)
    }

    private fun hg(dir: File, vararg args: String): Pair<Int, String> {
        val builder = ProcessBuilder(listOf("hg", "--config", "ui.interactive=off") + args.toList()).directory(dir).redirectErrorStream(true)
        builder.environment()["HGPLAIN"] = "1"; builder.environment()["HGUSER"] = "Tester <tester@example.com>"
        builder.redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        val process = builder.start()
        val out = String(process.inputStream.readBytes())
        return process.waitFor() to out
    }

    @Test
    fun `CSRF를 켠 설정에서도 hg 클라이언트가 push하고 이름표를 올린다`() {
        val token = (apiTokenService.create(member, "hg", setOf("repo"), null) as dev.yona.domain.apitoken.TokenCreation.Created).value
        val url = "http://hgcsrf:$token@localhost:$port/hgcsrf/csrf"
        val dir = File(work, "clone")
        assertEquals(0, hg(work, "clone", url, dir.path).first)
        File(dir, "a.txt").writeText("a\n"); hg(dir, "add", "a.txt"); hg(dir, "commit", "-m", "첫 커밋")
        val pushed = hg(dir, "push", url)
        assertEquals(0, pushed.first, pushed.second)
        assertEquals(0, hg(dir, "bookmark", "mark").first)
        val marked = hg(dir, "push", "-B", "mark", url)
        assertTrue("exporting bookmark mark" in marked.second && "abort" !in marked.second, marked.second)
        assertEquals(listOf("refs/heads/default", "refs/heads/mark"), hgRepositories.refNames("hgcsrf", "csrf"))
    }

    @Test
    fun `브라우저가 다른 사이트에서 보낼 수 있는 모양의 POST는 CSRF 검사로 거절한다`() {
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port/hgcsrf/csrf?cmd=unbundle"))
            .header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString("x")).build()
        assertEquals(403, HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode())
    }
}
