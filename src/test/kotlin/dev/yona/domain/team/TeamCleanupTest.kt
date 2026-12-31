package dev.yona.domain.team

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationManagementService
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectDeletionService
import dev.yona.domain.project.ProjectTransferRepository
import dev.yona.domain.project.ProjectTransferService
import dev.yona.domain.pullrequest.ForkService
import dev.yona.domain.site.SiteUserService
import dev.yona.domain.user.User
import dev.yona.repository.RepositoryService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.annotation.Transactional
import java.io.File
import kotlin.test.assertEquals

/**
 * 조직, 프로젝트, 사용자가 바뀔 때 팀의 기록을 함께 정리하는지 검증한다(X-44 T1, `team-stage-1.md` 5절). 관계없는 팀과 사람이 그대로 남는 것까지 보아, 모두 지워서 통과하는 일이 없게 한다.
 */
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-team-cleanup"])
class TeamCleanupTest : AbstractIntegrationTest() {

    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var management: OrganizationManagementService
    @Autowired private lateinit var deletion: ProjectDeletionService
    @Autowired private lateinit var transfers: ProjectTransferService
    @Autowired private lateinit var transferRows: ProjectTransferRepository
    @Autowired private lateinit var forks: ForkService
    @Autowired private lateinit var siteUsers: SiteUserService
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var teams: TeamRepository
    @Autowired private lateinit var service: TeamService
    @Autowired private lateinit var cleanup: TeamCleanup
    @Autowired private lateinit var em: EntityManager

    private lateinit var organization: Organization; private lateinit var other: Organization
    private lateinit var admin: User; private lateinit var member: User; private lateinit var stays: User
    private lateinit var first: Team; private lateinit var second: Team; private lateinit var elsewhere: Team

    /** 조직 둘에 모두 속한 [member]와 남을 [stays], 한 조직의 팀 둘과 다른 조직의 팀 하나이다. */
    @BeforeEach
    fun prepare() {
        organization = given.organization(); other = given.organization()
        admin = given.orgUser(organization, RoleType.ORG_ADMIN); member = given.orgUser(organization); stays = given.orgUser(organization); given.belong(member, other)
        first = given.team(organization); second = given.team(organization); elsewhere = given.team(other)
        for (team in listOf(first, second, elsewhere)) given.put(team, member)
        given.put(first, stays, TeamRole.MAINTAINER); em.flush()
    }

    @AfterEach
    fun clean() { File("build/tmp/it-team-cleanup").deleteRecursively() }

    private fun members() = listOf(first, second, elsewhere).map { given.membersOf(it).keys }
    private val untouched get() = listOf(setOf(member.loginId!!, stays.loginId!!), setOf(member.loginId!!), setOf(member.loginId!!))
    private val leftOrganization get() = listOf(setOf(stays.loginId!!), emptySet(), setOf(member.loginId!!))

    @Test
    fun `조직에서 내보낸 사람은 그 조직의 모든 팀에서 빠지고 다른 조직의 팀에는 남는다`() {
        assertEquals(untouched, members())
        assertEquals(null, management.removeMember(organization, admin, member.id!!)); em.flush()
        assertEquals(leftOrganization, members())
    }

    @Test
    fun `조직에서 스스로 나간 사람도 그 조직의 모든 팀에서 빠진다`() {
        assertEquals(null, management.leave(organization, member)); em.flush()
        assertEquals(leftOrganization, members())
    }

    @Test
    fun `사용자를 지우면 모든 조직의 팀에서 빠지고 다른 사람은 남는다`() {
        siteUsers.deleteUser(member); em.flush()
        assertEquals(listOf(setOf(stays.loginId!!), emptySet(), emptySet()), members())
    }

    @Test
    fun `조직을 지우면 그 조직의 팀만 없어진다`() {
        management.delete(organization)
        assertEquals(listOf(elsewhere.id), teams.findAll().map { it.id }.filter { it in listOf(first.id, second.id, elsewhere.id) })
        assertEquals(setOf(member.loginId!!), given.membersOf(elsewhere).keys)
    }

