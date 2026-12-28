package dev.yona.domain.project

import dev.yona.domain.board.PostingRepository
import dev.yona.repository.ProjectReadmeService
import dev.yona.repository.RepositoryService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

/**
 * 저장소 종류 변경이 실패했을 때를 검증한다. 원본: `app/controllers/ProjectApp.java:721-740`, `app/models/Project.java:658-670`.
 *
 * v1.6 `changeVCS`는 트랜잭션이 없어 README 표시 해제와 포크 연결 끊기가 저장 즉시 반영되고, 기존 저장소를 먼저 지운 뒤 새 저장소를 만들다 실패하면
 * 저장소만 지워진 중간 상태로 남았다([refactoring-backlog.md] R-74). 지금은 변경을 트랜잭션으로 묶고 새 저장소를 먼저 만든 뒤 기존 저장소를 지운다.
 * 새 저장소 생성이 실패하면 기존 저장소는 그대로이고 DB 변경은 되돌아간다(여기서는 트랜잭션이 걸려 있는지와 호출 순서를 확인한다).
 */
class ProjectVcsServiceTest {

    private val projects = mock(ProjectRepository::class.java)
    private val postings = mock(PostingRepository::class.java)
    private val postingService = mock(dev.yona.domain.board.PostingService::class.java)
    private val readme = mock(ProjectReadmeService::class.java)
    private val repositories = mock(RepositoryService::class.java)
    private val backends = dev.yona.repository.VcsBackends.of(lifecycles = listOf(FakeLifecycle(dev.yona.domain.vcs.VcsType.GIT), FakeLifecycle(dev.yona.domain.vcs.VcsType.SUBVERSION)))
    private val service = ProjectVcsService(projects, postings, postingService, readme, repositories, mock(dev.yona.domain.audit.AuditRecorder::class.java), backends, mock(dev.yona.domain.lfs.LfsService::class.java), ProjectNameLocks(projects, mock(OrganizationRepository::class.java), mock(dev.yona.domain.user.UserRepository::class.java)))

    @BeforeEach
    fun begin() {
        TransactionSynchronizationManager.initSynchronization()
        // 데이터베이스에서도 시험의 프로젝트와 같다
        `when`(projects.findPlaces(listOf(1L))).thenReturn(listOf(ProjectPlace(1L, "o", "p", "GIT")))
    }

    @AfterEach
    fun end() = TransactionSynchronizationManager.clearSynchronization()

    /** 서비스가 등록한 동기화를 스프링이 부르는 순서로 부른다. */
    private fun complete(committed: Boolean) {
        val registered = TransactionSynchronizationManager.getSynchronizations().toList()
        if (committed) registered.forEach { it.afterCommit() }
        registered.forEach { it.afterCompletion(if (committed) TransactionSynchronization.STATUS_COMMITTED else TransactionSynchronization.STATUS_ROLLED_BACK) }
    }

    private fun anyProject(): Project = any(Project::class.java) ?: Project()

    /** 등록부에 어떤 종류가 있는지만 보는 자리 표시 구현이다. */
    private class FakeLifecycle(override val type: dev.yona.domain.vcs.VcsType) : dev.yona.repository.RepositoryLifecycle {
        override fun create(owner: String, name: String) = Unit
        override fun delete(owner: String, name: String) = Unit
        override fun exists(owner: String, name: String) = true
        override fun move(owner: String, name: String, newOwner: String, newName: String) = true
        override fun refNames(owner: String, name: String) = emptyList<String>()
        override fun defaultBranch(owner: String, name: String) = "HEAD"
        override fun setDefaultBranch(owner: String, name: String, target: String) = Unit
    }

    @Test
    fun `변경은 트랜잭션으로 묶여 있다 (R-74)`() {
        assertNotNull(ProjectVcsService::class.java.getMethod("change", Project::class.java, String::class.java).getAnnotation(Transactional::class.java))
    }

