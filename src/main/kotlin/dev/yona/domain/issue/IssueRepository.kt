package dev.yona.domain.issue

import dev.yona.domain.enumeration.State
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

/** 초안이 아닌 이슈의 조건이다. 예전에는 초안의 상태가 열림이나 닫힘으로 바뀔 수 있었으므로 상태만으로는 초안을 거를 수 없다. */
private const val NOT_DRAFT = "(i.isDraft is null or i.isDraft = false)"

/** 이슈 저장소이다. 상태를 받는 조회와 개수는 초안을 뺀다. */
interface IssueRepository : JpaRepository<Issue, Long> {

    /** 프로젝트 안의 번호로 이슈를 조회한다 (v1.6 `Issue.findByNumber`). */
    fun findByProjectIdAndNumber(projectId: Long, number: Long): Issue?

    /** 프로젝트의 이슈를 번호 순서로 조회한다 (프로젝트 내보내기). */
    fun findByProjectIdOrderByIdAsc(projectId: Long): List<Issue>

    /**
     * 사용자가 담당자인 이슈 중 지정한 상태의 개수를 센다.
     * v1.6 `Issue.countOpenIssuesByUser`는 `assignee.user.id`와 `state = OPEN`으로 센다.
     */
    @Query("select count(i) from Issue i where i.assignee.user.id = :userId and i.state = :state and $NOT_DRAFT")
    fun countByAssigneeUserIdAndState(userId: Long, state: State): Long

    /** 프로젝트에서 지정한 상태의 이슈를 조건에 따라 읽는다. 초안은 빠진다. */
    @Query("select i from Issue i where i.project.id = :projectId and i.state = :state and $NOT_DRAFT")
    fun findByProjectIdAndState(projectId: Long, state: State, pageable: org.springframework.data.domain.Pageable): List<Issue>

    /** 프로젝트에서 가장 최근에 만든 이슈이다. 상태와 초안을 가리지 않는다 (v1.6 `Issue.findRecentlyCreated`). */
    fun findByProjectId(projectId: Long, pageable: org.springframework.data.domain.Pageable): List<Issue>

    /** 담당자가 없는 지정한 상태의 이슈 수이다 (v1.6 `countOpenIssuesByAssignee(project, null)`). */
    @Query("select count(i) from Issue i where i.project.id = :projectId and i.assignee is null and i.state = :state and $NOT_DRAFT")
    fun countByProjectIdAndAssigneeIsNullAndState(projectId: Long, state: State): Long

    /** 마일스톤이 없는 지정한 상태의 이슈 수이다 (v1.6 `countOpenIssuesByMilestone(project, null)`). */
    @Query("select count(i) from Issue i where i.project.id = :projectId and i.milestone is null and i.state = :state and $NOT_DRAFT")
    fun countByProjectIdAndMilestoneIsNullAndState(projectId: Long, state: State): Long

    /** 담당자(프로젝트의 담당자 행)마다 지정한 상태의 이슈 수를 `(담당자 번호, 수)`로 센다. 하위 이슈도 세고, 이슈가 없는 담당자는 빠진다 (v1.6 `Issue.countOpenIssuesByAssignee`). */
    @Query("select i.assignee.id, count(i) from Issue i where i.project.id = :projectId and i.assignee is not null and i.state = :state and $NOT_DRAFT group by i.assignee.id")
    fun countGroupedByAssignee(projectId: Long, state: State): List<Array<Any>>

    /** 마일스톤마다 지정한 상태의 이슈 수를 `(마일스톤 번호, 수)`로 센다. 이슈가 없는 마일스톤은 빠진다 (v1.6 `Issue.countOpenIssuesByMilestone`). */
    @Query("select i.milestone.id, count(i) from Issue i where i.project.id = :projectId and i.milestone is not null and i.state = :state and $NOT_DRAFT group by i.milestone.id")
    fun countGroupedByMilestone(projectId: Long, state: State): List<Array<Any>>

    /** 라벨마다 지정한 상태의 이슈 수를 `(라벨 번호, 수)`로 센다. 이슈가 없는 라벨은 빠진다 (v1.6 `Issue.countOpenIssuesByLabel`). */
    @Query("select l.id, count(i) from Issue i join i.labels l where i.project.id = :projectId and i.state = :state and $NOT_DRAFT group by l.id")
    fun countGroupedByLabel(projectId: Long, state: State): List<Array<Any>>

