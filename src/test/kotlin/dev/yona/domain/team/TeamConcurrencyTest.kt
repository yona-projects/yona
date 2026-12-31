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
    @Autowired private lateinit var deletion: dev.yona.domain.project.ProjectDeletionService
    @Autowired private lateinit var requests: dev.yona.domain.pullrequest.PullRequestReviewRequestService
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

    @Test
    fun `지우는 중인 팀에 사람과 권한과 리뷰 요청을 더하면 오류 없이 팀이 없다고 답한다`() {
        audit.record(AuditEvent("test.prepared"))
        val organization = given.organization(); val admin = given.orgUser(organization, RoleType.ORG_ADMIN); val member = given.orgUser(organization); val project = given.project(organization); val pr = given.pullRequest(project, given.manager(project))
        val transactions = TransactionTemplate(transactionManager)
        try {
            /** 팀을 지우는 트랜잭션이 끝나기 전에 [act]를 시작한 결과이다. */
            fun <T> during(act: (Team) -> T): T {
                val team = given.team(organization).also { given.put(it, admin) }; val deleted = CountDownLatch(1); val started = CountDownLatch(1)
                val removal = CompletableFuture.runAsync { transactions.executeWithoutResult { assertEquals(null, service.delete(team, admin)); deleted.countDown(); started.await(10, TimeUnit.SECONDS); Thread.sleep(700) } }
                deleted.await(20, TimeUnit.SECONDS)
                val result = CompletableFuture.supplyAsync { started.countDown(); act(team) }; removal.get(30, TimeUnit.SECONDS); return result.get(30, TimeUnit.SECONDS)
            }
            assertEquals(TeamError.UNKNOWN_TEAM, during { service.addMember(it, member.loginId, admin) })
            assertEquals(TeamError.UNKNOWN_TEAM, during { service.setProjectPermission(it, project, TeamPermission.READ, admin) })
            assertEquals(TeamError.UNKNOWN_TEAM, during { service.setAllProjectsPermission(it, TeamPermission.READ, admin) })
            assertEquals(TeamError.UNKNOWN_TEAM, during { service.update(it, "renamed", null, true, admin) })
            assertEquals(TeamError.UNKNOWN_TEAM, during { service.changeRole(it, admin.id!!, TeamRole.MAINTAINER, admin) })
            assertEquals(TeamError.UNKNOWN_TEAM, during { service.removeMember(it, admin.id!!, admin) })
            assertEquals(TeamError.UNKNOWN_TEAM, during { service.delete(it, admin) })
            assertEquals(dev.yona.domain.pullrequest.ReviewRequestResult.NOT_CANDIDATE, during { requests.requestTeam(pr, it, admin) })
        } finally {
            transactions.executeWithoutResult { deletion.delete(projects.findById(project.id!!).get()); cleanup.organizationDeleted(organization.id!!) }
            management.delete(organization); users.deleteAll(users.findAll().filter { it.loginId!!.startsWith("tm") })
            transactions.executeWithoutResult { logs.deleteAllInBatch(); heads.deleteAllInBatch() }
        }
    }

    @Autowired private lateinit var teams: TeamRepository
    @Autowired private lateinit var organizations: dev.yona.domain.project.OrganizationRepository
    @Autowired private lateinit var nameLocks: dev.yona.domain.project.ProjectNameLocks

    /** [first]의 트랜잭션이 끝나기 전에 [second]의 트랜잭션을 시작한 결과이다. [second]는 [prepare]로 읽어 둔 것을 가지고 기다린다. */
    private fun <P, T> overlapping(first: () -> Unit, prepare: () -> P, second: (P) -> T): T {
        val transactions = TransactionTemplate(transactionManager); val done = CountDownLatch(1); val prepared = CountDownLatch(1)
        val later = CompletableFuture.supplyAsync { transactions.execute { val read = prepare(); prepared.countDown(); done.await(20, TimeUnit.SECONDS); listOf(second(read)) }!!.single() }
        prepared.await(20, TimeUnit.SECONDS)
        CompletableFuture.runAsync { transactions.executeWithoutResult { first(); done.countDown(); Thread.sleep(700) } }.get(30, TimeUnit.SECONDS)
        return later.get(30, TimeUnit.SECONDS)
    }

    private fun cleaned(organization: dev.yona.domain.project.Organization, act: () -> Unit) {
        audit.record(AuditEvent("test.prepared")); val transactions = TransactionTemplate(transactionManager)
        try { act() } finally {
            transactions.executeWithoutResult { cleanup.organizationDeleted(organization.id!!) }
            management.delete(organizations.findById(organization.id!!).get()); users.deleteAll(users.findAll().filter { it.loginId!!.startsWith("tm") })
            transactions.executeWithoutResult { logs.deleteAllInBatch(); heads.deleteAllInBatch() }
        }
    }

    @Test
    fun `기다리던 저장이 그 사이 거둔 권한과 바뀐 이름을 되돌리지 않고 담당자에서 빠진 사람은 거절한다 (I-80)`() {
        val organization = given.organization(); val admin = given.orgUser(organization, RoleType.ORG_ADMIN); val lead = given.orgUser(organization)
        cleaned(organization) {
            fun team() = given.team(organization, all = TeamPermission.ADMIN).also { given.put(it, lead, TeamRole.MAINTAINER) }
            fun state(team: Team) = teams.findById(team.id!!).get().let { listOf(it.name, it.description, it.allProjectsPermission) }
            val revoked = team(); val renamed = team(); val dismissed = team()
            assertEquals(null, overlapping({ assertEquals(null, service.setAllProjectsPermission(revoked, null, admin)) }, { teams.findById(revoked.id!!).get() }) { service.update(it, it.name, "새 설명", true, lead) })
            assertEquals(listOf(revoked.name, "새 설명", null), state(revoked))
            assertEquals(null, overlapping({ assertEquals(null, service.update(renamed, "바뀐이름", null, true, admin)) }, { teams.findById(renamed.id!!).get() }) { service.update(it, null, "새 설명", null, lead) })
            assertEquals(listOf("바뀐이름", "새 설명", TeamPermission.ADMIN), state(renamed))
            assertEquals(TeamError.FORBIDDEN, overlapping({ assertEquals(null, service.removeMember(dismissed, lead.id!!, admin)) }, { teams.findById(dismissed.id!!).get().also { service.canManage(it, lead) } }) { service.update(it, it.name, "새 설명", true, lead) })
            assertEquals(null, state(dismissed)[1])
        }
    }

    @Test
    fun `조직 정보를 저장하는 요청과 겹쳐도 팀 만들기 설정이 남는다 (I-80)`() {
        val organization = given.organization(); val admin = given.orgUser(organization, RoleType.ORG_ADMIN)
        cleaned(organization) {
            overlapping({ assertEquals(null, service.setMembersCanCreate(organizations.findById(organization.id!!).get(), false, admin)) }, { organizations.findById(organization.id!!).get() }) { it.descr = "새 소개"; organizations.save(it) }
            assertEquals(listOf<Any?>("새 소개", false), organizations.findById(organization.id!!).get().let { listOf(it.descr, it.membersCanCreateTeams) })
        }
    }

    @Test
    fun `조직에서 내보내는 중인 사람은 팀을 만들지 못한다 (I-82)`() {
        val organization = given.organization(); val admin = given.orgUser(organization, RoleType.ORG_ADMIN); val leaving = given.orgUser(organization); val staying = given.orgUser(organization)
        cleaned(organization) {
            fun created(user: dev.yona.domain.user.User, name: String): TeamError? {
                val transactions = TransactionTemplate(transactionManager); val removed = CountDownLatch(1); val creating = CountDownLatch(1)
                val removal = CompletableFuture.runAsync { transactions.executeWithoutResult { assertEquals(null, management.removeMember(organization, admin, leaving.id!!)); removed.countDown(); creating.await(10, TimeUnit.SECONDS); Thread.sleep(700) } }
                removed.await(20, TimeUnit.SECONDS)
                val result = CompletableFuture.supplyAsync { creating.countDown(); service.create(organization, name, null, user).error }
                removal.get(30, TimeUnit.SECONDS); return result.get(30, TimeUnit.SECONDS)
            }
            assertEquals(TeamError.FORBIDDEN, created(leaving, "leaving")); assertEquals(null, service.create(organization, "staying", null, staying).error)
            assertEquals(listOf("staying"), teams.findByOrganizationId(organization.id!!).map { it.name })
        }
    }

    @Test
    fun `이름을 잠근 채 조직 행을 바꾸는 요청과 팀 이름을 바꾸는 요청이 서로 기다리지 않는다 (I-83)`() {
        val organization = given.organization(); val admin = given.orgUser(organization, RoleType.ORG_ADMIN); val team = given.team(organization)
        cleaned(organization) {
            val transactions = TransactionTemplate(transactionManager); val named = CountDownLatch(1); val renaming = CountDownLatch(1)
            val other = CompletableFuture.runAsync { transactions.executeWithoutResult { nameLocks.holdOrganization(organization, organization.name + "x"); named.countDown(); renaming.await(10, TimeUnit.SECONDS); Thread.sleep(700); organizations.lockById(organization.id!!) } }
            named.await(20, TimeUnit.SECONDS)
            val rename = CompletableFuture.supplyAsync { renaming.countDown(); service.update(team, "newname", null, true, admin) }
            other.get(10, TimeUnit.SECONDS); assertEquals(null, rename.get(10, TimeUnit.SECONDS)); assertEquals("newname", teams.findById(team.id!!).get().name)
        }
    }

    @Autowired private lateinit var projectUsers: dev.yona.domain.project.ProjectUserRepository
    @Autowired private lateinit var siteUsers: dev.yona.domain.site.SiteUserService

    @Test
    fun `기다리는 사이 프로젝트 관리자에서 빠지거나 프로젝트가 지워지면 팀에 권한을 주지 못한다 (I-120)`() {
        val organization = given.organization(); val team = given.team(organization); val project = given.project(organization); val doomed = given.project(organization); val manager = given.manager(project).also { given.join(it, doomed, RoleType.MANAGER) }; val staying = given.manager(project)
        cleaned(organization) {
            try {
                fun during(target: dev.yona.domain.project.Project, first: () -> Unit) = overlapping({ organizations.lockById(organization.id!!); first() }, { projects.findById(target.id!!).get() }) { service.setProjectPermission(team, it, TeamPermission.ADMIN, manager) }
                assertEquals(TeamError.FORBIDDEN, during(project) { projectUsers.deleteAll(projectUsers.findAll().filter { it.project?.id == project.id && it.user?.id == manager.id }) })
                assertEquals(TeamError.UNKNOWN_PROJECT, during(doomed) { deletion.delete(projects.findById(doomed.id!!).get()) })
                assertEquals(null, service.setProjectPermission(team, project, TeamPermission.READ, staying)); assertEquals(mapOf(project.id!! to TeamPermission.READ), given.projectsOf(team))
            } finally { TransactionTemplate(transactionManager).executeWithoutResult { listOf(project, doomed).mapNotNull { projects.findById(it.id!!).orElse(null) }.forEach { deletion.delete(it) } } }
        }
    }

    @Test
    fun `조직이나 사용자를 지우는 요청과 겹쳐도 오류가 없고 지운 사람이 팀에 남지 않는다 (I-125)`() {
        audit.record(AuditEvent("test.prepared")); val transactions = TransactionTemplate(transactionManager)
        val created = given.organization(); val deleted = given.organization(); val kept = given.organization(); val admin = given.orgUser(kept, RoleType.ORG_ADMIN).also { given.belong(it, created, RoleType.ORG_ADMIN); given.belong(it, deleted, RoleType.ORG_ADMIN) }; val leaving = given.orgUser(kept); val team = given.team(kept)
        try {
            overlapping({ assertEquals(null, service.create(created, "late", null, admin).error) }, { organizations.findById(created.id!!).get() }) { management.delete(it) }
            assertEquals(false, organizations.existsById(created.id!!)); assertEquals(emptyList(), teams.findByOrganizationId(created.id!!))
            assertEquals(TeamError.UNKNOWN_TEAM, overlapping({ management.delete(organizations.findById(deleted.id!!).get()) }, { organizations.findById(deleted.id!!).get() }) { service.create(it, "late", null, admin).error })
            assertEquals(TeamError.NOT_ORGANIZATION_MEMBER, overlapping({ siteUsers.deleteUser(users.findById(leaving.id!!).get()) }, { teams.findById(team.id!!).get() }) { service.addMember(it, leaving.loginId, admin) })
            assertEquals(null, overlapping({ assertEquals(null, service.addMember(team, admin.loginId, admin)) }, { users.findById(admin.id!!).get() }) { siteUsers.deleteUser(it); null })
            assertEquals(emptyMap(), given.membersOf(team))
        } finally {
            for (organization in listOf(created, deleted, kept)) organizations.findById(organization.id!!).ifPresent { management.delete(it) }
            users.deleteAll(users.findAll().filter { it.loginId!!.startsWith("tm") }); transactions.executeWithoutResult { logs.deleteAllInBatch(); heads.deleteAllInBatch() }
        }
    }

    @Autowired private lateinit var forks: dev.yona.domain.pullrequest.ForkService
    @Autowired private lateinit var repositories: dev.yona.repository.RepositoryService
    @Autowired private lateinit var pullRequests: dev.yona.domain.pullrequest.PullRequestRepository
    @Autowired private lateinit var transfer: TeamCleanup
    @Autowired private lateinit var favorites: dev.yona.domain.misc.FavoriteProjectRepository

    @Test
    fun `조직 안의 포크와 팀 삭제가 겹쳐도 둘 다 성공한다 (I-162)`() {
        val organization = given.organization(); val admin = given.orgUser(organization, RoleType.ORG_ADMIN); val original = given.project(organization); repositories.createRepository(original)
        fun granted() = given.team(organization).also { given.grant(it, original, TeamPermission.WRITE) }
        fun fork(name: String) = forks.fork(projects.findById(original.id!!).get(), organization.name!!, name, dev.yona.domain.enumeration.ProjectScope.PRIVATE, users.findById(admin.id!!).get())
        cleaned(organization) {
            try {
                val first = granted(); overlapping({ assertEquals(null, service.delete(first, admin)) }, { projects.findById(original.id!!).get() }) { fork("fork1").id!! }
                val second = granted(); assertEquals(null, overlapping({ fork("fork2") }, { teams.findById(second.id!!).get() }) { service.delete(it, admin) })
                assertEquals(emptyList(), teams.findByOrganizationId(organization.id!!)); assertEquals(3, projects.findByOrganizationId(organization.id!!).size)
            } finally { TransactionTemplate(transactionManager).executeWithoutResult { projects.findByOrganizationId(organization.id!!).sortedByDescending { it.id }.forEach { deletion.delete(it) } } }
        }
    }

    @Test
    fun `다른 조직으로 옮기는 중인 프로젝트에는 이전 조직의 팀에 리뷰를 요청하지 못한다 (I-163)`() {
        val organization = given.organization(); val other = given.organization(); val project = given.project(organization); val manager = given.manager(project); val author = given.orgUser(organization); val team = given.team(organization).also { given.put(it, given.orgUser(organization, RoleType.ORG_ADMIN)) }
        val pr = given.pullRequest(project, author)
        cleaned(organization) {
            try {
                val result = overlapping({ projects.save(projects.findById(project.id!!).get().also { it.organization = other; it.owner = other.name }); transfer.projectTransferred(project.id!!) }, { pullRequests.findById(pr.id!!).get().also { it.toProject?.organization?.name } }) { requests.requestTeam(it, team, manager) }
                assertEquals(dev.yona.domain.pullrequest.ReviewRequestResult.NOT_CANDIDATE, result)
                TransactionTemplate(transactionManager).executeWithoutResult { assertEquals(0, pullRequests.findById(pr.id!!).get().teamReviewRequests.size) }
            } finally { TransactionTemplate(transactionManager).executeWithoutResult { deletion.delete(projects.findById(project.id!!).get()) }; management.delete(organizations.findById(other.id!!).get()) }
        }
    }

    @Test
    fun `권한이나 리뷰를 주는 요청과 프로젝트를 지우는 요청이 겹쳐도 둘 다 성공한다 (I-272)`() {
        val organization = given.organization(); val admin = given.orgUser(organization, RoleType.ORG_ADMIN); val author = given.orgUser(organization); val team = given.team(organization).also { given.put(it, admin) }
        val granted = given.project(organization); val reviewed = given.project(organization); val pr = given.pullRequest(reviewed, author)
        cleaned(organization) {
            try {
                fun removing(project: dev.yona.domain.project.Project, first: () -> Unit) = overlapping(first, { projects.findById(project.id!!).get() }) { deletion.delete(it) }
                removing(granted) { assertEquals(null, service.setProjectPermission(team, projects.findById(granted.id!!).get(), TeamPermission.READ, admin)) }
                removing(reviewed) { assertEquals(dev.yona.domain.pullrequest.ReviewRequestResult.CHANGED, requests.requestTeam(pullRequests.findById(pr.id!!).get(), teams.findById(team.id!!).get(), admin)) }
                assertEquals(emptyList(), listOf(granted, reviewed).filter { projects.existsById(it.id!!) }); assertEquals(emptyMap(), given.projectsOf(team))
            } finally { TransactionTemplate(transactionManager).executeWithoutResult { listOf(granted, reviewed).mapNotNull { projects.findById(it.id!!).orElse(null) }.forEach { deletion.delete(it) } } }
        }
    }

    @Test
    fun `프로젝트를 고친 뒤 조직을 고치는 요청과 겹쳐도 서로 기다리지 않는다 (I-366)`() {
        // Cubrid는 프로젝트를 고칠 때마다 그 조직의 행을 확인하므로 모두 프로젝트, 조직의 순서로 잠가야 한다
        val organization = given.organization(); val admin = given.orgUser(organization, RoleType.ORG_ADMIN); val team = given.team(organization).also { given.put(it, admin) }; val project = given.project(organization); val fan = given.user()
        val pr = given.pullRequest(project, given.orgUser(organization)); repositories.createRepository(project); favorites.save(dev.yona.domain.misc.FavoriteProject(user = fan, project = project, owner = project.owner, projectName = project.name))
        val leaver = given.orgUser(organization); val gone = given.orgUser(organization); given.put(team, leaver); given.put(team, gone); given.join(gone, project); given.issue(project, assignee = gone)
        cleaned(organization) {
            try {
                fun overlapped(act: () -> Unit) {
                    val transactions = TransactionTemplate(transactionManager); val held = CountDownLatch(1)
                    val other = CompletableFuture.runAsync { transactions.executeWithoutResult { projects.lockById(project.id!!); held.countDown(); Thread.sleep(1000); organizations.lockById(organization.id!!) } }
                    held.await(20, TimeUnit.SECONDS); val mine = CompletableFuture.runAsync { transactions.executeWithoutResult { act() } }
                    other.get(30, TimeUnit.SECONDS); mine.get(30, TimeUnit.SECONDS)
                }
                val failed = linkedMapOf<String, () -> Unit>(
                    "권한 주기" to { assertEquals(null, service.setProjectPermission(teams.findById(team.id!!).get(), projects.findById(project.id!!).get(), TeamPermission.READ, admin)) },
                    "리뷰 요청" to { assertEquals(dev.yona.domain.pullrequest.ReviewRequestResult.CHANGED, requests.requestTeam(pullRequests.findById(pr.id!!).get(), teams.findById(team.id!!).get(), admin)) },
                    "포크" to { forks.fork(projects.findById(project.id!!).get(), organization.name!!, "forked", dev.yona.domain.enumeration.ProjectScope.PRIVATE, users.findById(admin.id!!).get()) },
                    "조직 탈퇴" to { assertEquals(null, management.leave(organizations.findById(organization.id!!).get(), users.findById(leaver.id!!).get())) },
                    "계정 삭제" to { siteUsers.deleteUser(users.findById(gone.id!!).get()) },
                    "팀 삭제" to { assertEquals(null, service.delete(teams.findById(team.id!!).get(), admin)) },
                    "이름 바꾸기" to { management.update(organizations.findById(organization.id!!).get(), organization.name + "x", null, null, null, null) }
                ).filterValues { act -> runCatching { overlapped(act) }.onFailure { println("겹친 요청의 실패: $it") }.isFailure }.keys
                assertEquals(emptySet(), failed)
            } finally { TransactionTemplate(transactionManager).executeWithoutResult { projects.findByOrganizationId(organization.id!!).sortedByDescending { it.id }.forEach { deletion.delete(it) } } }
        }
    }
}
