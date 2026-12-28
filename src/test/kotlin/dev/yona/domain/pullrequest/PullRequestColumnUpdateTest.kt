package dev.yona.domain.pullrequest

import dev.yona.support.AbstractIntegrationTest
import dev.yona.domain.enumeration.State
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import kotlin.test.assertEquals

/** 풀 리퀘스트를 저장할 때 바꾼 컬럼만 쓰는 것을 검증한다(A-717). 다른 트랜잭션이 필요해 시험에 트랜잭션을 걸지 않는다. */
class PullRequestColumnUpdateTest : AbstractIntegrationTest() {

    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var pullRequestService: PullRequestService

    /** 커밋한 행이 남으면 같은 데이터베이스를 쓰는 다른 시험(번호를 정해 넣거나 전체를 세는 시험)이 실패한다. */
    @org.junit.jupiter.api.AfterEach
    fun removeCommittedRows() = TransactionTemplate(transactions).executeWithoutResult {
        pullRequests.findAll().filter { it.id !in existing }.forEach(pullRequestService::delete)
        val sent = notifications.findAll().filter { it.id !in existingNotifications }
        sent.forEach { mails.deleteAll(mails.findByNotificationEventId(it.id!!)) }; notifications.deleteAll(sent)
    }

    @Autowired private lateinit var notifications: dev.yona.domain.notification.NotificationEventRepository
    @Autowired private lateinit var mails: dev.yona.domain.notification.NotificationMailRepository
    private lateinit var existing: Set<Long?>
    private lateinit var existingNotifications: Set<Long?>

    @org.junit.jupiter.api.BeforeEach
    fun rememberExistingRows() { existing = pullRequests.findAll().map { it.id }.toSet(); existingNotifications = notifications.findAll().map { it.id }.toSet() }

    @Autowired private lateinit var processor: PullRequestMergeProcessor
    @Autowired private lateinit var transactions: PlatformTransactionManager

