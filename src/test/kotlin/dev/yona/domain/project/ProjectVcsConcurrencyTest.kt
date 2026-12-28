package dev.yona.domain.project

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.misc.FavoriteProject
import dev.yona.domain.misc.FavoriteProjectRepository
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.repository.VcsBackends
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.CommittedRows
import jakarta.persistence.EntityManagerFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.Date
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 같은 프로젝트의 저장소 종류를 바꾸고, 이름을 바꾸고, 이전하고, 지우고, 만드는 요청이 겹칠 때를 실제로 커밋하며 검증한다. */
@AutoConfigureMockMvc
class ProjectVcsConcurrencyTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: ProjectVcsService
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var backends: VcsBackends
    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var nameLocks: ProjectNameLocks
    @Autowired private lateinit var attachments: dev.yona.domain.misc.AttachmentService
    @Autowired private lateinit var favorites: FavoriteProjectRepository
    @Autowired private lateinit var settings: ProjectSettingService
    @Autowired private lateinit var deletion: ProjectDeletionService
    @Autowired private lateinit var transferService: ProjectTransferService
    @Autowired private lateinit var createService: ProjectCreateService
    @Autowired private lateinit var externalService: ExternalProjectService
    @Autowired private lateinit var forkService: dev.yona.domain.pullrequest.ForkService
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
        users.save(User(loginId = owner, name = "주인", email = "$owner@example.com", state = UserState.ACTIVE))
        project = projects.save(Project(owner = owner, name = "race", vcs = "GIT", projectScope = dev.yona.domain.enumeration.ProjectScope.PUBLIC))
        repositories.createRepository(project)
    }

    @AfterEach
    fun tearDown() {
        for (place in listOf(owner to "race", owner to "renamed", "to$owner" to "race", "new$owner" to "race", "org$owner" to "made", "org$owner" to "race", "ORG$owner" to "made", "ORG$owner" to "race")) {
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

    /**
     * 삭제가 이름을 잠근 채 진행하는 동안 [task]가 같은 이름을 기다리게 한 뒤, 삭제가 딸린 행을 지우고 끝낸다. [task]가 행을 바꾼 뒤에 이름을 기다리면 삭제가 그 행을 기다려 둘 다 멈춘다. 한쪽이
     * JVM의 자물쇠라 데이터베이스가 교착으로 알아차리지 못한다.
     */
    private fun <T> whileDeleting(task: () -> T): T {
        val pool = Executors.newSingleThreadExecutor()
        try {
            return TransactionTemplate(transactionManager).execute {
                val target = projects.findById(project.id!!).get()
                nameLocks.holdUntilCompletion(owner, "race", null)
                val waiting = pool.submit<T> { task() }
                assertFailsWith<java.util.concurrent.TimeoutException>("이름을 기다린다") { waiting.get(1, TimeUnit.SECONDS) }
                deletion.delete(target)
                waiting
            }!!.get(30, TimeUnit.SECONDS)
        } finally { pool.shutdownNow() }
    }

    private fun member(): User {
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "m$owner", name = "관리자", email = "m$owner@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt))).also { siteAdmins.save(SiteAdmin(admin = it)) }
    }

    @Test
    fun `로고를 바꾸며 이름을 바꾸는 요청이 삭제와 겹쳐도 멈추지 않는다`() {
        val image = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")
        TransactionTemplate(transactionManager).executeWithoutResult { attachments.store(image.inputStream(), "logo.png", dev.yona.domain.enumeration.ResourceType.PROJECT, project.id!!, owner) }
        val logo = LogoUpload("new.png", image.size.toLong()) { image.inputStream() }
        assertEquals("거절", whileDeleting { try { settings.update(projects.findById(project.id!!).get(), ProjectSettingForm(name = "renamed"), logo, owner); "바꿈" } catch (e: ProjectChangedException) { "거절" } })
    }

    @Test
    fun `이전 수락이 삭제와 겹쳐도 멈추지 않는다`() {
        val sender = member()
        val transfer = transfers.save(ProjectTransfer(project = project, sender = sender, destination = "to$owner", requested = Date(), confirmKey = "key", newProjectName = "race"))
        assertEquals("거절", whileDeleting { try { transferService.accept(transfer.id!!, "key", sender) { true }.toString() } catch (e: ProjectChangedException) { "거절" } })
    }

    @Test
    fun `즐겨찾기한 프로젝트를 지우는 화면의 요청이 다른 삭제와 겹쳐도 멈추지 않는다`() {
        val user = member(); favorites.save(FavoriteProject(user = user, project = project, owner = owner, projectName = "race"))
        val session = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }
        assertEquals(400, whileDeleting { mockMvc.perform(delete("/$owner/race/delete").session(session)).andReturn().response.status })
    }

    /** 이름을 잠근 다른 요청이 있는 동안 [task]가 기다리는 것을 확인하고, 기다리는 채로 [meanwhile]을 한 뒤 놓는다. */
    private fun <T> whileHeld(task: () -> T, meanwhile: () -> Unit): T {
        val pool = Executors.newSingleThreadExecutor()
        try {
            return TransactionTemplate(transactionManager).execute {
                nameLocks.holdUntilCompletion(owner, "race", null)
                val waiting = pool.submit<T> { task() }
                assertFailsWith<java.util.concurrent.TimeoutException>("이름을 기다린다") { waiting.get(1, TimeUnit.SECONDS) }
                meanwhile()
                waiting
            }!!.get(30, TimeUnit.SECONDS)
        } finally { pool.shutdownNow() }
    }

    @Test
    fun `이름을 기다리는 동안에는 기본 브랜치를 바꾸지 않는다`() {
        repositories.openGitRepository(project).use { git -> git.newObjectInserter().use { inserter ->
            val tree = inserter.insert(org.eclipse.jgit.lib.TreeFormatter()); val who = org.eclipse.jgit.lib.PersonIdent("시험", "t@example.com")
            val commit = inserter.insert(org.eclipse.jgit.lib.CommitBuilder().apply { setTreeId(tree); author = who; committer = who; message = "처음" }); inserter.flush()
            git.updateRef("refs/heads/other").apply { setNewObjectId(commit) }.update()
        } }
        val before = repositories.defaultBranch(project)
        for (name in listOf("renamed", "race")) {
            val read = projects.findById(project.id!!).get()
            whileHeld({ settings.update(read, ProjectSettingForm(name = name, defaultBranch = "refs/heads/other"), null, null) }) { assertEquals(before, repositories.defaultBranch(project), name) }
            val now = projects.findById(project.id!!).get(); assertEquals("refs/heads/other", repositories.defaultBranch(now), name)
            settings.update(now, ProjectSettingForm(name = "race", defaultBranch = before), null, null)
        }
    }

    @Test
    fun `이름을 바꾸지 않는 설정 저장은 그 사이 바뀐 이름을 되돌리지 않는다`() {
        val user = member(); favorites.save(FavoriteProject(user = user, project = project, owner = owner, projectName = "race")); val pool = Executors.newSingleThreadExecutor()
        try {
            TransactionTemplate(transactionManager).executeWithoutResult {
                val read = projects.findById(project.id!!).get()
                pool.submit { TransactionTemplate(transactionManager).executeWithoutResult { settings.update(projects.findById(project.id!!).get(), ProjectSettingForm(name = "renamed"), null, null) } }.get(30, TimeUnit.SECONDS)
                settings.update(read, ProjectSettingForm(name = "race", overview = "설명"), null, null)
            }
        } finally { pool.shutdownNow() }
        val now = projects.findById(project.id!!).get()
        assertEquals("renamed" to "설명", now.name to now.overview); assertEquals("renamed", favorites.findByProjectId(project.id!!).single().projectName)
    }

    @Test
    fun `이전 링크를 기다리는 사이 보낸 사람이 다시 보내 열쇠가 바뀌었으면 옛 링크로 수락하지 못한다`() {
        users.save(User(loginId = "to$owner", name = "받는 사람", email = "to$owner@example.com", state = UserState.ACTIVE))
        val sender = member()
        val transfer = transfers.save(ProjectTransfer(project = project, sender = sender, destination = "to$owner", requested = Date(), confirmKey = "old", newProjectName = "race"))
        val result = whileHeld({ transferService.accept(transfer.id!!, "old", sender) { true } }) { transfers.findById(transfer.id!!).get().confirmKey = "new" }
        assertEquals(ProjectTransferService.AcceptResult.NotFound, result); assertEquals(owner, projects.findById(project.id!!).get().owner)
    }

    /** 조직 이름을 바꾸는 요청이 커밋하기 전에 [task]가 옛 이름의 조직에 프로젝트를 넣으려 한 결과이다. 옛 이름 아래에 프로젝트가 남으면 그 이름을 새로 차지한 사람의 것이 된다. */
    private fun whileRenamingOrganization(task: (Organization, User) -> Unit) {
        val creator = member(); val organization = organizations.save(Organization(name = "org$owner")); val pool = Executors.newSingleThreadExecutor()
        try {
            val waiting = TransactionTemplate(transactionManager).execute {
                organizationService.update(organizations.findById(organization.id!!).get(), "new$owner", null, null, null, null)
                pool.submit<String> { try { task(organization, creator); "만듦" } catch (e: ProjectChangedException) { "거절" } }.also { future ->
                    assertFailsWith<java.util.concurrent.TimeoutException>("조직 이름을 바꾸는 요청이 끝나기를 기다린다") { future.get(1, TimeUnit.SECONDS) }
                }
            }!!
            assertEquals("거절", waiting.get(30, TimeUnit.SECONDS))
            assertEquals(emptyList(), projects.findAll().filter { it.owner == "org$owner" || it.organization?.id == organization.id }.map { it.name })
        } finally { pool.shutdownNow() }
    }

    @Test
    fun `조직 이름을 바꾸는 사이에는 옛 이름으로 프로젝트를 만들지 못한다`() =
        whileRenamingOrganization { organization, creator -> createService.create(ProjectForm(owner = organization.name, name = "made", vcs = "GIT", projectScope = "PUBLIC"), creator) }

    @Test
    fun `조직 이름을 바꾸는 사이에는 옛 이름으로 API의 프로젝트를 만들지 못한다`() =
        whileRenamingOrganization { organization, creator -> externalService.create(ExternalProject(owner = organization.name!!, name = "made", overview = "", vcs = "GIT", scope = dev.yona.domain.enumeration.ProjectScope.PUBLIC, members = emptyList()), creator) }

    @Test
    fun `조직 이름을 바꾸는 사이에는 옛 이름으로 포크하지 못한다`() =
        whileRenamingOrganization { organization, creator -> forkService.fork(projects.findById(project.id!!).get(), organization.name!!, "made", dev.yona.domain.enumeration.ProjectScope.PUBLIC, creator) }

    @Test
    fun `조직 이름을 바꾸는 사이에는 옛 이름으로 이전하지 못한다`() = whileRenamingOrganization { organization, creator ->
        val transfer = transfers.save(ProjectTransfer(project = project, sender = creator, destination = organization.name, requested = Date(), confirmKey = "key", newProjectName = "race"))
        transferService.accept(transfer.id!!, "key", creator) { true }
    }

    /** 조직 [organization]의 지금 읽어 둔 이름으로 프로젝트를 두는 네 작업이다. */
    private fun operations(organization: Organization, creator: User): Map<String, () -> Unit> {
        val old = organization.name!!
        return mapOf(
            "만들기" to { createService.create(ProjectForm(owner = old, name = "made", vcs = "GIT", projectScope = "PUBLIC"), creator) },
            "API로 만들기" to { externalService.create(ExternalProject(owner = old, name = "made", overview = "", vcs = "GIT", scope = dev.yona.domain.enumeration.ProjectScope.PUBLIC, members = emptyList()), creator) },
            "포크" to { TransactionTemplate(transactionManager).executeWithoutResult { forkService.fork(projects.findById(project.id!!).get(), old, "made", dev.yona.domain.enumeration.ProjectScope.PUBLIC, creator) } },
            "이전" to { transferService.accept(transfers.save(ProjectTransfer(project = project, sender = creator, destination = old, requested = Date(), confirmKey = "key", newProjectName = "race")).id!!, "key", creator) { true } }
        ).mapValues { (_, task) -> { task(); Unit } }
    }

    @Test
    fun `이미 이름이 바뀐 조직의 옛 이름으로는 프로젝트를 두지 못한다`() {
        val creator = member(); val organization = organizations.save(Organization(name = "org$owner"))
        organizationService.update(organizations.findById(organization.id!!).get(), "new$owner", null, null, null, null)
        for ((name, task) in operations(organization, creator)) {
            assertFailsWith<ProjectChangedException>(name) { task() }
            assertEquals(emptyList(), projects.findAll().filter { it.owner == "org$owner" }.map { it.name }, name)
        }
    }

    @Test
    fun `조직 이름의 대소문자만 바뀌었으면 지금 표기로 프로젝트를 둔다`() {
        val creator = member(); val organization = organizations.save(Organization(name = "org$owner"))
        organizationService.update(organizations.findById(organization.id!!).get(), "ORG$owner", null, null, null, null)
        for ((name, task) in operations(organization, creator)) {
            task()
            val placed = projects.findAll().single { it.owner.equals("org$owner", ignoreCase = true) }
            assertEquals("ORG$owner" to organization.id, placed.owner to placed.organization?.id, name); assertEquals(true, backends.lifecycle("GIT").exists("ORG$owner", placed.name!!), name)
            if (name != "이전") TransactionTemplate(transactionManager).executeWithoutResult { deletion.deleteWithDirectories(projects.findById(placed.id!!).get()) }
        }
    }
}
