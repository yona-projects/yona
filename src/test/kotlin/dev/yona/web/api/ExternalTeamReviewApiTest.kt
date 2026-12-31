package dev.yona.web.api

import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.user.User
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.ApiTokenSupport
import dev.yona.support.TeamTestSupport
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import kotlin.test.assertEquals

/** 풀 리퀘스트의 외부 REST로 팀에 리뷰를 요청하고 취소한다(X-44 T7, `architecture/team-stage-7.md` 1.1절). */
@AutoConfigureMockMvc
@Transactional
class ExternalTeamReviewApiTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var tokens: ApiTokenRepository
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var em: EntityManager

    private val granted = HashMap<Long, String>()

    private fun call(user: User, method: String, path: String, json: String? = null): Pair<Int, JsonNode?> {
        val token = granted.getOrPut(user.id!!) { "teamreview${user.id}".also { ApiTokenSupport.grant(tokens, user, it) } }
        val response = mockMvc.perform(request(HttpMethod.valueOf(method), URI(null, null, "/-_-api/v1$path", null).toASCIIString().let(URI::create)).header("Authorization", "token $token").contentType(MediaType.APPLICATION_JSON).also { if (json != null) it.content(json) }).andReturn().response
        em.flush(); em.clear(); response.characterEncoding = "UTF-8"; return response.status to response.contentAsString.takeIf { it.isNotBlank() }?.let(JsonMapper.builder().build()::readTree)
    }

    @Test
    fun `팀을 후보로 찾아 리뷰를 요청하고 취소하며 조직 밖의 프로젝트 구성원에게는 팀을 알리지 않는다`() {
        val organization = given.organization(); val project = given.project(organization, scope = ProjectScope.PUBLIC); val manager = given.orgUser(organization).also { given.join(it, project, RoleType.MANAGER) }; val outside = given.user().also { given.join(it, project) }
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true))
        given.team(organization, "디자인").also { given.put(it, given.orgUser(organization)) }; val pr = given.pullRequest(project, given.orgUser(organization)); em.flush()
        val path = "/owners/${organization.name}/projects/${project.name}/pullrequests/${pr.number}"; val name = "${organization.name}/디자인"
        fun paths(node: JsonNode?, key: String) = node!!.get(key).toList().map { it.get("path").asString() }
        assertEquals(listOf(listOf(name), emptyList()), listOf(manager, outside).map { paths(call(it, "GET", "$path/reviewercandidates").second, "teams") })
        assertEquals(emptyList(), paths(call(manager, "GET", path).second, "requestedTeams"))
        assertEquals(listOf(400, 400, 400), listOf(outside to name, manager to "${organization.name}/없는팀", manager to "nobody/디자인").map { (user, reviewer) -> call(user, "POST", "$path/requestedreviewers", """{"reviewer":"$reviewer"}""").first })
        val (status, body) = call(manager, "POST", "$path/requestedreviewers", """{"reviewer":"$name"}"""); assertEquals(200, status); assertEquals(listOf(name), paths(body, "requestedTeams")); assertEquals(0, body!!.get("requestedReviewers").size())
        assertEquals(listOf(404, 200), listOf("없는팀", "디자인").map { call(manager, "DELETE", "$path/requestedreviewers/${organization.name}/$it").first }); assertEquals(emptyList(), pullRequests.findById(pr.id!!).get().teamReviewRequests.toList())
    }

    @Test
    fun `팀을 볼 수 없는 사람은 팀의 리뷰 요청을 취소하지 못하고 있는 팀인지도 알 수 없다 (I-121)`() {
        val organization = given.organization(); val project = given.project(organization, scope = ProjectScope.PUBLIC); val manager = given.orgUser(organization).also { given.join(it, project, RoleType.MANAGER) }; val outside = given.user().also { given.join(it, project) }
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true))
        val pending = given.team(organization, "대기").also { given.put(it, given.orgUser(organization)) }; given.team(organization, "비밀"); val pr = given.pullRequest(project, given.orgUser(organization)); em.flush()
        val path = "/owners/${organization.name}/projects/${project.name}/pullrequests/${pr.number}"; assertEquals(200, call(manager, "POST", "$path/requestedreviewers", """{"reviewer":"${pending.path}"}""").first)
        fun cancel(user: User) = listOf("대기", "비밀", "없는팀").map { call(user, "DELETE", "$path/requestedreviewers/${organization.name}/$it").first }
        assertEquals(listOf(404, 404, 404), cancel(outside)); assertEquals(listOf("대기"), pullRequests.findById(pr.id!!).get().teamReviewRequests.map { it.name })
        val screen = dev.yona.support.TeamScreenClient(mockMvc); val view = "/${organization.name}/${project.name}/pullRequest/${pr.number}"
        assertEquals(listOf(1 to 1, 1 to 0), listOf(manager, outside).map { screen.page(it, view).select("#review-area .reviewer-row.pending").let { row -> row.size to row.select(".review-cancel").size } })
        assertEquals(listOf(404, 200), listOf(outside, manager).map { screen.send(it, "$view/teamReviewRequests/${pending.id}/delete").status }); em.flush(); em.clear()
        assertEquals(listOf(200, 200, 404), cancel(manager))
    }

    @Test
    fun `리뷰를 요청받은 사람으로 거를 때 팀을 볼 수 없는 사람에게는 팀의 요청을 알리지 않는다 (I-201)`() {
        val organization = given.organization(); val project = given.project(organization, scope = ProjectScope.PUBLIC); val manager = given.manager(project); val insider = given.orgUser(organization); val outsider = given.user(); val crew = given.orgUser(organization)
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true))
        val team = given.team(organization, "보안").also { given.put(it, crew) }; val pr = given.pullRequest(project, given.orgUser(organization)); em.flush()
        assertEquals(200, call(manager, "POST", "/owners/${organization.name}/projects/${project.name}/pullrequests/${pr.number}/requestedreviewers", """{"reviewer":"${team.path}"}""").first)
        val screen = dev.yona.support.TeamScreenClient(mockMvc); val list = "/${organization.name}/${project.name}/pullRequests?reviewRequestedId=${crew.id}"
        fun listed(viewer: User?) = "/pullRequest/${pr.number}\"" in screen.open(viewer, list).contentAsString
        assertEquals(listOf(true, true, true, false, false), listOf(crew, insider, manager, outsider, null).map { listed(it) })
        fun viaRest(viewer: User) = query(viewer, "/owners/${organization.name}/projects/${project.name}/pullrequests", "reviewRequested=${crew.loginId}").second!!.get("items").size()
        assertEquals(listOf(1, 1, 0), listOf(crew, insider, outsider).map { viaRest(it) })
    }

    private fun query(user: User, path: String, query: String): Pair<Int, JsonNode?> {
        call(user, "GET", path)
        val response = mockMvc.perform(request(HttpMethod.GET, URI.create("/-_-api/v1$path?$query")).header("Authorization", "token ${granted.getValue(user.id!!)}")).andReturn().response
        return response.status to JsonMapper.builder().build().readTree(response.contentAsString)
    }
}
