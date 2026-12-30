package dev.yona.domain.team

import dev.yona.domain.audit.AuditChainHeadRepository
import dev.yona.domain.audit.AuditEvent
import dev.yona.domain.audit.AuditLogRepository
import dev.yona.domain.audit.AuditRecorder
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.OrganizationManagementService
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals

/**
 * 조직에서 내보내는 요청이 커밋하기 전에 같은 사람을 팀에 넣는 요청을 검증한다. 팀에 넣는 요청이 기다리지 않으면 아직 조직 구성원으로 보고 넣어, 조직에 없는 사람이 팀에 남는다.
 * 두 트랜잭션이 실제로 커밋해야 하므로 시험을 트랜잭션으로 감싸지 않고, 만든 행은 끝나면 지운다.
 */
class TeamConcurrencyTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: TeamService
    @Autowired private lateinit var management: OrganizationManagementService
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var audit: AuditRecorder
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var logs: AuditLogRepository
    @Autowired private lateinit var heads: AuditChainHeadRepository
    @Autowired private lateinit var cleanup: TeamCleanup
    @Autowired private lateinit var projects: dev.yona.domain.project.ProjectRepository
    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Test
    fun `조직에서 내보내는 중인 사람은 팀에 들어가지 못한다`() {
        audit.record(AuditEvent("test.prepared"))
        val organization = given.organization(); val admin = given.orgUser(organization, RoleType.ORG_ADMIN); val member = given.orgUser(organization); val other = given.orgUser(organization); val team = given.team(organization)
        val transactions = TransactionTemplate(transactionManager); val removed = CountDownLatch(1); val adding = CountDownLatch(1)
        try {
            val removal = CompletableFuture.runAsync {
                transactions.executeWithoutResult { assertEquals(null, management.removeMember(organization, admin, member.id!!)); removed.countDown(); adding.await(10, TimeUnit.SECONDS); Thread.sleep(700) }
            }
            removed.await(20, TimeUnit.SECONDS)
            val result = CompletableFuture.supplyAsync { adding.countDown(); service.addMember(team, member.loginId, admin) }
            removal.get(30, TimeUnit.SECONDS)
            assertEquals(TeamError.NOT_ORGANIZATION_MEMBER, result.get(30, TimeUnit.SECONDS))
            assertEquals(null, service.addMember(team, other.loginId, admin))
            assertEquals(setOf(other.loginId), given.membersOf(team).keys)
        } finally {
            management.delete(organization); users.deleteAll(listOf(admin, member, other))
            transactions.executeWithoutResult { logs.deleteAllInBatch(); heads.deleteAllInBatch() }
        }
    }

    @Test
    fun `같은 팀에 같은 프로젝트의 권한을 겹쳐 주어도 둘 다 성공하고 권한은 하나이다`() {
        audit.record(AuditEvent("test.prepared"))
        val organization = given.organization(); val admin = given.orgUser(organization, RoleType.ORG_ADMIN); val team = given.team(organization); val project = given.project(organization)
        val transactions = TransactionTemplate(transactionManager); val granted = CountDownLatch(1); val second = CountDownLatch(1)
        try {
            val first = CompletableFuture.runAsync {
                transactions.executeWithoutResult { assertEquals(null, service.setProjectPermission(team, project, TeamPermission.READ, admin)); granted.countDown(); second.await(10, TimeUnit.SECONDS); Thread.sleep(700) }
            }
            granted.await(20, TimeUnit.SECONDS)
            val result = CompletableFuture.supplyAsync { second.countDown(); service.setProjectPermission(team, project, TeamPermission.WRITE, admin) }
            first.get(30, TimeUnit.SECONDS)
            assertEquals(null, result.get(30, TimeUnit.SECONDS))
            assertEquals(mapOf(project.id!! to TeamPermission.WRITE), given.projectsOf(team))
        } finally {
            transactions.executeWithoutResult { cleanup.organizationDeleted(organization.id!!) }
            projects.delete(project); management.delete(organization); users.delete(admin)
            transactions.executeWithoutResult { logs.deleteAllInBatch(); heads.deleteAllInBatch() }
        }
    }
}
