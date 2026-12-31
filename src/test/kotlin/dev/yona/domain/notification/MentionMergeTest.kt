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
}
