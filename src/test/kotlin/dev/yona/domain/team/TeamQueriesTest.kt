package dev.yona.domain.team

import dev.yona.access.AccessControl
import dev.yona.access.MembershipConditions
import dev.yona.access.MembershipReader
import dev.yona.access.ProjectResource
import dev.yona.access.ReadConditions
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.team.TeamPermission.ADMIN
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamPermission.WRITE
import dev.yona.domain.user.User
import dev.yona.security.SessionPermissions
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/**
 * 팀이 있을 때 여러 건을 고르는 질의가 한 사람을 묻는 판정과 같은지 검증한다(`architecture/team-stage-2.md` 3절). 팀이 없는 경우는 [dev.yona.access.MembershipQueriesTest]가 본다.
 * 질의와 판정이 함께 틀리면 견주는 것만으로는 드러나지 않으므로, 골라야 하는 것을 이름으로도 적는다.
 */
@Transactional
class TeamQueriesTest : AbstractIntegrationTest() {

    @Autowired private lateinit var permissions: SessionPermissions
    @Autowired private lateinit var accessControl: AccessControl
    @Autowired private lateinit var conditions: ReadConditions
    @Autowired private lateinit var reader: MembershipReader
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var people: Map<String, User>
    private lateinit var places: Map<String, Project>

    @BeforeEach
    fun prepare() {
        val organization = given.organization(); val elsewhere = given.organization()
        places = mapOf(
            "granted" to given.project(organization), "other" to given.project(organization), "closed" to given.project(organization, scope = ProjectScope.PUBLIC).also { it.isCodeAccessibleMemberOnly = true; projects.save(it) },
            "elsewhere" to given.project(elsewhere), "personal" to given.project()
        )
        val granted = places.getValue("granted"); val closed = places.getValue("closed")
        fun teammate(permission: TeamPermission) = given.teammate(organization, granted, permission).also { user -> given.team(organization).let { given.put(it, user); given.grant(it, closed, permission) } }
        people = mapOf(
            "all" to given.teammate(organization, all = WRITE), "allRead" to given.teammate(organization, all = READ), "read" to teammate(READ), "write" to teammate(WRITE), "admin" to teammate(ADMIN),
            "teamless" to given.orgUser(organization), "registered" to given.orgUser(organization).also { given.join(it, granted); given.join(it, closed) }
        )
        // 등록되어 있으면서 팀에도 있는 사람이다. 목록에 두 번 나오면 안 된다
        given.team(organization).let { given.put(it, people.getValue("registered")); given.grant(it, granted, ADMIN) }
        entityManager.flush()
    }

    private fun chosen(clause: String, parameters: Map<String, Any?>): Set<String> =
        entityManager.createQuery("select p.id from Project p where p.id in :ids and $clause", java.lang.Long::class.java).setParameter("ids", places.values.map { it.id })
            .also { q -> parameters.forEach { (name, value) -> q.setParameter(name, value) } }.resultList.map { id -> places.entries.first { it.value.id == id.toLong() }.key }.toSortedSet()

    private fun judged(judge: (User, Project) -> Boolean) = people.mapValues { (_, user) -> places.filterValues { judge(user, it) }.keys.toSortedSet() as Set<String> }

    private fun names(ids: Collection<Long?>) = ids.mapNotNull { id -> people.entries.firstOrNull { it.value.id == id }?.key }

    @Test
    fun `구성원 판정은 쓰기 이상의 팀을 넣는다`() {
        val expected = mapOf(
            "all" to setOf("closed", "granted", "other"), "allRead" to emptySet(), "read" to emptySet(), "write" to setOf("closed", "granted"), "admin" to setOf("closed", "granted"),
            "teamless" to emptySet(), "registered" to setOf("closed", "granted")
        )
        assertEquals(expected, judged { user, project -> permissions.projectMember(user.id, project.id) })
    }

    @Test
    fun `프로젝트를 고르는 읽기 조건은 읽기 이상의 팀을 넣고 판정과 같다`() {
        val expected = mapOf(
            "all" to setOf("closed", "granted", "other"), "allRead" to setOf("closed", "granted", "other"), "read" to setOf("closed", "granted"), "write" to setOf("closed", "granted"),
            "admin" to setOf("closed", "granted"), "teamless" to emptySet(), "registered" to setOf("closed", "granted")
        )
        assertEquals(expected, people.mapValues { (_, user) -> chosen(MembershipConditions.reader("p", "me"), mapOf("me" to user.id)) })
        assertEquals(expected, judged { user, project -> permissions.projectReader(user.id, project.id) })
    }

