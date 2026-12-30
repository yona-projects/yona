package dev.yona.domain.team

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.ExternalProject
import dev.yona.domain.project.ExternalProjectService
import dev.yona.domain.project.ImportResult
import dev.yona.domain.project.NameHolder
import dev.yona.domain.project.Organization
import dev.yona.domain.project.ProjectCreateService
import dev.yona.domain.project.ProjectForm
import dev.yona.domain.project.ProjectImportForm
import dev.yona.domain.project.ProjectImportService
import dev.yona.domain.project.ProjectNameTakenException
import dev.yona.domain.project.ProjectService
import dev.yona.domain.project.ProjectSettingForm
import dev.yona.domain.project.ProjectSettingService
import dev.yona.domain.pullrequest.ForkService
import dev.yona.domain.user.User
import dev.yona.repository.RepositoryService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.annotation.Transactional
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * 프로젝트의 이름을 정하는 모든 경로가 같은 조직의 팀 이름을 피하는지 검증한다(로드맵 I-05). 하나라도 빠지면 `@조직/이름`이 팀과 프로젝트를 함께 가리킨다.
 * 같은 이름이라도 다른 소유자이면 되는 것을 함께 보아, 모두 막아서 통과하는 일이 없게 한다.
 */
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-team-names"])
class TeamNameConflictTest : AbstractIntegrationTest() {

    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var creation: ProjectCreateService
    @Autowired private lateinit var external: ExternalProjectService
    @Autowired private lateinit var importing: ProjectImportService
    @Autowired private lateinit var settings: ProjectSettingService
    @Autowired private lateinit var forks: ForkService
    @Autowired private lateinit var projectService: ProjectService
    @Autowired private lateinit var repositories: RepositoryService

    private lateinit var organization: Organization
    private lateinit var admin: User

    @BeforeEach
    fun prepare() { organization = given.organization(); admin = given.orgUser(organization, RoleType.ORG_ADMIN); given.team(organization, "Design") }

    @AfterEach
    fun clean() { File("build/tmp/it-team-names").deleteRecursively() }

    private fun form(owner: String?, name: String) = ProjectForm(owner = owner, name = name, projectScope = "PRIVATE", vcs = "GIT", menus = emptySet())

    @Test
    fun `새 프로젝트 화면은 팀이 쓰는 이름을 팀이 있다고 알리고 막는다`() {
        assertEquals(listOf("project.name.duplicate.team"), creation.validate(form(organization.name, "design"), admin).fields()["name"])
        assertEquals(null, creation.validate(form(admin.loginId, "design"), admin).fields()["name"], "개인 프로젝트는 겹치지 않는다")
        given.project(organization, "api"); assertEquals(listOf("project.name.duplicate"), creation.validate(form(organization.name, "API"), admin).fields()["name"], "프로젝트가 쓰는 이름의 안내는 그대로이다")
        assertFailsWith<ProjectNameTakenException> { creation.create(form(organization.name, "DESIGN"), admin) }
    }

    @Test
    fun `이전 REST와 가져오기도 팀이 쓰는 이름을 막는다`() {
        fun spec(owner: String) = ExternalProject(owner, "design", "", "GIT", ProjectScope.PRIVATE, emptyList())
        assertFailsWith<ProjectNameTakenException> { external.create(spec(organization.name!!), admin) }
        assertEquals("design", external.create(spec(admin.loginId!!), admin).name)
        fun import(owner: String?, name: String) = assertIs<ImportResult.Rejected>(importing.import(ProjectImportForm(owner, name, "", "PRIVATE", "", null, null, emptySet()), admin)).errors.fields()["name"]
        assertEquals(listOf("project.name.duplicate.team"), import(organization.name, "design")); assertEquals(null, import(organization.name, "design2"))
    }

    @Test
    fun `이름 바꾸기도 팀이 쓰는 이름을 막는다`() {
        val project = given.project(organization, "api"); repositories.createRepository(project)
        val checked = settings.validate(project, ProjectSettingForm(name = "DESIGN"), null)
        assertEquals("project.name.duplicate.team" to listOf("project.name.duplicate.team"), checked.warning to checked.errors.fields()["name"])
        assertEquals(false, settings.validate(project, ProjectSettingForm(name = "API"), null).hasErrors())
        assertFailsWith<ProjectNameTakenException> { settings.update(project, ProjectSettingForm(name = "design"), null, admin.loginId) }
    }

    @Test
    fun `포크와 이전에 제안하는 이름은 팀이 쓰는 이름을 피한다`() {
        val original = given.project(name = "design")
        assertEquals("design-1" to "design", forks.suggestName(original, organization.name!!) to forks.suggestName(original, admin.loginId!!))
        given.team(organization, "design-1"); given.project(organization, "design-2")
        assertEquals("design-3", projectService.newProjectName(organization.name!!, "design"), "이전받을 때도 이 함수로 이름을 정한다")
        assertEquals(NameHolder.TEAM to null, forks.nameHolder(organization.name!!, "design") to forks.nameHolder(organization.name!!, "design-3"))
        assertFailsWith<ProjectNameTakenException> { forks.fork(original, organization.name!!, "design", ProjectScope.PRIVATE, admin) }
    }
}
