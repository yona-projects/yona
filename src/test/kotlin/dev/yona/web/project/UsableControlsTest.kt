package dev.yona.web.project

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.issue.Issue
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamPermission.WRITE
import dev.yona.domain.user.User
import dev.yona.repository.RepositoryService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamScreenClient
import dev.yona.support.TeamTestSupport
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.transaction.annotation.Transactional
import java.io.File
import kotlin.test.assertEquals

/** 할 수 없는 일의 단추와 주소는 숨기고 할 수 있는 사람에게는 방법을 알리는지 검증한다(`decisions.md` D-170). */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-usable-controls"])
class UsableControlsTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var repositories: RepositoryService

    private lateinit var screen: TeamScreenClient
    private lateinit var project: Project
    private lateinit var issue: Issue
    private lateinit var manager: User
    private lateinit var member: User
    private lateinit var writer: User
    private lateinit var reader: User

    @BeforeEach
    fun prepare() {
        screen = TeamScreenClient(mockMvc); val organization = given.organization(); project = given.project(organization)
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true)); repositories.createRepository(project)
        manager = given.manager(project); member = given.user().also { given.join(it, project) }; writer = given.teammate(organization, project, WRITE); reader = given.teammate(organization, project, READ)
        issue = given.issue(project)
    }

    @AfterEach
    fun clean() { File("build/tmp/it-usable-controls").deleteRecursively() }

    private val base get() = "/${project.owner}/${project.name}"
    private fun has(users: List<User>, path: String, selector: String) = users.map { screen.page(it, base + path).select(selector).isNotEmpty() }

    @Test
    fun `빈 저장소에 처음 올리는 방법은 코드를 올릴 수 있는 사람 모두에게 보인다`() {
        for (vcs in listOf("GIT", "Mercurial", "Subversion")) {
            project.vcs = vcs; projects.save(project); repositories.createRepository(project)
            assertEquals(listOf(true, true, true, false), has(listOf(manager, member, writer, reader), "/code", ".nohead-wrap .clone-url"), vcs)
        }
    }

    @Test
    fun `복제 주소는 코드를 볼 수 있는 사람에게만 보인다`() {
        val orgPerson = given.orgUser(project.organization!!, RoleType.ORG_ADMIN)
        project.projectScope = ProjectScope.PUBLIC; projects.save(project); val people = listOf(member, reader, orgPerson, given.user())
        assertEquals(listOf(true, true, true, true), has(people, "", "#cloneURL"))
        project.isCodeAccessibleMemberOnly = true; projects.save(project)
        assertEquals(listOf(true, true, false, false), has(people, "", "#cloneURL")); assertEquals(listOf(true, true, false, false), has(people, "", "#cloneURLBtn"))
    }

    @Test
    fun `포크 단추는 코드를 볼 수 있는 사람에게만, 새 풀 리퀘스트 단추는 만들 수 있는 사람에게만 있다 (I-313)`() {
        val orgPerson = given.orgUser(project.organization!!, RoleType.ORG_ADMIN); val fork = "a[href$=/newFork]"; val create = ".shell-main a[href$=/newPullRequestForm]"
        for (path in listOf("?tabId=dashboard", "/pullRequests")) assertEquals(listOf(true, true, true, false), has(listOf(manager, member, writer, reader), path, create), path)
        project.projectScope = ProjectScope.PUBLIC; project.isCodeAccessibleMemberOnly = true; projects.save(project)
        assertEquals(listOf(true, true, false, false), has(listOf(member, reader, orgPerson, given.user()), "", fork))
    }

    @Test
    fun `새 마일스톤 단추와 단축키는 마일스톤을 만들 수 있는 사람에게만 있다`() {
        val people = listOf(manager, member, writer, reader); val own = given.issue(project, author = reader)
        for (path in listOf("/issueform", "/issue/${issue.number}", "?tabId=dashboard")) assertEquals(listOf(true, true, true, false), has(people, path, ".shell-main a[href$=/newMilestoneForm]"), path)
        assertEquals(listOf(true, false), has(listOf(manager, reader), "/issue/${own.number}/editform", "a[href$=/newMilestoneForm]"))
        assertEquals(listOf(true, false), listOf(member, reader).map { "/newMilestoneForm" in screen.open(it, "$base/milestones").contentAsString })
    }
}
