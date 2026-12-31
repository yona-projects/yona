package dev.yona.web.api

import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Organization
import dev.yona.domain.team.TeamPermission.ADMIN
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamPermission.WRITE
import dev.yona.domain.team.TeamRepository
import dev.yona.domain.team.TeamRole
import dev.yona.domain.user.User
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.ApiTokenSupport
import dev.yona.support.TeamTestSupport
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.BeforeEach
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

/** 팀의 외부 REST를 사람마다 견준다(X-44 T7, `architecture/team-stage-7.md` 1절). */
@AutoConfigureMockMvc
@Transactional
class ExternalTeamApiTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var tokens: ApiTokenRepository
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var teams: TeamRepository
    @Autowired private lateinit var em: EntityManager

    private lateinit var organization: Organization
    private lateinit var admin: User
    private lateinit var maintainer: User
    private lateinit var member: User
    private lateinit var stranger: User
    private val mapper = JsonMapper.builder().build()
    private val granted = HashMap<Pair<Long, List<String>?>, String>()

    @BeforeEach
    fun prepare() { organization = given.organization(); admin = given.orgUser(organization, RoleType.ORG_ADMIN); maintainer = given.orgUser(organization); member = given.orgUser(organization); stranger = given.user() }

    /** 응답의 상태 코드와 본문이다. */
    private class Answer(val status: Int, val body: JsonNode?) { val result: JsonNode get() = body!!.get("result") }

    private fun call(user: User, method: String, path: String, json: String? = null, scopes: List<String>? = null): Answer {
        val token = granted.getOrPut(user.id!! to scopes) { "teamapi${user.id}x${granted.size}".also { ApiTokenSupport.grant(tokens, user, it, scopes) } }
        val response = mockMvc.perform(request(HttpMethod.valueOf(method), URI(null, null, "/-_-api/v1${path.substringBefore('?')}", path.substringAfter('?', "").ifEmpty { null }, null).toASCIIString().let(URI::create)).header("Authorization", "token $token").contentType(MediaType.APPLICATION_JSON).also { if (json != null) it.content(json) }).andReturn().response
        em.flush(); em.clear(); response.characterEncoding = "UTF-8"; return Answer(response.status, response.contentAsString.takeIf { it.isNotBlank() }?.let(mapper::readTree))
    }
    private val base get() = "/orgs/${organization.name}/teams"
    private fun statuses(method: String, path: String, json: String? = null) = listOf(admin, maintainer, member, stranger).map { call(it, method, path, json).status }
    private fun design() = given.team(organization, "디자인").also { given.put(it, maintainer, TeamRole.MAINTAINER); em.flush() }

    @Test
    fun `팀 목록과 팀 하나와 구성원과 프로젝트는 조직에 속한 사람만 읽는다`() {
        design()
        for (path in listOf(base, "$base/디자인", "$base/디자인/members", "$base/디자인/projects")) assertEquals(listOf(200, 200, 200, 403), statuses("GET", path), path)
        assertEquals(listOf(404, 404, 404, 403), statuses("GET", "$base/없는팀")); assertEquals(404, call(admin, "GET", "/orgs/no-such-org/teams").status)
        val row = call(maintainer, "GET", base).result.single()
        assertEquals(listOf("디자인", "${organization.name}/디자인", organization.name, "1", "0", "maintainer"), listOf("name", "path", "organization", "memberCount", "projectCount", "role").map { row.get(it).asString() })
        assertEquals(true, row.get("allProjectsPermission").isNull && row.get("notificationsEnabled").asBoolean()); assertEquals(false, call(member, "GET", "$base/디자인").result.has("role"), "팀에 없으면 역할이 없다")
        assertEquals(listOf("${maintainer.loginId} maintainer"), call(member, "GET", "$base/디자인/members").result.toList().map { "${it.get("loginId").asString()} ${it.get("role").asString()}" })
    }

    @Test
    fun `조직 구성원이 팀을 만들고 잘못된 이름과 겹치는 이름과 밖의 사람은 거절한다`() {
        given.project(organization, "taken"); em.flush()
        val made = call(member, "POST", base, """{"name":"web","description":"화면","notificationsEnabled":false}""")
        assertEquals(201, made.status); assertEquals(listOf("web", "화면", "false", "maintainer"), listOf("name", "description", "notificationsEnabled", "role").map { made.result.get(it).asString() })
        assertEquals(listOf(400, 400, 409, 409, 400, 403), listOf(member to """{"name":"두 낱말"}""", member to "{}", member to """{"name":"WEB"}""", member to """{"name":"taken"}""", member to """{"name":"long","description":"${"가".repeat(256)}"}""", stranger to """{"name":"out"}""").map { (user, json) -> call(user, "POST", base, json).status })
        assertEquals(1, teams.findByOrganizationId(organization.id!!).size)
    }

    @Test
    fun `보낸 항목만 바꾸고 조직의 모든 프로젝트는 조직 관리자만 바꾸며 삭제도 조직 관리자만 한다`() {
        val id = design().id!!; fun saved() = teams.findById(id).get()
        assertEquals(listOf(200, 200, 403, 403), statuses("PATCH", "$base/디자인", """{"description":"새 설명"}""")); assertEquals(listOf("디자인", "새 설명", true), saved().let { listOf(it.name, it.description, it.notificationsEnabled) })
        assertEquals(listOf(200, 403, 403, 403), statuses("PATCH", "$base/디자인", """{"allProjectsPermission":"read"}""")); assertEquals(READ, saved().allProjectsPermission)
        assertEquals("read", call(member, "GET", "$base/디자인").result.get("allProjectsPermission").asString())
        assertEquals(listOf(400, 400, 409, 400), listOf("""{}""", """{"allProjectsPermission":"owner"}""", """{"name":"ops"}""".also { given.team(organization, "ops"); em.flush() }, """{"notificationsEnabled":"yes"}""").map { call(admin, "PATCH", "$base/디자인", it).status })
        assertEquals(403, call(maintainer, "PATCH", "$base/디자인", """{"description":"섞음","allProjectsPermission":"admin"}""").status); assertEquals("새 설명" to READ, saved().let { it.description to it.allProjectsPermission }, "하나라도 할 수 없으면 아무것도 바꾸지 않는다")
        assertEquals(200, call(admin, "PATCH", "$base/디자인", """{"allProjectsPermission":null}""").status); assertEquals(null, saved().allProjectsPermission)
        assertEquals("ux", call(maintainer, "PATCH", "$base/디자인", """{"name":"ux","notificationsEnabled":false}""").result.get("name").asString()); assertEquals(false, saved().notificationsEnabled)
        assertEquals(listOf(403, 403, 403), listOf(maintainer, member, stranger).map { call(it, "DELETE", "$base/ux").status }); assertEquals(204, call(admin, "DELETE", "$base/ux").status); assertEquals(false, teams.existsById(id))
    }

    @Test
    fun `팀을 관리하는 사람이 구성원을 넣고 바꾸고 빼며 조직 구성원이 아니면 409로 알린다`() {
        val team = design(); fun put(user: User, target: String?, json: String? = null) = call(user, "PUT", "$base/디자인/members/$target", json)
        assertEquals(listOf(403, 403), listOf(member, stranger).map { put(it, member.loginId).status })
        assertEquals("member", put(maintainer, member.loginId).result.get("role").asString()); assertEquals("maintainer", put(maintainer, member.loginId, """{"role":"maintainer"}""").result.get("role").asString())
        assertEquals("maintainer", put(maintainer, member.loginId).result.get("role").asString(), "역할을 생략하면 그대로 둔다"); assertEquals(TeamRole.MAINTAINER, given.membersOf(team)[member.loginId])
        assertEquals(listOf(400, 404, 409), listOf(put(maintainer, member.loginId, """{"role":"owner"}"""), put(maintainer, "nobody-here"), put(maintainer, stranger.loginId)).map { it.status })
        assertEquals("not a member of the organization", put(maintainer, stranger.loginId).body!!.get("message").asString()); assertEquals("maintainer", put(maintainer, admin.loginId, """{"role":"maintainer"}""").result.get("role").asString())
        assertEquals(listOf(204, 404), List(2) { call(maintainer, "DELETE", "$base/디자인/members/${admin.loginId}").status })
        val plain = given.orgUser(organization).also { given.put(teams.findById(team.id!!).get(), it); em.flush() }
        assertEquals(listOf(403, 204), listOf(call(plain, "DELETE", "$base/디자인/members/${maintainer.loginId}").status, call(plain, "DELETE", "$base/디자인/members/${plain.loginId}").status), "본인은 스스로 나간다")
        assertEquals(setOf(maintainer.loginId, member.loginId), given.membersOf(team).keys.toSet<String?>())
    }

    @Test
    fun `프로젝트 권한은 그 프로젝트의 관리자가 정하고 읽을 수 없는 프로젝트는 없는 것과 같다`() {
        val team = design(); val secret = given.project(organization, "secret"); val open = given.project(organization, "open", ProjectScope.PUBLIC); val keeper = given.orgUser(organization).also { given.join(it, secret, RoleType.MANAGER) }; em.flush()
        fun put(user: User, project: String, json: String) = call(user, "PUT", "$base/디자인/projects/$project", json).status
        assertEquals(listOf(404, 200, 403, 404, 400, 400), listOf(put(maintainer, "secret", """{"permission":"write"}"""), put(keeper, "SECRET", """{"permission":"write"}"""), put(keeper, "open", """{"permission":"read"}"""), put(admin, "nothing", """{"permission":"read"}"""), put(keeper, "secret", """{"permission":"owner"}"""), put(keeper, "secret", "{}")))
        assertEquals(200, put(admin, "open", """{"permission":"admin"}""")); assertEquals(mapOf(secret.id!! to WRITE, open.id!! to ADMIN), given.projectsOf(team))
        fun listed(user: User) = call(user, "GET", "$base/디자인/projects").result.toList().map { "${it.get("owner").asString()}/${it.get("name").asString()} ${it.get("permission").asString()}" }
        assertEquals(listOf(listOf("${organization.name}/open admin", "${organization.name}/secret write"), listOf("${organization.name}/open admin")), listOf(admin, member).map { listed(it) }); assertEquals("1", call(member, "GET", "$base/디자인").result.get("projectCount").asString())
        assertEquals(listOf(404, 204, 404), listOf(call(member, "DELETE", "$base/디자인/projects/secret").status, call(keeper, "DELETE", "$base/디자인/projects/secret").status, call(keeper, "DELETE", "$base/디자인/projects/secret").status))
        assertEquals(mapOf(open.id!! to ADMIN), given.projectsOf(team))
    }

    @Test
    fun `프로젝트에 들어온 팀과 권한의 출처는 그 프로젝트의 관리자가 읽는다`() {
        val project = given.project(organization, "target"); val outside = given.manager(project); val direct = given.team(organization, "direct"); given.team(organization, "whole", all = WRITE); given.team(organization, "nothing"); given.grant(direct, project, READ); em.flush()
        fun rows(user: User) = call(user, "GET", "/owners/${organization.name}/projects/target/teams")
        assertEquals(listOf(200, 200, 403, 403), listOf(admin, outside, member, stranger).map { rows(it).status })
        assertEquals(listOf("direct read read null", "whole write null write"), rows(outside).result.toList().map { row -> listOf("name", "permission", "direct", "allProjects").joinToString(" ") { row.get(it).let { v -> if (v.isNull) "null" else v.asString() } } })
        val personal = given.project(owner = stranger.loginId).also { given.join(stranger, it, RoleType.MANAGER) }; em.flush(); assertEquals(0, call(stranger, "GET", "/owners/${stranger.loginId}/projects/${personal.name}/teams").result.size())
    }

    @Test
    fun `토큰의 범위가 모자라면 할 수 있는 사람도 거절한다`() {
        design(); val project = given.project(organization, "scoped"); em.flush()
        assertEquals(listOf(200, 403, 403), listOf(call(admin, "GET", base, scopes = listOf("read:org")).status, call(admin, "POST", base, """{"name":"no"}""", listOf("read:org")).status, call(admin, "GET", base, scopes = listOf("repo")).status))
        assertEquals(listOf(200, 403, 200), listOf(call(admin, "PATCH", "$base/디자인", """{"description":"x"}""", listOf("write:org")).status, call(admin, "DELETE", "$base/디자인", scopes = listOf("read:org")).status, call(admin, "GET", "/owners/${organization.name}/projects/${project.name}/teams", scopes = listOf("read:repo")).status))
    }

    @Test
    fun `토큰의 범위가 닿지 않는 비공개 프로젝트는 보이지 않고 권한도 바꾸지 못한다 (I-81)`() {
        val team = design(); val secret = given.project(organization, "secret"); val open = given.project(organization, "open", ProjectScope.PUBLIC); given.grant(team, secret, READ); given.grant(team, open, READ); em.flush()
        fun names(vararg scopes: String) = call(admin, "GET", "$base/디자인/projects", scopes = scopes.toList()).result.toList().map { it.get("name").asString() }.sorted()
        assertEquals(listOf(listOf("open"), listOf("open", "secret"), listOf("open", "secret")), listOf(names("read:org", "public_repo"), names("read:org", "repo"), names("read:org", "read:repo")))
        assertEquals(emptyList(), names("read:org"))
        // 수도 목록과 같다(I-276)
        fun counts(vararg scopes: String) = listOf(call(admin, "GET", "$base/디자인", scopes = scopes.toList()).result, call(admin, "GET", base, scopes = scopes.toList()).result.single()).map { it.get("projectCount").asInt() }
        assertEquals(listOf(listOf(0, 0), listOf(1, 1), listOf(2, 2)), listOf(counts("read:org"), counts("read:org", "public_repo"), counts("read:org", "repo")))
        fun changed(vararg scopes: String) = listOf("secret", "open").map { call(admin, "PUT", "$base/디자인/projects/$it", """{"permission":"write"}""", scopes.toList()).status } + call(admin, "PATCH", "$base/디자인", """{"allProjectsPermission":"read"}""", scopes.toList()).status
        assertEquals(listOf(403, 403, 403), changed("write:org")); assertEquals(mapOf(secret.id!! to READ, open.id!! to READ), given.projectsOf(team)); assertEquals(null, teams.findById(team.id!!).get().allProjectsPermission)
        assertEquals(listOf(403, 200, 403), changed("write:org", "public_repo")); assertEquals(listOf(200, 200, 200), changed("write:org", "repo"))
        fun removed(vararg scopes: String) = listOf("secret", "open").map { call(admin, "DELETE", "$base/디자인/projects/$it", scopes = scopes.toList()).status }
        assertEquals(listOf(403, 403), removed("write:org")); assertEquals(listOf(403, 204), removed("write:org", "public_repo")); assertEquals(listOf(204, 404), removed("write:org", "repo"))
        assertEquals(listOf(403, 404), listOf(listOf("write:org"), listOf("write:org", "repo")).map { call(admin, "PUT", "$base/디자인/projects/nowhere", """{"permission":"read"}""", it).status }, "범위가 모자라면 있는지도 알리지 않는다")
        assertEquals(200, call(admin, "PUT", "$base/디자인/members/${member.loginId}", scopes = listOf("write:org")).status, "구성원은 조직의 일이다")
    }

    @Test
    fun `사이트 관리자의 프로젝트 만들기는 팀이 쓰는 이름도 프로젝트가 쓰는 이름처럼 400과 status 409로 알린다 (I-129)`() {
        design(); given.project(organization, "taken"); val site = given.siteAdmin().also { given.belong(it, organization, RoleType.ORG_ADMIN) }; em.flush()
        val answers = listOf("디자인", "taken").map { call(site, "POST", "/owners/${organization.name}/projects", """{"projectName":"$it"}""") }
        assertEquals(listOf(400 to "409", 400 to "409"), answers.map { it.status to it.body?.get("status")?.asString() }); assertEquals(listOf("Conflict", "Conflict"), answers.map { it.body!!.get("reason").asString() })
        assertEquals("a team with the same name exists", answers[0].body!!.get("message").asString())
    }

    @Autowired private lateinit var notes: dev.yona.domain.notification.NotificationEventRepository

    @Test
    fun `자기 댓글을 고치며 새로 부른 사람만 알림을 받는다 (I-446)`() {
        val project = given.project(scope = dev.yona.domain.enumeration.ProjectScope.PUBLIC); val author = given.manager(project); val before = given.user(); val late = given.user(); val path = "/owners/${project.owner}/projects/${project.name}"
        fun received() = notes.findAll().filter { it.eventType == dev.yona.domain.enumeration.EventType.COMMENT_UPDATED }.map { note -> note.receivers.map { it.loginId }.toSet() }
        val issue = given.issue(project, author); val posting = dev.yona.domain.board.Posting(project = project, number = 1, title = "글", body = "본문", authorId = author.id, authorLoginId = author.loginId, createdDate = java.util.Date(), updatedDate = java.util.Date()).also { em.persist(it) }; em.flush()
        for ((target, key) in listOf("$path/issues/${issue.number}/comments" to "comment", "$path/posts/1/comments" to "body")) {
            val made = call(author, "POST", target, """{"$key":"@${before.loginId} 처음"}"""); assertEquals(201, made.status, "$target ${made.body}")
            val id = (call(author, "GET", target).result.last()).get("id").asLong(); val count = received().size
            assertEquals(200, call(author, "PATCH", "$target/$id", """{"body":"@${before.loginId} 부르지 않고 고침"}""").status); assertEquals(count, received().size, target)
            assertEquals(200, call(author, "PATCH", "$target/$id", """{"body":"@${before.loginId} @${late.loginId} 부름"}""").status)
            assertEquals(setOf(late.loginId), received().drop(count).single(), target)
        }
    }

    @Test
    fun `로그인 ID의 대소문자를 다르게 적어도 같은 사람이다 (I-557)`() {
        val project = given.project(organization, scope = dev.yona.domain.enumeration.ProjectScope.PUBLIC); val owner = given.manager(project); val at = "/owners/${project.owner}/projects/${project.name}"; val issue = given.issue(project, owner)
        val pr = given.pullRequest(project, owner); design(); val newcomer = given.user(); em.flush(); val other = { user: User -> user.loginId!!.uppercase() }
        assertEquals(true, listOf(member, newcomer).all { other(it) != it.loginId })
        val answers = linkedMapOf(
            "팀에 넣기" to call(admin, "PUT", "$base/디자인/members/${other(member)}", """{"role":"member"}"""), "팀에서 빼기" to call(admin, "DELETE", "$base/디자인/members/${other(member)}"),
            "프로젝트에 넣기" to call(owner, "POST", "$at/members", """{"loginId":"${other(newcomer)}"}"""), "프로젝트에서 빼기" to call(owner, "DELETE", "$at/members/${other(newcomer)}"),
            "조직에 넣기" to call(admin, "POST", "/orgs/${organization.name}/members", """{"loginId":"${other(newcomer)}"}"""), "조직에서 빼기" to call(admin, "DELETE", "/orgs/${organization.name}/members/${other(newcomer)}"),
            "이슈의 담당자" to call(owner, "PATCH", "$at/issues/${issue.number}", """{"assignees":["${other(member)}"]}"""), "이슈 목록" to call(owner, "GET", "$at/issues?assignee=${other(member)}&author=${other(owner)}"),
            "풀 리퀘스트의 담당자" to call(owner, "POST", "$at/pullrequests/${pr.number}/assignees", """{"assignees":["${other(member)}"]}"""), "풀 리퀘스트 목록" to call(owner, "GET", "$at/pullrequests?assignee=${other(member)}&author=${other(owner)}"),
            "리뷰 요청" to call(owner, "POST", "$at/pullrequests/${pr.number}/requestedreviewers", """{"reviewer":"${other(member)}"}"""), "리뷰 요청 취소" to call(owner, "DELETE", "$at/pullrequests/${pr.number}/requestedreviewers/${other(member)}")
        )
        assertEquals(emptyMap(), answers.filterValues { it.status !in 200..204 }.mapValues { "${it.value.status} ${it.value.body}" })
        assertEquals(listOf(1, 1), listOf("이슈 목록", "풀 리퀘스트 목록").map { answers.getValue(it).body!!.get("items").size() })
        assertEquals(member.loginId, answers.getValue("이슈의 담당자").result.get("assignees").get(0).get("loginId").asString())
    }

    @Test
    fun `읽기 팀으로만 코드를 보는 조직 관리자는 REST로 태그를 지우지 못한다 (I-564)`() {
        val project = given.project(organization, scope = dev.yona.domain.enumeration.ProjectScope.PROTECTED).also { it.isCodeAccessibleMemberOnly = true }; given.team(organization).also { given.put(it, admin); given.grant(it, project, dev.yona.domain.team.TeamPermission.READ) }; em.flush()
        assertEquals(listOf(403, 404), listOf(admin, given.manager(project)).map { call(it, "DELETE", "/owners/${project.owner}/projects/${project.name}/tags/none").status })
    }

    @Test
    fun `읽기 팀으로만 코드를 보는 조직 관리자는 REST로 기본 브랜치를 바꾸지 못한다 (I-570)`() {
        val project = given.project(organization, scope = dev.yona.domain.enumeration.ProjectScope.PROTECTED).also { it.isCodeAccessibleMemberOnly = true }; given.team(organization).also { given.put(it, admin); given.grant(it, project, dev.yona.domain.team.TeamPermission.READ) }; em.flush()
        assertEquals(listOf(403, 400), listOf(admin, given.manager(project)).map { call(it, "PATCH", "/owners/${project.owner}/projects/${project.name}", """{"defaultBranch":"none"}""").status })
        assertEquals(200, call(admin, "PATCH", "/owners/${project.owner}/projects/${project.name}", """{"description":"말"}""").status)
    }

    @Test
    fun `membersOnly는 팀을 볼 수 있는 사람에게 쓰기 팀의 리뷰도 준다 (I-588)`() {
        val project = given.project(organization, scope = dev.yona.domain.enumeration.ProjectScope.PUBLIC); val writer = given.teammate(organization, project, dev.yona.domain.team.TeamPermission.WRITE); val reader = given.teammate(organization, project, dev.yona.domain.team.TeamPermission.READ)
        val pr = given.pullRequest(project, writer); val manager = given.manager(project)
        for (by in listOf(writer, reader)) em.persist(dev.yona.domain.pullrequest.PullRequestReview(pullRequest = pr, authorId = by.id, authorLoginId = by.loginId, verdict = dev.yona.domain.enumeration.ReviewVerdict.COMMENTED, contents = "말", createdDate = java.util.Date()))
        em.flush()
        fun seen(user: User) = call(user, "GET", "/owners/${project.owner}/projects/${project.name}/activity/reviews?since=2020-01-01&membersOnly=true").body!!.get("items").toList().map { it.get("reviewer").asString() }
        assertEquals(listOf(listOf(writer.loginId!!), emptyList<String>()), listOf(manager, given.user()).map(::seen))
    }

    @Test
    fun `읽기 팀으로만 코드를 보는 사람은 REST로도 풀 리퀘스트를 만들지 못한다 (I-658)`() {
        val project = given.project(organization).also { it.isCodeAccessibleMemberOnly = true }; val write = dev.yona.domain.team.TeamPermission.WRITE
        val both = given.teammate(organization, all = write).also { person -> given.team(organization).also { given.put(it, person); given.grant(it, project, dev.yona.domain.team.TeamPermission.READ) } }; val writer = given.teammate(organization, project, write); em.flush()
        // 저장소가 없으므로 만들 수 있는 사람은 브랜치가 없다는 400을 받는다
        assertEquals(listOf(403, 400), listOf(both, writer).map { call(it, "POST", "/owners/${project.owner}/projects/${project.name}/pullrequests", """{"title":"t","fromBranch":"none","toBranch":"none"}""").status })
    }

    @Test
    fun `조직 밖의 프로젝트 관리자도 설정 화면처럼 REST로 팀의 권한을 주고 거두지만 다른 것은 보지 못한다 (I-671)`() {
        val project = given.project(organization); val other = given.project(organization); design(); val manager = given.manager(project); em.flush()
        fun at(name: String?) = "$base/디자인/projects/$name"
        assertEquals(listOf(200, 204, 403, 403, 403), listOf(
            call(manager, "PUT", at(project.name), """{"permission":"write"}"""), call(manager, "DELETE", at(project.name)), call(manager, "PUT", at(other.name), """{"permission":"write"}"""), call(manager, "GET", "$base/디자인"), call(given.user(), "PUT", at(project.name), """{"permission":"write"}""")
        ).map { it.status })
    }

    @Test
    fun `조직에서 나간 프로젝트의 옛 주소로 팀의 이름을 알아낼 수 없다 (I-679)`() {
        design(); val mover = given.user(); val moved = given.project(owner = mover.loginId).also { it.previousOwnerLoginId = organization.name; it.previousName = "foo"; given.join(mover, it, dev.yona.domain.enumeration.RoleType.MANAGER) }; em.flush()
        assertEquals(200, call(mover, "GET", "/owners/${organization.name}/projects/foo").status, moved.name)
        assertEquals(listOf(403, 403), listOf("디자인", "없는팀").map { call(mover, "PUT", "$base/$it/projects/foo", """{"permission":"read"}""").status })
    }
}
