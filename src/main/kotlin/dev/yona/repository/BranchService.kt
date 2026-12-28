package dev.yona.repository

import dev.yona.domain.project.Project
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
import org.springframework.stereotype.Service
import java.util.Date

/**
 * 브랜치 한 줄이다. v1.6 `playRepository.GitBranch`에 해당한다.
 *
 * @property name 참조 전체 이름(`refs/heads/master`)
 * @property shortName 화면에 보여 줄 이름. `refs/heads/` 접두어를 뗀다
 * @property headCommitId 머리 커밋 전체 번호
 * @property headCommitShortId 머리 커밋 7자리 번호
 * @property committerDate 머리 커밋의 커밋 시각
 * @property pullRequest 이 브랜치에서 나간 가장 최근 풀 리퀘스트. 없으면 `null`
 */
data class BranchInfo(
    val name: String, val shortName: String, val headCommitId: String, val headCommitShortId: String, val committerDate: Date, val pullRequest: PullRequest?
)

/**
 * 브랜치 목록과 삭제를 맡는다. v1.6 `GitRepository.getBranches`, `getHeadBranch`, `deleteBranch`에 해당한다(목록은 브랜치만, D-30).
 * 읽기와 삭제는 [RefReader]가 맡고([VcsBackends]가 프로젝트의 종류로 고른다), 이 서비스는 풀 리퀘스트를 더하고 지표를 쓴다.
 */
@Service
class BranchService(
    private val backends: VcsBackends,
    private val pullRequests: PullRequestRepository,
    private val metrics: dev.yona.observability.VcsMetrics
) {

    private fun refs(project: Project) = backends.refs(project.vcs)

    /**
     * `refs/heads/` 아래의 브랜치만 머리 커밋이 최근인 순서로 모은다.
     *
     * v1.6 `getBranches`는 태그와 원격 참조(`refs/remotes/` 아래)까지 "브랜치"로 모았다. 태그와 원격 참조는 브랜치 화면과 풀 리퀘스트의
     * 출발, 도착 목록에서 의미가 없어(`decisions.md` D-30) 이 함수의 결과에서 뺀다. 태그와 원격 참조를 포함한 이름은 [RepositoryService.refNames]를 쓴다.
     */
    fun branches(project: Project, original: Project? = null): List<BranchInfo> = metrics.operation(project.vcs, "branches") { infos(project, original, refs(project).branches(project)) }

    /** 기본 브랜치(`HEAD`가 가리키는 브랜치)이다. 저장소가 비어 `HEAD`를 풀 수 없으면 `null`이다. */
    fun headBranch(project: Project, original: Project? = null): BranchInfo? = refs(project).headBranch(project)?.let { infos(project, original, listOf(it)).single() }

    /** [branchName](`refs/heads/…`)이 [branches] 목록에 있으면 `true`이다. 이름 그대로 견주며 풀 리퀘스트는 읽지 않는다. */
    fun exists(project: Project, branchName: String): Boolean = refs(project).branches(project).any { it.name == branchName }

    /** 브랜치를 지운다(병합 여부와 관계없이 강제로). 기본 브랜치이면 [DefaultBranchDeletionException]이다. */
    fun delete(project: Project, branchName: String) = refs(project).deleteBranch(project, branchName)

    private fun infos(project: Project, original: Project?, heads: List<RefHead>): List<BranchInfo> {
        val latest = latestPullRequests(project, original, heads.map { it.name })
        return heads.map { head ->
            BranchInfo(
                name = head.name, shortName = head.name.removePrefix(HEADS_PREFIX), headCommitId = head.headCommitId, headCommitShortId = head.headCommitShortId,
                committerDate = head.committerDate, pullRequest = latest[head.name]
            )
        }
    }

    /**
     * 브랜치마다 가장 최근(번호가 큰) 풀 리퀘스트이다. [original]이 있으면 그 원본으로 보낸 풀 리퀘스트도 찾는다 (v1.6 `PullRequest.findTheLatestOneFrom`).
     * 브랜치 수만큼 질의하지 않게 이름을 묶어 읽는다.
     */
    private fun latestPullRequests(project: Project, original: Project?, branches: List<String>): Map<String, PullRequest> {
        val ids = listOfNotNull(project.id, original?.id)
        return branches.chunked(BRANCHES_PER_QUERY).flatMap { pullRequests.findLatestFromBranches(requireNotNull(project.id), it, ids) }
            .groupBy { requireNotNull(it.fromBranch) }.mapValues { (_, found) -> found.maxBy { it.number ?: 0L } }
    }

    private companion object {
        const val HEADS_PREFIX = "refs/heads/"

        /** 질의 하나에 넣는 브랜치 이름의 수이다. DB마다 매개 변수 수에 한도가 있다. */
        const val BRANCHES_PER_QUERY = 500
    }
}
