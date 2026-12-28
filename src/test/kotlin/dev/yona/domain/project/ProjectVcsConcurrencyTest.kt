package dev.yona.domain.project

import dev.yona.repository.RepositoryService
import dev.yona.repository.VcsBackends
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.CommittedRows
import jakarta.persistence.EntityManagerFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.springframework.beans.factory.annotation.Autowired
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals

/** 같은 프로젝트의 저장소 종류를 바꾸는 요청이 겹칠 때를 실제로 커밋하며 검증한다. */
class ProjectVcsConcurrencyTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: ProjectVcsService
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var backends: VcsBackends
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
        listOf("GIT", "Subversion").forEach { repositories.deleteRepository(Project(owner = owner, name = "race", vcs = it)) }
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
                    try { service.change(read, target); "changed" } catch (e: VcsAlreadyChangedException) { "already" }
                }
            }.map { it.get(30, TimeUnit.SECONDS) }
        } finally { pool.shutdownNow() }
        assertEquals(listOf("already", "changed"), results.sorted())
        assertEquals("Subversion", projects.findById(project.id!!).get().vcs)
        assertEquals(true to false, exists("Subversion") to exists("GIT"), "새 저장소만 남는다")
    }
}
