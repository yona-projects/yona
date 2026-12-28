package dev.yona.web.code

import com.zaxxer.hikari.HikariDataSource
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.repository.RepositoryService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.GitTestSupport
import jakarta.servlet.Filter
import jakarta.servlet.ServletOutputStream
import jakarta.servlet.WriteListener
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpServletResponseWrapper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.context.WebApplicationContext
import java.io.File
import javax.sql.DataSource
import kotlin.test.assertEquals

/**
 * 큰 파일을 응답에 흘려 쓰는 동안 데이터베이스 연결을 쥐지 않는지 검증한다. 쥐고 있으면 느리게 받는 사람 몇 명으로 연결 풀이 바닥난다. 시험이 트랜잭션을 열면 가려지므로
 * 바깥 트랜잭션 없이 돌리고 만든 행은 끝에 지운다.
 */
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-large-download"])
class LargeFileDownloadConnectionTest : AbstractIntegrationTest() {

    @Autowired private lateinit var context: WebApplicationContext
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var dataSource: DataSource

    private var project: Project? = null

    @AfterEach
    fun clean() {
        project?.let { p -> menuSettings.findAll().filter { it.project?.id == p.id }.forEach(menuSettings::delete); projects.delete(p) }
        File("build/tmp/it-large-download").deleteRecursively()
    }

    @Test
    fun `큰 파일을 흘려 쓰는 동안 트랜잭션과 연결을 쥐지 않는다`() {
        val p = projects.save(Project(owner = "largedl", name = "p", vcs = "GIT", projectScope = ProjectScope.PUBLIC)).also { project = it }
        menuSettings.save(ProjectMenuSetting(project = p, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(p)
        val size = 50 * 1024 * 1024 + 1
        GitTestSupport.commitFiles(repositories, p, mapOf("huge.bin" to ByteArray(size)))
        for (kind in listOf("rawcode", "image", "files")) {
            var seen: Pair<Boolean, Int>? = null; var written = 0L
            // 응답에 처음 쓰는 순간의 트랜잭션과 쓰는 중인 연결 수를 적는다. 본문은 버린다
            val observer = Filter { request, response, chain ->
                chain.doFilter(request, object : HttpServletResponseWrapper(response as HttpServletResponse) {
                    override fun getOutputStream() = object : ServletOutputStream() {
                        override fun isReady() = true
                        override fun setWriteListener(listener: WriteListener?) = Unit
                        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                        override fun write(bytes: ByteArray, offset: Int, length: Int) {
                            if (seen == null) seen = TransactionSynchronizationManager.isActualTransactionActive() to dataSource.unwrap(HikariDataSource::class.java).hikariPoolMXBean.activeConnections
                            written += length
                        }
                    }
                })
            }
            val mockMvc = MockMvcBuilders.webAppContextSetup(context).addFilters<DefaultMockMvcBuilder>(observer).build()
            assertEquals(200, mockMvc.perform(get("/largedl/p/$kind/HEAD/huge.bin")).andReturn().response.status, kind)
            assertEquals(size.toLong(), written, kind); assertEquals(false to 0, seen, kind)
        }
    }
}
