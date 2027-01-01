package dev.yona.domain.board

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.repository.RepositoryService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.GitTestSupport
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.test.context.TestPropertySource
import java.io.File
import java.util.Date
import kotlin.test.assertEquals

/** 서버를 시작할 때 README 글을 맞추는 일을 검증한다. 시작할 때는 열린 트랜잭션이 없으므로 이 시험도 트랜잭션 없이 돈다(I-733). */
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-readme-startup"])
class ReadmePostsStartupTest : AbstractIntegrationTest() {

    @Autowired private lateinit var repair: dev.yona.domain.site.StoredDataRepair
    @Autowired private lateinit var postings: PostingRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var repositories: RepositoryService
    private val made = mutableListOf<Pair<Project, Posting>>()

    @AfterEach
    fun clean() { made.forEach { (project, posting) -> postings.deleteById(posting.id!!); projects.deleteById(project.id!!) }; File("build/tmp/it-readme-startup").deleteRecursively() }

    @Autowired private lateinit var data: dev.yona.domain.site.DataService

    private fun stale(): Posting {
        val project = projects.save(Project(owner = "rpstart", name = "web", vcs = "GIT", projectScope = ProjectScope.PUBLIC)); repositories.createRepository(project)
        GitTestSupport.commitFiles(repositories, project, mapOf("README.md" to "저장소 README".toByteArray()))
        return postings.save(Posting(project = project, number = 1, title = "README", body = "옛 글", numOfComments = 0, readme = true, createdDate = Date(), updatedDate = Date())).also { made += project to it }
    }

    @Test
    fun `서버를 시작하면 README 글의 본문이 저장소의 내용이 된다`() {
        val posting = stale(); repair.run(DefaultApplicationArguments())
        assertEquals("저장소 README", postings.findById(posting.id!!).get().body)
    }

    @Test
    fun `자료를 가져온 뒤에도 README 글의 본문이 저장소의 내용이 된다 (I-739)`() {
        val posting = stale(); data.import(java.io.ByteArrayInputStream("{}".toByteArray()))
        assertEquals("저장소 README", postings.findById(posting.id!!).get().body)
    }
}