    @Test
    fun `새 저장소 생성이 실패하면 기존 저장소를 지우지 않고 종류도 되돌린다 (R-74, v1_6은 저장소만 지워졌다)`() {
        val project = Project(id = 1L, owner = "o", name = "p", vcs = "GIT")
        `when`(readme.read(project)).thenReturn(null)
        `when`(projects.findByOriginalProjectId(1L)).thenReturn(emptyList())
        doThrow(IllegalStateException("create failed")).`when`(repositories).createRepository(project)

        assertFailsWith<IllegalStateException> { service.change(project) }

        verify(repositories, never()).deleteRepository(anyProject())
        assertEquals("GIT", project.vcs)
        verify(projects, never()).save(project)
    }

    @Test
    fun `새 저장소를 먼저 만들고 기존 저장소를 지운다 (R-74)`() {
        val project = Project(id = 1L, owner = "o", name = "p", vcs = "GIT")
        `when`(readme.read(project)).thenReturn(null)
        `when`(projects.findByOriginalProjectId(1L)).thenReturn(emptyList())
        val vcsAtCall = mutableListOf<String>()
        `when`(repositories.createRepository(project)).thenAnswer { vcsAtCall += "create:" + project.vcs; null }
        doAnswer { call -> vcsAtCall += "delete:" + call.getArgument<Project>(0).vcs; null }.`when`(repositories).deleteRepository(anyProject())

        service.change(project)

        assertEquals(listOf("create:Subversion"), vcsAtCall, "커밋하기 전에는 기존 저장소를 지우지 않는다(07-21)")
        complete(committed = true)
        assertEquals(listOf("create:Subversion", "delete:GIT"), vcsAtCall, "새 종류로 만들고, 커밋한 뒤 기존 종류로 지운다")
        assertEquals("Subversion", project.vcs)
        verify(projects).save(project)
    }

    @Test
    fun `바꿀 수 있는 종류는 등록된 종류에서 지금 종류를 뺀 것이다`() {
        assertEquals(listOf("Subversion"), service.targets(Project(vcs = "GIT")))
        assertEquals(listOf("GIT"), service.targets(Project(vcs = "Subversion")))
    }

    @Test
    fun `대상을 정해 바꾸면 그 종류로 만들고 기존 저장소를 지운다`() {
        val project = Project(id = 1L, owner = "o", name = "p", vcs = "GIT")
        `when`(readme.read(project)).thenReturn(null)
        `when`(projects.findByOriginalProjectId(1L)).thenReturn(emptyList())
        service.change(project, "Subversion")
        assertEquals("Subversion", project.vcs)
        verify(repositories).createRepository(project)
        complete(committed = true)
        verify(repositories).deleteRepository(anyProject())
    }

    @Test
    fun `커밋하지 못하면 기존 저장소를 지우지 않는다, 새로 만든 저장소는 만드는 쪽이 지운다 (07-21, RepositoryRollbackTest)`() {
        val project = Project(id = 1L, owner = "o", name = "p", vcs = "GIT")
        `when`(readme.read(project)).thenReturn(null)
        `when`(projects.findByOriginalProjectId(1L)).thenReturn(emptyList())
        val deleted = mutableListOf<String?>()
        doAnswer { call -> deleted += call.getArgument<Project>(0).vcs; null }.`when`(repositories).deleteRepository(anyProject())
        service.change(project, "Subversion")
        complete(committed = false)
        assertEquals(emptyList(), deleted)
    }

    @Test
    fun `대상이 지금 종류이거나 등록되지 않은 종류이면 아무것도 바꾸지 않는다`() {
        val project = Project(id = 1L, owner = "o", name = "p", vcs = "GIT")
        assertFailsWith<IllegalArgumentException> { service.change(project, "GIT") }
        assertFailsWith<IllegalArgumentException> { service.change(project, "Mercurial") }
        assertFailsWith<IllegalArgumentException> { service.change(project, "") }
        verify(repositories, never()).createRepository(project)
        verify(repositories, never()).deleteRepository(anyProject())
        assertEquals("GIT", project.vcs)
    }

    @Test
    fun `대상을 주는 변경도 트랜잭션으로 묶여 있다`() {
        assertNotNull(ProjectVcsService::class.java.getMethod("change", Project::class.java, String::class.java).getAnnotation(Transactional::class.java))
    }
}
