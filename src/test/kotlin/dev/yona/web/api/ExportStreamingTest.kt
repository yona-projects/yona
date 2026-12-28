package dev.yona.web.api

import com.zaxxer.hikari.HikariDataSource
import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.audit.AuditActor
import dev.yona.domain.audit.AuditActorType
import dev.yona.domain.audit.AuditEvent
import dev.yona.domain.audit.AuditLogRepository
import dev.yona.domain.audit.AuditRecorder
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.project.OrganizationService
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.ApiTokenSupport
import dev.yona.support.CommittedRows
import jakarta.persistence.EntityManagerFactory
import jakarta.servlet.Filter
import jakarta.servlet.ServletOutputStream
import jakarta.servlet.WriteListener
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpServletResponseWrapper
import java.io.File
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.context.WebApplicationContext
import java.io.ByteArrayOutputStream
import java.util.Date
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 감사 로그와 프로젝트의 내려받기가 응답을 쓰는 동안 데이터베이스 연결을 쥐지 않는지, 감사 로그를 내려받은 일이 실제로 저장되는지 검증한다. 시험이 트랜잭션을 열면 둘 다 가려지므로
 * 바깥 트랜잭션 없이 돌리고 만든 행은 끝에 지운다.
 */
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-export-streaming"])
class ExportStreamingTest : AbstractIntegrationTest() {

    @Autowired private lateinit var context: WebApplicationContext
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository
    @Autowired private lateinit var organizations: OrganizationService
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var tokens: ApiTokenRepository
    @Autowired private lateinit var recorder: AuditRecorder
    @Autowired private lateinit var logs: AuditLogRepository
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var entityManagerFactory: EntityManagerFactory

    private lateinit var rows: CommittedRows
    private val stamp = System.nanoTime()

    @AfterEach
    fun clean() { File("build/tmp/it-export-streaming").deleteRecursively() }

    @BeforeEach
    fun rememberRows() { rows = CommittedRows(dataSource, entityManagerFactory) }

    @AfterEach
    fun deleteRows() = rows.deleteNew()

    private fun admin(): User = users.save(User(loginId = "es$stamp", name = "es$stamp", email = "es$stamp@example.com", state = UserState.ACTIVE, createdDate = Date())).also {
        siteAdmins.save(SiteAdmin(admin = it)); ApiTokenSupport.grant(tokens, it, "tk$stamp", listOf("site_admin", "admin:org", "read:user", "repo"))
    }

    /** 내려받은 본문과, 응답에 쓸 때마다 본 것(트랜잭션 안인지, 쓰는 중인 연결 수)이다. */
    private class Download(val status: Int, val body: String, val seen: List<Pair<Boolean, Int>>)

    private fun download(path: String): Download {
        val seen = mutableListOf<Pair<Boolean, Int>>(); val body = ByteArrayOutputStream()
        val observer = Filter { request, response, chain ->
            chain.doFilter(request, object : HttpServletResponseWrapper(response as HttpServletResponse) {
                override fun getOutputStream() = object : ServletOutputStream() {
                    override fun isReady() = true
                    override fun setWriteListener(listener: WriteListener?) = Unit
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        seen += TransactionSynchronizationManager.isActualTransactionActive() to dataSource.unwrap(HikariDataSource::class.java).hikariPoolMXBean.activeConnections
                        body.write(bytes, offset, length)
                    }
                }
            })
        }
        val mockMvc = MockMvcBuilders.webAppContextSetup(context).apply<DefaultMockMvcBuilder>(springSecurity()).addFilters<DefaultMockMvcBuilder>(observer).build()
        val response = mockMvc.perform(get("/-_-api/v1$path").accept(MediaType.APPLICATION_JSON).header("Authorization", "token tk$stamp")).andReturn().response
        return Download(response.status, body.toString(Charsets.UTF_8), seen)
    }

    @Test
    fun `감사 로그를 내려받은 일은 범위마다 감사 로그에 저장되고 쓰는 동안 연결을 쥐지 않는다`() {
        val me = admin(); val org = organizations.create("eso$stamp", "", me)
        // 한 번에 읽는 건수(500)를 넘겨 두 번째 묶음도 읽는다
        repeat(501) { recorder.record(AuditEvent("auth.es$stamp", targetType = "user", organizationId = org.id, details = mapOf("n" to it), actor = AuditActor(AuditActorType.USER, me.id, me.loginId))) }
        for ((path, scope) in listOf("/admin/audit" to "site", "/orgs/eso$stamp/audit" to "organization", "/user/audit" to "user")) {
            val before = logs.count()
            val got = download("$path?format=jsonl&action=auth.es$stamp")
            assertEquals(200, got.status, "$path ${got.body.take(300)}"); assertEquals(501, got.body.trim().lines().size, path)
            assertEquals(before + 1, logs.count(), "$path: 내려받은 일이 저장되지 않았다")
            val last = logs.findFirstByOrderByIdDesc()!!
            assertEquals("audit.exported", last.action); assertTrue("\"scope\":\"$scope\"" in last.details!!, last.details)
            assertTrue(got.seen.size > 1, "나누어 쓰지 않아 묶음 사이를 볼 수 없다"); assertEquals(listOf(false to 0), got.seen.distinct(), path)
        }
    }

    @Test
    fun `프로젝트를 내보내며 쓰는 동안 연결을 쥐지 않는다`() {
        val me = admin()
        val project = projects.save(Project(owner = me.loginId, name = "p", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date()))
        projectUsers.save(ProjectUser(user = me, project = project, role = roles.findById(RoleType.MANAGER.id).get()))
        issues.saveAll((1L..201L).map { Issue(project = project, number = it, title = "i$it", body = "본문".repeat(50), state = State.OPEN, authorId = me.id, authorLoginId = me.loginId, authorName = me.name, createdDate = Date(), updatedDate = Date()) })
        val got = download("/owners/${me.loginId}/projects/p/exports")
        assertEquals(200, got.status, got.body.take(300))
        val json = tools.jackson.databind.json.JsonMapper.builder().build().readTree(got.body)
        assertEquals(201, json["issueCount"].asInt()); assertEquals((1..201).toList(), json["issues"].toList().map { it["number"].asInt() }); assertEquals(me.loginId, json["members"][0]["loginId"].asString())
        assertTrue(got.seen.size > 1); assertEquals(listOf(false to 0), got.seen.distinct())
    }
}
