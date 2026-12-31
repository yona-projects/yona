package dev.yona.domain.notification

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.misc.Unwatch
import dev.yona.domain.misc.UnwatchRepository
import dev.yona.domain.pullrequest.PullRequestReviewRequestService
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamRepository
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/** 팀에 리뷰를 요청하면 누가 알림을 받는지 검증한다(X-44 T6, `architecture/team-stage-6.md` 2절). */
@Transactional
class TeamReviewNotificationTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: PullRequestReviewRequestService
    @Autowired private lateinit var notifications: NotificationEventRepository
    @Autowired private lateinit var unwatches: UnwatchRepository
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var teams: TeamRepository
    @Autowired private lateinit var em: EntityManager

    @Test
    fun `볼 수 있는 활성 구성원이 받고 요청한 사람과 작성자와 구독을 해제한 사람은 받지 않으며 멘션 알림을 끈 팀도 받는다`() {
        val organization = given.organization(); val project = given.project(organization); val author = given.orgUser(organization).also { given.join(it, project) }; val actor = given.orgUser(organization).also { given.join(it, project) }
        val able = given.teammate(organization, project, READ); val muted = given.teammate(organization, project, READ); val locked = given.teammate(organization, project, READ).also { it.state = UserState.LOCKED }; val blind = given.orgUser(organization)
        val team = given.team(organization, "reviewers").also { it.notificationsEnabled = false; teams.save(it); for (person in listOf(able, muted, locked, blind, author, actor)) given.put(it, person) }
        val pr = given.pullRequest(project, author); unwatches.save(Unwatch(user = muted, resourceType = ResourceType.PULL_REQUEST, resourceId = pr.id.toString())); em.flush()
        service.requestTeam(pr, team, actor); em.flush()
        val note = notifications.findAll().single { it.eventType == EventType.PULL_REQUEST_REVIEW_REQUESTED && it.resourceId == pr.id.toString() }
        assertEquals(setOf(able.loginId), note.receivers.map { it.loginId }.toSet()); assertEquals("${organization.name}/reviewers", note.newValue)
    }
}
