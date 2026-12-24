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
import kotlin.test.assertEquals

/**
 * 읽기 전용 요청 안에서 부른 최근 방문 기록이 요청 트랜잭션과 따로 저장되는지 검증한다.
 *
 * 화면 컨트롤러 가운데에는 `@Transactional(readOnly = true)`인 것이 있고, 그 안에서 [RecentVisitService.visits]를 부른다.
 * MariaDB와 PostgreSQL은 읽기 전용 트랜잭션의 쓰기를 거부(`Cannot execute statement in a READ ONLY transaction`)하므로 기록은 쓰기 가능한
 * 별도 트랜잭션이어야 한다. H2는 이를 막지 않아 DB 오류로는 드러나지 않으므로, 바깥 트랜잭션을 롤백해도 기록이 남는지로 분리를 확인한다.
 * v1.6은 이 기록을 비동기로 따로 실행했다([decisions.md] A-15).
 */
class RecentVisitReadOnlyTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: RecentVisitService
    @Autowired private lateinit var recentProjects: RecentProjectRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    private val created = mutableListOf<Long>()
    private var userId: Long? = null

    @AfterEach
    fun cleanUp() {
        userId?.let { recentProjects.deleteAll(recentProjects.findByUserIdOrderByIdDesc(it)); users.deleteById(it) }
        created.forEach { projects.deleteById(it) }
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
}
