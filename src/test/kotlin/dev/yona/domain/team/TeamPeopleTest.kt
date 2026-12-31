package dev.yona.domain.team

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RequestState
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.issue.IssueSharerRepository
import dev.yona.domain.issue.IssueSharerService
import dev.yona.domain.misc.Unwatch
import dev.yona.domain.misc.UnwatchRepository
import dev.yona.domain.misc.Watch
import dev.yona.domain.misc.WatchRepository
import dev.yona.domain.notification.NotificationEventRepository
import dev.yona.domain.notification.ProjectMemberRequestEvent
import dev.yona.domain.project.Project
import dev.yona.domain.pullrequest.PullRequestReviewRuleNoticeActivity
import dev.yona.domain.team.TeamPermission.ADMIN
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamPermission.WRITE
import dev.yona.domain.user.User
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/** 팀으로 들어온 사람을 구성원이나 관리자처럼 대하는 곳을 검증한다(`decisions.md` D-173). */
@Transactional
class TeamPeopleTest : AbstractIntegrationTest() {

    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var sharing: IssueSharerService
    @Autowired private lateinit var sharers: IssueSharerRepository
    @Autowired private lateinit var publisher: ApplicationEventPublisher
    @Autowired private lateinit var notifications: NotificationEventRepository
    @Autowired private lateinit var watches: WatchRepository
    @Autowired private lateinit var unwatches: UnwatchRepository
    @Autowired private lateinit var em: EntityManager

    @Test
    fun `프로젝트에 공유하면 쓰기 이상의 팀도 공유받고 팀을 볼 수 없는 사람이 공유하면 등록된 구성원만 받는다 (I-86)`() {
        val organization = given.organization(); val shared = given.project(organization, scope = ProjectScope.PUBLIC); val registered = given.user().also { given.join(it, shared) }
        val write = given.teammate(organization, shared, WRITE); val everywhere = given.teammate(organization, all = ADMIN); given.teammate(organization, shared, READ); given.orgUser(organization); given.team(organization).also { given.put(it, registered); given.grant(it, shared, WRITE) }
        fun after(actor: User, add: Boolean = true, issue: dev.yona.domain.issue.Issue = given.issue(given.project())) = issue.also { em.flush(); sharing.changeByProject(it, actor, shared.id!!, add); em.flush() }.let { row -> row to sharers.findAll().filter { it.issue?.id == row.id }.map { it.loginId }.sortedBy { it } }
        val (issue, inside) = after(given.orgUser(organization)); assertEquals(listOf(registered, write, everywhere).map { it.loginId }.sortedBy { it }, inside)
        assertEquals(listOf(registered.loginId), after(given.user()).second); assertEquals(emptyList(), after(given.siteAdmin(), add = false, issue = issue).second)
    }

    private fun watching(user: User, project: Project) = user.also { watches.save(Watch(user = it, resourceType = ResourceType.PROJECT, resourceId = project.id.toString())) }
    private fun received(type: EventType) = notifications.findAll().filter { it.eventType == type }.flatMap { note -> note.receivers.map { it.loginId } }.sortedBy { it }

    @Test
    fun `가입 신청은 프로젝트를 지켜보는 관리 팀의 사람도 받는다 (I-87)`() {
        val organization = given.organization(); val project = given.project(organization); val manager = watching(given.manager(project), project); val admin = watching(given.teammate(organization, project, ADMIN), project); val everywhere = watching(given.teammate(organization, all = ADMIN), project)
        given.teammate(organization, project, ADMIN); watching(given.teammate(organization, project, WRITE), project); watching(given.teammate(organization, project, READ), project)
        watching(given.teammate(organization, project, ADMIN), project).also { unwatches.save(Unwatch(user = it, resourceType = ResourceType.PROJECT, resourceId = project.id.toString())) }
        given.team(organization).also { given.put(it, manager); given.grant(it, project, ADMIN) }; val applicant = given.orgUser(organization); em.flush()
        publisher.publishEvent(ProjectMemberRequestEvent(project, applicant, RequestState.REQUEST, applicant)); em.flush()
        assertEquals(listOf(manager, admin, everywhere).map { it.loginId }.sortedBy { it }, received(EventType.MEMBER_ENROLL_REQUEST))
    }

    @Test
    fun `리뷰 규칙의 안내는 관리 팀의 사람도 받는다 (I-87)`() {
        val organization = given.organization(); val project = given.project(organization); val manager = given.manager(project); val admin = given.teammate(organization, project, ADMIN); given.teammate(organization, project, WRITE); val author = given.orgUser(organization, RoleType.ORG_MEMBER).also { given.join(it, project) }
        val pr = given.pullRequest(project, author); em.flush()
        publisher.publishEvent(PullRequestReviewRuleNoticeActivity(pr)); em.flush()
        assertEquals(listOf(manager, admin, author).map { it.loginId }.sortedBy { it }, received(EventType.PULL_REQUEST_REVIEW_RULE_NOTICE))
    }

    @Test
    fun `팀을 볼 수 없는 사람이 프로젝트의 공유를 거두어도 팀으로 들어온 공유자가 남지 않고 공유자가 아니던 사람의 이력은 없다 (I-274)`() {
        val organization = given.organization(); val shared = given.project(organization, scope = ProjectScope.PUBLIC); val registered = given.user().also { given.join(it, shared) }; given.teammate(organization, shared, WRITE)
        val issue = given.issue(given.project()); sharing.changeByProject(issue, given.orgUser(organization), shared.id!!, true); val late = given.teammate(organization, shared, WRITE); em.flush()
        assertEquals(2, sharers.findAll().count { it.issue?.id == issue.id }); assertEquals(true, registered.id != late.id)
        sharing.changeByProject(issue, given.user(), shared.id!!, false); em.flush()
        assertEquals(emptyList(), sharers.findAll().filter { it.issue?.id == issue.id }.map { it.loginId })
        assertEquals(0, em.createQuery("select count(e) from IssueEvent e where e.issue.id = :issue and e.oldValue = :login", java.lang.Long::class.java).setParameter("issue", issue.id).setParameter("login", late.loginId).singleResult.toInt())
    }
}
