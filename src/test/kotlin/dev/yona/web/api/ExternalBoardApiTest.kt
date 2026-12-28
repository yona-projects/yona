package dev.yona.web.api

import dev.yona.domain.board.PostingCommentRepository
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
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
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 외부용 게시판 API를 검증한다: 글 여러 개 등록, 댓글 등록.
 *
 * 원본: `app/controllers/api/BoardApi.java`(`newPostings`, `newPostingComment`).
 */
@AutoConfigureMockMvc
@Transactional
@RecordApplicationEvents
class ExternalBoardApiTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var apiTokenRepository: dev.yona.domain.apitoken.ApiTokenRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var postings: PostingRepository
    @Autowired private lateinit var comments: PostingCommentRepository
    @Autowired private lateinit var events: ApplicationEvents
    @Autowired private lateinit var entityManager: EntityManager

    private var sequence = 0

    private fun newUser(token: String? = null): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        val saved = users.save(User(loginId = "xb$n", name = "xb$n", email = "xb$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt), token = token))
        token?.let { dev.yona.support.ApiTokenSupport.grant(apiTokenRepository, saved, it) }
        return saved
    }

    private fun member(scope: ProjectScope = ProjectScope.PUBLIC, role: RoleType = RoleType.MEMBER): Pair<User, Project> {
        val n = ++sequence
        val user = newUser("xbtk$n")
        val project = projects.save(Project(owner = "xbo$n", name = "xbp$n", vcs = "GIT", projectScope = scope, lastIssueNumber = 0, lastPostingNumber = 0))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(role.id).get()))
        return user to project
    }

    private fun api(project: Project, path: String) = "/-_-api/v1/owners/${project.owner}/projects/${project.name}/$path"

    private fun json(builder: org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder, token: String?, body: String?) =
        mockMvc.perform(builder.apply { token?.let { header("Authorization", "token $it") } }.contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).apply { body?.let { content(it) } })

    private val dateFormat get() = SimpleDateFormat("yyyy-MM-dd a hh:mm:ss Z", Locale.ENGLISH)

    @Test
    fun `글 여러 개를 번호와 작성자, 시각과 함께 등록한다`() {
        val (user, project) = member(role = RoleType.MANAGER)
        val author = newUser()
        val created = dateFormat.format(Date(1_600_000_000_000L)); val before = System.currentTimeMillis() - 2000
        val body = """{"posts":[{"title":"가져온 글","body":"내용 @${user.loginId}","author":{"email":"${author.email}"},"createdAt":"$created","updatedAt":"$created","number":5},{"title":"다음 글"}]}"""
        json(post(api(project, "posts")), user.token, body).andExpect(status().isCreated)
            .andExpect(jsonPath("$[0].status").value(201)).andExpect(jsonPath("$[0].location").value("/${project.owner}/${project.name}/post/5"))
            // 번호를 지정해 가져온 글은 카운터를 올리지 않는다. 다음 글은 v1.6 getLastPostingNumber 보정으로 가장 큰 번호 다음(6)을 받는다.
            .andExpect(jsonPath("$[1].location").value("/${project.owner}/${project.name}/post/6"))
        entityManager.flush(); entityManager.clear()
        val saved = postings.findAll().filter { it.project?.id == project.id }.associateBy { it.number }
        assertEquals("가져온 글", saved[5]!!.title); assertEquals(author.loginId, saved[5]!!.authorLoginId); assertEquals(1_600_000_000_000L / 1000, saved[5]!!.createdDate!!.time / 1000)
        assertEquals(user.loginId, saved[6]!!.authorLoginId)
        // v1.6 BoardApi는 createdAt, updatedAt을 생략하면 생성자의 기본값을 null로 덮어써 최근 순 정렬에서 빠졌다. v2는 이슈 가져오기처럼 지금 시각으로 채운다
        assertTrue(saved[6]!!.createdDate!!.time in before..System.currentTimeMillis() + 2000); assertEquals(saved[6]!!.createdDate, saved[6]!!.updatedDate)
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/${project.owner}/${project.name}/post/6")).andExpect(status().isOk)
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/${project.owner}/${project.name}/posts")).andExpect(status().isOk)
        assertEquals(0, events.stream(dev.yona.domain.board.PostingCreatedActivity::class.java).count())
    }

    @Test
    fun `글 등록의 오류와 권한`() {
        val (user, project) = member()
        json(post(api(project, "posts")), user.token, """{"nope":1}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.message").value("No posts key exists or value wasn't array!"))
        mockMvc.perform(post(api(project, "posts")).header("Authorization", "token ${user.token}").contentType(MediaType.TEXT_PLAIN).content("x")).andExpect(status().isBadRequest).andExpect(jsonPath("$.message").value("Expecting Json data"))
        val (_, secret) = member(ProjectScope.PRIVATE)
        json(post(api(secret, "posts")), user.token, """{"posts":[{"title":"t"}]}""").andExpect(status().isForbidden)
    }

    @Test
    fun `댓글을 달면 작성자와 시각을 정하고 글의 댓글 수가 맞는다`() {
        val (user, project) = member(role = RoleType.MANAGER)
        val author = newUser()
        json(post(api(project, "posts")), user.token, """{"posts":[{"title":"글"}]}""").andExpect(status().isCreated)
        val created = dateFormat.format(Date(1_600_000_000_000L))
        json(post(api(project, "posts/1/comments")), user.token, """{"body":"댓글","createdAt":"$created","author":{"email":"${author.email}"}}""").andExpect(status().isCreated)
            .andExpect(jsonPath("$.status").value(201)).andExpect(jsonPath("$.location").value(org.hamcrest.Matchers.startsWith("/${project.owner}/${project.name}/post/1#comment-")))
        entityManager.flush(); entityManager.clear()
        val saved = comments.findAll().single()
        assertEquals(author.loginId, saved.authorLoginId); assertEquals(1_600_000_000_000L / 1000, saved.createdDate!!.time / 1000)
        assertEquals(1, postings.findAll().single { it.project?.id == project.id }.numOfComments)
    }

    @Test
    fun `글과 댓글의 시각은 ISO-8601도 받고 없거나 읽을 수 없으면 지금 시각으로 채운다`() {
        val (user, project) = member(); val before = System.currentTimeMillis() - 2000
        fun now(date: Date?) = assertTrue(date != null && date.time in before..System.currentTimeMillis() + 2000, "$date")
        val iso = java.time.Instant.parse("2026-02-01T09:00:00Z").toEpochMilli()
        json(post(api(project, "posts")), user.token, """{"posts":[{"title":"ISO","createdAt":"2026-02-01T18:00:00+0900","updatedAt":"2026-02-02"},{"title":"만든 시각만","createdAt":"2026-02-01T09:00:00Z"},{"title":"깨진 시각","createdAt":"어제 오후","updatedAt":"오늘"}]}""")
            .andExpect(status().isCreated)
        for (createdAt in listOf("\"2026-02-01T09:00:00Z\"", "\"어제 오후\"", "null")) json(post(api(project, "posts/1/comments")), user.token, """{"body":"댓글","createdAt":$createdAt}""").andExpect(status().isCreated)
        json(post(api(project, "posts/1/comments")), user.token, """{"body":"시각 없음"}""").andExpect(status().isCreated)
        entityManager.flush(); entityManager.clear()
        val saved = postings.findAll().filter { it.project?.id == project.id }.associateBy { it.title }
        assertEquals(iso, saved["ISO"]!!.createdDate!!.time); assertEquals(java.time.Instant.parse("2026-02-02T00:00:00Z").toEpochMilli(), saved["ISO"]!!.updatedDate!!.time)
        assertEquals(iso, saved["만든 시각만"]!!.createdDate!!.time); assertEquals(iso, saved["만든 시각만"]!!.updatedDate!!.time)
        now(saved["깨진 시각"]!!.createdDate); assertEquals(saved["깨진 시각"]!!.createdDate, saved["깨진 시각"]!!.updatedDate)
        val made = comments.findAll().filter { it.posting?.project?.id == project.id }.sortedBy { it.id }
        assertEquals(iso, made[0].createdDate!!.time); assertEquals(4, made.size); made.drop(1).forEach { now(it.createdDate) }
    }

    @Test
    fun `댓글의 오류와 권한`() {
        val (user, project) = member()
        json(post(api(project, "posts")), user.token, """{"posts":[{"title":"글"}]}""")
        mockMvc.perform(post(api(project, "posts/1/comments")).header("Authorization", "token ${user.token}").contentType(MediaType.TEXT_PLAIN).content("x")).andExpect(status().isBadRequest)
        json(post(api(project, "posts/9/comments")), user.token, """{"body":"x"}""").andExpect(status().isNotFound)
        val (owner, secret) = member(ProjectScope.PRIVATE)
        json(post(api(secret, "posts")), owner.token, """{"posts":[{"title":"비밀"}]}""").andExpect(status().isCreated)
        json(post(api(secret, "posts/1/comments")), user.token, """{"body":"x"}""").andExpect(status().isForbidden)
        assertTrue(true)
    }

    @Test
    fun `남의 이름이나 번호를 지정하는 가져오기는 프로젝트 관리자만 한다 (이슈의 M-13과 같다)`() {
        val (user, project) = member(); val victim = newUser()
        json(post(api(project, "posts")), user.token, """{"posts":[{"title":"위조","author":{"email":"${victim.email}"}}]}""").andExpect(status().isForbidden)
        json(post(api(project, "posts")), user.token, """{"posts":[{"title":"번호","number":9}]}""").andExpect(status().isForbidden)
        json(post(api(project, "posts")), user.token, """{"posts":[{"title":"내 글"}]}""").andExpect(status().isCreated)
        json(post(api(project, "posts/1/comments")), user.token, """{"body":"위조","author":{"email":"${victim.email}"}}""").andExpect(status().isForbidden)
        assertEquals(1, postings.findAll().count { it.project?.id == project.id }); assertEquals(0, comments.findAll().size)
    }

    @Test
    fun `하나라도 잘못된 글이 있으면 아무것도 만들지 않는다`() {
        val (user, project) = member()
        json(post(api(project, "posts")), user.token, """{"posts":[{"title":"a"},{"body":"제목 없음"}]}""").andExpect(status().isBadRequest)
        assertEquals(0, postings.findAll().count { it.project?.id == project.id })
    }
}
