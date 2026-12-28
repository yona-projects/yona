package dev.yona.web.api

import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.ApiTokenSupport
import dev.yona.support.TestDatabase
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 내보내기가 도중에 실패했을 때의 응답을 실제 내장 Tomcat에서 확인한다. MockMvc에는 연결이 없어 응답이 정상으로 끝났는지 볼 수 없다. 실패를 알리지 않으면 이전 도구가 일부만 담긴 자료를 온전한
 * 것으로 알고 가져온다.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["yona.notification-mail-enabled=false", "yona.secret=test-secret", "yona.update.interval=0", "yona.data-dir=build/tmp/it-export-failure"]
)
class ExternalProjectExportFailureTest {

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
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var tokens: ApiTokenRepository
    @MockitoSpyBean private lateinit var issueJson: IssueJson

    private val http = HttpClient.newHttpClient()

    /** 이슈가 [count]건인 프로젝트를 내보낸다. [failAt]번째 묶음을 읽을 때 실패하고, 0이면 실패하지 않는다. */
    private fun export(count: Long, failAt: Int): HttpResponse<String> {
        val id = "exf${System.nanoTime()}"
        val user = users.save(User(loginId = id, name = id, email = "$id@example.com", state = UserState.ACTIVE))
        ApiTokenSupport.grant(tokens, user, "tk-$id")
        val project = projects.save(Project(owner = id, name = "p", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date()))
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(RoleType.MANAGER.id).get()))
        issues.saveAll((1L..count).map { Issue(project = project, number = it, title = "i$it", body = "본문".repeat(50), state = State.OPEN, authorId = user.id, authorLoginId = id, authorName = id, createdDate = Date(), updatedDate = Date()) })
        var chunk = 0
        Mockito.doAnswer { if (++chunk == failAt) error("질의가 실패했다") else it.callRealMethod() }.`when`(issueJson).of(Mockito.anyList<Issue>() ?: emptyList(), any())
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port/-_-api/v1/owners/$id/projects/p/exports")).header("Authorization", "token tk-$id").build()
        return http.send(request, HttpResponse.BodyHandlers.ofString())
    }

    /** 널을 받지 않는 매개변수에 넘기는 무엇이든 받는 조건이다. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> any(): T = Mockito.any<T>() as T

    @Test
    fun `보내기 시작한 뒤에 실패하면 정상으로 끝나지 않고 연결이 끊긴다`() {
        assertEquals(200, export(201, 0).statusCode())
        assertFailsWith<IOException> { export(201, 2) }
    }

    @Test
    fun `보내기 전에 실패하면 500이고 일부만 담긴 자료를 주지 않는다`() {
        val response = export(1, 1)
        assertEquals(500, response.statusCode())
        assertTrue("\"message\"" in response.body() && "issues" !in response.body(), response.body())
    }
}