    @Test
    fun `프로젝트를 지우면 그 프로젝트의 권한만 없어지고 팀은 남는다`() {
        val gone = given.project(organization); val kept = given.project(organization)
        given.grant(first, gone, TeamPermission.WRITE); given.grant(first, kept, TeamPermission.READ); given.grant(second, gone, TeamPermission.ADMIN); em.flush()
        deletion.delete(gone)
        assertEquals(listOf(mapOf(kept.id!! to TeamPermission.READ), emptyMap()), listOf(first, second).map { given.projectsOf(it) })
        assertEquals(true, teams.existsById(first.id!!) && teams.existsById(second.id!!))
    }

    /** 저장소까지 만든 프로젝트에 [first]는 쓰기, [second]는 읽기 권한을 준다. */
    private fun shared(): Project = given.project(organization).also { repositories.createRepository(it); given.grant(first, it, TeamPermission.WRITE); given.grant(second, it, TeamPermission.READ); em.flush() }

    @Test
    fun `프로젝트를 다른 소유자로 이전하면 이전 조직 팀의 권한이 없어지고 다른 프로젝트의 권한은 남는다`() {
        val moved = shared(); val kept = given.project(organization).also { given.grant(first, it, TeamPermission.READ) }
        for (receiver in listOf(given.user().loginId!!)) {
            transfers.request(moved, given.manager(moved), receiver); em.flush()
            val row = transferRows.findByProjectId(moved.id!!).single()
            assertEquals(moved, (transfers.accept(row.id!!, row.confirmKey!!, null) { true } as ProjectTransferService.AcceptResult.Done).project)
        }
        em.flush()
        assertEquals(listOf(mapOf(kept.id!! to TeamPermission.READ), emptyMap()), listOf(first, second).map { given.projectsOf(it) })
    }

    @Test
    fun `같은 조직으로 포크하면 팀의 권한을 복사하고 다른 곳으로 포크하면 복사하지 않는다`() {
        val original = shared(); given.belong(admin, other, RoleType.ORG_ADMIN)
        val inside = forks.fork(original, organization.name!!, "inside", ProjectScope.PRIVATE, admin)
        val outside = forks.fork(original, other.name!!, "outside", ProjectScope.PRIVATE, admin); val personal = forks.fork(original, admin.loginId!!, "personal", ProjectScope.PRIVATE, admin)
        em.flush()
        assertEquals(mapOf("inside" to listOf(TeamPermission.WRITE, TeamPermission.READ), "outside" to listOf(null, null), "personal" to listOf(null, null), "original" to listOf(TeamPermission.WRITE, TeamPermission.READ)),
            mapOf("inside" to inside, "outside" to outside, "personal" to personal, "original" to original).mapValues { (_, project) -> listOf(first, second).map { given.projectsOf(it)[project.id] } })
    }

    @Test
    fun `팀이나 조직을 지우거나 프로젝트를 지우거나 이전하면 대기 중인 리뷰 요청도 없어지고 다른 것은 남는다`() {
        fun request(project: Project) = given.pullRequest(project, stays).also { it.teamReviewRequests += listOf(first, second); em.persist(it); em.flush() }
        fun pending(pr: dev.yona.domain.pullrequest.PullRequest): Set<Long?> { em.flush(); em.clear(); return em.find(dev.yona.domain.pullrequest.PullRequest::class.java, pr.id).teamReviewRequests.map { it.id }.toSet() }
        val kept = request(given.project(organization)); val moved = request(shared()); val gone = request(given.project(organization)); assertEquals(setOf(first.id, second.id), pending(kept))
        transfers.request(moved.toProject!!, given.manager(moved.toProject!!), given.user().loginId!!); em.flush(); val row = transferRows.findByProjectId(moved.toProject!!.id!!).single(); transfers.accept(row.id!!, row.confirmKey!!, null) { true }
        assertEquals(listOf(emptySet(), setOf(first.id, second.id)), listOf(moved, kept).map { pending(it) })
        deletion.delete(em.find(Project::class.java, gone.toProject!!.id)); assertEquals(null, em.find(dev.yona.domain.pullrequest.PullRequest::class.java, gone.id))
        assertEquals(null, service.delete(em.find(Team::class.java, first.id), em.find(User::class.java, admin.id))); assertEquals(setOf(second.id), pending(kept))
        cleanup.organizationDeleted(organization.id!!); assertEquals(emptySet(), pending(kept))
    }
}
