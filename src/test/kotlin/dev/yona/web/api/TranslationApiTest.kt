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
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import dev.yona.translation.TranslationClient
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.http.MediaType

import kotlin.test.assertEquals

/**
 * 번역 API(`POST /translation`)를 검증한다. 번역 서비스 호출은 [TranslationClient]를 대체해 확인한다.
 *
 * 원본: `app/controllers/api/IssueApi.java:977-1004`.
 */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.translation-api=http://translator.test/api"])
class TranslationApiTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var entityManager: EntityManager
    @MockitoBean private lateinit var client: TranslationClient

    private var sequence = 0

    private fun newUser(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "tr$n", name = "tr$n", email = "tr$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    @Test
    fun `이슈를 번역해 마크다운으로 그려 돌려준다`() {
        val project = projects.save(Project(owner = "tro", name = "trp", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 1))
        issues.save(Issue(project = project, number = 1, title = "제목", body = "본문 & 끝", state = State.OPEN, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
        org.mockito.Mockito.doReturn("**Translated**").`when`(client).translateLines(org.mockito.ArgumentMatchers.anyList())
        mockMvc.perform(post("/translation").session(login(newUser())).contentType(MediaType.APPLICATION_JSON).content("""{"owner":"tro","projectName":"trp","type":"issue","number":1}"""))
            .andExpect(status().isOk).andExpect(jsonPath("$.translated").value(org.hamcrest.Matchers.containsString("<strong>Translated</strong>")))
        // 번역 서비스에는 `&`를 `%26`으로 바꾼 줄 목록이 간다(v1.6과 같다).
        org.mockito.Mockito.verify(client).translateLines(listOf("Title: 제목", "", "본문 %26 끝"))
    }

    @Test
    fun `본문이 줄바꿈으로 끝나면 끝의 빈 줄은 보내지 않는다 (Java String_split)`() {
        val project = projects.save(Project(owner = "tro2", name = "trp2", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 1))
        issues.save(Issue(project = project, number = 1, title = "제목", body = "본문\r\n\r\n", state = State.OPEN, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
        org.mockito.Mockito.doReturn("x").`when`(client).translateLines(org.mockito.ArgumentMatchers.anyList())
        mockMvc.perform(post("/translation").session(login(newUser())).contentType(MediaType.APPLICATION_JSON).content("""{"owner":"tro2","projectName":"trp2","type":"issue","number":1}"""))
            .andExpect(status().isOk)
        org.mockito.Mockito.verify(client).translateLines(listOf("Title: 제목", "", "본문"))
    }

    @Test
    fun `읽을 수 없는 비공개 프로젝트의 이슈는 번역하지 않는다 (C092, R-80)`() {
        val project = projects.save(Project(owner = "tro3", name = "trp3", vcs = "GIT", projectScope = ProjectScope.PRIVATE, lastIssueNumber = 1))
        issues.save(Issue(project = project, number = 1, title = "비밀 제목", body = "비밀 본문", state = State.OPEN, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
        mockMvc.perform(post("/translation").session(login(newUser())).contentType(MediaType.APPLICATION_JSON).content("""{"owner":"tro3","projectName":"trp3","type":"issue","number":1}"""))
            .andExpect(status().isForbidden)
        // 번역 서비스에는 아무것도 보내지 않는다
        org.mockito.Mockito.verifyNoInteractions(client)
    }

    @Test
    fun `남의 초안 이슈는 번역하지 않는다 (보안 점검 M-15)`() {
        val project = projects.save(Project(owner = "tro4", name = "trp4", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 1))
        val author = newUser()
        issues.save(Issue(project = project, number = 1, title = "초안 제목", body = "초안 본문", state = State.DRAFT, isDraft = true, authorId = author.id, authorLoginId = author.loginId, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
        mockMvc.perform(post("/translation").session(login(newUser())).contentType(MediaType.APPLICATION_JSON).content("""{"owner":"tro4","projectName":"trp4","type":"issue","number":1}"""))
            .andExpect(status().isNotFound)
        org.mockito.Mockito.verifyNoInteractions(client)
    }

    @Test
    fun `댓글은 경로의 프로젝트에 속한 것만 번역한다 (C092)`() {
        val open = projects.save(Project(owner = "tro4", name = "trp4", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 1))
        val secret = projects.save(Project(owner = "tro5", name = "trp5", vcs = "GIT", projectScope = ProjectScope.PRIVATE, lastIssueNumber = 1))
        val issue = issues.save(Issue(project = secret, number = 1, title = "t", body = "b", state = State.OPEN, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
        val comment = entityManager.let { em ->
            val c = dev.yona.domain.comment.IssueComment(contents = "비밀 댓글", createdDate = Date(), issue = issue, projectId = secret.id!!)
            em.persist(c); em.flush(); c
        }
        // 읽을 수 있는 공개 프로젝트 경로에 비공개 프로젝트의 댓글 번호를 넣어도 번역하지 않는다
        mockMvc.perform(post("/translation").session(login(newUser())).contentType(MediaType.APPLICATION_JSON).content("""{"owner":"tro4","projectName":"trp4","type":"issue-comment","number":${comment.id}}"""))
            .andExpect(status().isNotFound)
        org.mockito.Mockito.verifyNoInteractions(client)
    }

    @Test
    fun `없는 대상은 404이고 로그인하지 않으면 거절한다`() {
        val project = projects.save(Project(owner = "tro2", name = "trp2", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        mockMvc.perform(post("/translation").session(login(newUser())).contentType(MediaType.APPLICATION_JSON).content("""{"owner":"tro2","projectName":"trp2","type":"issue","number":9}"""))
            .andExpect(status().isNotFound)
        mockMvc.perform(post("/translation").contentType(MediaType.APPLICATION_JSON).content("""{"owner":"tro2","projectName":"trp2","type":"issue","number":9}""")).andExpect(status().is3xxRedirection)
        org.junit.jupiter.api.Assertions.assertNotNull(project.id)
    }

    @Test
    fun `비공개 프로젝트의 이슈를 공유받은 사람은 그 이슈를 번역할 수 있고 다른 글은 번역하지 못한다`() {
        val project = projects.save(Project(owner = "tro9", name = "trp9", vcs = "GIT", projectScope = ProjectScope.PRIVATE, lastIssueNumber = 2))
        val (shared, other) = (1L..2L).map { issues.save(Issue(project = project, number = it, title = "제목$it", body = "본문", state = State.OPEN, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date())) }
        val sharer = newUser()
        entityManager.persist(dev.yona.domain.issue.IssueSharer(created = java.time.LocalDate.now(), loginId = sharer.loginId, user = sharer, issue = shared)); entityManager.flush()
        org.mockito.Mockito.doReturn("ok").`when`(client).translateLines(org.mockito.ArgumentMatchers.anyList())
        val session = login(sharer)
        fun translate(number: Long?) = mockMvc.perform(post("/translation").session(session).contentType(MediaType.APPLICATION_JSON).content("""{"owner":"tro9","projectName":"trp9","type":"issue","number":$number}"""))
        translate(shared.number).andExpect(status().isOk)
        // 읽을 수 없는 글과 없는 글은 구분되지 않는다
        translate(other.number).andExpect(status().isForbidden)
        translate(99).andExpect(status().isForbidden)
    }

    @Test
    fun `번역 단추는 요청할 수 있는 로그인한 사용자에게만 보인다`() {
        val project = projects.save(Project(owner = "tro5", name = "trp5", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 1, lastPostingNumber = 1))
        entityManager.persist(dev.yona.domain.project.ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        issues.save(Issue(project = project, number = 1, title = "제목", body = "본문", state = State.OPEN, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
        val post = dev.yona.domain.board.Posting(project = project, number = 1, title = "글", body = "본문", notice = false, readme = false, numOfComments = 1, createdDate = Date(), updatedDate = Date()).also { entityManager.persist(it) }
        entityManager.persist(dev.yona.domain.board.PostingComment(contents = "댓글", createdDate = Date(), authorLoginId = "x", authorName = "x", posting = post, projectId = project.id!!)); entityManager.flush(); entityManager.clear()
        val session = login(newUser())
        fun buttons(path: String, session: MockHttpSession?) = org.jsoup.Jsoup.parse(
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/tro5/trp5/$path").apply { session?.let { session(it) } }).andExpect(status().isOk).andReturn().response.contentAsString
        ).select("#translate, .comment-translate").size
        assertEquals(listOf(1, 2), listOf("issue/1", "post/1").map { buttons(it, session) })
        assertEquals(listOf(0, 0), listOf("issue/1", "post/1").map { buttons(it, null) })
    }

    @Test
    fun `이슈 메뉴를 끈 프로젝트의 이슈와 댓글은 번역하지 않는다`() {
        val project = projects.save(Project(owner = "tro6", name = "trp6", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 1))
        entityManager.persist(dev.yona.domain.project.ProjectMenuSetting(project = project, code = true, issue = false, pullRequest = true, review = true, milestone = true, board = true))
        val issue = issues.save(Issue(project = project, number = 1, title = "제목", body = "본문", state = State.OPEN, numOfComments = 1, weight = 0, createdDate = Date(), updatedDate = Date()))
        val comment = dev.yona.domain.comment.IssueComment(contents = "댓글", createdDate = Date(), authorLoginId = "x", authorName = "x", issue = issue, projectId = project.id!!).also { entityManager.persist(it) }; entityManager.flush()
        val session = login(newUser()); val setting = entityManager.createQuery("select m from ProjectMenuSetting m where m.project.id = :id", dev.yona.domain.project.ProjectMenuSetting::class.java).setParameter("id", project.id).singleResult
        // 옮겨 온 자료처럼 값이 없어도 화면과 같이 꺼진 것이다
        for (off in listOf(false, null)) for ((type, number) in listOf("issue" to 1L, "issue-comment" to comment.id!!)) {
            setting.issue = off; entityManager.flush()
            mockMvc.perform(post("/translation").session(session).contentType(MediaType.APPLICATION_JSON).content("""{"owner":"tro6","projectName":"trp6","type":"$type","number":$number}""")).andExpect(status().isNotFound)
        }
        org.mockito.Mockito.verifyNoInteractions(client)
    }

    @Autowired private lateinit var repositories: dev.yona.repository.RepositoryService
    @Autowired private lateinit var postings: dev.yona.domain.board.PostingRepository

    @Test
    fun `저장소의 README를 보이는 글은 저장소의 내용을 번역한다 (I-720)`() {
        val project = projects.save(Project(owner = "tro9", name = "trp9", vcs = "GIT", projectScope = ProjectScope.PUBLIC)); repositories.createRepository(project)
        dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("README.md" to "새 글".toByteArray()))
        postings.save(dev.yona.domain.board.Posting(project = project, number = 1, title = "README", body = "옛 글", numOfComments = 0, readme = true, createdDate = Date(), updatedDate = Date()))
        org.mockito.Mockito.doReturn("x").`when`(client).translateLines(org.mockito.ArgumentMatchers.anyList())
        mockMvc.perform(post("/translation").session(login(newUser())).contentType(MediaType.APPLICATION_JSON).content("""{"owner":"tro9","projectName":"trp9","type":"posting","number":1}""")).andExpect(status().isOk)
        org.mockito.Mockito.verify(client).translateLines(listOf("Title: README", "", "새 글"))
    }
}
