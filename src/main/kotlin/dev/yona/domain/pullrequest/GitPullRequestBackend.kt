package dev.yona.domain.pullrequest

import dev.yona.repository.CommitInfo
import dev.yona.domain.vcs.VcsType
import dev.yona.repository.RepositoryService
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.CommitBuilder
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.RefUpdate
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.transport.RefSpec
import org.springframework.stereotype.Component
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/**
 * Git 저장소의 풀 리퀘스트 병합 구현이다([PullRequestBackend]). 풀 리퀘스트를 받는 프로젝트의 저장소에서 병합을 시도하고 실행한다. v1.6 `PullRequest.Merger`, `attemptMerge`, `updateMerge`, `merge`,
 * `fetchSourceBranch`(`app/models/PullRequest.java:356-570,872-950`)에 해당한다.
 *
 * 병합은 모두 받는 프로젝트의 저장소 안에서 일어난다. 보내는 프로젝트의 브랜치를 가져온(fetch) 뒤 JGit의 RECURSIVE 전략으로 작업 트리 없이 병합한다.
 * - 새 요청의 충돌 확인: 임시 참조 `refs/yona/pull-check/<프로젝트 번호>/<브랜치>`(소유자와 이름에는 참조 이름에 쓸 수 없는 글자가 있을 수 있다)로 가져와 확인한 뒤 지운다
 * - 요청이 있는 동안의 병합 결과: 보내는 브랜치를 `refs/yona/pull/<번호>/head`, 병합 커밋을 `refs/yona/pull/<번호>/merged`에 둔다
 *
 * 가져오기와 참조 갱신은 저장소 단위로 한 번에 하나씩만 실행한다(v1.6 주석 "locking this repository is required because of fetch and update").
 */
@Component
class GitPullRequestBackend(private val repositories: RepositoryService, private val identity: PullRequestIdentity) : PullRequestBackend {

    override val type: VcsType get() = VcsType.GIT

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    private val locks = ConcurrentHashMap<Long, ReentrantLock>()

    /** [pullRequest]의 보내는 브랜치를 받는 브랜치에 병합할 수 있는지 시험한다. 저장소를 바꾸지 않는다(임시 참조는 지운다). */
    override fun attempt(pullRequest: PullRequest): MergeAttempt = locked(pullRequest) { repository ->
        val temp = "refs/yona/pull-check/${pullRequest.fromProject?.id}/${pullRequest.fromBranch}"
        fetch(repository, pullRequest, temp)
        try {
            merge(repository, requireNotNull(pullRequest.toBranch), temp).first
        } finally {
            repository.updateRef(temp).apply { isForceUpdate = true }.delete()
        }
    }

    /**
     * 보내는 브랜치를 `refs/yona/pull/<번호>/head`로 가져와 병합하고, 충돌하지 않으면 병합 커밋을 만들어 `refs/yona/pull/<번호>/merged`에 둔다.
     * 병합 커밋은 사이트 이름과 시스템 메일 주소로 만든다.
     */
    override fun update(pullRequest: PullRequest): MergeUpdate = locked(pullRequest) { repository ->
        val head = headRef(pullRequest)
        fetch(repository, pullRequest, head)
        val (attempt, treeId) = merge(repository, requireNotNull(pullRequest.toBranch), head)
        if (attempt.conflict) return@locked MergeUpdate(attempt, null)
        val commitId = createCommit(repository, pullRequest, attempt, treeId!!, identity.system().let { PersonIdent(it.name, it.email) }, reuse = true)
        updateRef(repository, mergedRef(pullRequest), commitId, identity.system().let { PersonIdent(it.name, it.email) })
        MergeUpdate(attempt, commitId.name)
    }

