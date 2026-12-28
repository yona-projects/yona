package dev.yona.repository

import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectNameTakenException
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 프로젝트를 만드는 트랜잭션이 저장소를 만든 뒤에 취소되면(커밋하며 감사 기록이나 제약에서 실패하는 경우 등) 만든 저장소도 지우는지 검증한다. */
class RepositoryRollbackTest : AbstractIntegrationTest() {

    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var transactionManager: PlatformTransactionManager
    @Autowired private lateinit var properties: dev.yona.config.YonaProperties

    private val transaction by lazy { TransactionTemplate(transactionManager) }
    private val owner = "rollback${System.nanoTime()}"

    private fun project(name: String, vcs: String) = Project(owner = owner, name = name, vcs = vcs)

    /** 데이터 디렉터리에 남은 이 시험의 저장소 이름이다. */
    private fun left(): List<String> = File(properties.dataDir).walkTopDown().maxDepth(4).filter { it.parentFile?.name == owner }.map { it.name.removeSuffix(".git") }.sorted().toList()

    @AfterEach
    fun deleteLeft() { File(properties.dataDir).walkTopDown().maxDepth(3).filter { it.name == owner }.toList().forEach { it.deleteRecursively() } }

    @ParameterizedTest
    @ValueSource(strings = ["GIT", "Subversion", "Mercurial"])
    fun `만든 뒤에 취소되면 저장소를 지우고 커밋하면 남긴다`(vcs: String) {
        transaction.executeWithoutResult { status -> repositories.createRepository(project("gone", vcs)); assertEquals(listOf("gone"), left()); status.setRollbackOnly() }
        assertEquals(emptyList(), left())
        transaction.executeWithoutResult { repositories.createRepository(project("kept", vcs)) }
        assertEquals(listOf("kept"), left())
    }

    @ParameterizedTest
    @ValueSource(strings = ["GIT", "Mercurial"])
    fun `포크하려고 복제한 뒤에 취소되면 복제한 것만 지운다`(vcs: String) {
        val original = project("original", vcs); repositories.createRepository(original)
        transaction.executeWithoutResult { status -> repositories.cloneRepository(original, project("fork", vcs)); assertEquals(listOf("fork", "original"), left()); status.setRollbackOnly() }
        assertEquals(listOf("original"), left())
    }

    @ParameterizedTest
    @ValueSource(strings = ["GIT", "Mercurial"])
    fun `포크할 자리에 예전에 실패한 저장소가 남아 있으면 지우고 복제한다`(vcs: String) {
        val original = project("original", vcs); repositories.createRepository(original)
        repositories.createRepository(project("fork", vcs)) // 프로젝트 행은 없고 저장소만 있다
        repositories.cloneRepository(original, project("fork", vcs))
        assertEquals(listOf("fork", "original"), left())
    }

    @Test
    fun `부른 뒤에 프로젝트의 종류를 되돌려도 만든 저장소만 지운다`() {
        val project = project("changed", "GIT"); repositories.createRepository(project)
        assertFailsWith<ProjectNameTakenException> {
            transaction.executeWithoutResult {
                project.vcs = "Mercurial"; repositories.createRepository(project); project.vcs = "GIT"
                throw ProjectNameTakenException(owner, "changed")
            }
        }
        repositories.openGitRepository(project).use { assertEquals(true, it.isBare) }
        assertEquals(listOf("changed"), left())
    }
}