    @Test
    fun `병합 중 표시를 켜는 사이 병합된 요청을 다시 열린 상태로 되돌리지 않는다`() {
        val id = pullRequests.save(PullRequest(title = "처음", state = State.OPEN, checkedCommitId = "c")).id!!
        try {
            TransactionTemplate(transactions).executeWithoutResult {
                pullRequests.findById(id) // 열려 있을 때 읽었다
                TransactionTemplate(transactions, org.springframework.transaction.support.DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW)).executeWithoutResult {
                    pullRequests.findById(id).get().apply { state = State.MERGED; mergedCommitIdTo = "merged"; title = "고친 제목" }
                }
                processor.start(id)
            }
            val saved = pullRequests.findById(id).get()
            assertEquals(listOf(State.MERGED, "merged", "고친 제목"), listOf(saved.state, saved.mergedCommitIdTo, saved.title))
        } finally { pullRequests.deleteById(id) }
    }

    @Autowired private lateinit var workflow: PullRequestWorkflow
    @Autowired private lateinit var projects: dev.yona.domain.project.ProjectRepository
    @Autowired private lateinit var users: dev.yona.domain.user.UserRepository

    /** 열려 있을 때 읽은 요청을, 다른 트랜잭션이 병합한 뒤에 [change]로 고친 결과이다. */
    private fun changedAfterMerge(change: (PullRequest, dev.yona.domain.user.User) -> Unit) = changedAfter({ it.state = State.MERGED }, change = change)

    /** 먼저 읽은 요청을, 다른 트랜잭션이 [first]로 고친 뒤에 [change]로 고친 결과이다. */
    private fun changedAfter(first: (PullRequest) -> Unit, checked: String? = null, change: (PullRequest, dev.yona.domain.user.User) -> Unit): PullRequest {
        val tag = System.nanoTime(); val salt = dev.yona.security.LegacyPasswordHasher.generateSalt()
        val user = users.save(dev.yona.domain.user.User(loginId = "cu$tag", name = "cu$tag", email = "cu$tag@example.com", state = dev.yona.domain.enumeration.UserState.ACTIVE, passwordSalt = salt, password = dev.yona.security.LegacyPasswordHasher.hash("1234", salt)))
        val project = projects.save(dev.yona.domain.project.Project(owner = "cu$tag", name = "p", vcs = "GIT", projectScope = dev.yona.domain.enumeration.ProjectScope.PUBLIC))
        val id = pullRequests.save(PullRequest(title = "처음", number = 1, state = State.OPEN, contributor = user, toProject = project, fromProject = project, fromBranch = "refs/heads/a", toBranch = "refs/heads/master", checkedCommitId = checked)).id!!
        TransactionTemplate(transactions).executeWithoutResult {
            val stale = pullRequests.findById(id).get()
            listOf(stale.reviewRequests, stale.assignees, stale.labels).forEach { it.size } // 다른 트랜잭션이 고치기 전에 읽었다
            TransactionTemplate(transactions, org.springframework.transaction.support.DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW)).executeWithoutResult {
                first(pullRequests.findById(id).get())
            }
            change(stale, user)
        }
        return pullRequests.findById(id).get()
    }

    @Test
    fun `병합된 뒤에 도착한 브랜치 변경은 아무것도 바꾸지 않고 알리며 제목만 고치는 것은 받는다`() {
        var accepted: Boolean? = null
        val refused = changedAfterMerge { pr, user -> accepted = workflow.update(pr, "고친 제목", "본문", "refs/heads/b", null, user) }
        assertEquals(false, accepted); assertEquals(listOf(State.MERGED, "처음", "refs/heads/a", "refs/heads/master"), listOf(refused.state, refused.title, refused.fromBranch, refused.toBranch))
        val renamed = changedAfterMerge { pr, user -> accepted = workflow.update(pr, "고친 제목", null, "refs/heads/a", null, user) }
        assertEquals(true, accepted); assertEquals(listOf(State.MERGED, "고친 제목"), listOf(renamed.state, renamed.title))
    }

    @Test
    fun `병합된 뒤에 도착한 닫기는 상태를 바꾸지 않고 알린다`() {
        var closed: Boolean? = null
        assertEquals(State.MERGED, changedAfterMerge { pr, user -> closed = workflow.close(pr, user) }.state); assertEquals(false, closed)
        assertEquals(State.CLOSED, changedAfter({ it.title = "제목" }) { pr, user -> closed = workflow.close(pr, user) }.state); assertEquals(true, closed)
    }

    @Autowired private lateinit var commits: PullRequestCommitRepository
    @Autowired private lateinit var events: PullRequestEventService
    @Autowired private lateinit var publisher: org.springframework.context.ApplicationEventPublisher
    @Autowired private lateinit var reviewService: PullRequestReviewService
    @Autowired private lateinit var entityManager: jakarta.persistence.EntityManager

    /** 가져올 커밋이 없어 병합된 것으로 볼 요청을, 저장소를 병합해 보는 사이 다른 트랜잭션이 [during]으로 고친 결과이다. */
    private fun changedDuringCheck(during: (PullRequest) -> Unit) = changedAfter({ it.checkedCommitId = "seen" }) { _, user ->
        TransactionTemplate(transactions, org.springframework.transaction.support.DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW)).executeWithoutResult {
            val id = pullRequests.findAll().maxOf { it.id!! }; val merger = org.mockito.Mockito.mock(PullRequestMerger::class.java)
            org.mockito.Mockito.doAnswer {
                TransactionTemplate(transactions, org.springframework.transaction.support.DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW)).executeWithoutResult { during(pullRequests.findById(id).get()) }
                MergeUpdate(MergeAttempt(false, emptyList(), "a".repeat(40), "b".repeat(40)), "c".repeat(40))
            }.`when`(merger).update(pullRequests.findById(id).get())
            PullRequestMergeProcessor(pullRequests, commits, merger, events, users, publisher, reviewService, entityManager).process(id, user.id!!, false)
        }
    }

    @Test
    fun `검사하는 사이 브랜치를 바꾸거나 닫은 요청을 병합된 것으로 만들지 않는다`() {
        val moved = changedDuringCheck { it.toBranch = "refs/heads/release" }
        assertEquals(listOf(State.OPEN, "refs/heads/release", null, "seen"), listOf(moved.state, moved.toBranch, moved.mergedCommitIdTo, moved.checkedCommitId))
        assertEquals(State.CLOSED, changedDuringCheck { it.state = State.CLOSED }.state)
        assertEquals(State.MERGED, changedDuringCheck { it.title = "제목만 바꿈" }.let { assertEquals("제목만 바꿈", it.title); it.state })
    }

    @Test
    fun `보내지 않은 항목은 그사이 다른 사람이 고친 값을 그대로 둔다`() {
        val saved = changedAfter({ it.toBranch = "refs/heads/dev"; it.body = "다른 사람의 본문"; it.checkedToBranch = "refs/heads/dev" }) { pr, user -> workflow.update(pr, "고친 제목", null, null, null, user) }
        assertEquals(listOf("고친 제목", "다른 사람의 본문", "refs/heads/a", "refs/heads/dev"), listOf(saved.title, saved.body, saved.fromBranch, saved.toBranch))
        val other = changedAfter({ it.title = "다른 사람의 제목" }) { pr, user -> workflow.update(pr, null, "본문", null, null, user) }
        assertEquals(listOf("다른 사람의 제목", "본문"), listOf(other.title, other.body))
    }

    @Autowired private lateinit var dataSource: javax.sql.DataSource

    @Test
    fun `모든 데이터베이스에서 다른 트랜잭션이 커밋한 값을 다시 읽을 수 있는 격리 수준을 쓴다`() {
        assertEquals(java.sql.Connection.TRANSACTION_READ_COMMITTED, dataSource.connection.use { it.transactionIsolation })
    }

    @Autowired private lateinit var repositories: dev.yona.repository.RepositoryService
    @Autowired private lateinit var rulesets: dev.yona.domain.project.RulesetRepository
    @Autowired private lateinit var reviews: PullRequestReviewRepository

    @Test
    fun `변경 요청 해결을 요구하는 규칙이 있어도 트랜잭션 밖에서 받아들일 수 있다 (A-717)`() {
        val tag = System.nanoTime(); val salt = dev.yona.security.LegacyPasswordHasher.generateSalt()
        fun user(n: String) = users.save(dev.yona.domain.user.User(loginId = "$n$tag", name = n, email = "$n$tag@example.com", state = dev.yona.domain.enumeration.UserState.ACTIVE, passwordSalt = salt, password = dev.yona.security.LegacyPasswordHasher.hash("1234", salt)))
        val author = user("ca"); val reviewer = user("cr")
        val project = projects.save(dev.yona.domain.project.Project(owner = "ca$tag", name = "p", vcs = "GIT", projectScope = dev.yona.domain.enumeration.ProjectScope.PUBLIC))
        repositories.createRepository(project)
        dev.yona.support.GitTestSupport.pushCommits(repositories, project, dev.yona.support.GitTestSupport.TestCommit("기반", mapOf("a.txt" to "a\n".toByteArray())))
        dev.yona.support.GitTestSupport.appendCommits(repositories, project, dev.yona.support.GitTestSupport.TestCommit("변경", mapOf("b.txt" to "b\n".toByteArray())), branch = "feature")
        rulesets.save(dev.yona.domain.project.Ruleset(project = project, name = "r", pattern = "master", createdDate = java.util.Date()).apply { requireNoChangesRequested = true })
        val id = pullRequests.save(PullRequest(title = "t", number = 1, state = State.OPEN, contributor = author, toProject = projects.findById(project.id!!).get(), fromProject = project, fromBranch = "refs/heads/feature", toBranch = "refs/heads/master")).id!!
        processor.process(id, author.id!!, true)
        reviews.save(PullRequestReview(pullRequest = pullRequests.findById(id).get(), authorId = reviewer.id, authorLoginId = reviewer.loginId, verdict = dev.yona.domain.enumeration.ReviewVerdict.CHANGES_REQUESTED, createdDate = java.util.Date()))
        assertEquals(AcceptResult.NOT_REVIEWED, workflow.accept(pullRequests.findById(id).get(), author))
    }

    private fun reviewer(name: String): dev.yona.domain.user.User {
        val tag = System.nanoTime()
        return users.save(dev.yona.domain.user.User(loginId = "$name$tag", name = name, email = "$name$tag@example.com", state = dev.yona.domain.enumeration.UserState.ACTIVE))
    }

    @Test
    fun `승인을 제출하는 사이 새 커밋의 검사가 끝났으면 보지 않은 커밋에 승인을 남기지 않는다 (A-714)`() {
        val reviewer = reviewer("rv"); var result: ReviewResult? = null
        val saved = changedAfter({ it.checkedCommitId = "new" }, checked = "seen") { pr, _ -> result = reviewService.submit(pr, reviewer, dev.yona.domain.enumeration.ReviewVerdict.APPROVED, null) }
        assertEquals("SOURCE_CHANGED", result?.name); assertEquals(emptyList(), saved.reviewers.map { it.id })
        assertEquals(emptyList(), reviews.findByPullRequestIdOrderByCreatedDateAscIdAsc(saved.id!!).map { it.verdict })
    }

    @Test
    fun `리뷰를 제출하거나 해제하는 사이 해제된 다른 승인을 되살리지 않는다 (A-714)`() {
        val first = reviewer("ra"); val second = reviewer("rb")
        fun inNew(action: () -> Unit) = TransactionTemplate(transactions, org.springframework.transaction.support.DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW)).executeWithoutResult { action() }
        val saved = changedAfter({}) { pr, author ->
            val id = pr.id!!
            inNew { reviewService.submit(pullRequests.findById(id).get(), first, dev.yona.domain.enumeration.ReviewVerdict.APPROVED, null) }
            val stale = pr.reviewHistory.single() // 해제되기 전에 읽었다
            inNew { reviewService.dismissStaleApprovals(pullRequests.findById(id).get()) }
            assertEquals(ReviewResult.SUBMITTED, reviewService.submit(pr, second, dev.yona.domain.enumeration.ReviewVerdict.APPROVED, null))
            assertEquals(DismissResult.ALREADY_DISMISSED, reviewService.dismiss(pr, stale, author, "사유"))
        }
        assertEquals(listOf(second.id), saved.reviewers.map { it.id })
        assertEquals(PullRequestReviewService.STALE_REASON, reviews.findByPullRequestIdOrderByCreatedDateAscIdAsc(saved.id!!).first().dismissedReason)
    }

    @Autowired private lateinit var requests: PullRequestReviewRequestService
    @Autowired private lateinit var assignees: PullRequestAssigneeService
    @Autowired private lateinit var labels: PullRequestLabelService
    @Autowired private lateinit var projectUsers: dev.yona.domain.project.ProjectUserRepository
    @Autowired private lateinit var roles: dev.yona.domain.user.RoleRepository
    @Autowired private lateinit var issueLabels: dev.yona.domain.issue.IssueLabelRepository
    @Autowired private lateinit var categories: dev.yona.domain.issue.IssueLabelCategoryRepository

    private fun join(pr: PullRequest, vararg members: dev.yona.domain.user.User) = members.forEach {
        projectUsers.save(dev.yona.domain.project.ProjectUser(user = it, project = pr.toProject, role = roles.findById(dev.yona.domain.enumeration.RoleType.MEMBER.id).get()))
    }

    private fun <T> loaded(id: Long, read: (PullRequest) -> T): T = TransactionTemplate(transactions).execute { read(pullRequests.findById(id).get()) }!!

    @Test
    fun `같은 사람에게 리뷰를 동시에 요청하거나 취소하면 나중 것은 바꾼 것이 없다`() {
        val reviewer = reviewer("rq"); var result: ReviewRequestResult? = null
        val saved = changedAfter({ join(it, reviewer); it.reviewRequests.add(reviewer) }) { pr, actor -> result = requests.request(pr, users.findById(reviewer.id!!).get(), actor) }
        assertEquals(ReviewRequestResult.UNCHANGED, result); assertEquals(listOf(reviewer.id), loaded(saved.id!!) { pr -> pr.reviewRequests.map { it.id } })
        val closed = changedAfter({ join(it, reviewer); it.state = State.CLOSED }) { pr, actor -> result = requests.request(pr, users.findById(reviewer.id!!).get(), actor) }
        assertEquals(ReviewRequestResult.NOT_OPEN, result); assertEquals(0, loaded(closed.id!!) { it.reviewRequests.size })
    }

    @Test
    fun `담당자를 서로 다른 사람으로 동시에 정해도 한 명만 남는다`() {
        val first = reviewer("as"); val second = reviewer("at")
        val saved = changedAfter({ join(it, first, second); it.assignees.add(first) }) { pr, actor -> assertEquals(AssignResult.CHANGED, assignees.set(pr, users.findById(second.id!!).get(), actor)) }
        assertEquals(listOf(second.id), loaded(saved.id!!) { pr -> pr.assignees.map { it.id } })
    }

    @Test
    fun `배타 분류의 라벨을 동시에 붙여도 하나만 남는다`() {
        lateinit var second: dev.yona.domain.issue.IssueLabel
        val saved = changedAfter({ pr ->
            val category = categories.save(dev.yona.domain.issue.IssueLabelCategory(project = pr.toProject, name = "우선순위", isExclusive = true))
            fun label(name: String) = issueLabels.save(dev.yona.domain.issue.IssueLabel(project = pr.toProject, category = category, name = name, color = "#fff"))
            second = label("높음"); pr.labels.add(label("낮음"))
        }) { pr, actor -> assertEquals(LabelResult.CHANGED, labels.add(pr, issueLabels.findById(second.id!!).get(), actor)) }
        assertEquals(listOf("높음"), loaded(saved.id!!) { pr -> pr.labels.map { it.name } })
    }

    @Test
    fun `제목과 본문은 줄을 나눠 이슈 번호를 찾는다`() {
        val tag = System.nanoTime(); val author = reviewer("is")
        val project = projects.save(dev.yona.domain.project.Project(owner = "is$tag", name = "p", vcs = "GIT", projectScope = dev.yona.domain.enumeration.ProjectScope.PUBLIC))
        for (n in listOf(1L, 12L)) issues.save(dev.yona.domain.issue.Issue(project = project, number = n, title = "이슈 $n", state = State.OPEN, authorId = author.id, authorLoginId = author.loginId))
        val pr = pullRequestService.create(PullRequestForm("버그 #1", "2차 수정", project, project, "refs/heads/a", "refs/heads/master"), author).pullRequest
        assertEquals(listOf(1L), issueEvents.findByNewValueAndSenderLoginIdAndEventType(pr.id.toString(), author.loginId!!, dev.yona.domain.enumeration.EventType.ISSUE_REFERRED_FROM_PULL_REQUEST).map { it.issue?.number })
    }

    @Autowired private lateinit var issues: dev.yona.domain.issue.IssueRepository
    @Autowired private lateinit var issueEvents: dev.yona.domain.issue.IssueEventRepository
}