    @Test
    fun `코드를 보는 조건은 직접 추가한 팀이면 단계와 상관없이 넣고 판정과 같다`() {
        val expected = mapOf(
            "all" to emptySet(), "allRead" to emptySet(), "read" to setOf("closed", "granted"), "write" to setOf("closed", "granted"), "admin" to setOf("closed", "granted"),
            "teamless" to emptySet(), "registered" to setOf("closed", "granted")
        )
        assertEquals(expected, people.mapValues { (_, user) -> chosen(MembershipConditions.codeMember("p", "me"), mapOf("me" to user.id)) })
        assertEquals(expected, judged { user, project -> permissions.codeMember(user.id, project.id) })
        assertEquals(setOf("read", "write", "admin", "registered"), names(reader.codeMemberIds(places.getValue("closed").id!!)).toSet())
    }

    @Test
    fun `단계가 비어 있는 팀의 프로젝트 행은 코드를 보는 조건에서도 직접 추가한 것이 아니다 (I-315)`() {
        val closed = places.getValue("closed"); val person = given.teammate(closed.organization!!, all = WRITE)
        given.team(closed.organization!!).let { given.put(it, person); entityManager.persist(TeamProject(team = it, project = closed, permission = null, createdDate = java.util.Date())) }; entityManager.flush()
        assertEquals(false, permissions.codeMember(person.id, closed.id)); assertEquals(emptySet(), chosen(MembershipConditions.codeMember("p", "user"), mapOf("user" to person.id)))
    }

    @Autowired private lateinit var directory: TeamDirectory

    @Test
    fun `단계가 비어 있는 행은 팀과 프로젝트의 화면에서도 추가하지 않은 것이다 (I-367)`() {
        val other = places.getValue("other"); val organization = other.organization!!; val admin = given.orgUser(organization, dev.yona.domain.enumeration.RoleType.ORG_ADMIN); val team = given.team(organization)
        entityManager.persist(TeamProject(team = team, project = other, permission = null, createdDate = java.util.Date())); entityManager.flush()
        assertEquals(false, directory.teamsOf(other).any { it.team.id == team.id }); assertEquals(true, directory.addableTeams(other).any { it.id == team.id })
        assertEquals(emptyList(), directory.projects(team, admin)); assertEquals(true, directory.grantableProjects(team, admin).any { it.id == other.id }); assertEquals(0, directory.list(organization, admin).single { it.team.id == team.id }.projectCount)
    }

    @Test
    fun `사용자를 고르는 조건과 번호는 등록된 사람이 앞이고 한 사람은 한 번이다`() {
        val granted = places.getValue("granted").id!!
        val byQuery = entityManager.createQuery("select u.id from User u where u.id in :ids and ${MembershipConditions.readableBy("u", "project")}", java.lang.Long::class.java)
            .setParameter("ids", people.values.map { it.id }).setParameter("project", granted).resultList.map { it.toLong() }
        assertEquals(setOf("all", "allRead", "read", "write", "admin", "registered"), names(byQuery).toSet())
        assertEquals(listOf("registered", "all", "allRead", "read", "write", "admin"), names(reader.projectReaderIds(granted, withSiteManagers = false)))
        assertEquals(listOf("registered", "all", "allRead", "read", "write", "admin"), names(reader.projectReaderIds(granted, withSiteManagers = true)))
        assertEquals(listOf("registered", "all", "allRead", "read", "write", "admin"), names(reader.projectReaders(granted).map { it.id }))
        assertEquals(emptyList(), names(reader.projectReaderIds(places.getValue("personal").id!!, withSiteManagers = true)))
    }

    @Test
    fun `목록의 읽기 조건과 풀 리퀘스트 조건은 하나씩 연 것과 같다`() {
        val projectsRead = mapOf(
            "all" to setOf("closed", "granted", "other"), "allRead" to setOf("closed", "granted", "other"), "read" to setOf("closed", "granted"), "write" to setOf("closed", "granted"), "admin" to setOf("closed", "granted"),
            "teamless" to setOf("closed"), "registered" to setOf("closed", "granted")
        )
        assertEquals(projectsRead, people.mapValues { (_, user) -> conditions.project(user, "p").let { chosen(it.clause, it.parameters) } })
        assertEquals(projectsRead, judged { user, project -> accessControl.isAllowed(user, project.asResource(), Operation.READ) })
        // 닫힌 프로젝트의 풀 리퀘스트는 직접 추가한 팀만 본다
        val pullRequests = projectsRead.mapValues { (name, seen) -> if (name in setOf("all", "allRead", "teamless")) seen - "closed" else seen }
        assertEquals(pullRequests, people.mapValues { (_, user) -> conditions.pullRequestProject(user, "p").let { chosen(it.clause, it.parameters) } })
        assertEquals(pullRequests, judged { user, project -> accessControl.isAllowed(user, ProjectResource("0", ResourceType.PULL_REQUEST, project), Operation.READ) })
        assertEquals(setOf("read", "write", "admin", "registered"), accessControl.readersAmong(people.values, ProjectResource("0", ResourceType.PULL_REQUEST, places.getValue("closed"))).map { it.id }.let(::names).toSet())
    }
}
