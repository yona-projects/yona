package dev.yona.domain.pullrequest

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.IssueListService
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.team.Team
import dev.yona.domain.team.TeamDirectory
import dev.yona.domain.team.TeamRepository
import dev.yona.domain.team.TeamUserRepository
import dev.yona.domain.user.User
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 리뷰 요청과 취소의 결과이다. */
enum class ReviewRequestResult {
    /** 요청했거나 취소했다 */
    CHANGED,

    /** 이미 대기 중인 사람을 또 요청했거나, 대기 중이 아닌 사람의 요청을 취소했다. 아무것도 바꾸지 않았다 */
    UNCHANGED,

    /** 요청 대상이 될 수 없다(작성자, 프로젝트를 읽을 수 없는 사람, 활성이 아닌 사용자) */
    NOT_CANDIDATE,

    /** 열린 풀 리퀘스트에만 요청할 수 있다 */
    NOT_OPEN
}

/**
 * 풀 리퀘스트의 리뷰를 사람에게 요청하고 취소한다. v1.6에 없는 추가 항목이다(로드맵 X-27, `decisions.md` D-37). 권한 확인(풀 리퀘스트 수정 권한)은 호출하는 쪽이 한다.
 *
 * 대기 중인 요청만 연결 테이블 `pull_request_review_request`에 저장하며([PullRequest.reviewRequests]) 이력은 타임라인 이벤트가 남긴다.
 * 요청 대상은 **그 프로젝트나 소속 조직에 속한 활성 사용자**이고(담당자 후보 규칙을 그대로 쓴다, [IssueListService.assignableUsers]) 작성자는 제외한다. 이미 리뷰한 사람도 다시 요청할 수 있다(GitHub의 다시 요청).
 * 요청하면 타임라인에 기록하고 요청받은 사람에게 알림과 웹훅을 보낸다. 취소는 타임라인에만 남긴다. 리뷰를 제출하면 [fulfil]이 요청을 말없이 지운다.
 * 팀에도 요청할 수 있다([requestTeam], X-44).
 * 새 커밋으로 오래된 승인이 해제되어도 자동으로 다시 요청하지 않는다.
 */
