package dev.yona.domain.notification

import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.board.PostingUpdatedActivity
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.issue.IssueChangedActivity
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/** 짧은 사이에 거듭 고친 글의 알림이 하나로 합쳐질 때 새로 부른 사람이 빠지지 않는지 검증한다(I-123, `decisions.md` D-172). */
@Transactional
class MentionMergeTest : AbstractIntegrationTest() {

    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var postings: PostingRepository
    @Autowired private lateinit var publisher: ApplicationEventPublisher
    @Autowired private lateinit var notifications: NotificationEventRepository
    @Autowired private lateinit var em: EntityManager
    @Autowired private lateinit var service: dev.yona.domain.board.PostingService
    @Autowired private lateinit var workflow: dev.yona.domain.pullrequest.PullRequestWorkflow
    @Autowired private lateinit var watches: dev.yona.domain.misc.WatchRepository

    /** [edits]의 차례로 본문을 고치고 남은 알림의 이전 값과 받는 사람을 본다. */
    private fun merged(type: EventType, edits: List<String>, edit: (from: String, to: String) -> Unit): Pair<String?, Set<String?>> {
        edits.zipWithNext().forEach { (from, to) -> edit(from, to); em.flush() }
        return notifications.findAll().single { it.eventType == type }.let { it.oldValue to it.receivers.map { user -> user.loginId }.toSet() }
    }

    @Test
    fun `새로 부른 뒤 곧바로 다시 고쳐도 부른 사람이 알림을 받고 도로 뺀 사람과 전부터 부른 사람은 받지 않는다`() {
        val project = given.project(scope = ProjectScope.PUBLIC); val author = given.user(); val before = given.user(); val late = given.user(); val dropped = given.user()
        val edits = listOf("@${before.loginId} 처음", "@${before.loginId} @${late.loginId} @${dropped.loginId} 둘째", "@${before.loginId} @${late.loginId} 셋째")
        val posting = postings.save(Posting(project = project, number = 1, title = "글", body = edits.first(), authorId = author.id, authorLoginId = author.loginId, createdDate = java.util.Date(), updatedDate = java.util.Date()))
        val issue = given.issue(project, author).also { it.body = edits.first() }; em.flush()
        assertEquals(edits.first() to setOf(late.loginId), merged(EventType.POSTING_BODY_CHANGED, edits) { from, to -> posting.body = to; publisher.publishEvent(PostingUpdatedActivity(posting, from, author)) })
        assertEquals(edits.first() to setOf(late.loginId), merged(EventType.ISSUE_BODY_CHANGED, edits) { from, to -> issue.body = to; publisher.publishEvent(IssueChangedActivity(issue, EventType.ISSUE_BODY_CHANGED, from, to, author)) })
    }

    private fun received(type: EventType, id: Long? = null) = notifications.findAll().filter { it.eventType == type && (id == null || it.resourceId == id.toString()) }.map { note -> note.receivers.map { it.loginId }.toSet() }
    private fun watch(user: dev.yona.domain.user.User, type: dev.yona.domain.enumeration.ResourceType, id: Long) = watches.save(dev.yona.domain.misc.Watch(user = user, resourceType = type, resourceId = id.toString()))

    @Test
    fun `풀 리퀘스트의 본문을 고치며 새로 부른 볼 수 있는 사람만 알림을 받는다 (I-205)`() {
        val project = given.project(); val author = given.manager(project); val before = given.manager(project); val late = given.manager(project); val watcher = given.manager(project); val outsider = given.user()
        val pr = given.pullRequest(project, author).also { it.body = "@${before.loginId} 처음" }; watch(watcher, dev.yona.domain.enumeration.ResourceType.PULL_REQUEST, pr.id!!); em.flush()
        fun edit(title: String?, body: String?) { assertEquals(true, workflow.update(pr, title, body, null, null, author)); em.flush() }
        edit("새 제목", null); edit(null, "@${before.loginId} 부르지 않고 고침"); assertEquals(emptyList(), received(EventType.PULL_REQUEST_BODY_CHANGED))
        edit(null, "@${before.loginId} @${late.loginId} @${outsider.loginId} @${author.loginId} 부름"); edit(null, "@${before.loginId} @${late.loginId} @${outsider.loginId} 곧바로 고침")
        assertEquals(listOf(setOf(late.loginId)), received(EventType.PULL_REQUEST_BODY_CHANGED))
    }

    @Test
    fun `REST로 자기 글을 고치면 새로 부른 사람만 받고 화면에서 알리지 않기로 하면 아무도 받지 않는다 (I-204)`() {
        val project = given.project(scope = ProjectScope.PUBLIC); val author = given.user(); val late = given.user(); val watcher = given.user()
        fun post() = postings.save(Posting(project = project, number = postings.count() + 1, title = "글", body = "처음", authorId = author.id, authorLoginId = author.loginId, createdDate = java.util.Date(), updatedDate = java.util.Date())).also { watch(watcher, dev.yona.domain.enumeration.ResourceType.BOARD_POST, it.id!!); em.flush() }
        fun edit(posting: Posting, body: String, notify: Boolean, mentioned: Boolean) { service.update(posting, author, dev.yona.domain.board.PostForm("글", body, false, false), notify, mentioned); em.flush() }
        edit(post(), "@${late.loginId} 조용히", notify = false, mentioned = false); edit(post(), "부르지 않음", notify = false, mentioned = true); assertEquals(emptyList(), received(EventType.POSTING_BODY_CHANGED))
        edit(post(), "@${late.loginId} 부름", notify = false, mentioned = true); assertEquals(listOf(setOf(late.loginId)), received(EventType.POSTING_BODY_CHANGED))
        // 모두에게 알린 뒤 곧바로 REST로 고치면 하나로 합쳐진다. 앞의 알림을 받기로 한 사람이 빠지지 않는다
        val both = post(); edit(both, "모두에게", notify = true, mentioned = false); edit(both, "@${late.loginId} 이어서", notify = false, mentioned = true)
        assertEquals(listOf(setOf(watcher.loginId, late.loginId)), received(EventType.POSTING_BODY_CHANGED, both.id))
        edit(both, "뺐다", notify = false, mentioned = true); assertEquals(listOf(setOf(watcher.loginId)), received(EventType.POSTING_BODY_CHANGED, both.id))
    }
}
