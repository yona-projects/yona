package dev.yona.domain.pullrequest

import dev.yona.config.YonaProperties
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 병합 검사가 한 번에 하나만 돌고, 차례를 기다리는 동안 데이터베이스 연결을 잡지 않는 것을 검증한다(A-717). */
class PullRequestCheckRunnerTest {

    /** 열려 있는 트랜잭션 수를 센다. */
    private class CountingTransactions : AbstractPlatformTransactionManager() {
        val open = AtomicInteger()
        override fun doGetTransaction() = Any()
        override fun doBegin(transaction: Any, definition: TransactionDefinition) { open.incrementAndGet() }
        override fun doCommit(status: DefaultTransactionStatus) { Thread.sleep(50); open.decrementAndGet() }
        override fun doRollback(status: DefaultTransactionStatus) { open.decrementAndGet() }
    }

    @Test
    fun `같은 프로젝트의 병합 검사는 하나씩 돌고 기다리는 검사는 트랜잭션을 열지 않는다 (A-717)`() {
        val transactions = CountingTransactions(); val processor = mock(PullRequestMergeProcessor::class.java)
        val running = AtomicInteger(); val most = AtomicInteger(); val opened = AtomicInteger(); val done = CountDownLatch(4)
        fun answer(id: Long) = doAnswer {
            most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            Thread.sleep(400) // 다른 검사가 모두 차례를 기다리게 한다
            opened.accumulateAndGet(transactions.open.get(), ::maxOf); running.decrementAndGet(); done.countDown()
        }.`when`(processor).process(id, 9, false)
        answer(1); answer(2)
        val runner = BackgroundJobRunner(YonaProperties(backgroundAsync = true), transactions, io.micrometer.core.instrument.simple.SimpleMeterRegistry())
        val checks = PullRequestCheckRunner(runner, processor, mock(PullRequestRepository::class.java))
        repeat(2) { checks.check(1, 9); checks.check(2, 9) }
        assertTrue(done.await(20, TimeUnit.SECONDS))
        assertEquals(1, most.get()); assertEquals(1, opened.get())
    }

    @Test
    fun `받아들이기는 돌고 있는 병합 검사가 끝난 뒤에 상태를 읽는다 (A-717)`() {
        val processor = mock(PullRequestMergeProcessor::class.java); val pullRequests = mock(PullRequestRepository::class.java)
        val started = CountDownLatch(1); val finished = java.util.concurrent.atomic.AtomicBoolean(); val readAfter = java.util.concurrent.atomic.AtomicBoolean()
        doAnswer { started.countDown(); Thread.sleep(500); finished.set(true) }.`when`(processor).process(1, 9, false)
        doAnswer { 7L }.`when`(pullRequests).findToProjectIdById(1)
        doAnswer { readAfter.set(finished.get()); dev.yona.domain.enumeration.State.CLOSED }.`when`(pullRequests).findStateById(1)
        val runner = BackgroundJobRunner(YonaProperties(backgroundAsync = true), CountingTransactions(), io.micrometer.core.instrument.simple.SimpleMeterRegistry())
        val checks = PullRequestCheckRunner(runner, processor, pullRequests)
        val constructor = PullRequestWorkflow::class.java.declaredConstructors.first { c -> c.parameterTypes.none { it.name.contains("DefaultConstructorMarker") } }
        val workflow = constructor.newInstance(*constructor.parameterTypes.map { if (it == PullRequestCheckRunner::class.java) checks else if (it == PullRequestRepository::class.java) pullRequests else mock(it) }.toTypedArray()) as PullRequestWorkflow
        checks.check(1, 9); assertTrue(started.await(10, TimeUnit.SECONDS))
        val request = PullRequest(id = 1, toProject = dev.yona.domain.project.Project(id = 7))
        assertEquals(AcceptResult.NOT_OPEN, workflow.accept(request, dev.yona.domain.user.User(id = 9)))
        assertTrue(readAfter.get())
    }

    private fun synchronous(processor: PullRequestMergeProcessor, pullRequests: PullRequestRepository) =
        PullRequestCheckRunner(BackgroundJobRunner(YonaProperties(backgroundAsync = false), CountingTransactions(), io.micrometer.core.instrument.simple.SimpleMeterRegistry()), processor, pullRequests)

