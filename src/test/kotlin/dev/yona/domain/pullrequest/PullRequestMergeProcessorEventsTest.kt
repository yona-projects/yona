package dev.yona.domain.pullrequest

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.PullRequestCommitState
import dev.yona.domain.enumeration.State
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.CommitInfo
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.context.ApplicationEventPublisher
import java.util.Date
import java.util.Optional
import kotlin.test.assertEquals

/**
 * 병합 검사가 만드는 이벤트와 커밋 행을 검증한다.
 * 보낼 커밋이 없어 병합으로 판정되면 병합 이벤트와 알림을 남기고(C038, R-42-1), 빠졌다 돌아온 커밋은 새 행을 만들지 않고 되살린다(R-42-6, 현재는 설명만 드린 상태).
 */
class PullRequestMergeProcessorEventsTest {

    private val pullRequests = mock(PullRequestRepository::class.java)
    private val commits = mock(PullRequestCommitRepository::class.java)
    private val merger = mock(PullRequestMerger::class.java)
    private val events = mock(PullRequestEventService::class.java)
    private val users = mock(UserRepository::class.java)
    private val publisher = mock(ApplicationEventPublisher::class.java)
    private val processor = PullRequestMergeProcessor(pullRequests, commits, merger, events, users, publisher, mock(PullRequestReviewService::class.java), mock(jakarta.persistence.EntityManager::class.java), mock(dev.yona.domain.notification.MentionService::class.java))
    private val sender = User(id = 2, loginId = "sender")

    private fun attempt(list: List<CommitInfo>) = MergeUpdate(MergeAttempt(false, list, "0".repeat(40), "0".repeat(40)), null)

    private fun prepare(): PullRequest {
        val pr = PullRequest(id = 1, state = State.OPEN)
        `when`(pullRequests.findById(1L)).thenReturn(Optional.of(pr))
        `when`(users.findById(2L)).thenReturn(Optional.of(sender))
        org.mockito.Mockito.doReturn(pr).`when`(pullRequests).save(pr)
        return pr
    }

    @Test
    fun `보낼 커밋이 없어 병합으로 판정되면 병합 이벤트와 병합 알림을 남긴다 (C038, R-42-1)`() {
        val pr = prepare()
        `when`(merger.update(pr)).thenReturn(attempt(emptyList()))
        processor.process(1, 2, newPullRequest = false)
        assertEquals(State.MERGED, pr.state)
        kotlin.test.assertNotNull(pr.received, "API의 mergedAt이다"); assertEquals(pr.updated, pr.received)
        verify(events).addMerge(sender, EventType.PULL_REQUEST_MERGED, State.MERGED, pr)
        val captor = ArgumentCaptor.forClass(Any::class.java)
        verify(publisher).publishEvent(captor.capture())
        val activity = captor.value as PullRequestChangedActivity
        assertEquals(EventType.PULL_REQUEST_STATE_CHANGED, activity.type)
        assertEquals("open", activity.oldValue)
        assertEquals("merged", activity.newValue)
    }

    @Test
    fun `이미 병합된 풀 리퀘스트는 이벤트를 다시 남기지 않는다 (C038)`() {
        val pr = prepare().also { it.state = State.MERGED }
        `when`(merger.update(pr)).thenReturn(attempt(emptyList()))
        processor.process(1, 2, newPullRequest = false)
        verify(events, never()).addMerge(sender, EventType.PULL_REQUEST_MERGED, State.MERGED, pr)
    }

    @Test
    fun `새 커밋이 생기면 갱신 시각이 남는다 (R-42-3)`() {
        val pr = prepare()
        `when`(merger.update(pr)).thenReturn(attempt(listOf(commit("c1"))))
        `when`(commits.findByPullRequestId(1L)).thenReturn(emptyList())
        org.mockito.Mockito.doAnswer { it.arguments[0] }.`when`(commits).save(org.mockito.ArgumentMatchers.any(PullRequestCommit::class.java))
        processor.process(1, 2, newPullRequest = false)
        kotlin.test.assertNotNull(pr.updated)
    }