    /**
     * 요청을 받아들인다. 보내는 브랜치를 가져와 [method] 방식으로 병합하고 받는 브랜치를 갱신한다. 새 커밋은 [sender] 이름으로 만든다.
     *
     * - [MergeMethod.MERGE]: 부모가 둘인 병합 커밋(v1.6)
     * - [MergeMethod.SQUASH]: 같은 병합 결과 트리에 부모가 받는 브랜치의 머리 하나뿐인 커밋. 작성자는 풀 리퀘스트 작성자이다
     * - [MergeMethod.REBASE]: 원래 커밋을 받는 브랜치 위에 순서대로 다시 적용한다. 메시지와 작성자는 그대로이고 커밋한 사람만 [sender]이다
     *
     * 충돌하거나(리베이스는 한 커밋에서라도), 리베이스인데 병합 커밋이 섞여 있으면 아무것도 바꾸지 않고 `null`이다.
     *
     * @param commitTitle 병합 커밋과 스쿼시 커밋의 제목. 비우면 기본 제목이다(리베이스는 쓰지 않는다)
     * @param commitMessage 병합 커밋과 스쿼시 커밋의 본문. 비우면 기본 본문이다(리베이스는 쓰지 않는다)
     */
    override fun merge(
        pullRequest: PullRequest, sender: MergePerson, method: MergeMethod, commitTitle: String?, commitMessage: String?, expectedSource: String?
    ): MergeUpdate? = locked(pullRequest) { repository ->
        val who = PersonIdent(sender.name, sender.email)
        // 숨은 참조([headRef])는 병합 검사가 본 커밋을 뜻하므로 병합이 정해진 뒤에 옮긴다. 충돌하거나 거절되면 그대로 둔다
        val temp = "refs/yona/pull-check/${pullRequest.fromProject?.id}/${pullRequest.fromBranch}"
        fetch(repository, pullRequest, temp)
        val (attempt, treeId) = try {
            merge(repository, requireNotNull(pullRequest.toBranch), temp)
        } finally {
            repository.updateRef(temp).apply { isForceUpdate = true }.delete()
        }
        if (expectedSource != null && attempt.rightParent != expectedSource) throw SourceMovedException(pullRequest.fromBranch.orEmpty())
        if (attempt.conflict) return@locked null
        val toBranch = requireNotNull(pullRequest.toBranch)
        val commitId = when (method) {
            MergeMethod.MERGE -> createCommit(repository, pullRequest, attempt, treeId!!, who, reuse = false, customTitle = commitTitle, customMessage = commitMessage)
            MergeMethod.SQUASH -> createSquash(repository, pullRequest, attempt, treeId!!, who, commitTitle, commitMessage)
            MergeMethod.REBASE -> (replay(repository, attempt, who) as? Replay.Done)?.tip ?: return@locked null
        }
        moveTarget(repository, toBranch, attempt.left, commitId, who)
        // 병합은 끝났으므로 기록에 실패해도 병합을 실패로 알리지 않는다
        try {
            updateRef(repository, headRef(pullRequest), ObjectId.fromString(attempt.rightParent), who)
        } catch (e: Exception) {
            log.warn("병합한 풀 리퀘스트 {}의 보내는 커밋을 기록하지 못했다", pullRequest.id, e)
        }
        MergeUpdate(attempt, commitId.name)
    }

    /**
     * 리베이스 병합을 할 수 없는 이유이다. 할 수 있으면 `null`, 커밋 하나라도 충돌하면 `conflict`, 병합 커밋이 섞여 있으면 `merge-commits`이다.
     * 받는 저장소의 참조와 작업 트리는 바꾸지 않는다(임시 참조는 지운다). 커밋이 [REBASE_CHECK_LIMIT]개를 넘으면 시험하지 않고 할 수 있는 것으로 본다
     * (`decisions.md` D-41 7번).
     */
    override fun rebaseBlocked(pullRequest: PullRequest): String? = locked(pullRequest) { repository ->
        val temp = "refs/yona/pull-check/${pullRequest.fromProject?.id}/${pullRequest.fromBranch}"
        fetch(repository, pullRequest, temp)
        try {
            val (attempt, _) = merge(repository, requireNotNull(pullRequest.toBranch), temp)
            if (attempt.commits.size > REBASE_CHECK_LIMIT) return@locked null
            when (replay(repository, attempt, null)) {
                is Replay.Done -> null
                Replay.Conflict -> "conflict"
                Replay.MergeCommits -> "merge-commits"
            }
        } finally {
            repository.updateRef(temp).apply { isForceUpdate = true }.delete()
        }
    }

    /** 리베이스 재적용의 결과이다. */
    private sealed interface Replay {
        data class Done(val tip: ObjectId) : Replay
        data object Conflict : Replay
        data object MergeCommits : Replay
    }

    /**
     * [attempt]의 커밋을 오래된 것부터 받는 브랜치 머리 위에 하나씩 다시 적용한다. [committer]가 있으면 커밋을 만들고 마지막 커밋을 돌려주며, 없으면 트리만 합쳐 가능 여부만 본다.
     */
    private fun replay(repository: Repository, attempt: MergeAttempt, committer: PersonIdent?): Replay {
        RevWalk(repository).use { walk ->
            val originals = attempt.commits.reversed().map { walk.parseCommit(repository.resolve(it.id)) }
            if (originals.any { it.parentCount != 1 }) return Replay.MergeCommits
            var tip: ObjectId = attempt.left
            var tree: ObjectId = walk.parseCommit(attempt.left).tree.id
            repository.newObjectInserter().use { inserter ->
                for (original in originals) {
                    val merger = V16ResolveMerger(repository)
                    merger.setBase(walk.parseCommit(original.getParent(0)).tree.id)
                    if (!merger.merge(tree, original.tree.id)) return Replay.Conflict
                    tree = merger.resultTreeId
                    if (committer != null) {
                        val builder = CommitBuilder()
                        builder.setTreeId(tree)
                        builder.setParentId(tip)
                        builder.author = original.authorIdent
                        builder.setCommitter(committer)
                        builder.message = original.fullMessage
                        tip = inserter.insert(builder)
                    }
                }
                inserter.flush()
            }
            return Replay.Done(tip)
        }
    }

