package dev.yona.support

import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import jakarta.persistence.EntityManagerFactory
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 커밋한 행을 지우는 시험 도우미가 새 행만, 연결 표와 서로 가리키는 행까지 지우는지 검증한다. */
class CommittedRowsTest : AbstractIntegrationTest() {

    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var entityManagerFactory: EntityManagerFactory

    @Test
    fun `만든 뒤에 생긴 행만 연결 표의 행과 함께 지운다`() {
        val tag = System.nanoTime()
        fun user(name: String) = users.save(User(loginId = "$name$tag", name = name, email = "$name$tag@example.com", state = UserState.ACTIVE))
        val before = CommittedRows(dataSource, entityManagerFactory); val kept = user("crk")
        val rows = CommittedRows(dataSource, entityManagerFactory); val counts = listOf(users.count(), projects.count(), pullRequests.count())
        val made = user("crm"); val origin = projects.save(Project(owner = "cr$tag", name = "o", vcs = "GIT")); val fork = projects.save(Project(owner = "cr$tag", name = "f", vcs = "GIT", originalProject = origin))
        pullRequests.save(PullRequest(title = "t", state = State.OPEN, contributor = made, toProject = origin, fromProject = fork, assignees = mutableSetOf(kept)))
        rows.deleteNew()
        assertEquals(counts, listOf(users.count(), projects.count(), pullRequests.count())); assertTrue(users.existsById(kept.id!!))
        before.deleteNew()
        assertTrue(!users.existsById(kept.id!!))
    }
}
