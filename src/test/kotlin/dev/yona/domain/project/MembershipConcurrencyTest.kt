package dev.yona.domain.project

import dev.yona.domain.audit.AuditChainHeadRepository
import dev.yona.domain.audit.AuditEvent
import dev.yona.domain.audit.AuditLogRepository
import dev.yona.domain.audit.AuditRecorder
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.Date
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals

/**
 * 조직과 프로젝트의 구성원을 동시에 바꾸는 요청을 검증한다. 마지막 관리자 검사와 이미 구성원인지 보는 검사는 다른 요청이 커밋하기 전의 상태를 보면 둘 다 통과한다
 * (07-14, 07-15, 08-18). 두 트랜잭션이 실제로 커밋해야 하므로 시험을 트랜잭션으로 감싸지 않고, 만든 행은 끝나면 지운다.
 */
class MembershipConcurrencyTest : AbstractIntegrationTest() {

    @Autowired private lateinit var management: OrganizationManagementService
    @Autowired private lateinit var members: ProjectMemberService
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var organizationUsers: OrganizationUserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var audit: AuditRecorder
    @Autowired private lateinit var logs: AuditLogRepository
    @Autowired private lateinit var heads: AuditChainHeadRepository
    @Autowired private lateinit var em: jakarta.persistence.EntityManager
    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    private val stamp = System.nanoTime()
    private var sequence = 0
    private val createdUsers = mutableListOf<User>()
    private val createdOrganizations = mutableListOf<Organization>()
    private val createdProjects = mutableListOf<Project>()

    private val transactions get() = TransactionTemplate(transactionManager)

    /** 감사 기록의 사슬 머리 행을 먼저 만든다. 없으면 겹친 두 요청이 모두 첫 행을 만들다 부딪친다. */
    @BeforeEach
    fun prepare() { audit.record(AuditEvent("test.prepared")) }

    @AfterEach
    fun clean() {
        organizationUsers.deleteAll(organizationUsers.findAll().filter { row -> createdOrganizations.any { it.id == row.organization?.id } })
        projectUsers.deleteAll(projectUsers.findAll().filter { row -> createdProjects.any { it.id == row.project?.id } })
        val ids = createdUsers.mapNotNull { it.id }
        transactions.executeWithoutResult {
            val events = em.createQuery("select e.id from NotificationEvent e where e.senderId in :ids", Long::class.javaObjectType).setParameter("ids", ids).resultList
            for (event in events) {
                for (table in listOf("notification_mail", "notification_event_n4user")) em.createNativeQuery("delete from $table where notification_event_id = :id").setParameter("id", event).executeUpdate()
                em.createQuery("delete from NotificationEvent e where e.id = :id").setParameter("id", event).executeUpdate()
            }
        }
        projects.deleteAll(createdProjects); organizations.deleteAll(createdOrganizations); users.deleteAll(createdUsers)
        transactions.executeWithoutResult { logs.deleteAllInBatch(); heads.deleteAllInBatch() }
    }

    private fun user(): User = users.save(User(loginId = "mc${++sequence}x$stamp", name = "mc", email = "mc$sequence-$stamp@example.com", state = UserState.ACTIVE)).also { createdUsers += it }

    private fun organization(vararg admins: User): Organization {
        val org = organizations.save(Organization(name = "mcorg${++sequence}x$stamp", created = Date())).also { createdOrganizations += it }
        admins.forEach { organizationUsers.save(OrganizationUser(user = it, organization = org, role = roles.findById(RoleType.ORG_ADMIN.id).get())) }
        return org
    }

    /** [first]를 한 트랜잭션에서 하고 커밋하기 전에 [second]를 다른 트랜잭션에서 시작한다. 뒤의 요청이 기다리면 앞의 요청이 먼저 커밋한다. */
    private fun overlapping(first: () -> Unit, second: () -> Unit) {
        val done = CountDownLatch(1)
        lateinit var other: CompletableFuture<Void>
        transactions.executeWithoutResult {
            first()
            other = CompletableFuture.runAsync { transactions.executeWithoutResult { second(); done.countDown() } }
            done.await(1500, TimeUnit.MILLISECONDS)
        }
        other.get(30, TimeUnit.SECONDS)
    }

    private fun admins(org: Organization) = organizationUsers.countByOrganizationIdAndRoleId(org.id!!, RoleType.ORG_ADMIN.id)

    @Test
    fun `관리자 둘이 동시에 나가거나 서로 내보내거나 역할을 내려도 한 명은 남는다`() {
        val removals = listOf<(Organization, User) -> Unit>(
            { org, user -> management.leave(org, user) },
            { org, user -> management.removeMember(org, user, user.id!!) },
            { org, user -> management.editMember(org, user, user.id!!, RoleType.ORG_MEMBER.id.toString()) }
        )
        removals.forEachIndexed { index, remove ->
            val a = user(); val b = user(); val org = organization(a, b)
            overlapping({ remove(org, a) }, { remove(org, b) })
            assertEquals(1, admins(org), "방법 $index")
        }
    }

    @Test
    fun `같은 사용자를 동시에 더해도 행은 하나이다`() {
        val admin = user(); val target = user(); val org = organization(admin)
        overlapping({ management.addMember(org, admin, target.loginId) }, { management.addMember(org, admin, target.loginId) })
        assertEquals(1, organizationUsers.findAll().count { it.organization?.id == org.id && it.user?.id == target.id })

        val project = projects.save(Project(owner = admin.loginId, name = "mcp$stamp", vcs = "GIT", projectScope = ProjectScope.PRIVATE)).also { createdProjects += it }
        overlapping({ members.addMember(project, admin, target.loginId) }, { members.addMember(project, admin, target.loginId) })
        assertEquals(1, projectUsers.findAll().count { it.project?.id == project.id && it.user?.id == target.id })
    }
}
