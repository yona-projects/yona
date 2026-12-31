package dev.yona.domain.user

import dev.yona.access.ReadCondition
import dev.yona.access.ReadConditions
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.State
import dev.yona.domain.issue.Issue
import dev.yona.domain.pullrequest.PullRequest
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * 사용자 페이지에 보일 최근 이슈와 풀 리퀘스트를 읽는다. 보는 사람이 읽을 수 있는 것만 데이터베이스에서 골라 정해진 개수까지만 읽으므로, 활동이 많은 사용자의 페이지도 이력 전체를 메모리에
 * 올리지 않는다. 읽은 뒤에 거르면 읽을 수 없는 것이 자리를 차지해 보일 것이 빠진다.
 */
@Component
class RecentActivityQueries(private val entityManager: EntityManager, private val readConditions: ReadConditions) {

    /**
     * 사용자가 담당했거나 작성한 이슈 중 [from] 이후에 갱신되었고 [viewer]가 읽을 수 있는 프로젝트의 것을 최근 갱신 순으로 [limit]개까지 읽는다. 같은 시각이면 상태 순이다. 초안은 뺀다
     * (v1.6 `Issue.findRecentlyIssuesByDaysAgo`).
     */
    @Transactional(readOnly = true)
    fun issues(userId: Long, from: Date, viewer: User?, limit: Int): List<Issue> {
        val readable = viewer?.let { readConditions.project(it, "i.project") } ?: publicOnly("i.project.projectScope = :readPublic")
        return entityManager.createQuery(
            "select i from Issue i left join i.assignee a where (a.user.id = :userId or i.authorId = :userId) and i.updatedDate >= :from and (i.isDraft is null or i.isDraft = false) " +
                "and (i.state is null or i.state <> :draft) and ${readable.clause} order by i.updatedDate desc, i.state asc, i.id asc", Issue::class.java
        ).setParameter("userId", userId).setParameter("from", from).setParameter("draft", State.DRAFT).setMaxResults(limit).also { readable.bind(it) }.resultList
    }

    /**
     * 사용자가 보낸 열린 풀 리퀘스트 중 [from] 이후에 갱신되었고 [viewer]가 볼 수 있는 것을 최근 갱신 순으로 [limit]개까지 읽는다. 코드를 구성원에게만 연 프로젝트의 것은 구성원과 직접 추가한 팀의 사람과 사이트 관리자에게만 보인다
     * (v1.6 `PullRequest.findOpendPullRequestsByDaysAgo`는 이름과 달리 상태를 가리지 않아 닫힌 것과 병합된 것도 나왔다, R-48-3).
     */
    @Transactional(readOnly = true)
    fun pullRequests(userId: Long, from: Date, viewer: User?, limit: Int): List<PullRequest> {
        val readable = viewer?.let { readConditions.pullRequestProject(it, "r.toProject") }
            ?: publicOnly("r.toProject.projectScope = :readPublic and (r.toProject.isCodeAccessibleMemberOnly is null or r.toProject.isCodeAccessibleMemberOnly = false)")
        return entityManager.createQuery(
            "select r from PullRequest r where r.contributor.id = :userId and r.state = :open and r.updated >= :from and ${readable.clause} order by r.updated desc, r.id asc", PullRequest::class.java
        ).setParameter("userId", userId).setParameter("from", from).setParameter("open", State.OPEN).setMaxResults(limit).also { readable.bind(it) }.resultList
    }

    /** 익명이 읽을 수 있는 공개 프로젝트의 조건이다. 익명 접근을 막은 사이트의 판정은 부르는 쪽이 권한 검사로 한다. */
    private fun publicOnly(clause: String) = ReadCondition("($clause)", mapOf("readPublic" to ProjectScope.PUBLIC))
}
