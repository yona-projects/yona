package dev.yona.domain.project

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import com.zaxxer.hikari.HikariDataSource
import dev.yona.security.LegacyPasswordHasher
import org.junit.jupiter.api.RepeatedTest
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals

/**
 * 읽기 전용 요청 안에서 부른 최근 방문 기록이 요청 트랜잭션과 따로 저장되는지 검증한다.
 *
 * 화면 컨트롤러 가운데에는 `@Transactional(readOnly = true)`인 것이 있고, 그 안에서 [RecentVisitService.visits]를 부른다.
 * MariaDB와 PostgreSQL은 읽기 전용 트랜잭션의 쓰기를 거부(`Cannot execute statement in a READ ONLY transaction`)하므로 기록은 쓰기 가능한
 * 별도 트랜잭션이어야 한다. H2는 이를 막지 않아 DB 오류로는 드러나지 않으므로, 바깥 트랜잭션을 롤백해도 기록이 남는지로 분리를 확인한다.
 * v1.6은 이 기록을 비동기로 따로 실행했다([decisions.md] A-15).
 */
@AutoConfigureMockMvc
class RecentVisitReadOnlyTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: RecentVisitService
    @Autowired private lateinit var recentProjects: RecentProjectRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var audits: dev.yona.domain.audit.AuditLogRepository
    @Autowired private lateinit var auditHeads: dev.yona.domain.audit.AuditChainHeadRepository

    private val created = mutableListOf<Long>()
    private var userId: Long? = null
    private var menuId: Long? = null

    /** 스프링 시험 도구가 시험 스레드에 넣어 둔 가짜 웹 요청을 비운다. 그대로 두면 기록이 요청이 끝날 때로 미뤄진다. */
    @org.junit.jupiter.api.BeforeEach
    fun outsideWebRequest() = org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes()

    @AfterEach
    fun cleanUp() {
        userId?.let { recentProjects.deleteAll(recentProjects.findByUserIdOrderByIdDesc(it)); users.deleteById(it) }
        menuId?.let { menuSettings.deleteById(it) }
        created.forEach { projects.deleteById(it) }
        // 로그인이 커밋한 감사 기록도 지운다. 사슬의 끝을 함께 지워야 다음 기록이 새 사슬로 이어진다
        TransactionTemplate(transactionManager).executeWithoutResult { audits.deleteAllInBatch(); auditHeads.deleteAllInBatch() }
    }

    @Test
    fun `읽기 전용 트랜잭션 안에서 부른 방문 기록은 바깥 트랜잭션이 롤백돼도 남는다`() {
        val suffix = System.nanoTime()
        val user = users.save(User(loginId = "rvro$suffix", email = "rvro$suffix@example.com", state = UserState.ACTIVE)).also { userId = it.id }
        val project = projects.save(Project(owner = "rvro$suffix", name = "p", projectScope = ProjectScope.PUBLIC)).also { created += requireNotNull(it.id) }

        TransactionTemplate(transactionManager).apply { isReadOnly = true }.execute { status ->
            service.visits(user, project)
            status.setRollbackOnly()
        }

        assertEquals(listOf(project.id), recentProjects.findByUserIdOrderByIdDesc(requireNotNull(user.id)).map { it.project?.id })
    }

    private fun fixture(): Pair<User, Project> {
        val suffix = System.nanoTime(); val salt = LegacyPasswordHasher.generateSalt()
        val user = users.save(User(loginId = "rvro$suffix", name = "방문자", email = "rvro$suffix@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt))).also { userId = it.id }
        return user to newProject()
    }

    private fun newProject() = System.nanoTime().let { projects.save(Project(owner = "rvro$it", name = "p$it", projectScope = ProjectScope.PUBLIC)) }.also { created += requireNotNull(it.id) }

    private fun visited(user: User) = recentProjects.findByUserIdOrderByIdDesc(requireNotNull(user.id)).map { it.project?.id }

    /** [count]개 작업을 동시에 돌리고 모두 [seconds]초 안에 끝나는지 본다. 예외가 나면 그대로 던진다. */
    private fun together(count: Int, seconds: Long, task: (Int, CyclicBarrier) -> Unit) {
        val barrier = CyclicBarrier(count)
        val pool = Executors.newFixedThreadPool(count)
        try {
            (0 until count).map { n -> pool.submit { task(n, barrier) } }.forEach { it.get(seconds, TimeUnit.SECONDS) }
        } finally { pool.shutdownNow() }
    }

    /** 읽기 전용 화면 하나를 처리하는 웹 요청을 흉내 낸다. 요청이 끝나면 서블릿 컨테이너처럼 요청의 뒷일을 실행한다. */
    private fun view(body: () -> Unit) {
        val request = ServletRequestAttributes(MockHttpServletRequest())
        RequestContextHolder.setRequestAttributes(request)
        try {
            TransactionTemplate(transactionManager).apply { isReadOnly = true }.executeWithoutResult { body() }
        } finally {
            RequestContextHolder.resetRequestAttributes()
            request.requestCompleted()
        }
    }

    @Test
    fun `연결 풀을 가득 채운 읽기 전용 화면이 동시에 방문을 기록해도 연결을 더 기다리지 않는다`() {
        val (user, _) = fixture()
        val size = dataSource.unwrap(HikariDataSource::class.java).maximumPoolSize
        val targets = (1..size).map { newProject() }
        together(size, 15) { n, barrier -> view { users.count(); barrier.await(20, TimeUnit.SECONDS); service.visits(user, targets[n]) } }
        assertEquals(targets.map { it.id }.toSet(), visited(user).toSet())
    }

    @Test
    fun `읽기 전용 화면을 열면 응답이 끝났을 때 방문이 기록되어 있다`() {
        val (user, project) = fixture()
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true)).also { menuId = it.id }
        val session = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }
        mockMvc.perform(get("/${project.owner}/${project.name}/issues").session(session)).andExpect(status().isOk)
        assertEquals(listOf(project.id), visited(user))
    }

    @RepeatedTest(20)
    fun `같은 프로젝트의 방문을 동시에 기록해도 오류가 나지 않는다`() {
        val (user, project) = fixture()
        view { service.visits(user, project) }
        together(3, 20) { n, barrier ->
            view {
                service.markIssueOrPostingVisited(user, -1L - n) // 직전 방문과 같다고 건너뛰지 않게 한다
                service.visits(user, project)
                barrier.await(20, TimeUnit.SECONDS)
            }
        }
        assertEquals(listOf(project.id), visited(user))
    }
}
