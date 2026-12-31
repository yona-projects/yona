package dev.yona.domain.pullrequest

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ReviewVerdict
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Organization
import dev.yona.domain.project.Project
import dev.yona.domain.team.Team
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamRepository
import dev.yona.domain.user.User
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/** 팀에 리뷰를 요청하는 규칙을 검증한다(X-44 T6, `architecture/team-stage-6.md` 2절). */
@Transactional
class TeamReviewRequestTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: PullRequestReviewRequestService
    @Autowired private lateinit var reviews: PullRequestReviewService
    @Autowired private lateinit var search: PullRequestSearchService
    @Autowired private lateinit var events: PullRequestEventRepository
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var teams: TeamRepository
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var em: EntityManager

    private lateinit var organization: Organization
    private lateinit var project: Project
    private lateinit var manager: User
    private lateinit var author: User

    @BeforeEach
    fun prepare() {
        organization = given.organization(); project = given.project(organization, scope = ProjectScope.PUBLIC); manager = given.orgUser(organization).also { given.join(it, project, dev.yona.domain.enumeration.RoleType.MANAGER) }; author = given.orgUser(organization)
    }

    private fun crew(vararg people: User, name: String = "crew${System.nanoTime() % 1_000_000}"): Team = given.team(organization, name).also { team -> people.forEach { given.put(team, it) } }
    private fun pending(pr: PullRequest): Set<Long?> { em.flush(); em.clear(); return pullRequests.findById(pr.id!!).get().teamReviewRequests.map { it.id }.toSet() }
    private fun fresh(pr: PullRequest) = pullRequests.findById(pr.id!!).get()
    private fun trail(pr: PullRequest, type: EventType) = events.findByPullRequestIdOrderByCreatedAscIdAsc(pr.id!!).filter { it.eventType == type }

    @Test
    fun `팀에 요청하면 대기 중이 되고 타임라인에 남으며 또 요청해도 하나이고 취소하면 지워진다`() {
        val team = crew(given.orgUser(organization)); val pr = given.pullRequest(project, author)
        assertEquals(listOf(ReviewRequestResult.CHANGED, ReviewRequestResult.UNCHANGED), listOf(service.requestTeam(pr, team, manager), service.requestTeam(pr, team, manager)))
        assertEquals(setOf(team.id), pending(pr)); assertEquals(listOf("${organization.name}/${team.name}"), trail(pr, EventType.PULL_REQUEST_REVIEW_REQUESTED).map { it.newValue })
        assertEquals(listOf(ReviewRequestResult.CHANGED, ReviewRequestResult.UNCHANGED), listOf(service.cancelTeam(fresh(pr), team, manager), service.cancelTeam(fresh(pr), team, manager)))
        assertEquals(emptySet(), pending(pr)); assertEquals(listOf("${organization.name}/${team.name}"), trail(pr, EventType.PULL_REQUEST_REVIEW_UNREQUESTED).map { it.oldValue })
        val closed = given.pullRequest(project, author).also { it.state = State.CLOSED; pullRequests.save(it) }; assertEquals(ReviewRequestResult.NOT_OPEN, service.requestTeam(closed, team, manager))
    }

    @Test
    fun `볼 수 있는 구성원이 있는 그 조직의 팀에만 요청하고 후보에도 그 팀만 나온다`() {
        val secret = given.project(organization); val boss = given.orgUser(organization).also { given.join(it, secret, dev.yona.domain.enumeration.RoleType.MANAGER) }
        val able = crew(given.orgUser(organization), given.teammate(organization, secret, READ), name = "able"); val blind = crew(given.orgUser(organization), name = "blind"); val empty = crew(name = "empty"); val onlyAuthor = crew(boss, name = "onlyauthor")
        val locked = crew(given.teammate(organization, secret, READ).also { it.state = UserState.LOCKED }, name = "locked"); val foreign = given.team(given.organization(), "foreign").also { given.put(it, boss) }
        val pr = given.pullRequest(secret, boss)
        assertEquals(listOf(ReviewRequestResult.CHANGED) + List(5) { ReviewRequestResult.NOT_CANDIDATE }, listOf(able, blind, empty, onlyAuthor, locked, foreign).map { service.requestTeam(pr, it, boss) })
        val another = given.pullRequest(secret, boss)
        assertEquals(listOf("able"), service.teamCandidates(another, "", boss).map { it.name }.filter { it in setOf("able", "blind", "empty", "onlyauthor", "locked", "foreign") })
        assertEquals(listOf(listOf("able"), emptyList(), listOf("able")), listOf("ABL", "zzz", "${organization.name}/a").map { q -> service.teamCandidates(another, q, boss).map { it.name } })
        assertEquals(emptyList(), service.teamCandidates(pr, "able", boss), "이미 대기 중인 팀은 뺀다")
    }

    @Test
    fun `코드를 구성원에게만 열면 코드를 볼 수 있는 구성원이 있는 팀만 후보이다`() {
        project.isCodeAccessibleMemberOnly = true; val direct = crew(given.orgUser(organization), name = "direct").also { given.grant(it, project, READ) }; crew(given.orgUser(organization), name = "ordinary")
        em.flush(); assertEquals(listOf(direct.name), service.teamCandidates(given.pullRequest(project, author), "", manager).map { it.name })
    }

    @Test
    fun `팀 이름은 조직 사람과 프로젝트 관리자와 사이트 관리자에게만 후보로 나온다`() {
        val team = crew(given.orgUser(organization)); val outsideManager = given.manager(project); val stranger = given.user(); val pr = given.pullRequest(project, stranger)
        assertEquals(listOf(1, 1, 1, 0, 0), listOf(manager, outsideManager, given.siteAdmin(), stranger, null).map { service.teamCandidates(pr, team.name!!, it).size })
        assertEquals(ReviewRequestResult.NOT_CANDIDATE, service.requestTeam(pr, team, stranger))
    }

    @Test
    fun `팀 구성원이 리뷰하면 그 사람이 든 팀의 요청이 모두 지워지고 다른 사람과 작성자의 리뷰로는 남는다`() {
        val reviewer = given.orgUser(organization); val other = given.orgUser(organization); val a = crew(reviewer, author, name = "a1"); val b = crew(reviewer, name = "b1"); val c = crew(other, name = "c1"); val pr = given.pullRequest(project, author)
        for (team in listOf(a, b, c)) service.requestTeam(pr, team, manager); service.request(pr, reviewer, manager)
        reviews.submit(pr, manager, ReviewVerdict.COMMENTED, "팀에 없는 사람"); assertEquals(setOf(a.id, b.id, c.id), pending(pr))
        reviews.submit(fresh(pr), author, ReviewVerdict.COMMENTED, "작성자의 의견"); assertEquals(setOf(a.id, b.id, c.id), pending(pr))
        reviews.submit(fresh(pr), reviewer, ReviewVerdict.COMMENTED, "의견"); assertEquals(setOf(c.id), pending(pr)); assertEquals(emptyList(), fresh(pr).reviewRequests.toList())
        assertEquals(ReviewRequestResult.CHANGED, service.requestTeam(fresh(pr), a, manager), "다시 요청할 수 있다")
    }

    @Test
    fun `리뷰가 요청된 풀 리퀘스트를 찾으면 내가 든 팀의 것도 나오고 내가 만든 것은 나오지 않는다`() {
        val member = given.orgUser(organization); val team = crew(member, author); val pr = given.pullRequest(project, author); val mine = given.pullRequest(project, member); val none = given.pullRequest(project, author)
        for (each in listOf(pr, mine)) assertEquals(ReviewRequestResult.CHANGED, service.requestTeam(each, team, manager)); em.flush()
        fun found(user: User) = search.search(PullRequestSearchCondition(project = project, category = PullRequestCategory.OPEN, reviewRequestedId = user.id, reviewRequestedThroughTeams = true), 50).items.map { it.id }.toSet()
        assertEquals(listOf(setOf(pr.id), setOf(mine.id), emptySet()), listOf(member, author, manager).map { found(it) }); assertEquals(false, none.id in found(member))
    }

    @Autowired private lateinit var emf: jakarta.persistence.EntityManagerFactory

    @Test
    fun `풀 리퀘스트를 볼 수 없는 사람은 리뷰어 후보가 아니고 요청할 수도 없다 (I-202)`() {
        val closed = given.project(organization, scope = ProjectScope.PROTECTED).also { it.isCodeAccessibleMemberOnly = true }; val lead = given.manager(closed); val registered = given.orgUser(organization).also { given.join(it, closed) }
        val plain = given.orgUser(organization); val everywhere = given.teammate(organization, all = dev.yona.domain.team.TeamPermission.WRITE); val direct = given.teammate(organization, closed, dev.yona.domain.team.TeamPermission.READ); val pr = given.pullRequest(closed, given.manager(closed)); em.flush()
        val people = listOf(lead, registered, direct, plain, everywhere)
        assertEquals(listOf(true, true, true, false, false), people.map { person -> person.id in service.candidates(pr, person.loginId!!, lead).map { it.id } })
        assertEquals(List(3) { ReviewRequestResult.CHANGED } + List(2) { ReviewRequestResult.NOT_CANDIDATE }, people.map { service.request(fresh(pr), it, lead) })
    }

    @Test
    fun `팀을 찾거나 요청할 때 상관없는 팀의 사람까지 권한을 확인하지 않는다 (I-206)`() {
        val hidden = given.project(organization); val lead = given.manager(hidden); val wanted = given.team(organization, "wanted").also { team -> given.grant(team, hidden, dev.yona.domain.team.TeamPermission.READ); given.put(team, given.orgUser(organization)) }
        given.team(organization, "crowd").also { team -> given.grant(team, hidden, dev.yona.domain.team.TeamPermission.READ); repeat(20) { given.put(team, given.orgUser(organization)) } }; val pr = given.pullRequest(hidden, given.manager(hidden)); em.flush(); em.clear()
        val statistics = emf.unwrap(org.hibernate.SessionFactory::class.java).statistics.also { it.isStatisticsEnabled = true }
        try {
            fun queries(act: () -> Unit): Long { val before = statistics.prepareStatementCount; act(); return statistics.prepareStatementCount - before }
            val narrow = queries { assertEquals(listOf("wanted"), service.teamCandidates(fresh(pr), "wanted", lead).map { it.name }) }; val wide = queries { assertEquals(2, service.teamCandidates(fresh(pr), "", lead).size) }
            val one = queries { assertEquals(ReviewRequestResult.CHANGED, service.requestTeam(fresh(pr), wanted, lead)) }
            // 상관없는 20명까지 확인하면 100개를 넘는다. 데이터베이스에 따라 저장에 드는 질의의 수가 조금 다르다
            assertEquals(listOf(true, true), listOf(narrow < 25, one < 60), "검색 $narrow, 전체 $wide, 요청 $one")
        } finally { statistics.isStatisticsEnabled = false }
    }

    private fun <T> counted(act: () -> T): Triple<T, Long, Long> {
        em.flush(); em.clear(); val statistics = em.entityManagerFactory.unwrap(org.hibernate.SessionFactory::class.java).statistics; statistics.isStatisticsEnabled = true; statistics.clear()
        return try { val result = act(); Triple(result, statistics.prepareStatementCount, statistics.getEntityStatistics(User::class.java.name).loadCount) } finally { statistics.isStatisticsEnabled = false }
    }

    @Test
    fun `조직에 사람이 많아도 후보는 필요한 만큼만 권한을 확인한다 (I-310)`() {
        val closed = given.project(organization, scope = ProjectScope.PROTECTED); val pr = given.pullRequest(closed, author); val people = (1..40).map { given.orgUser(organization) }; crew(*people.toTypedArray(), name = "큰팀")
        val (found, queries) = counted { service.candidates(fresh(pr), "tm", null, limit = 3).size }; assertEquals(3, found); assertEquals(true, queries < 40, "질의 ${queries}개")
        val (teams, teamQueries) = counted { service.teamCandidates(fresh(pr), "", em.find(User::class.java, manager.id)).map { it.name } }; assertEquals(listOf<String?>("큰팀"), teams); assertEquals(true, teamQueries < 40, "질의 ${teamQueries}개")
    }

    @Test
    fun `몇 사람이 후보인지 물을 때 조직의 사람을 모두 읽지 않는다 (I-314)`() {
        val pr = given.pullRequest(project, author); val people = (1..20).map { given.orgUser(organization) }; val stranger = given.user()
        val (ids, _, loaded) = counted { service.candidateIds(fresh(pr), listOf(people.first().id!!, stranger.id!!).map { em.find(User::class.java, it) }) }
        assertEquals(setOf(people.first().id!!), ids); assertEquals(true, loaded < 10, "사용자 ${loaded}명")
    }
}