    @Test
    fun `빠졌다 돌아온 커밋은 새 행을 만들지 않고 PRIOR를 CURRENT로 되돌린다 (R-42-6)`() {
        val pr = prepare()
        val prior = PullRequestCommit(id = 7, pullRequest = pr, commitId = "c1", state = PullRequestCommitState.PRIOR)
        `when`(merger.update(pr)).thenReturn(attempt(listOf(commit("c1"))))
        `when`(commits.findByPullRequestId(1L)).thenReturn(listOf(prior))
        org.mockito.Mockito.doAnswer { it.arguments[0] }.`when`(commits).save(org.mockito.ArgumentMatchers.any(PullRequestCommit::class.java))
        processor.process(1, 2, newPullRequest = false)
        assertEquals(PullRequestCommitState.CURRENT, prior.state)
        verify(commits, never()).save(org.mockito.ArgumentMatchers.argThat { it !== prior && it.commitId == "c1" })
    }

    private fun commit(id: String) = CommitInfo(id, id, "m", "m", "a", "a@x", Date(), "a", "a@x", Date(), 1)

    @Test
    fun `차례를 기다리는 사이 병합된 요청은 검사하지 않고 병합 중 표시만 끈다 (A-717)`() {
        val pr = prepare().also { it.state = State.MERGED; it.mergedCommitIdTo = "merged"; it.isMerging = true }
        `when`(merger.update(pr)).thenReturn(MergeUpdate(MergeAttempt(false, emptyList(), "0".repeat(40), "0".repeat(40)), "other"))
        processor.process(1, 2, newPullRequest = false)
        assertEquals("merged", pr.mergedCommitIdTo); assertEquals(State.MERGED, pr.state); assertEquals(null, pr.receiver); assertEquals(false, pr.isMerging)
        processor.start(1); assertEquals(false, pr.isMerging)
    }

    @Test
    fun `닫힌 요청의 브랜치를 바꾸면 병합 결과를 새로 계산하되 상태는 닫힘 그대로이다 (R-43-3)`() {
        for (list in listOf(listOf(commit("c1")), emptyList())) {
            val pr = prepare().also { it.state = State.CLOSED; it.mergedCommitIdTo = "old" }
            `when`(merger.update(pr)).thenReturn(MergeUpdate(MergeAttempt(false, list, "0".repeat(40), "0".repeat(40)), "new"))
            org.mockito.Mockito.doAnswer { it.arguments[0] }.`when`(commits).save(org.mockito.ArgumentMatchers.any(PullRequestCommit::class.java))
            processor.process(1, 2, newPullRequest = false)
            assertEquals("new", pr.mergedCommitIdTo); assertEquals(State.CLOSED, pr.state); assertEquals(null, pr.receiver)
        }
    }

    @Test
    fun `앞서 본 커밋은 저장소를 바꾸기 전 단계에서 따로 저장한다 (A-714)`() {
        val pr = prepare(); `when`(merger.fetchedSource(pr)).thenReturn("reviewed")
        processor.rememberSource(1, false); assertEquals("reviewed", pr.checkedCommitId)
        // 이미 기록이 있으면 그대로 둔다
        `when`(merger.fetchedSource(pr)).thenReturn("other"); processor.rememberSource(1, false); assertEquals("reviewed", pr.checkedCommitId)
    }

    @Test
    fun `앞서 본 커밋을 읽을 수 없으면 알 수 없다는 표시를 검사 전에 저장하고 새 요청에는 적지 않는다 (A-714)`() {
        val fresh = prepare(); processor.rememberSource(1, true); assertEquals(null, fresh.checkedCommitId)
        val missing = prepare(); processor.rememberSource(1, false); kotlin.test.assertNotNull(missing.checkedCommitId)
        val broken = prepare(); org.mockito.Mockito.doThrow(IllegalStateException("읽지 못했다")).`when`(merger).fetchedSource(broken)
        processor.rememberSource(1, false); kotlin.test.assertNotNull(broken.checkedCommitId)
    }
}
