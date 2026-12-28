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
import dev.yona.security.YonaAuthentication
import dev.yona.support.AbstractIntegrationTest
import dev.yona.translation.TranslationClient
import dev.yona.translation.TranslationFailedException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyList
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.support.TransactionSynchronizationManager
import kotlin.test.assertEquals

/** 번역 서비스가 느리거나 실패할 때의 번역 API를 바깥 트랜잭션 없이 검증한다. 만든 데이터는 시험이 끝나면 지운다. */
@AutoConfigureMockMvc
@TestPropertySource(properties = ["yona.translation-api=http://127.0.0.1:1/translate"])
class TranslationApiFailureTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var issues: IssueRepository
    @MockitoBean private lateinit var client: TranslationClient

    private val cleanups = mutableListOf<() -> Unit>()

    @AfterEach
    fun cleanUp() = cleanups.asReversed().forEach { it() }

    private fun translate() = run {
        val stamp = System.nanoTime()
        val user = users.save(User(loginId = "traf$stamp", name = "traf", email = "traf$stamp@example.com", state = UserState.ACTIVE)).also { u -> cleanups += { users.deleteById(u.id!!) } }
        val project = projects.save(Project(owner = "traf$stamp", name = "p", vcs = "GIT", projectScope = ProjectScope.PUBLIC)).also { p -> cleanups += { projects.deleteById(p.id!!) } }
        issues.save(Issue(project = project, number = 1, title = "제목", body = "본문", state = State.OPEN)).also { i -> cleanups += { issues.deleteById(i.id!!) } }
        val session = MockHttpSession().also { it.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, SecurityContextImpl(YonaAuthentication.of(user))) }
        mockMvc.perform(post("/translation").session(session).contentType(MediaType.APPLICATION_JSON).content("""{"owner":"${project.owner}","projectName":"p","type":"issue","number":1}"""))
    }

    @Test
    fun `번역을 기다리는 동안 데이터베이스 연결을 잡지 않는다`() {
        val active = mutableListOf<Boolean>()
        doAnswer { active += TransactionSynchronizationManager.isActualTransactionActive(); "번역" }.`when`(client).translateLines(anyList())
        translate().andExpect(status().isOk)
        assertEquals(listOf(false), active)
    }

    @Test
    fun `번역 서비스의 실패는 500이 아니라 502이다`() {
        doThrow(TranslationFailedException("502")).`when`(client).translateLines(anyList())
        translate().andExpect(status().isBadGateway)
    }
}
