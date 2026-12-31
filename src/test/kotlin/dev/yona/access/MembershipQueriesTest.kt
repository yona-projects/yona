package dev.yona.access

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.OrganizationUser
import dev.yona.domain.project.OrganizationUserRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.SessionPermissions
import dev.yona.support.AbstractIntegrationTest
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/**
 * 질의에 넣는 [MembershipConditions]와 번호를 읽는 [MembershipReader]가 한 사람을 묻는 [SessionPermissions]와 같은 답을 내는지 검증한다. 둘이 어긋나면 목록에는 나오는데 열면 403이거나
 * 그 반대가 된다.
 */
@Transactional
class MembershipQueriesTest : AbstractIntegrationTest() {

    @Autowired private lateinit var permissions: SessionPermissions
    @Autowired private lateinit var reader: MembershipReader
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var organizationUsers: OrganizationUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var people: Map<String, User>
    private lateinit var places: List<Project>
    private lateinit var groups: List<Organization>

    /** 조직 둘과 프로젝트 넷(조직마다 하나, 조직이 없는 것 둘)에 역할이 다른 사용자를 등록한다. 번호 순서와 등록한 순서가 다르다. */
    @BeforeEach
    fun prepare() {
        people = listOf("late", "manager", "member", "site", "orgadmin", "orgmember", "stranger").associateWith {
            users.save(User(loginId = "mq-$it", name = it, email = "mq-$it@example.com", state = UserState.ACTIVE))
        }
        groups = listOf("mq-a", "mq-b").map { organizations.save(Organization(name = it)) }
        places = listOf(groups[0], groups[1], null, null).mapIndexed { i, group -> projects.save(Project(owner = group?.name ?: "mq-owner", name = "p$i", vcs = "GIT", projectScope = ProjectScope.PRIVATE, organization = group)) }
        fun role(type: RoleType) = roles.findById(type.id).get()
        fun join(name: String, project: Int, type: RoleType) = projectUsers.save(ProjectUser(user = people[name], project = places[project], role = role(type)))
        fun belong(name: String, group: Int, type: RoleType) = organizationUsers.save(OrganizationUser(user = people[name], organization = groups[group], role = role(type)))
        join("site", 0, RoleType.SITEMANAGER); join("manager", 0, RoleType.MANAGER); join("member", 0, RoleType.MEMBER); join("late", 0, RoleType.MEMBER)
        join("member", 2, RoleType.MEMBER); join("member", 1, RoleType.SITEMANAGER)
        belong("orgmember", 0, RoleType.ORG_MEMBER); belong("orgadmin", 0, RoleType.ORG_ADMIN); belong("orgadmin", 1, RoleType.ORG_MEMBER)
        entityManager.flush()
    }

    private val placeIds get() = places.map { it.id!! }
    private val peopleIds get() = people.values.map { it.id!! }

    private fun projectsWhere(clause: String, vararg parameters: Pair<String, Any?>): Set<Long> =
        entityManager.createQuery("select p.id from Project p where p.id in :ids and $clause", java.lang.Long::class.java).setParameter("ids", placeIds)
            .also { q -> parameters.forEach { (name, value) -> q.setParameter(name, value) } }.resultList.map { it.toLong() }.toSet()

    private fun usersWhere(clause: String, vararg parameters: Pair<String, Any?>): Set<Long> =
        entityManager.createQuery("select u.id from User u where u.id in :ids and $clause", java.lang.Long::class.java).setParameter("ids", peopleIds)
            .also { q -> parameters.forEach { (name, value) -> q.setParameter(name, value) } }.resultList.map { it.toLong() }.toSet()

    /** [expected]와 [actual]이 사용자마다 같고, 고른 것이 하나도 없거나 전부인 헛된 비교가 아닌지 본다. */
    private fun assertSameChoice(expected: Map<String, Set<Long>>, actual: Map<String, Set<Long>>, all: Int) {
        assertEquals(expected, actual)
        assertEquals(true, expected.values.sumOf { it.size } in 1 until expected.size * all, "고른 것이 없거나 전부이면 견준 것이 아니다")
    }

