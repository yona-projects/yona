package dev.yona.domain.pullrequest

import dev.yona.repository.hg.HgTopics
import dev.yona.repository.VcsBackends
import org.springframework.stereotype.Service

/**
 * 병합된 풀 리퀘스트의 보내는 브랜치를 지우거나 되살린다. v1.6 `GitRepository.canDeleteFromBranch`, `deleteFromBranch`, `canRestoreBranch`,
 * `restoreBranch`(`app/playRepository/GitRepository.java:1263-1365`)에 해당한다. 저장소를 종류와 무관한 계약([VcsBackends])으로 읽으므로 Git과 Mercurial이
 * 같이 쓴다(Mercurial은 이름표가 브랜치이다, D-86).
 *
 * 보내는 브랜치는 받는 프로젝트의 저장소가 그 머리 커밋을 이미 가지고 있고(병합됨) 보내는 저장소의 현재(HEAD) 브랜치가 아닐 때만 지울 수 있다.
 * 지울 때 머리 커밋 번호를 요청의 `lastCommitId`에 남기고, 되살릴 때 그 커밋에서 같은 이름의 브랜치를 다시 만든다.
 */
@Service
class PullRequestBranchService(private val backends: VcsBackends) {

    /**
     * [branch]가 [project]에 있는 브랜치이면 그 전체 이름(`refs/heads/…`)이고, 없으면 `null`이다. 저장하고 병합할 때는 받은 값이 아니라 이 이름을 써야 한다. `HEAD`처럼 짧은
     * 이름을 그대로 쓰면 JGit은 기본 브랜치로 읽는데 병합 규칙에는 걸리지 않는다(A-710).
     */
    fun canonical(project: dev.yona.domain.project.Project, branch: String?): String? {
        if (branch.isNullOrEmpty()) return null
        val full = if (branch.startsWith("refs/")) branch else "refs/heads/$branch"
        return backends.refs(project.vcs).branches(project).firstOrNull { it.name == full }?.name
    }

    /** 보내는 브랜치를 지울 수 있으면 `true`이다. */
    fun canDelete(pullRequest: PullRequest): Boolean = deletableHead(pullRequest) != null

    /** 지울 수 있는 보내는 브랜치의 머리 커밋 번호이다. 지울 수 없으면 `null`이다. */
    private fun deletableHead(pullRequest: PullRequest): String? {
        val from = requireNotNull(pullRequest.fromProject)
        val to = requireNotNull(pullRequest.toProject)
        val branch = pullRequest.fromBranch
        // Mercurial topic은 지울 수 있는 ref가 아니다. 병합하면 public이 되어 저절로 사라진다(D-148)
        if (HgTopics.isTopicBranch(from.vcs, branch)) return null
        val refs = backends.refs(from.vcs)
        val head = refs.branches(from).firstOrNull { it.name == branch } ?: return null
        if (branch == refs.headBranch(from)?.name) return null
        // 삭제를 막는 규칙 묶음이 있는 브랜치는 지우지 않는다(`decisions.md` D-46, A-251). 이 경로는 관리자 우회를 두지 않는다
        if (from.rulesetsFor(branch).any { it.pushViolation(dev.yona.domain.vcs.RefUpdateType.DELETE) != null }) return null
        return head.headCommitId.takeIf { backends.commits(to.vcs).commit(to, it) != null }
    }

    /** 보내는 브랜치를 지우고 지운 머리 커밋 번호를 돌려준다. 지울 수 없거나, 확인한 뒤 다른 푸시로 브랜치가 움직이거나 없어졌으면 지우지 않고 `null`이다. */
    fun delete(pullRequest: PullRequest): String? {
        val head = deletableHead(pullRequest) ?: return null
        val from = requireNotNull(pullRequest.fromProject)
        return head.takeIf { backends.refs(from.vcs).deleteBranchAt(from, requireNotNull(pullRequest.fromBranch), it) }
    }

    /** 보내는 브랜치가 없고 지울 때 남긴 커밋 번호가 있으면 `true`이다. */
    fun canRestore(pullRequest: PullRequest): Boolean {
        val from = requireNotNull(pullRequest.fromProject)
        return pullRequest.lastCommitId != null && backends.refs(from.vcs).branches(from).none { it.name == pullRequest.fromBranch }
    }

    /** 지워진 보내는 브랜치를 마지막 커밋에서 다시 만든다. 되살릴 수 없으면 아무것도 하지 않는다. */
    fun restore(pullRequest: PullRequest) {
        if (!canRestore(pullRequest)) return
        val from = requireNotNull(pullRequest.fromProject)
        backends.refs(from.vcs).createBranch(from, pullRequest.fromBranch.orEmpty().removePrefix("refs/heads/"), requireNotNull(pullRequest.lastCommitId))
    }
}
