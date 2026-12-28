package dev.yona.web.api

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/**
 * 즐겨찾기 토글이 거절하는 경우를 바깥 트랜잭션 없이 검증한다. 시험에 트랜잭션을 걸면 요청이 그 트랜잭션에 참여해, 요청이 끝날 때 나는 롤백 전용 오류가
 * 드러나지 않는다. 만든 데이터는 시험이 끝나면 직접 지운다.
 */
@AutoConfigureMockMvc
class FavoriteApiRollbackTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var issues: IssueRepository

    private val stamp = System.nanoTime()
    private val cleanups = mutableListOf<() -> Unit>()

    @AfterEach
    fun cleanUp() = cleanups.asReversed().forEach { it() }

    private fun session(): MockHttpSession {
        val salt = LegacyPasswordHasher.generateSalt()
        val user = users.save(User(loginId = "far$stamp", name = "far", email = "far$stamp@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        cleanups += { users.deleteById(user.id!!) }
        return MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }
    }

    @Test
    fun `없는 번호와 읽을 수 없는 대상은 500이 아니라 400이다`() {
        val session = session()
        val hidden = projects.save(Project(owner = "faro$stamp", name = "secret", vcs = "GIT", projectScope = ProjectScope.PRIVATE)).also { p -> cleanups += { projects.deleteById(p.id!!) } }
        val issue = issues.save(Issue(project = hidden, number = 1, title = "비공개 제목", state = State.OPEN)).also { i -> cleanups += { issues.deleteById(i.id!!) } }
        for ((path, message) in listOf(
            "favoriteIssues/999999999" to "Wrong issue id", "favoriteIssues/${issue.id}" to "Wrong issue id", "favoriteProjects/999999999" to "Wrong project id",
            "favoriteProjects/${hidden.id}" to "Wrong project id", "favoriteOrganizations/999999999" to "Wrong organization id"
        )) mockMvc.perform(post("/user/$path").session(session).accept(MediaType.APPLICATION_JSON)).andExpect(status().isBadRequest).andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN)).andExpect(content().string(message))
    }
}
