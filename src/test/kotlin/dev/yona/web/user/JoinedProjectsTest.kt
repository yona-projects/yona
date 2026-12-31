package dev.yona.web.user

import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.issue.IssueListService
import dev.yona.domain.project.MyProjects
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectListService
import dev.yona.domain.project.ProjectListTab
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.migration.MigrationService
import dev.yona.domain.team.TeamPermission.ADMIN
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamPermission.WRITE
import dev.yona.domain.user.User
import dev.yona.domain.user.UserMenuService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.ApiTokenSupport
import dev.yona.support.TeamTestSupport
import org.jsoup.Jsoup
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/** "참여 중인 프로젝트"의 기준이 사이드바, 프로젝트 목록, 사용자 페이지, 외부 REST, 이슈 옮기기에서 같은지 검증한다(로드맵 I-01, `architecture/team-stage-4.md` 4절). */
@AutoConfigureMockMvc
@Transactional
class JoinedProjectsTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var menu: UserMenuService
    @Autowired private lateinit var lists: ProjectListService
    @Autowired private lateinit var issues: IssueListService
    @Autowired private lateinit var migration: MigrationService
    @Autowired private lateinit var tokens: ApiTokenRepository

    private lateinit var user: User
    private lateinit var own: Project
    private lateinit var ownInOtherCase: Project
    private lateinit var registered: Project
    private lateinit var asSiteManager: Project
    private lateinit var byReadTeam: Project
    private lateinit var byAllProjectsTeam: Project
    private lateinit var byBoth: Project
    private lateinit var unrelated: Project

    @BeforeEach
    fun prepare() {
        val direct = given.organization(); val whole = given.organization()
        user = given.user("joiner"); given.belong(user, direct); given.belong(user, whole)
        fun Project.ready() = also { menuSettings.save(ProjectMenuSetting(project = it, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true)) }
        own = given.project(owner = user.loginId, name = "own").ready().also { given.join(user, it, RoleType.MANAGER) }
        ownInOtherCase = given.project(owner = user.loginId!!.uppercase(), name = "ownupper").ready().also { given.join(user, it, RoleType.MANAGER) }
        registered = given.project(direct, "registered").ready().also { given.join(user, it) }
        asSiteManager = given.project(direct, "assitemanager").ready().also { given.join(user, it, RoleType.SITEMANAGER) }
        byReadTeam = given.project(direct, "byread").ready(); byBoth = given.project(direct, "byboth").ready().also { given.join(user, it) }
        for (permission in listOf(READ, WRITE)) given.team(direct).also { given.put(it, user); given.grant(it, byBoth, permission); if (permission == READ) given.grant(it, byReadTeam, READ) }
        byAllProjectsTeam = given.project(whole, "byall").ready(); given.put(given.team(whole, all = READ), user)
        unrelated = given.project(direct, "unrelated").ready()
    }

    private val joined get() = listOf(registered, byReadTeam, byBoth, byAllProjectsTeam).map { it.name!! }.sorted()
    private val owned get() = listOf(own, ownInOtherCase).map { it.name!! }
    private fun session() = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", TeamTestSupport.PASSWORD)) }
    private fun page() = Jsoup.parse(mockMvc.perform(get("/${user.loginId}").param("selected", "projects").session(session())).andReturn().response.contentAsString)
    private fun List<Project>.names() = map { it.name!! }.sorted()

    @Test
    fun `참여 중인 프로젝트는 다섯 곳에서 같고 팀으로 들어간 것을 한 번씩만 넣으며 사이트 관리자 역할과 내 소유는 넣지 않는다`() {
        assertEquals(joined, menu.justMember(user).names(), "사이드바")
        val mine = MyProjects(user, ProjectListTab.JOINED)
        assertEquals(joined, lists.page(null, emptySet(), 1, false, mine).content.map { it.project }.names(), "프로젝트 목록")
        assertEquals(joined.size.toLong(), lists.count(mine), "프로젝트 목록의 개수")
        val shown = page().select("#joinedProjects .project-name").map { it.text().substringAfterLast("/").trim() }.sorted()
        assertEquals(joined, shown, "사용자 페이지")
        val token = "joined${user.id}"; ApiTokenSupport.grant(tokens, user, token)
        val body = mockMvc.perform(get("/-_-api/v1/user/projects").header("Authorization", "token $token")).andReturn().response.contentAsString
        assertEquals((joined + owned).sorted(), Regex("\"owner\":\"[^\"]*\",\"name\":\"([^\"]+)\"").findAll(body).map { it.groupValues[1] }.toList().sorted(), "외부 REST")
        // 참여 중인 것에 내 소유와 즐겨찾기, 최근 방문을 더하는 곳이라, 사이트 관리자 역할로 옮길 수 있는 곳도 v1.6처럼 남긴다
        assertEquals((joined + owned + asSiteManager.name!!).sorted(), issues.movableProjects(user).names(), "이슈를 옮길 프로젝트")
    }

    @Test
    fun `소유자의 대소문자가 다른 내 프로젝트는 내가 만든 목록에 나온다`() {
        assertEquals(owned.sorted(), menu.createdByMe(user).names())
    }

    @Test
    fun `사용자 페이지의 탈퇴 단추는 등록된 프로젝트에만 있다`() {
        val leavable = page().select("#projects [data-leave-url]").map { it.attr("data-projectname") }.sorted()
        assertEquals(listOf(registered, byBoth).names(), leavable)
    }

    @Test
    fun `이관할 프로젝트에는 관리 팀으로 들어간 것과 사이트 관리자 역할로 들어간 것이 있고 쓰기 팀으로 들어간 것은 없다`() {
        val organization = given.organization(); val person = given.orgUser(organization); val byAdminTeam = given.project(organization, "byadmin"); val byWriteTeam = given.project(organization, "bywrite")
        given.team(organization).also { given.put(it, person); given.grant(it, byAdminTeam, ADMIN); given.grant(it, byWriteTeam, WRITE) }
        val siteManager = given.siteAdmin(); given.join(siteManager, unrelated, RoleType.SITEMANAGER)
        assertEquals(listOf(listOf("byadmin"), listOf("unrelated")), listOf(person, siteManager).map { who -> migration.sourceProjects(who).map { it["projectName"].toString() } })
    }

    @Test
    fun `팀으로 들어간 프로젝트는 그 조직의 팀을 볼 수 있는 사람에게만 사용자 페이지에 나온다 (I-273)`() {
        val organization = given.organization(); val open = dev.yona.domain.enumeration.ProjectScope.PUBLIC
        val person = given.orgUser(organization); val plain = given.project(organization, "openregistered", open).also { given.join(person, it) }; val byTeam = given.project(organization, "openbyteam", open)
        given.put(given.team(organization).also { given.grant(it, byTeam, WRITE) }, person)
        fun seen(viewer: User?): List<String> {
            val session = MockHttpSession(); if (viewer != null) mockMvc.perform(post("/users/login").session(session).param("loginIdOrEmail", viewer.loginId!!).param("password", TeamTestSupport.PASSWORD))
            return Jsoup.parse(mockMvc.perform(get("/${person.loginId}").param("selected", "projects").session(session)).andReturn().response.contentAsString).select("#joinedProjects .project-name").map { it.text().substringAfterLast("/").trim() }.sorted()
        }
        val both = listOf(plain, byTeam).names()
        assertEquals(listOf(both, both, both, listOf(plain).names(), listOf(plain).names()), listOf(person, given.orgUser(organization), given.manager(byTeam), given.user(), null).map { seen(it) })
    }
}