@Service
class PullRequestReviewRequestService(
    private val pullRequests: PullRequestRepository,
    private val events: PullRequestEventService,
    private val publisher: ApplicationEventPublisher,
    private val listService: IssueListService,
    private val directory: TeamDirectory,
    private val teams: TeamRepository,
    private val projects: dev.yona.domain.project.ProjectRepository,
    private val teamUsers: TeamUserRepository,
    private val organizations: OrganizationRepository,
    private val accessControl: AccessControl,
    private val entityManager: jakarta.persistence.EntityManager
) {

    companion object {
        /** 후보 검색이 돌려주는 최대 사람 수이다. */
        const val MAX_CANDIDATES = 20
    }

    /** [reviewer]에게 리뷰를 요청한다. */
    @Transactional
    fun request(pullRequest: PullRequest, reviewer: User, actor: User): ReviewRequestResult {
        entityManager.lockLatest(pullRequest)
        if (pullRequest.state != State.OPEN) return ReviewRequestResult.NOT_OPEN
        if (!isCandidate(pullRequest, reviewer)) return ReviewRequestResult.NOT_CANDIDATE
        if (pullRequest.reviewRequests.any { it.id == reviewer.id }) return ReviewRequestResult.UNCHANGED
        pullRequest.reviewRequests.add(reviewer)
        pullRequests.save(pullRequest)
        events.addReviewRequest(actor, pullRequest, requireNotNull(reviewer.loginId), requested = true)
        publisher.publishEvent(PullRequestChangedActivity(pullRequest, EventType.PULL_REQUEST_REVIEW_REQUESTED, null, reviewer.loginId, actor))
        return ReviewRequestResult.CHANGED
    }

    /** 대기 중인 [reviewer]의 요청을 취소한다. 알림은 보내지 않고 타임라인에만 남긴다. */
    @Transactional
    fun cancel(pullRequest: PullRequest, reviewer: User, actor: User): ReviewRequestResult {
        entityManager.lockLatest(pullRequest)
        if (!pullRequest.reviewRequests.removeIf { it.id == reviewer.id }) return ReviewRequestResult.UNCHANGED
        pullRequests.save(pullRequest)
        events.addReviewRequest(actor, pullRequest, requireNotNull(reviewer.loginId), requested = false)
        return ReviewRequestResult.CHANGED
    }

    /**
     * [team]에 리뷰를 요청한다(X-44, `architecture/team-stage-6.md` 2절). 팀 구성원 한 명이 리뷰를 제출하면 [fulfil]이 요청을 지운다. 알림은 이 풀 리퀘스트를 볼 수 있는 구성원에게 간다.
     */
    @Transactional
    fun requestTeam(pullRequest: PullRequest, team: Team, actor: User): ReviewRequestResult {
        entityManager.lockLatest(pullRequest)
        if (pullRequest.state != State.OPEN) return ReviewRequestResult.NOT_OPEN
        if (!teamsVisibleTo(pullRequest, actor) || reviewableTeams(pullRequest) { it.id == team.id }.isEmpty()) return ReviewRequestResult.NOT_CANDIDATE
        // 프로젝트를 다른 소유자에게 옮기는 요청이 끼어들면 남의 조직 팀의 요청이 남아 아무도 취소하지 못한다(I-163). 조직보다 먼저 잠근다(I-366)
        val projectId = requireNotNull(pullRequest.toProject?.id)
        if (projects.lockById(projectId) == 0) return ReviewRequestResult.NOT_CANDIDATE
        val project = projects.findById(projectId).get().also { entityManager.refresh(it) }
        // 팀을 지우는 요청이 확인과 저장 사이에 끼어들면 외래 키에 걸린다. 팀 삭제와 같은 행을 잠그고 다시 본다
        organizations.lockById(requireNotNull(team.organization?.id))
        if (!teams.existsById(requireNotNull(team.id))) return ReviewRequestResult.NOT_CANDIDATE
        if (project.organization?.id != team.organization?.id) return ReviewRequestResult.NOT_CANDIDATE
        if (pullRequest.teamReviewRequests.any { it.id == team.id }) return ReviewRequestResult.UNCHANGED
        pullRequest.teamReviewRequests.add(team)
        pullRequests.save(pullRequest)
        events.addReviewRequest(actor, pullRequest, team.path, requested = true)
        publisher.publishEvent(PullRequestChangedActivity(pullRequest, EventType.PULL_REQUEST_REVIEW_REQUESTED, null, team.path, actor))
        return ReviewRequestResult.CHANGED
    }

    /** 대기 중인 [team]의 요청을 취소한다. 알림은 보내지 않고 타임라인에만 남긴다. 팀을 볼 수 없는 [actor]는 요청할 수 없는 것처럼 취소할 수도 없다(I-121). */
    @Transactional
    fun cancelTeam(pullRequest: PullRequest, team: Team, actor: User): ReviewRequestResult {
        entityManager.lockLatest(pullRequest)
        if (!teamsVisibleTo(pullRequest, actor)) return ReviewRequestResult.NOT_CANDIDATE
        if (!pullRequest.teamReviewRequests.removeIf { it.id == team.id }) return ReviewRequestResult.UNCHANGED
        pullRequests.save(pullRequest)
        events.addReviewRequest(actor, pullRequest, team.path, requested = false)
        return ReviewRequestResult.CHANGED
    }

    /**
     * 리뷰를 요청할 수 있는 팀 가운데 이름이나 `조직/이름`에 [query]가 든 것이다. 이미 대기 중인 팀은 뺀다. 이름 순서이다. 팀을 볼 수 없는 [viewer](조직 밖의 작성자 등)에게는 비어 있다.
     */
    @Transactional(readOnly = true)
    fun teamCandidates(pullRequest: PullRequest, query: String, viewer: User?): List<Team> {
        if (!teamsVisibleTo(pullRequest, viewer)) return emptyList()
        val pending = pullRequest.teamReviewRequests.mapNotNull { it.id }.toSet()
        return reviewableTeams(pullRequest) { it.id !in pending && it.path.contains(query.trim(), ignoreCase = true) }.sortedBy { it.name.orEmpty().lowercase() }
    }

    /** [viewer]가 받는 프로젝트의 팀 이름을 알아도 되는지이다([TeamDirectory.visibleIn]). */
    fun teamsVisibleTo(pullRequest: PullRequest, viewer: User?): Boolean = directory.visibleIn(requireNotNull(pullRequest.toProject), viewer)

    /** 받는 프로젝트의 조직에서, 작성자가 아닌 활성 구성원 가운데 이 풀 리퀘스트를 볼 수 있는 사람이 한 명이라도 있는 팀이다. 볼 사람이 없는 팀에 요청하면 채워지지 않는다. 사람마다 권한을 조회하므로 [chosen]인 팀만 확인한다(I-206). */
    private fun reviewableTeams(pullRequest: PullRequest, chosen: (Team) -> Boolean): List<Team> {
        val rows = teamUsers.findOfOrganization(requireNotNull(pullRequest.toProject?.organization?.id)).filter { row -> row.team?.let(chosen) == true }
        val reads = accessControl.readerOf(pullRequest.asResource()); val known = HashMap<Long?, Boolean>()
        fun mayReview(user: User) = user.state == UserState.ACTIVE && user.id != pullRequest.contributor?.id && known.getOrPut(user.id) { reads(user) }
        // 한 사람만 찾으면 되므로 팀마다 볼 수 있는 첫 사람에서 멈춘다(I-310)
        return rows.groupBy { it.team?.id }.values.filter { members -> members.any { row -> row.user?.let(::mayReview) == true } }.mapNotNull { it.first().team }
    }

    /**
     * 리뷰를 제출한 [reviewer]와 그 사람이 든 팀의 대기 중인 요청을 말없이 지운다(리뷰 이벤트가 이미 타임라인에 있다). 요청의 행은 리뷰를 제출하는 쪽이 이미 잠갔다. 작성자는 리뷰어가 아니므로 작성자가 남긴
     * 의견은 팀의 요청을 채우지 않는다.
     */
    @Transactional
    fun fulfil(pullRequest: PullRequest, reviewer: User) {
        val alone = pullRequest.reviewRequests.removeIf { it.id == reviewer.id }
        val withTeam = reviewer.id != pullRequest.contributor?.id && pullRequest.teamReviewRequests.removeIf { teamUsers.findByTeamIdAndUserId(requireNotNull(it.id), requireNotNull(reviewer.id)) != null }
        if (alone || withTeam) pullRequests.save(pullRequest)
    }

    /**
     * [user]가 이 풀 리퀘스트의 리뷰 요청을 받을 수 있는지이다: 활성 사용자이고 작성자가 아니며 받는 프로젝트의 구성원이거나 소속 조직의 구성원이다
     * (비공개 조직 프로젝트는 조직 관리자만, 담당자 후보 규칙과 같다). 코드를 구성원에게만 연 프로젝트처럼 이 풀 리퀘스트를 볼 수 없는 사람은 요청받아도 리뷰하지 못하므로 뺀다(I-202).
     */
    @Transactional(readOnly = true)
    fun isCandidate(pullRequest: PullRequest, user: User): Boolean = candidateIds(pullRequest, listOf(user)).isNotEmpty()

    /** [people] 가운데 리뷰를 요청받을 수 있는 사람의 번호이다([isCandidate]). */
    @Transactional(readOnly = true)
    fun candidateIds(pullRequest: PullRequest, people: List<User>): Set<Long> {
        val possible = people.filter { it.state == UserState.ACTIVE && it.id != pullRequest.contributor?.id }
        if (possible.isEmpty()) return emptySet()
        val members = listService.assignableIds(requireNotNull(pullRequest.toProject))
        return accessControl.readersAmong(possible.filter { it.id in members }, pullRequest.asResource()).mapNotNullTo(HashSet()) { it.id }
    }

    /** 받는 프로젝트에 속한 사람들이다(프로젝트 구성원과 소속 조직 구성원). */
    private fun members(pullRequest: PullRequest): List<User> = listService.assignableUsers(requireNotNull(pullRequest.toProject), null, false)

    /**
     * 리뷰를 요청할 수 있는 사람을 이름이나 로그인 ID로 찾는다(최대 [limit]명, 이름 순서). 화면의 검색 상자는 빈 검색어에 목록을 보이지 않지만([listAll]이 `false`),
     * REST는 빈 검색어에 후보 전체를 돌려준다([listAll]이 `true`). 받는 프로젝트나 소속 조직에 속하고 이 풀 리퀘스트를 볼 수 있는 활성 사용자만 나오고 작성자와 이미 대기 중인 사람은 뺀다.
     * 요청하는 본인이 속해 있으면 후보에 들어간다(자기 자신에게도 요청할 수 있고 알림은 가지 않는다).
     */
    @Transactional(readOnly = true)
    fun candidates(pullRequest: PullRequest, query: String, viewer: User?, listAll: Boolean = false, limit: Int = MAX_CANDIDATES): List<User> {
        val trimmed = query.trim().lowercase()
        if (trimmed.isEmpty() && !listAll) return emptyList()
        val pending = pullRequest.reviewRequests.mapNotNull { it.id }.toSet()
        return members(pullRequest).filter {
            it.state == UserState.ACTIVE && it.id != pullRequest.contributor?.id && it.id !in pending &&
                (trimmed.isEmpty() || it.loginId.orEmpty().lowercase().contains(trimmed) || it.name.orEmpty().lowercase().contains(trimmed))
        }.asSequence().filter(accessControl.readerOf(pullRequest.asResource())).take(limit).toList() // 필요한 만큼 찾으면 멈춘다. 사람마다 권한을 조회한다(I-310)
    }
}