    /** 나머지는 모두 모의 객체인 [PullRequestWorkflow]이다. */
    private fun workflow(vararg given: Any): PullRequestWorkflow {
        val constructor = PullRequestWorkflow::class.java.declaredConstructors.first { c -> c.parameterTypes.none { it.name.contains("DefaultConstructorMarker") } }
        return constructor.newInstance(*constructor.parameterTypes.map { type -> (given.toList() + CountingTransactions()).firstOrNull { type.isInstance(it) } ?: mock(type) }.toTypedArray()) as PullRequestWorkflow
    }

    @Test
    fun `검사는 앞서 본 커밋을 적은 뒤에 시작한다 (A-714)`() {
        val processor = mock(PullRequestMergeProcessor::class.java); val pullRequests = mock(PullRequestRepository::class.java)
        doAnswer { 7L }.`when`(pullRequests).findToProjectIdById(1)
        synchronous(processor, pullRequests).check(1, 9)
        org.mockito.Mockito.inOrder(processor).apply { verify(processor).start(1); verify(processor).rememberSource(1, false); verify(processor).process(1, 9, false) }
    }

    @Test
    fun `차례가 오지 않으면 병합 중이 아니라 다른 작업이 돌고 있다고 알린다 (A-717)`() {
        val pullRequests = mock(PullRequestRepository::class.java)
        val checks = synchronous(mock(PullRequestMergeProcessor::class.java), pullRequests).also { it.acceptWaitMillis = 100 }
        val held = CountDownLatch(1); val release = CountDownLatch(1)
        val other = kotlin.concurrent.thread { checks.exclusively(7) { held.countDown(); release.await(20, TimeUnit.SECONDS) } }
        assertTrue(held.await(10, TimeUnit.SECONDS))
        try {
            assertEquals(AcceptResult.BUSY, workflow(checks, pullRequests).accept(PullRequest(id = 1, toProject = dev.yona.domain.project.Project(id = 7)), dev.yona.domain.user.User(id = 9)))
        } finally { release.countDown(); other.join() }
    }

    @Test
    fun `커밋 목록을 저장하지 못해도 병합의 나머지 처리를 끝낸다 (A-717)`() {
        val processor = mock(PullRequestMergeProcessor::class.java); val pullRequests = mock(PullRequestRepository::class.java)
        val merger = mock(PullRequestMerger::class.java); val branches = mock(PullRequestBranchService::class.java); val events = mock(PullRequestEventService::class.java)
        val project = dev.yona.domain.project.Project(id = 7, owner = "o", name = "p"); val accepter = dev.yona.domain.user.User(id = 9)
        val pr = PullRequest(id = 1, toProject = project, fromProject = project, toBranch = "refs/heads/master", fromBranch = "refs/heads/f", state = dev.yona.domain.enumeration.State.OPEN)
        doAnswer { pr.state }.`when`(pullRequests).findStateById(1); doAnswer { java.util.Optional.of(pr) }.`when`(pullRequests).findById(1L)
        doAnswer { "b" }.`when`(merger).sourceTip(pr)
        doAnswer { "refs/heads/master" }.`when`(branches).canonical(project, "refs/heads/master")
        val merged = MergeUpdate(MergeAttempt(false, emptyList(), "a", "b"), "m")
        doAnswer { merged }.`when`(merger).merge(pr, MergePerson("", ""), MergeMethod.MERGE, null, null, null)
        org.mockito.Mockito.doThrow(IllegalStateException("저장하지 못했다")).`when`(processor).recordMerged(pr, emptyList())
        assertEquals(AcceptResult.MERGED, workflow(synchronous(processor, pullRequests), processor, pullRequests, merger, branches, events).accept(pr, accepter))
        org.mockito.Mockito.verify(events).addState(accepter, pr, dev.yona.domain.enumeration.State.MERGED, MergeMethod.MERGE)
    }