    @Test
    fun `프로젝트를 고르는 조건은 한 사람을 묻는 판정과 같다`() {
        assertSameChoice(
            people.mapValues { (_, user) -> places.filter { permissions.projectReader(user.id, it.id) }.map { it.id!! }.toSet() },
            people.mapValues { (_, user) -> projectsWhere(MembershipConditions.reader("p", "me"), "me" to user.id) }, places.size
        )
        assertSameChoice(
            people.mapValues { (_, user) -> places.filter { permissions.belongsToOrganization(user.id, it.organization?.id) }.map { it.id!! }.toSet() },
            people.mapValues { (_, user) -> projectsWhere(MembershipConditions.inOrganization("p", "me"), "me" to user.id) }, places.size
        )
        assertSameChoice(
            people.mapValues { (_, user) -> places.filter { permissions.organizationRole(user.id, it.organization?.id, RoleType.ORG_ADMIN) }.map { it.id!! }.toSet() },
            people.mapValues { (_, user) -> projectsWhere(MembershipConditions.inAdministeredOrganization("p", "me", "admin"), "me" to user.id, "admin" to RoleType.ORG_ADMIN.id) }, places.size
        )
    }

    @Test
    fun `참여 중인 조건은 사이트 관리자 역할로 들어간 것을 빼고 JPQL과 Criteria가 같다`() {
        val expected = mapOf("late" to setOf(0), "manager" to setOf(0), "member" to setOf(0, 2), "site" to emptySet(), "orgadmin" to emptySet(), "orgmember" to emptySet(), "stranger" to emptySet()).mapValues { (_, places) -> places.map { this.places[it].id!! }.toSet() }
        assertEquals(expected, people.mapValues { (_, user) -> projectsWhere(MembershipConditions.joined("p", "me", "site"), "me" to user.id, "site" to RoleType.SITEMANAGER.id) })
        assertEquals(expected, people.mapValues { (_, user) ->
            val cb = entityManager.criteriaBuilder; val query = cb.createQuery(Project::class.java); val root = query.from(Project::class.java)
            entityManager.createQuery(query.select(root).where(root.get<Long>("id").`in`(placeIds), MembershipConditions.joined(root, query, cb, user.id!!))).resultList.map { it.id!! }.toSet()
        })
    }

    @Test
    fun `사용자를 고르는 조건은 한 사람을 묻는 판정과 같다`() {
        assertSameChoice(
            places.associate { place -> place.name!! to people.values.filter { permissions.projectMember(it.id, place.id) }.map { it.id!! }.toSet() },
            places.associate { place -> place.name!! to usersWhere(MembershipConditions.readableBy("u", "project"), "project" to place.id) }, people.size
        )
        assertSameChoice(
            groups.associate { group -> group.name!! to people.values.filter { permissions.belongsToOrganization(it.id, group.id) }.map { it.id!! }.toSet() },
            groups.associate { group -> group.name!! to usersWhere(MembershipConditions.belongsTo("u", "organization"), "organization" to group.id) }, people.size
        )
    }

    @Test
    fun `구성원의 번호는 등록한 순서이고 사이트 관리자와 일반 구성원을 골라 뺄 수 있다`() {
        fun names(ids: List<Long>) = ids.map { id -> people.entries.first { it.value.id == id }.key }
        assertEquals(listOf("site", "manager", "member", "late"), names(reader.projectReaderIds(placeIds[0], withSiteManagers = true)))
        assertEquals(listOf("manager", "member", "late"), names(reader.projectReaderIds(placeIds[0], withSiteManagers = false)))
        assertEquals(listOf("orgmember", "orgadmin"), names(reader.organizationMemberIds(groups[0].id!!)))
        assertEquals(listOf("orgadmin"), names(reader.organizationMemberIds(groups[0].id!!, adminsOnly = true)))
        assertEquals(emptyList(), names(reader.projectReaderIds(placeIds[3], withSiteManagers = true)))
    }

    @Test
    fun `구성원을 사용자로 읽어도 번호로 읽은 것과 순서가 같다`() {
        assertEquals(listOf("site", "manager", "member", "late"), reader.projectReaders(placeIds[0]).map { it.name })
        assertEquals(listOf("orgmember", "orgadmin"), reader.organizationMembers(groups[0].id!!).map { it.name })
        assertEquals(emptyList(), reader.projectReaders(placeIds[3]).map { it.name })
    }

    @Test
    fun `사용자가 속한 조직은 등록한 순서이고 프로젝트는 번호 순서이다`() {
        val member = people.getValue("member").id!!
        assertEquals(listOf(0, 2).map { places[it].id }, reader.projectsOf(member).map { it.id }, "사이트 관리자 역할로 들어간 1번은 참여한 것이 아니다")
        assertEquals(listOf(0, 1, 2).map { places[it].id }, reader.reachableProjects(member).map { it.id })
        assertEquals(groups.map { it.id!! }, reader.organizationIdsOf(people.getValue("orgadmin").id!!))
        assertEquals(emptyList<Any?>(), reader.projectsOf(people.getValue("stranger").id!!) + reader.organizationIdsOf(people.getValue("stranger").id!!))
    }
}
