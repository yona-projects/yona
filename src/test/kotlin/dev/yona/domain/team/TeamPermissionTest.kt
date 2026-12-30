package dev.yona.domain.team

import dev.yona.access.AccessControl
import dev.yona.access.ProjectResource
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Project
import dev.yona.domain.team.TeamPermission.ADMIN
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamPermission.WRITE
import dev.yona.domain.user.User
import dev.yona.security.SessionPermissions
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** 팀의 쓰기와 관리 권한이 프로젝트 구성원, 관리자와 같은 일을 하는지 검증한다(`architecture/team-stage-2.md` 3절). */
@Transactional
class TeamPermissionTest : AbstractIntegrationTest() {

    @Autowired private lateinit var permissions: SessionPermissions
    @Autowired private lateinit var accessControl: AccessControl
    @Autowired private lateinit var given: TeamTestSupport

    @Test
    fun `팀의 단계마다 구성원과 관리자인지, 등록되었는지, 코드를 보는지가 다르다`() {
        val organization = given.organization(); val project = given.project(organization)
        fun judge(user: User) = listOf(
            permissions.projectMember(user.id, project.id), permissions.projectManager(user.id, project.id), permissions.projectManagerNow(user.id, project.id),
            permissions.registeredInProject(user.id, project.id), permissions.codeMember(user.id, project.id)
        )
        val registered = given.orgUser(organization).also { given.join(it, project) }
        val judged = linkedMapOf(
            "구성원" to registered, "관리자" to given.manager(project), "팀 없음" to given.orgUser(organization),
            "읽기" to given.teammate(organization, project, READ), "쓰기" to given.teammate(organization, project, WRITE), "관리" to given.teammate(organization, project, ADMIN),
            "모두 쓰기" to given.teammate(organization, all = WRITE), "모두 관리" to given.teammate(organization, all = ADMIN)
        ).mapValues { judge(it.value) }
        assertEquals(
            mapOf(
                "구성원" to listOf(true, false, false, true, true), "관리자" to listOf(true, true, true, true, true), "팀 없음" to listOf(false, false, false, false, false),
                "읽기" to listOf(false, false, false, false, true), "쓰기" to listOf(true, false, false, false, true), "관리" to listOf(true, true, true, false, true),
                "모두 쓰기" to listOf(true, false, false, false, false), "모두 관리" to listOf(true, true, true, false, false)
            ),
            judged
        )
    }

    /** 프로젝트와 그 안의 리소스에 할 수 있는 일을 모두 모은다. 탈퇴는 등록한 사람의 일이라 뺀다. */
    private fun abilities(user: User, project: Project): Set<String> {
        val types = listOf(ResourceType.ISSUE_POST, ResourceType.ISSUE_COMMENT, ResourceType.BOARD_POST, ResourceType.MILESTONE, ResourceType.CODE, ResourceType.PULL_REQUEST, ResourceType.COMMENT_THREAD, ResourceType.WIKI_PAGE, ResourceType.PROJECT_LABELS)
        val inside = Operation.entries.flatMap { operation -> types.filter { accessControl.isAllowed(user, ProjectResource("0", it, project), operation) }.map { "$operation $it" } }
        val outside = (Operation.entries - Operation.LEAVE).filter { accessControl.isAllowed(user, project.asResource(), it) }.map { "$it PROJECT" }
        val made = ResourceType.entries.filter { accessControl.isProjectResourceCreatable(user, project, it) }.map { "CREATE $it" }
        val privileged = listOfNotNull("BYPASS".takeIf { accessControl.canBypass(user, project) }, "TEMPLATE".takeIf { accessControl.canChangeIssueTemplate(user, project) })
        return (inside + outside + made + privileged).toSet()
    }

    @Test
    fun `쓰기는 구성원이 하는 일과 같고 관리는 관리자가 하는 일과 같다`() {
        for (scope in ProjectScope.entries) {
            val organization = given.organization(); val project = given.project(organization, scope = scope)
            // 견주는 사람도 조직 구성원이어야 조직 규칙으로 얻는 것이 같다
            val member = abilities(given.orgUser(organization).also { given.join(it, project) }, project)
            val manager = abilities(given.orgUser(organization).also { given.join(it, project, RoleType.MANAGER) }, project)
            assertNotEquals(member, manager)
            assertEquals(listOf(member, member), listOf(given.teammate(organization, project, WRITE), given.teammate(organization, all = WRITE)).map { abilities(it, project) }, "$scope 쓰기")
            assertEquals(listOf(manager, manager), listOf(given.teammate(organization, project, ADMIN), given.teammate(organization, all = ADMIN)).map { abilities(it, project) }, "$scope 관리")
        }
    }

    @Test
    fun `팀에서 빠지거나 팀의 권한을 거두면 바로 막힌다`() {
        val organization = given.organization(); val project = given.project(organization); val user = given.orgUser(organization); val admin = given.orgUser(organization, RoleType.ORG_ADMIN)
        val team = given.team(organization); given.put(team, user)
        fun reads() = accessControl.isAllowed(user, project.asResource(), Operation.READ)
        val seen = mutableListOf(reads())
        service.setProjectPermission(team, project, WRITE, admin); seen += reads()
        service.setProjectPermission(team, project, null, admin); seen += reads()
        service.setAllProjectsPermission(team, WRITE, admin); seen += reads()
        service.removeMember(team, user.id!!, admin); seen += reads()
        assertEquals(listOf(false, true, false, true, false), seen)
    }

    @Autowired private lateinit var service: TeamService
}