    @Test
    fun `병합하는 동안 고친 제목은 두고 브랜치는 실제로 병합한 것을 적는다 (A-717)`() {
        val processor = mock(PullRequestMergeProcessor::class.java); val pullRequests = mock(PullRequestRepository::class.java)
        val merger = mock(PullRequestMerger::class.java); val branches = mock(PullRequestBranchService::class.java)
        val closer = mock(PullRequestIssueCloser::class.java)
        val project = dev.yona.domain.project.Project(id = 7, owner = "o", name = "p")
        fun request(title: String, from: String = "refs/heads/f", to: String = "refs/heads/master") = PullRequest(id = 1, title = title, toProject = project, fromProject = project, toBranch = to, fromBranch = from, state = dev.yona.domain.enumeration.State.OPEN)
        val before = request("처음"); var stored = before; val saved = mutableListOf<PullRequest>()
        doAnswer { dev.yona.domain.enumeration.State.OPEN }.`when`(pullRequests).findStateById(1); doAnswer { java.util.Optional.of(stored) }.`when`(pullRequests).findById(1L)
        doAnswer { saved += it.getArgument<PullRequest>(0); it.getArgument(0) }.`when`(pullRequests).save(org.mockito.ArgumentMatchers.any(PullRequest::class.java) ?: before)
        doAnswer { "b" }.`when`(merger).sourceTip(before)
        doAnswer { "refs/heads/master" }.`when`(branches).canonical(project, "refs/heads/master")
        doAnswer { stored = request("고친 제목", "refs/heads/other", "refs/heads/dev").also { it.isConflict = true }; MergeUpdate(MergeAttempt(false, emptyList(), "a", "b"), "m") }.`when`(merger).merge(before, MergePerson("", ""), MergeMethod.MERGE, null, null, null)
        assertEquals(AcceptResult.MERGED, workflow(synchronous(processor, pullRequests), processor, pullRequests, merger, branches, closer).accept(before, dev.yona.domain.user.User(id = 9)))
        org.mockito.Mockito.verify(closer).closeReferenced(org.mockito.ArgumentMatchers.argThat { it?.title == "고친 제목" } ?: before, org.mockito.ArgumentMatchers.any(dev.yona.domain.user.User::class.java) ?: dev.yona.domain.user.User(id = 9))
        assertEquals(false, saved.last().isConflict, "병합했으므로 충돌하지 않는다. 표시가 남으면 변경 내용을 보여 주지 않는다")
        assertEquals(listOf("refs/heads/f", "refs/heads/master"), saved.last().let { listOf(it.fromBranch, it.toBranch) })
        assertEquals(listOf("고친 제목", "m", dev.yona.domain.enumeration.State.MERGED), saved.last().let { listOf(it.title, it.mergedCommitIdTo, it.state) })
    }

    @Test
    fun `한 요청의 검사가 실패해도 나머지를 검사하고 실패한 요청의 병합 중 표시를 끈다 (A-717)`() {
        val processor = mock(PullRequestMergeProcessor::class.java); val pullRequests = mock(PullRequestRepository::class.java)
        org.mockito.Mockito.doThrow(IllegalStateException("저장하지 못했다")).`when`(processor).process(1, 9, false)
        val checks = synchronous(processor, pullRequests)
        checks.checkAll("시험", listOf(1, 2), 9)
        org.mockito.Mockito.verify(processor).process(2, 9, false); org.mockito.Mockito.verify(pullRequests).updateMerging(1, false)
        assertEquals(listOf(false, false), listOf(checks.isPending(1), checks.isPending(2)))
    }

    @Test
    fun `기다리거나 도는 검사만 진행 중으로 본다 (A-717)`() {
        val processor = mock(PullRequestMergeProcessor::class.java); val pullRequests = mock(PullRequestRepository::class.java)
        lateinit var checks: PullRequestCheckRunner; val seen = mutableListOf<Boolean>()
        doAnswer { seen += checks.isPending(1); seen += checks.isPending(2) }.`when`(processor).process(1, 9, false)
        checks = synchronous(processor, pullRequests); checks.checkAll("시험", listOf(1, 2), 9)
        assertEquals(listOf(true, true), seen); assertEquals(false, checks.isPending(1))
    }
}
