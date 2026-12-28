package dev.yona.domain.comment

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.pullrequest.PullRequestReviewService
import dev.yona.domain.enumeration.ReviewVerdict
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.CommittedRows
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 스레드의 마지막 공개 댓글을 지우는 일이 답글을 달거나 임시 답글을 제출하는 일과 겹쳐도 공개 답글이 숨은 스레드에 갇히지 않는지 검증한다. 두 트랜잭션이 겹쳐야 하므로 바깥 트랜잭션 없이
 * 돌리고 만든 행은 끝에 지운다.
 */
class ReviewCommentRaceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var comments: ReviewCommentService
    @Autowired private lateinit var pending: PendingReviewService
    @Autowired private lateinit var reviews: PullRequestReviewService
    @Autowired private lateinit var reviewComments: ReviewCommentRepository
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var transactionManager: PlatformTransactionManager
    @Autowired private lateinit var entityManagerFactory: jakarta.persistence.EntityManagerFactory
    private lateinit var rows: CommittedRows
    private val stamp = System.nanoTime(); private var sequence = 0
    private val pool = Executors.newFixedThreadPool(2)

    @BeforeEach
    fun rememberRows() { rows = CommittedRows(jdbc.dataSource!!, entityManagerFactory) }

    @AfterEach
    fun deleteRows() { pool.shutdownNow(); rows.deleteNew() }

    private fun user() = "rr${++sequence}-$stamp".let { users.save(User(loginId = it, name = it, email = "$it@example.com", state = UserState.ACTIVE)) }

    private fun <T : Any> tx(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }!!

    private fun pullRequest(): Long {
        val p = projects.save(Project(owner = "rro$stamp", name = "p${++sequence}", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date()))
        return pullRequests.save(
            PullRequest(
                toProject = p, fromProject = p, number = 1, title = "요청", contributor = user(), state = State.OPEN, toBranch = "refs/heads/master", fromBranch = "refs/heads/feature",
                mergedCommitIdFrom = "a".repeat(40), mergedCommitIdTo = "b".repeat(40)
            )
        ).id!!
    }

    private fun comment(pr: Long, by: User, text: String, thread: Long? = null, asPending: Boolean = false): Pair<Long, Long> = tx {
        val request = pullRequests.findById(pr).get()
        comments.commentOnPullRequest(request.toProject!!, request, null, by, text, thread, null, pending = asPending).let { it.id!! to it.thread!!.id!! }
    }

    private fun delete(id: Long) = tx { comments.delete(reviewComments.findById(id).get()) }

    /** [first]를 커밋하기 전에 [second]를 시작한다. [second]가 기다리지 않고 끝나면 그 뒤에, 기다리면 잠시 뒤에 [first]를 커밋한다. [second]가 던진 예외를 돌려준다. */
    private fun overlap(first: () -> Unit, second: () -> Unit): Throwable? {
        val done = CountDownLatch(1); val finished = CountDownLatch(1)
        val a = pool.submit { tx { first(); done.countDown(); finished.await(2, TimeUnit.SECONDS) } }
        val b = pool.submit { try { assertTrue(done.await(20, TimeUnit.SECONDS)); second() } finally { finished.countDown() } }
        a.get(30, TimeUnit.SECONDS)
        return try { b.get(30, TimeUnit.SECONDS); null } catch (e: ExecutionException) { e.cause } catch (e: TimeoutException) { throw AssertionError("끝나지 않았다", e) }
    }

    private fun isHidden(thread: Long) = jdbc.queryForObject("select count(*) from comment_thread where id = ? and pending_date is not null", Long::class.java, thread) == 1L

    private fun countOf(thread: Long, condition: String) = jdbc.queryForObject("select count(*) from review_comment where thread_id = ? and $condition", Long::class.java, thread)

    @Test
    fun `임시 답글을 제출하는 동안 마지막 공개 댓글을 지워도 공개된 답글의 스레드는 보인다`() {
        val pr = pullRequest(); val b = user(); val (last, thread) = comment(pr, user(), "마지막 공개 댓글"); comment(pr, b, "임시 답글", thread, asPending = true)
        assertEquals(null, overlap({ reviews.submit(pullRequests.findById(pr).get(), b, ReviewVerdict.COMMENTED, "의견") }, { delete(last) }))
        assertEquals(1, countOf(thread, "pending_date is null")); assertEquals(false, isHidden(thread))
    }

    @Test
    fun `공개 답글을 다는 동안 마지막 공개 댓글을 지워도 답글의 스레드는 보인다`() {
        val pr = pullRequest(); val b = user(); val (last, thread) = comment(pr, user(), "마지막 공개 댓글"); comment(pr, user(), "임시 답글", thread, asPending = true)
        val request = { pullRequests.findById(pr).get() }
        assertEquals(null, overlap({ request().let { comments.commentOnPullRequest(it.toProject!!, it, null, b, "공개 답글", thread, null) } }, { delete(last) }))
        assertEquals(1, countOf(thread, "pending_date is null")); assertEquals(false, isHidden(thread))
    }

    @Test
    fun `마지막 공개 댓글을 지우는 동안 단 공개 답글은 숨은 스레드에 들어가지 않는다`() {
        val pr = pullRequest(); val b = user(); val (last, thread) = comment(pr, user(), "마지막 공개 댓글"); comment(pr, user(), "임시 답글", thread, asPending = true)
        // 웹 요청처럼 스레드를 먼저 읽어 둔 뒤에 단다
        val refused = overlap({ comments.delete(reviewComments.findById(last).get()) }) { comment(pr, b, "공개 답글", thread) }
        assertTrue(refused is IllegalArgumentException, "$refused"); assertEquals(true, isHidden(thread)); assertEquals(0, countOf(thread, "pending_date is null"))
    }

    @Test
    fun `임시 답글을 버리는 동안 마지막 공개 댓글을 지우면 빈 스레드가 남지 않는다`() {
        val pr = pullRequest(); val b = user(); val (last, thread) = comment(pr, user(), "마지막 공개 댓글"); comment(pr, b, "임시 답글", thread, asPending = true)
        assertEquals(null, overlap({ pending.discard(pullRequests.findById(pr).get(), b) }, { delete(last) }))
        assertEquals(0L, jdbc.queryForObject("select count(*) from comment_thread where id = ?", Long::class.java, thread))
    }
}