    /** 프로젝트에서 하위 이슈를 포함해 지정한 상태인 이슈 수이다. 담당자별 비율의 분모에 쓴다(R-68-1). */
    @Query("select count(i) from Issue i where i.project.id = :projectId and i.state = :state and $NOT_DRAFT")
    fun countByProjectIdAndState(projectId: Long, state: State): Long

    /** 프로젝트의 최상위 이슈(부모가 없는 이슈) 중 지정한 상태의 개수이다 (v1.6 `Issue.countIssues`). */
    @Query("select count(i) from Issue i where i.project.id = :projectId and i.parent is null and i.state = :state and $NOT_DRAFT")
    fun countByProjectIdAndParentIsNullAndState(projectId: Long, state: State): Long

    /** 프로젝트의 최상위 이슈 중 초안을 뺀 개수이다 (v1.6 `Issue.countIssues(projectId, State.ALL)`). */
    @Query("select count(i) from Issue i where i.project.id = :projectId and i.parent is null and i.state <> :state and $NOT_DRAFT")
    fun countByProjectIdAndParentIsNullAndStateNot(projectId: Long, state: State): Long

    /** 마일스톤에 속한 이슈 중 지정한 상태의 개수이다 (v1.6 `Milestone.getNumOpenIssues`, `getNumClosedIssues`). */
    @Query("select count(i) from Issue i where i.milestone.id = :milestoneId and i.state = :state and $NOT_DRAFT")
    fun countByMilestoneIdAndState(milestoneId: Long, state: State): Long

    /** 마일스톤마다 상태별 이슈 수를 센다. 한 줄은 마일스톤 번호, 상태, 개수이다. 초안은 빠진다. */
    @Query("select i.milestone.id, i.state, count(i) from Issue i where i.milestone.id in :milestoneIds and $NOT_DRAFT group by i.milestone.id, i.state")
    fun countByMilestoneIds(milestoneIds: Collection<Long>): List<Array<Any>>

    /** 마일스톤에 속한 열린 이슈와 닫힌 이슈를 번호 순으로 읽는다. 한 줄은 이슈 번호(행), 마일스톤 번호, 상태, 이슈 번호, 제목, 담당자 이름이다. 본문은 읽지 않는다. */
    @Query("select i.id, i.milestone.id, i.state, i.number, i.title, u.name from Issue i left join i.assignee a left join a.user u where i.milestone.id in :milestoneIds and i.state in (dev.yona.domain.enumeration.State.OPEN, dev.yona.domain.enumeration.State.CLOSED) and $NOT_DRAFT order by i.id")
    fun findSummariesByMilestoneIds(milestoneIds: Collection<Long>): List<Array<Any?>>

    /** 마일스톤에 속한 이슈에 붙은 라벨이다. 한 줄은 이슈 번호(행)와 라벨이다. */
    @Query("select i.id, l from Issue i join i.labels l where i.milestone.id in :milestoneIds")
    fun findLabelsByMilestoneIds(milestoneIds: Collection<Long>): List<Array<Any>>

    /** 마일스톤에 속한 모든 이슈를 번호 내림차순으로 조회한다 (v1.6 `Milestone.sortedByNumberOfIssue`). */
    fun findByMilestoneIdOrderByNumberDesc(milestoneId: Long): List<Issue>

    /** 마일스톤을 지울 때 속한 이슈의 마일스톤을 비운다. */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update Issue i set i.milestone = null where i.milestone.id = :milestoneId")
    fun clearMilestone(milestoneId: Long): Int

    /**
     * 사용자가 담당했거나 작성한 이슈 중 [from] 이후에 갱신된 것을 최근 갱신 순으로 조회한다. 같은 시각이면 상태 순이다
     * (v1.6 `Issue.findRecentlyIssuesByDaysAgo`).
     */
    @Query("select i from Issue i left join i.assignee a where (a.user.id = :userId or i.authorId = :userId) and i.updatedDate >= :from order by i.updatedDate desc, i.state asc, i.id asc")
    fun findRecentlyByUser(userId: Long, from: java.util.Date): List<Issue>
}