    private fun createSquash(
        repository: Repository, pullRequest: PullRequest, attempt: MergeAttempt, treeId: ObjectId, who: PersonIdent, customTitle: String?, customMessage: String?
    ): ObjectId {
        val builder = CommitBuilder()
        builder.setTreeId(treeId)
        builder.setParentId(attempt.left)
        val contributor = pullRequest.contributor
        builder.author = PersonIdent(contributor?.name ?: contributor?.loginId ?: who.name, contributor?.email ?: who.emailAddress)
        builder.setCommitter(who)
        val title = customTitle?.takeIf { it.isNotBlank() } ?: MergeMessages.squashTitle(pullRequest)
        val body = customMessage?.takeIf { it.isNotBlank() } ?: MergeMessages.defaults(pullRequest, MergeMethod.SQUASH, attempt.commits.map { it.shortMessage }).second
        builder.message = MergeMessages.compose(title, body, pullRequest)
        repository.newObjectInserter().use { inserter ->
            val id = inserter.insert(builder)
            inserter.flush()
            return id
        }
    }

    /** [from]에서 [to]까지의 범위에 있는 커밋을 최근 것이 앞이 되게 돌려준다 (v1.6 `GitRepository.diffCommits`). */
    override fun commitsBetween(pullRequest: PullRequest, from: String, to: String): List<CommitInfo> =
        repositories.openGitRepository(requireNotNull(pullRequest.toProject)).use { repository ->
            val sinceId = repository.resolve(from) ?: return emptyList()
            val untilId = repository.resolve(to) ?: return emptyList()
            commits(repository, sinceId, untilId)
        }

    override fun sourceTip(pullRequest: PullRequest): String? =
        repositories.openGitRepository(requireNotNull(pullRequest.fromProject)).use { it.resolve(requireNotNull(pullRequest.fromBranch))?.name }

    override fun fetchedSource(pullRequest: PullRequest): String? =
        repositories.openGitRepository(requireNotNull(pullRequest.toProject)).use { it.exactRef(headRef(pullRequest))?.objectId?.name }

    /** 이 풀 리퀘스트 보내는 브랜치의 참조 이름이다 (v1.6 `getRefNameToFetchedSource`). */
    override fun headRef(pullRequest: PullRequest) = "refs/yona/pull/${pullRequest.id}/head"

    /** 이 풀 리퀘스트 병합 결과의 참조 이름이다 (v1.6 `getNameOfRefToMerged`). */
    override fun mergedRef(pullRequest: PullRequest) = "refs/yona/pull/${pullRequest.id}/merged"

    private fun <T> locked(pullRequest: PullRequest, action: (Repository) -> T): T {
        val lock = locks.computeIfAbsent(requireNotNull(pullRequest.toProject?.id)) { ReentrantLock() }
        lock.lock()
        try {
            return repositories.openGitRepository(requireNotNull(pullRequest.toProject)).use(action)
        } finally {
            lock.unlock()
        }
    }

    private fun fetch(repository: Repository, pullRequest: PullRequest, destination: String) {
        val source = repositories.openGitRepository(requireNotNull(pullRequest.fromProject)).use { it.directory }
        // 포크의 태그가 받는 저장소에 따라 들어오지 않게 한다
        Git(repository).fetch().setRemote(source.toURI().toString()).setTagOpt(org.eclipse.jgit.transport.TagOpt.NO_TAGS)
            .setRefSpecs(RefSpec().setSource(pullRequest.fromBranch).setDestination(destination).setForceUpdate(true)).call()
    }

    /** [left]와 [right] 참조를 병합한다. 충돌하지 않으면 병합 결과의 트리 번호를 함께 돌려준다. */
    private fun merge(repository: Repository, left: String, right: String): Pair<MergeAttempt, ObjectId?> {
        val merger = V16RecursiveMerger(repository)
        val leftParent = requireNotNull(repository.resolve(left)) { "Ref '$left' does not exist in Git repository '$repository'" }
        val rightParent = requireNotNull(repository.resolve(right)) { "Ref '$right' does not exist in Git repository '$repository'" }
        val merged = merger.merge(leftParent, rightParent)
        val commits = commits(repository, leftParent, rightParent)
        return MergeAttempt(!merged, commits, leftParent.name, rightParent.name) to (if (merged) merger.resultTreeId else null)
    }

    private fun commits(repository: Repository, from: ObjectId, to: ObjectId): List<CommitInfo> =
        Git(repository).log().addRange(from, to).call().map { info(it) }

