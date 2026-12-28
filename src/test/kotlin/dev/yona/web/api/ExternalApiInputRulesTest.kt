package dev.yona.web.api

import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.comment.IssueComment
import dev.yona.domain.comment.IssueCommentRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueLabel
import dev.yona.domain.issue.IssueLabelCategory
import dev.yona.domain.issue.IssueLabelCategoryRepository
import dev.yona.domain.issue.IssueLabelRepository
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.Milestone
import dev.yona.domain.issue.MilestoneRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals

/**
 * 외부 REST(`/-_-api/v1`)가 함께 지키는 입력과 오류 응답의 규칙을 검증한다. 틀린 입력은 500이 아니라 400이고, 오류 응답의 본문은 화면(HTML)이 아니라
 * `{"message": 문장}`이며, 조건으로 준 값을 읽을 수 없으면 조건을 버리지 않고 거절한다.
 */
@AutoConfigureMockMvc
@Transactional
class ExternalApiInputRulesTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository
    @Autowired private lateinit var apiTokens: dev.yona.domain.apitoken.ApiTokenRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var comments: IssueCommentRepository
    @Autowired private lateinit var postings: PostingRepository
    @Autowired private lateinit var milestones: MilestoneRepository
    @Autowired private lateinit var labels: IssueLabelRepository
    @Autowired private lateinit var categories: IssueLabelCategoryRepository
    @Autowired private lateinit var em: EntityManager

    private var sequence = 0
    private val long = "가".repeat(256)

    private inner class Fixture(val project: Project, val user: User, val token: String) {
        val issue: Issue = issues.save(Issue(project = project, number = 1, title = "제목", body = "본문", state = State.OPEN, authorId = user.id, authorLoginId = user.loginId, authorName = user.name, numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()))
        val post: Posting = postings.save(Posting(project = project, number = 1, title = "글", body = "글 본문", authorId = user.id, authorLoginId = user.loginId, authorName = user.name, numOfComments = 0, createdDate = Date(), updatedDate = Date()))
        val milestone: Milestone = milestones.save(Milestone(project = project, title = "m", contents = "설명", state = State.OPEN))
        val label: IssueLabel = labels.save(IssueLabel(project = project, category = categories.save(IssueLabelCategory(project = project, name = "분류")), name = "라벨", color = "#fff"))
        fun api(path: String) = "/-_-api/v1/owners/${project.owner}/projects/${project.name}" + (if (path.isEmpty()) "" else "/$path")
        fun send(builder: MockHttpServletRequestBuilder, body: String? = null): ResultActions = call(builder, token, body)
    }

    private fun newUser(): Pair<User, String> {
        val n = ++sequence
        val user = users.save(User(loginId = "air$n", name = "air$n", email = "air$n@example.com", state = UserState.ACTIVE))
        dev.yona.support.ApiTokenSupport.grant(apiTokens, user, "airt$n")
        return user to "airt$n"
    }

    private fun fixture(): Fixture {
        val n = ++sequence
        val (user, token) = newUser()
        val project = projects.save(Project(owner = "airo$n", name = "airp$n", vcs = "GIT", projectScope = ProjectScope.PUBLIC, lastIssueNumber = 1, lastPostingNumber = 1))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        projectUsers.save(ProjectUser(user = user, project = project, role = roles.findById(RoleType.MANAGER.id).get()))
        return Fixture(project, user, token)
    }

    private fun call(builder: MockHttpServletRequestBuilder, token: String?, body: String? = null): ResultActions =
        mockMvc.perform(builder.apply { token?.let { header("Authorization", "token $it") } }.contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).apply { body?.let { content(it) } })

    /** 상태와 함께 본문이 `{"message": ...}` JSON인지 본다. */
    private fun ResultActions.error(code: Int): ResultActions =
        andExpect(status().`is`(code)).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)).andExpect(jsonPath("$.message").isNotEmpty)

    @Test
    fun `문자열 자리에 객체나 배열이 오면 400이고 아무것도 바뀌지 않는다`() {
        val f = fixture()
        f.send(post(f.api("issues")), """{"issues":[{"title":{"a":1}}]}""").error(400)
        f.send(post(f.api("issues")), """{"issues":[{"title":"t","body":[]}]}""").error(400)
        f.send(post(f.api("issues")), """{"issues":[{"title":"t","createdAt":{}}]}""").error(400)
        f.send(put(f.api("issues/1")), """{"title":{},"body":"b","state":"OPEN","assignees":[]}""").error(400)
        f.send(post(f.api("issues/1/comments")), """{"comment":[]}""").error(400)
        f.send(post(f.api("posts")), """{"posts":[{"title":["a"]}]}""").error(400)
        f.send(post(f.api("posts/1/comments")), """{"body":{}}""").error(400)
        f.send(post(f.api("labels")), """{"labels":[{"labelName":{},"labelColor":"#fff","category":"c"}]}""").error(400)
        f.send(post(f.api("milestones")), """{"milestones":[{"title":[]}]}""").error(400)
        f.send(post(f.api("pullrequests")), """{"title":{"a":1}}""").error(400)
        f.send(post(f.api("issues/1/weight")), """{"delta":99999999999}""").error(400)
        // 기본값을 주고 읽던 곳은 오류 없이 내용을 지웠다
        f.send(patch(f.api("issues/1")), """{"body":{}}""").error(400)
        f.send(patch(f.api("posts/1")), """{"body":["x"]}""").error(400)
        f.send(patch(f.api("milestones/${f.milestone.id}")), """{"description":{}}""").error(400)
        em.flush(); em.clear()
        assertEquals("본문", issues.findById(f.issue.id!!).get().body)
        assertEquals("글 본문", postings.findById(f.post.id!!).get().body)
        assertEquals("설명", milestones.findById(f.milestone.id!!).get().contents)
    }

    @Test
    fun `이슈와 게시글의 제목은 비울 수 없고 255자까지이다`() {
        val f = fixture()
        for (title in listOf("\"\"", "\"  \"", "null", "\"$long\"")) {
            f.send(post(f.api("issues")), """{"issues":[{"title":$title}]}""").error(400)
            f.send(put(f.api("issues/1")), """{"title":$title,"body":"b","state":"OPEN","assignees":[]}""").error(400)
            f.send(patch(f.api("issues/1")), """{"title":$title}""").error(400)
            f.send(post(f.api("posts")), """{"posts":[{"title":$title}]}""").error(400)
            f.send(patch(f.api("posts/1")), """{"title":$title}""").error(400)
        }
        val limit = "가".repeat(255)
        f.send(post(f.api("issues")), """{"issues":[{"title":"$limit"}]}""").andExpect(status().isCreated)
        f.send(patch(f.api("posts/1")), """{"title":"$limit"}""").andExpect(status().isOk)
    }

    @Test
    fun `토큰으로 다는 이슈 댓글의 내용은 비울 수 없다`() {
        val f = fixture()
        for (text in listOf("\"\"", "\" \"", "null")) f.send(post(f.api("issues/1/comments")), """{"comment":$text}""").error(400)
        assertEquals(0, comments.countByIssueId(f.issue.id!!))
        f.send(post(f.api("issues/1/comments")), """{"comment":"내용"}""").andExpect(status().isCreated)
        // 가져오기 흐름은 내용이 없어도 받는다(v1.6)
        f.send(post(f.api("issues/1/comments")), """{"author":{"email":"${f.user.email}"}}""").andExpect(status().isCreated)
    }

    @Test
    fun `번호는 64비트 정수만 받는다`() {
        val f = fixture()
        for (number in listOf("99999999999999999999", "${f.milestone.id}.7")) f.send(patch(f.api("issues/1")), """{"milestone":$number}""").error(400)
        for (number in listOf("99999999999999999999", "${f.label.id}.7")) {
            f.send(patch(f.api("issues/1")), """{"labels":[$number]}""").error(400)
            f.send(post(f.api("issues/1/labels")), """{"labels":[$number]}""").error(400)
            f.send(post(f.api("posts/1/labels")), """{"labels":[$number]}""").error(400)
        }
        for (number in listOf("99999999999999999999", "${f.project.id}.7")) {
            f.send(post(f.api("issues/1/sharers")), """{"projects":[$number]}""").error(400)
            f.send(post(f.api("issues")), """{"issues":[{"title":"t","number":$number}]}""").error(400)
            f.send(post(f.api("posts")), """{"posts":[{"title":"t","number":$number}]}""").error(400)
        }
    }

    @Test
    fun `쪽 번호가 아주 크면 빈 쪽이다`() {
        val f = fixture()
        for (page in listOf(30_000_000, Int.MAX_VALUE)) {
            f.send(get("/-_-api/v1/search?keyword=a&searchType=issue&pageNum=$page")).andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(0))
            f.send(get("/-_-api/v1/search/pullrequests?keyword=a&pageNum=$page")).andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(0))
            f.send(get(f.api("issues?page=$page&pageSize=100"))).andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(0))
            f.send(get(f.api("posts?page=$page&pageSize=100"))).andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(0))
            f.send(get(f.api("pullrequests?page=$page&pageSize=100"))).andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(0))
            f.send(get("/-_-api/v1/user/issues?page=$page&pageNum=100")).andExpect(status().isOk).andExpect(jsonPath("$.result.length()").value(0))
        }
    }

    @Test
    fun `라벨 번호로 읽을 수 없는 조건은 버리지 않고 400이다`() {
        val f = fixture()
        for (path in listOf("issues", "posts", "pullrequests")) {
            f.send(get(f.api("$path?labelIds=bug"))).error(400)
            f.send(get(f.api("$path?labelIds=${f.label.id},x"))).error(400)
            f.send(get(f.api("$path?labelIds="))).andExpect(status().isOk)
            f.send(get(f.api("$path?labelIds=${f.label.id}, ${f.label.id}"))).andExpect(status().isOk)
        }
    }

    @Test
    fun `마일스톤 제목과 설명과 라벨 색은 열의 길이를 넘지 못한다`() {
        val f = fixture()
        f.send(patch(f.api("milestones/${f.milestone.id}")), """{"title":"$long"}""").error(400)
        f.send(post(f.api("milestones")), """{"milestones":[{"title":"$long"}]}""").error(400)
        f.send(patch(f.api("labels/${f.label.id}")), """{"labelColor":"rgb(${" ".repeat(256)}1,1,1)"}""").error(400)
        f.send(post(f.api("labels")), """{"labels":[{"labelName":"$long","labelColor":"#fff","category":"c"}]}""").error(400)
        f.send(post(f.api("labels")), """{"labels":[{"labelName":"n","labelColor":"#fff","category":"$long"}]}""").error(400)
        f.send(patch(f.api("")), """{"description":"$long"}""").error(400)
        call(post("/-_-api/v1/user/projects"), f.token, """{"name":"long-overview","description":"$long"}""").error(400)
        call(post("/-_-api/v1/orgs"), f.token, """{"name":"air-org","description":"$long"}""").error(400)
        call(post("/-_-api/v1/orgs"), f.token, """{"name":"air-org","description":"설명"}""").andExpect(status().isCreated)
        call(patch("/-_-api/v1/orgs/air-org"), f.token, """{"description":"$long"}""").error(400)
    }

    @Test
    fun `라벨과 마일스톤의 일괄 등록은 빈 값을 받지 않고 하나도 만들지 않는다`() {
        val f = fixture()
        for (item in listOf("""{"labelName":null,"labelColor":"#fff","category":"c"}""", """{"labelName":"n","labelColor":"#fff","category":""}""", """{"labelName":" ","labelColor":"#fff","category":"c"}""")) {
            f.send(post(f.api("labels")), """{"labels":[{"labelName":"먼저","labelColor":"#fff","category":"c"},$item]}""").error(400)
        }
        assertEquals(1, labels.findByProjectIdOrderByCategoryNameAscNameAsc(f.project.id!!).size)
        for (title in listOf("\"\"", "null")) f.send(post(f.api("milestones")), """{"milestones":[{"title":"먼저"},{"title":$title}]}""").error(400)
        assertEquals(1, milestones.findByProjectId(f.project.id!!, org.springframework.data.domain.Sort.by("id")).size)
        f.send(post(f.api("milestones")), """{"milestones":[{}]}""").andExpect(status().isCreated).andExpect(jsonPath("$[0].title").value("No title"))
    }

    @Test
    fun `없는 대상과 형식 오류와 접근 거부의 본문은 화면이 아니라 JSON이다`() {
        val f = fixture()
        for (path in listOf("posts/9999", "posts/9999/comments", "issues/9999/comments", "posts/9999/watchers?type=posts")) f.send(get(f.api(path))).error(404)
        f.send(patch(f.api("labels/999999")), """{"labelName":"x"}""").error(404)
        f.send(patch(f.api("milestones/999999")), """{"title":"x"}""").error(404)
        f.send(post(f.api("posts/9999/comments")), """{"body":"x"}""").error(404)
        f.send(get(f.api("posts?page=abc"))).error(400)
        f.send(get("/-_-api/v1/user/issues?filter=nothing")).error(400)
        f.send(get(f.api("labels/abc/nothing"))).error(404)
        val (_, outsider) = newUser()
        val hidden = fixture().also { it.project.projectScope = ProjectScope.PRIVATE; projects.save(it.project) }
        call(post(hidden.api("issues")), outsider, """{"issues":[{"title":"x"}]}""").error(403)
        call(post("/-_-api/v1/owners/none/projects/none/labels"), outsider, """{"labels":[]}""").error(403)
        // 웹 화면의 오류는 그대로 HTML이다
        mockMvc.perform(get("/nothing/to/see/here")).andExpect(status().isNotFound).andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
    }

    @Test
    fun `사용자 만들기는 로그인 ID와 이름과 이메일의 형식이 틀린 항목을 400으로 알리고 만들지 않는다`() {
        val (admin, token) = newUser().also { siteAdmins.save(SiteAdmin(admin = it.first)) }
        val before = users.count()
        val bad = listOf(
            """{"name":"kim"}""", """{"loginId":"","name":"k","email":"k1@example.com"}""", """{"loginId":"a/b","name":"k","email":"k2@example.com"}""",
            """{"loginId":"sites","name":"k","email":"k3@example.com"}""", """{"loginId":"kim-1","name":"","email":"k4@example.com"}""", """{"loginId":"kim-2","name":"k","email":"nope"}""", """{"loginId":"kim-3","name":"k"}"""
        )
        val result = call(post("/-_-api/v1/users"), token, """{"users":[${bad.joinToString(",")},{"loginId":"kim-ok","name":"k","email":"kok@example.com"}]}""").andExpect(status().isCreated)
        bad.indices.forEach { result.andExpect(jsonPath("$[$it].status").value(400)).andExpect(jsonPath("$[$it].reason").value("Bad Request")) }
        result.andExpect(jsonPath("$[${bad.size}].status").value(201))
        assertEquals(before + 1, users.count(), admin.loginId)
    }

    @Test
    fun `응답의 시각을 그대로 기간 조건과 가져오기에 쓸 수 있고 아주 먼 연도는 400이다`() {
        val f = fixture()
        f.send(get(f.api("issues")).param("createdSince", "2020-10-30T10:15:30+0900")).andExpect(status().isOk).andExpect(jsonPath("$.totalCount").value(1))
        f.send(post(f.api("issues")), """{"issues":[{"title":"옮긴 이슈","createdAt":"2020-10-30T10:15:30+0900","number":7}]}""").andExpect(status().isCreated)
        assertEquals(java.time.Instant.parse("2020-10-30T01:15:30Z").toEpochMilli(), issues.findByProjectIdAndNumber(f.project.id!!, 7)!!.createdDate!!.time)
        f.send(get(f.api("issues")).param("createdSince", "+999999999-01-01T00:00:00")).error(400)
        f.send(patch(f.api("milestones/${f.milestone.id}")), """{"due_on":"+999999999-01-01T00:00:00"}""").error(400)
        f.send(patch(f.api("milestones/${f.milestone.id}")), """{"due_on":"2030-01-02T12:00:00+0900"}""").andExpect(status().isOk)
    }

    @Test
    fun `댓글 목록은 번호가 아니라 단 시각의 순서이다`() {
        val f = fixture()
        for ((text, time) in listOf("나중" to 1_700_000_100_000L, "먼저" to 1_700_000_000_000L)) {
            comments.save(IssueComment(contents = text, createdDate = Date(time), authorId = f.user.id, authorLoginId = f.user.loginId, authorName = f.user.name, issue = f.issue, projectId = f.project.id!!))
        }
        f.send(get(f.api("issues/1/comments"))).andExpect(jsonPath("$.result[0].body").value("먼저")).andExpect(jsonPath("$.result[1].body").value("나중"))
    }

    @Test
    fun `시각 항목의 형식 오류는 틀린 항목의 이름을 알린다`() {
        val f = fixture()
        for (name in listOf("createdAt", "updatedAt", "dueDate")) f.send(post(f.api("issues")), """{"issues":[{"title":"t","$name":{}}]}""").error(400).andExpect(jsonPath("$.message").value("$name must be a string"))
        for (name in listOf("createdAt", "updatedAt")) f.send(post(f.api("posts")), """{"posts":[{"title":"t","$name":{}}]}""").error(400).andExpect(jsonPath("$.message").value("$name must be a string"))
        for (path in listOf("issues/1/comments", "posts/1/comments")) f.send(post(f.api(path)), """{"body":"b","createdAt":{}}""").error(400).andExpect(jsonPath("$.message").value("createdAt must be a string"))
    }

    /**
     * v1.6에 있던 경로 가운데 일부는 오류를 평문이나 빈 본문으로 답한다. v1.6의 응답 계약이라 `{"message": 문장}`으로 바꾸지 않는다. 근거는 `IssueApi.java:62-88,166,519`,
     * `BoardApi.java:168`, `UserApi.java:344-360`이다.
     */
    @Test
    fun `v1_6에 있던 경로의 평문과 빈 본문 오류는 그대로 둔다`() {
        val f = fixture()
        for (path in listOf("issues/1/comments", "posts/1/comments", "issuelabel/1")) {
            f.send(post(f.api(path)), "{").andExpect(status().isBadRequest).andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN)).andExpect(content().string("Expecting Json data"))
        }
        for (query in listOf("", "?postNumber=x")) f.send(post(f.api("issues/imports$query"))).andExpect(status().isBadRequest).andExpect(content().string(""))
        val (admin, token) = newUser().also { siteAdmins.save(SiteAdmin(admin = it.first)) }
        val path = "/-_-api/v1/admin/users/${f.user.loginId}"
        call(patch("/-_-api/v1/admin/users/nobody-${admin.id}"), token, """{"state":"locked"}""").andExpect(status().isUnauthorized).andExpect(content().string(""))
        call(patch(path), token, "{").andExpect(status().isBadRequest).andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN)).andExpect(content().string("Empty json body"))
        call(patch(path), token, """{"state":"nonsense"}""").andExpect(status().isBadRequest).andExpect(content().string(""))
        call(patch(path), token, """{"state":"SITE_ADMIN"}""").andExpect(status().isForbidden).andExpect(content().string(""))
    }
}
