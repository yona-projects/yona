package dev.yona.domain.issue

import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.misc.RecentIssueRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals

/** 최근 본 이슈와 글의 기록이 겹치는 요청을 실패시키지 않는 것을 검증한다. 여러 트랜잭션이 필요해 시험에 트랜잭션을 걸지 않는다. */
class RecentIssueServiceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: RecentIssueService
    @Autowired private lateinit var recentIssues: RecentIssueRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var postings: PostingRepository
    @Autowired private lateinit var transactions: PlatformTransactionManager

    /** 화면 하나를 여는 요청처럼 트랜잭션 안에서 [view]를 부르고, 트랜잭션이 끝난 뒤에 요청을 마친다. */
    private fun request(view: () -> Unit, beforeCompletion: () -> Unit = {}) {
        val attributes = ServletRequestAttributes(MockHttpServletRequest())
        RequestContextHolder.setRequestAttributes(attributes)
        try {
            TransactionTemplate(transactions).executeWithoutResult { view() }
            beforeCompletion()
        } finally {
            attributes.requestCompleted(); RequestContextHolder.resetRequestAttributes()
        }
    }

    private fun together(count: Int, action: () -> Unit) {
        val pool = Executors.newFixedThreadPool(count); val barrier = CyclicBarrier(count)
        try {
            (1..count).map { pool.submit { barrier.await(20, TimeUnit.SECONDS); action() } }.forEach { it.get(60, TimeUnit.SECONDS) }
        } finally { pool.shutdownNow() }
    }

    @Test
    fun `같은 사용자가 같은 이슈와 글을 동시에 열어도 실패하지 않고 기록은 하나이다`() {
        val tag = System.nanoTime()
        val user = users.save(User(loginId = "ri$tag", name = "ri", email = "ri$tag@example.com", state = UserState.ACTIVE))
        val project = projects.save(Project(owner = "ri$tag", name = "p", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        val issue = issues.save(Issue(project = project, number = 1, title = "이슈", state = State.OPEN)); val posting = postings.save(Posting(project = project, number = 1, title = "글"))
        fun rows() = recentIssues.findByUserIdOrderByIdDesc(user.id!!).reversed()
        try {
            request({ service.visits(user, issue) }) { assertEquals(0, rows().size, "요청의 트랜잭션에서 쓰지 않는다") }
            assertEquals(listOf(issue.id), rows().map { it.issue?.id })
            repeat(5) {
                recentIssues.deleteAllInBatch(rows())
                repeat(2) { together(8) { request({ service.visits(user, issue) }) } }
                repeat(2) { together(8) { request({ service.visits(user, posting) }) } }
                assertEquals(1, rows().count { it.issue?.id == issue.id }); assertEquals(1, rows().count { it.postingId == posting.id })
            }
        } finally {
            recentIssues.deleteAllInBatch(rows()); issues.delete(issue); postings.delete(posting); projects.delete(project); users.delete(user)
        }
    }

    @Autowired private lateinit var emf: jakarta.persistence.EntityManagerFactory

    @Test
    fun `백 개를 넘은 오래된 기록만 지우고 남길 기록의 이슈는 읽지 않는다`() {
        val tag = System.nanoTime()
        val user = users.save(User(loginId = "rl$tag", name = "rl", email = "rl$tag@example.com", state = UserState.ACTIVE)); val project = projects.save(Project(owner = "rl$tag", name = "p", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        val seen = (1L..104L).map { issues.save(Issue(project = project, number = it, title = "이슈 $it", state = State.OPEN)) }
        seen.take(103).forEach { recentIssues.save(dev.yona.domain.misc.RecentIssue(user = user, issue = it, title = it.title, createdDate = java.util.Date())) }
        val statistics = emf.unwrap(org.hibernate.SessionFactory::class.java).statistics; statistics.isStatisticsEnabled = true
        try {
            val before = statistics.entityLoadCount
            request({ service.visits(user, seen.last()) })
            kotlin.test.assertTrue(statistics.entityLoadCount - before < 20, "읽은 엔티티 ${statistics.entityLoadCount - before}개")
            assertEquals(seen.takeLast(100).map { it.id }, recentIssues.findByUserIdOrderByIdDesc(user.id!!).reversed().map { it.issue?.id })
        } finally {
            statistics.isStatisticsEnabled = false
            recentIssues.deleteAllInBatch(recentIssues.findByUserIdOrderByIdDesc(user.id!!).reversed()); issues.deleteAll(seen); projects.delete(project); users.delete(user)
        }
    }
}
