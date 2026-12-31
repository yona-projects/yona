package dev.yona.domain.pullrequest

import dev.yona.domain.enumeration.State
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor
import org.springframework.data.jpa.repository.Query

/** 풀 리퀘스트 저장소이다. */
interface PullRequestRepository : JpaRepository<PullRequest, Long>, JpaSpecificationExecutor<PullRequest> {

    /** [projectId]가 받은 풀 리퀘스트를 담당한 사람들이다. */
    @org.springframework.data.jpa.repository.Query("select distinct a from PullRequest p join p.assignees a where p.toProject.id = :projectId")
    fun findAssignees(@org.springframework.data.repository.query.Param("projectId") projectId: Long): List<dev.yona.domain.user.User>

    /** [id]번 요청이 지금 데이터베이스에 저장된 상태이다. 이미 읽어 둔 엔티티의 값이 아니라 다시 조회한 값이다. */
    @Query("select p.state from PullRequest p where p.id = :id")
    fun findStateById(id: Long): State?

    /** [id]번 요청의 병합 중 표시만 바꾼다. 앞서 읽은 엔티티를 통째로 저장하면 그사이 병합 검사가 해제한 승인이 되살아난다(A-714). */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("update PullRequest p set p.isMerging = :merging where p.id = :id")
    fun updateMerging(id: Long, merging: Boolean): Int

    /** [id]번 요청을 받는 프로젝트의 번호이다. */
    @Query("select p.toProject.id from PullRequest p where p.id = :id")
    fun findToProjectIdById(id: Long): Long?

    /** 켜져 있는 병합 중 표시를 모두 끄고, 바꾼 행의 수를 돌려준다. */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("update PullRequest p set p.isMerging = false where p.isMerging = true")
    fun clearMerging(): Int

    /** `refs/`로 시작하지 않는 보내는 브랜치의 이름 앞에 `refs/heads/`를 붙이고, 바꾼 행의 수를 돌려준다. `HEAD`와 빈 이름은 그대로 둔다. */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("update PullRequest p set p.fromBranch = concat('refs/heads/', p.fromBranch) where p.fromBranch not like 'refs/%' and p.fromBranch <> 'HEAD' and p.fromBranch <> ''")
    fun completeFromBranches(): Int

    /** `refs/`로 시작하지 않는 받는 브랜치의 이름 앞에 `refs/heads/`를 붙이고, 바꾼 행의 수를 돌려준다. `HEAD`와 빈 이름은 그대로 둔다. */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("update PullRequest p set p.toBranch = concat('refs/heads/', p.toBranch) where p.toBranch not like 'refs/%' and p.toBranch <> 'HEAD' and p.toBranch <> ''")
    fun completeToBranches(): Int

    /** [projectId]번 프로젝트가 받은 풀 리퀘스트의 가장 큰 번호이다. 하나도 없으면 `null`이다. */
    @Query("select max(p.number) from PullRequest p where p.toProject.id = :projectId")
    fun findMaxNumber(projectId: Long): Long?

    /** 받는 프로젝트와 번호로 풀 리퀘스트를 조회한다 (v1.6 `PullRequest.findOne`). */
    fun findByToProjectIdAndNumber(projectId: Long, number: Long): PullRequest?

    /** [projectId]번 프로젝트가 보낸 풀 리퀘스트를 받는 프로젝트들이다. */
    @Query("select p from Project p where p.id in (select r.toProject.id from PullRequest r where r.fromProject.id = :projectId)")
    fun findReceivingProjects(projectId: Long): List<dev.yona.domain.project.Project>

    /** 받는 프로젝트가 받은 풀 리퀘스트를 [pageable]의 정렬과 크기로 조회한다 (v1.6 `PullRequest.findRecentlyReceived`). */
    fun findByToProjectId(projectId: Long, pageable: org.springframework.data.domain.Pageable): List<PullRequest>

    /** 받는 프로젝트가 받은 지정한 상태의 풀 리퀘스트를 [pageable]의 정렬과 크기로 조회한다 (v1.6 `PullRequest.findRecentlyReceivedOpen`). */
    fun findByToProjectIdAndState(projectId: Long, state: State, pageable: org.springframework.data.domain.Pageable): List<PullRequest>

    /** 받는 프로젝트 기준으로 지정한 상태의 풀 리퀘스트 개수를 센다 (v1.6 `PullRequest.countOpenedPullRequests`). */
    fun countByToProjectIdAndState(projectId: Long, state: State): Long