    private fun info(commit: RevCommit) = CommitInfo(
        id = commit.name, shortId = commit.abbreviate(7).name(), shortMessage = commit.shortMessage, message = commit.fullMessage,
        authorName = commit.authorIdent.name, authorEmail = commit.authorIdent.emailAddress, authorDate = commit.authorIdent.`when`,
        committerName = commit.committerIdent.name, committerEmail = commit.committerIdent.emailAddress, commitTime = Date(commit.commitTime * 1000L), parentCount = commit.parentCount
    )

    /**
     * 병합 커밋을 만든다. [reuse]이고 이미 있는 병합 결과 참조가 같은 두 부모를 가지면 그 트리를 다시 쓴다(v1.6 `getMergedTreeIfReusable`).
     */
    private fun createCommit(
        repository: Repository, pullRequest: PullRequest, attempt: MergeAttempt, treeId: ObjectId, who: PersonIdent, reuse: Boolean,
        customTitle: String? = null, customMessage: String? = null
    ): ObjectId {
        val builder = CommitBuilder()
        builder.setTreeId(if (reuse) reusableTree(repository, pullRequest, attempt) ?: treeId else treeId)
        builder.setParentIds(attempt.left, attempt.right)
        builder.author = who
        builder.setCommitter(who)
        builder.message = if (customTitle.isNullOrBlank() && customMessage.isNullOrBlank()) MergeMessages.message(pullRequest, attempt.commits) else {
            MergeMessages.compose(
                customTitle?.takeIf { it.isNotBlank() } ?: MergeMessages.mergeTitle(pullRequest),
                customMessage?.takeIf { it.isNotBlank() } ?: MergeMessages.mergeBody(pullRequest, attempt.commits.map { it.shortMessage }), pullRequest
            )
        }
        repository.newObjectInserter().use { inserter ->
            val id = inserter.insert(builder)
            inserter.flush()
            return id
        }
    }

    private fun reusableTree(repository: Repository, pullRequest: PullRequest, attempt: MergeAttempt): ObjectId? = try {
        val id = repository.findRef(mergedRef(pullRequest))?.objectId
        if (id == null) null else RevWalk(repository).use { walk ->
            val commit = walk.parseCommit(id)
            if (commit.parentCount == 2 && commit.getParent(0).id == attempt.left && commit.getParent(1).id == attempt.right) commit.tree.id else null
        }
    } catch (e: Exception) {
        null
    }

    /**
     * 받는 브랜치 [ref]를 병합을 시작할 때의 끝 [expected]에서 [id]로 옮긴다. 병합을 계산하는 사이에 푸시나 웹 편집이 브랜치를 옮겼으면 덮어쓰지 않고
     * [TargetMovedException]이다. v1.6은 강제로 갱신해 그 커밋이 브랜치에서 사라졌다(A-695).
     */
    private fun moveTarget(repository: Repository, ref: String, expected: ObjectId, id: ObjectId, who: PersonIdent) {
        val update = repository.updateRef(ref)
        update.setNewObjectId(id)
        update.setExpectedOldObjectId(expected)
        update.setRefLogIdent(who)
        update.setRefLogMessage("merged", true)
        when (val result = update.update()) {
            RefUpdate.Result.NEW, RefUpdate.Result.FAST_FORWARD, RefUpdate.Result.NO_CHANGE -> Unit
            RefUpdate.Result.LOCK_FAILURE, RefUpdate.Result.REJECTED -> throw TargetMovedException(ref)
            else -> throw IllegalStateException("참조 $ref 를 갱신하지 못했다: $result")
        }
    }

    private fun updateRef(repository: Repository, ref: String, id: ObjectId, who: PersonIdent) {
        val update = repository.updateRef(ref)
        update.setNewObjectId(id)
        update.isForceUpdate = true
        update.setRefLogIdent(who)
        update.setRefLogMessage("merged", true)
        when (val result = update.update()) {
            // v1.6은 NO_CHANGE(같은 초에 같은 병합 커밋을 다시 만든 경우)를 오류로 보았다. 결과가 같으므로 성공으로 본다 ([decisions.md] A-77).
            RefUpdate.Result.NEW, RefUpdate.Result.FAST_FORWARD, RefUpdate.Result.FORCED, RefUpdate.Result.NO_CHANGE -> Unit
            else -> throw IllegalStateException("참조 $ref 를 갱신하지 못했다: $result")
        }
    }

    private val MergeAttempt.left: ObjectId get() = ObjectId.fromString(leftParent)

    private val MergeAttempt.right: ObjectId get() = ObjectId.fromString(rightParent)

    private companion object {
        /** 리베이스 가능 여부를 시험하는 커밋 수의 상한이다. 넘으면 시험하지 않는다. */
        const val REBASE_CHECK_LIMIT = 200
    }
}
