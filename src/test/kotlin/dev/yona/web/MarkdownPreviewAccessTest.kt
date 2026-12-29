package dev.yona.web

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.GitTestSupport
import dev.yona.support.GitTestSupport.TestCommit
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 마크다운 미리보기가 읽을 수 없는 프로젝트와 그 커밋이 있는지를 알려 주지 않는 것을 확인한다. */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-code-browser"])
class MarkdownPreviewAccessTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var repositories: RepositoryService

    private fun project(name: String, scope: ProjectScope): Pair<Project, String> {
        val project = projects.save(Project(owner = "mdpreview", name = name, vcs = "GIT", projectScope = scope))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(project)
        GitTestSupport.pushCommits(repositories, project, TestCommit("처음 $name", mapOf("a.txt" to name.toByteArray())))
        return project to repositories.openGitRepository(project).use { it.resolve("HEAD").name }
    }

    private fun preview(path: String, body: String) = mockMvc.perform(post("/markdown/$path").contentType(MediaType.APPLICATION_JSON).content("""{"body": "$body"}""")).andReturn().response

    @Test
    fun `읽을 수 없는 프로젝트의 미리보기는 커밋과 프로젝트를 링크로 바꾸지 않는다`() {
        val (_, sha) = project("secret", ProjectScope.PRIVATE)
        val html = preview("mdpreview/secret", "@mdpreview/secret ${sha.take(8)}").contentAsString
        assertFalse(sha in html, html); assertFalse("project-link" in html, html)
    }

    @Test
    fun `읽을 수 있는 프로젝트에서도 읽을 수 없는 프로젝트의 커밋과 이름은 링크로 바꾸지 않는다`() {
        val (_, hidden) = project("secret", ProjectScope.PRIVATE); val (_, shown) = project("open", ProjectScope.PUBLIC)
        val html = preview("mdpreview/open", "@mdpreview/secret mdpreview/secret@${hidden.take(8)} @mdpreview/open ${shown.take(8)}").contentAsString
        assertFalse(hidden in html, html); assertTrue(shown in html, html)
        assertEquals(1, Regex("project-link").findAll(html).count(), html)
    }

    @Test
    fun `깨진 JSON이나 빈 본문이나 JSON이 아닌 본문을 보내면 서버 오류가 아니라 400이다`() {
        for (body in listOf("{\"body\":", "")) assertEquals(400, mockMvc.perform(post("/markdown/any/any").contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().response.status, body)
        assertEquals(400, mockMvc.perform(post("/markdown/any/any").contentType(MediaType.APPLICATION_FORM_URLENCODED).content("body=x")).andReturn().response.status, "JSON이 아닌 본문")
    }
}

/** 익명 접근을 막은 사이트의 미리보기이다. */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-code-browser", "yona.allows-anonymous-access=false"])
class MarkdownPreviewAnonymousTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository

    @Test
    fun `익명 접근을 막은 사이트는 로그인하지 않은 미리보기를 받지 않는다`() {
        users.save(User(loginId = "mdhidden", name = "숨은 이름", email = "mdhidden@example.com", state = UserState.ACTIVE))
        val response = mockMvc.perform(post("/markdown/any/any").contentType(MediaType.APPLICATION_JSON).content("""{"body": "@mdhidden"}""")).andReturn().response
        assertEquals(303, response.status); assertFalse("숨은 이름" in response.contentAsString)
    }
}