    /**
     * 보내는 프로젝트의 [branches]에서 나간 풀 리퀘스트 가운데 브랜치마다 가장 최근(번호가 큰) 것이다. 받는 프로젝트는 [toProjectIds] 중 하나이다
     * (v1.6 `PullRequest.findTheLatestOneFrom`). 받는 프로젝트가 여럿이고 번호가 같으면 먼저 만든 것이다.
     * 데이터베이스의 정렬 규칙이 대소문자를 무시해도 이름이 그대로 같은 것만 돌려준다.
     */
    fun findLatestFromBranches(projectId: Long, branches: Collection<String>, toProjectIds: Collection<Long>): List<PullRequest> {
        val wanted = branches.toSet()
        val latest = findNumbersFromBranches(projectId, wanted, toProjectIds).filter { it.branch in wanted }.groupBy { it.branch }.values.map { rows -> rows.maxBy { it.number ?: 0L }.id }
        return if (latest.isEmpty()) emptyList() else findAllById(latest)
    }

    /** [findLatestFromBranches]가 고를 후보이다. 엔티티를 읽지 않고 번호와 브랜치만 읽는다. */
    @Query("select p.id as id, p.fromBranch as branch, p.number as number from PullRequest p where p.fromProject.id = :projectId and p.fromBranch in :branches and p.toProject.id in :toProjectIds order by p.id")
    fun findNumbersFromBranches(projectId: Long, branches: Collection<String>, toProjectIds: Collection<Long>): List<BranchNumber>

    /** 풀 리퀘스트의 번호와 보내는 브랜치이다. */
    interface BranchNumber {
        val id: Long
        val branch: String?
        val number: Long?
    }

    /** 보내는 프로젝트의 브랜치에서 나간 풀 리퀘스트 중 [states] 상태인 것이다 (v1.6 `PullRequest.findByFromProjectAndBranch`는 열림과 거절됨). 데이터베이스의 정렬 규칙이 대소문자를 무시해도 이름이 그대로 같은 것만 돌려준다. */
    fun findByFromProjectIdAndFromBranchAndStateIn(projectId: Long, branch: String, states: Collection<State>): List<PullRequest> =
        findSentFrom(projectId, branch, states).filter { it.fromBranch == branch }

    /** [findByFromProjectIdAndFromBranchAndStateIn]의 질의이다. 이름의 대소문자까지 같은지는 확인하지 않는다. */
    @Query("select r from PullRequest r where r.fromProject.id = :projectId and r.fromBranch = :branch and r.state in :states order by r.id")
    fun findSentFrom(projectId: Long, branch: String, states: Collection<State>): List<PullRequest>

    /** 같은 두 프로젝트의 같은 두 브랜치 사이에 [state] 상태인 요청이다 (v1.6 `findDuplicatedPullRequest`). 데이터베이스의 정렬 규칙이 대소문자를 무시해도 이름이 그대로 같은 것만 돌려준다. */
    fun findFirstByFromProjectIdAndFromBranchAndToProjectIdAndToBranchAndState(
        fromProjectId: Long, fromBranch: String, toProjectId: Long, toBranch: String, state: State
    ): PullRequest? = findSentFrom(fromProjectId, fromBranch, listOf(state)).firstOrNull { it.fromBranch == fromBranch && it.toProject?.id == toProjectId && it.toBranch == toBranch }

    /**
     * 프로젝트의 브랜치와 관련된 아직 끝나지 않은 요청이다. 그 프로젝트의 브랜치에서 보낸 요청과 그 브랜치로 받는 요청 가운데 닫힘, 병합이 아닌 것이다
     * (v1.6 `PullRequest.findRelatedPullRequests`). 데이터베이스의 정렬 규칙이 대소문자를 무시해도 이름이 그대로 같은 것만 돌려준다.
     */
    fun findRelated(projectId: Long, branch: String): List<PullRequest> = findRelatedCandidates(projectId, branch).filter {
        (it.fromProject?.id == projectId && it.fromBranch == branch) || (it.toProject?.id == projectId && it.toBranch == branch)
    }

    /** [findRelated]의 질의이다. 이름의 대소문자까지 같은지는 확인하지 않는다. */
    @org.springframework.data.jpa.repository.Query(
        "select r from PullRequest r where ((r.fromProject.id = :projectId and r.fromBranch = :branch) or (r.toProject.id = :projectId and r.toBranch = :branch)) " +
            "and r.state <> dev.yona.domain.enumeration.State.CLOSED and r.state <> dev.yona.domain.enumeration.State.MERGED order by r.id"
    )
    fun findRelatedCandidates(projectId: Long, branch: String): List<PullRequest>
}
