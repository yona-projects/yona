package dev.yona.domain.project

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.repository.VcsBackends
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.CommittedRows
import jakarta.persistence.EntityManagerFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.Date
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 같은 프로젝트의 저장소 종류를 바꾸는 요청이 서로 겹치거나 이름 변경, 이전, 삭제와 겹칠 때를 실제로 커밋하며 검증한다. */
class ProjectVcsConcurrencyTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: ProjectVcsService
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var backends: VcsBackends
    @Autowired private lateinit var settings: ProjectSettingService
    @Autowired private lateinit var deletion: ProjectDeletionService
    @Autowired private lateinit var transferService: ProjectTransferService
    @Autowired private lateinit var transfers: ProjectTransferRepository
    @Autowired private lateinit var organizationService: OrganizationManagementService
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository
    @Autowired private lateinit var transactionManager: PlatformTransactionManager
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var entityManagerFactory: EntityManagerFactory

    private val owner = "vcsrace${System.nanoTime()}"
    private lateinit var rows: CommittedRows
    private lateinit var project: Project

    @BeforeEach
    fun setUp() {
        rows = CommittedRows(dataSource, entityManagerFactory)
        project = projects.save(Project(owner = owner, name = "race", vcs = "GIT", projectScope = dev.yona.domain.enumeration.ProjectScope.PUBLIC))
        repositories.createRepository(project)
    }

    @AfterEach
    fun tearDown() {
        for (place in listOf(owner to "race", owner to "renamed", "to$owner" to "race", "new$owner" to "race")) {
            listOf("GIT", "Subversion").forEach { repositories.deleteRepository(Project(owner = place.first, name = place.second, vcs = it)) }
        }
        rows.deleteNew()
    }

    private fun exists(vcs: String) = backends.lifecycle(vcs).exists(owner, "race")

    @RepeatedTest(5)
    fun `겹쳐 바꾸면 한 번만 바뀌고 나머지는 이미 바뀌었다고 답하며 새 저장소가 남는다`() {
        val barrier = CyclicBarrier(2); val pool = Executors.newFixedThreadPool(2)
        val results = try {
            // 대상을 주지 않은 요청(v1.6의 번갈아 바꾸기)이 겹쳐도 다시 되돌아가지 않아야 한다
            listOf("Subversion", null).map { target ->
                pool.submit<String> {
                    val read = projects.findById(project.id!!).get()
                    barrier.await(10, TimeUnit.SECONDS)
                    try { service.change(read, target); "changed" } catch (e: ProjectChangedException) { "already" }
                }
            }.map { it.get(30, TimeUnit.SECONDS) }
        } finally { pool.shutdownNow() }
        assertEquals(listOf("already", "changed"), results.sorted())
        assertEquals("Subversion", projects.findById(project.id!!).get().vcs)
        assertEquals(true to false, exists("Subversion") to exists("GIT"), "새 저장소만 남는다")
    }

    /** [project]를 읽은 뒤 다른 요청이 저장소 종류를 바꾸고, 그 읽은 것으로 [task]를 한다. 옛 종류의 저장소를 옮기거나 지우지 않고 거절해야 한다. */
    private fun afterVcsChanged(task: (Project) -> Unit) {
        val pool = Executors.newSingleThreadExecutor()
        try {
            assertFailsWith<ProjectChangedException> {
                TransactionTemplate(transactionManager).executeWithoutResult {
                    val read = projects.findById(project.id!!).get()
                    pool.submit { service.change(projects.findById(project.id!!).get(), "Subversion") }.get(30, TimeUnit.SECONDS)
                    task(read)
                }
            }
        } finally { pool.shutdownNow() }
        val now = projects.findById(project.id!!).get()
        assertEquals(listOf(owner, "race", "Subversion"), listOf(now.owner, now.name, now.vcs))
        assertEquals(true to false, exists("Subversion") to exists("GIT"))
    }

    @Test
    fun `읽은 뒤에 저장소 종류가 바뀌었으면 이름을 바꾸지 않는다`() = afterVcsChanged { settings.update(it, ProjectSettingForm(name = "renamed"), null, null) }

    @Test
    fun `읽은 뒤에 저장소 종류가 바뀌었으면 프로젝트를 지우지 않는다`() = afterVcsChanged { deletion.deleteWithDirectories(it) }

    @Test
    fun `읽은 뒤에 저장소 종류가 바뀌었으면 이전하지 않는다`() {
        val sender = users.save(User(loginId = "s$owner", name = "보낸 사람", email = "s$owner@example.com", state = UserState.ACTIVE)); siteAdmins.save(SiteAdmin(admin = sender))
        val transfer = transfers.save(ProjectTransfer(project = project, sender = sender, destination = "to$owner", requested = Date(), confirmKey = "key", newProjectName = "race"))
        afterVcsChanged { transferService.accept(transfer.id!!, "key", sender) { true } }
    }

    @Test
    fun `읽은 뒤에 저장소 종류가 바뀌었으면 조직 이름을 바꾸지 않는다`() {
        val organization = organizations.save(Organization(name = owner)); project.organization = organization; project = projects.save(project)
        afterVcsChanged { organizationService.update(organizations.findById(organization.id!!).get(), "new$owner", null, null, null, null) }
    }

    @Test
    fun `이름을 바꾸는 동안에는 저장소 종류를 바꾸지 못하고 기다렸다가 거절한다`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val waiting = TransactionTemplate(transactionManager).execute {
                settings.update(projects.findById(project.id!!).get(), ProjectSettingForm(name = "renamed"), null, null)
                val stale = Project(id = project.id, owner = owner, name = "race", vcs = "GIT")
                pool.submit<String> { try { service.change(stale, "Subversion"); "changed" } catch (e: ProjectChangedException) { "refused" } }.also { future ->
                    assertFailsWith<java.util.concurrent.TimeoutException>("이름을 바꾸는 요청이 끝나기를 기다린다") { future.get(700, TimeUnit.MILLISECONDS) }
                }
            }!!
            assertEquals("refused", waiting.get(30, TimeUnit.SECONDS))
        } finally { pool.shutdownNow() }
        assertEquals(true, backends.lifecycle("GIT").exists(owner, "renamed")); assertEquals(false to false, exists("GIT") to exists("Subversion"))
    }
}
