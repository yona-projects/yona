package dev.yona.domain.pullrequest

import io.github.search5.hg4j.HgUser
import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.NodeId
import io.github.search5.hg4j.model.GraftOutcome
import io.github.search5.hg4j.model.MergeOutcome
import dev.yona.domain.vcs.VcsType
import dev.yona.repository.CommitInfo
import dev.yona.repository.hg.HgChangesets
import dev.yona.repository.hg.HgCommitReader
import dev.yona.repository.hg.HgPullRefs
import dev.yona.repository.hg.HgRepositories
import dev.yona.repository.hg.HgRevisions
import dev.yona.repository.hg.HgTopics
import java.time.OffsetDateTime
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/**
 * Mercurial 저장소의 풀 리퀘스트 병합 구현이다([PullRequestBackend], X-7 8b와 8c, `decisions.md` D-86, D-87). Git의 [GitPullRequestBackend]와 같은 일을 한다.
 *
 * - **가져오기**: 보내는 프로젝트(포크)의 체인지셋을 받는 저장소로 가져와 secret 단계로 두고 예약 이름표 `yona/pull/<번호>/head`로 가리킨다([HgPullRefs]).
 * - **병합 가능 여부**: 저장소를 쓰지 않는 hg4j `TreeMergeCommand`로 계산한다. 파일 이름 바꿈과 복사는 따라가고, 폴더 이름 바꿈과 한쪽 삭제와 다른 쪽
 *   수정과 파일 단위 병합 도구가 필요한 병합은 충돌로 본다(`mercurial-plan.md` 4.2절).
 * - **병합 커밋**: hg4j `MergeCommitCommand`로 부모가 둘인 체인지셋을 만든다(p1은 받는 쪽 머리, p2는 보내는 쪽 머리, Git의 `--no-ff`처럼 한쪽이
 *   다른 쪽의 조상이어도 만든다). 요청이 있는 동안에는 secret이고 예약 이름표 `…/merged`가 가리키며, 받아들이면 공개 단계로 올리고 받는 이름표를 옮긴다.
 * - **스쿼시**([createSquash])는 hg4j `MergeCommitCommand.setSquash`(부모가 받는 머리 하나뿐, 공개 API를 조합해서는 할 수 없다), **리베이스**는 `GraftInMemory`(작업 파일 없이 그래프트)로 한다.
 *
 * 가져오기와 참조 갱신은 받는 프로젝트 단위로 한 번에 하나씩만 실행한다.
 */
@Component
class HgPullRequestBackend(
    private val repositories: HgRepositories,
    private val refs: HgPullRefs,
    private val commits: HgCommitReader,
    private val identity: PullRequestIdentity
) : PullRequestBackend {

    override val type: VcsType get() = VcsType.MERCURIAL

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    private val locks = ConcurrentHashMap<Long, ReentrantLock>()

    /** 병합 시험의 결과와 두 머리이다. */
    private class Merged(val conflict: Boolean, val commits: List<CommitInfo>, val left: String, val right: String, val defaultHeads: Set<String>)

    override fun attempt(pullRequest: PullRequest): MergeAttempt = locked(pullRequest) {
        val merged = prepare(pullRequest, refName = null)
        MergeAttempt(merged.conflict, merged.commits, merged.left, merged.right)
    }

    override fun update(pullRequest: PullRequest): MergeUpdate = locked(pullRequest) {
        val merged = prepare(pullRequest, refName = headRef(pullRequest))
        val attempt = MergeAttempt(merged.conflict, merged.commits, merged.left, merged.right)
        if (merged.conflict) return@locked MergeUpdate(attempt, null)
        val to = requireNotNull(pullRequest.toProject)
        // 이미 있는 병합 결과가 같은 두 부모를 가지면 다시 쓴다(v1.6 `getMergedTreeIfReusable`)
        val reusable = refs.resolve(owner(to), name(to), mergedRef(pullRequest))?.takeIf { parentsOf(to, it) == listOf(merged.left, merged.right) }
        // 미리보기 병합은 secret이어야 한다. 같은 프로젝트의 브랜치끼리면 부모가 secret이 아니라 새 커밋이 draft가 되어 clone과 `default` 끝에 드러난다
        val node = reusable ?: createMerge(pullRequest, merged, identity.system().let { "${it.name} <${it.email}>" })
            .also { if (it != merged.left) refs.hide(owner(to), name(to), it) }
        refs.point(owner(to), name(to), mergedRef(pullRequest), node)
        MergeUpdate(attempt, node)
    }

    override fun merge(pullRequest: PullRequest, sender: MergePerson, method: MergeMethod, commitTitle: String?, commitMessage: String?, expectedSource: String?): MergeUpdate? = locked(pullRequest) {
        if (targetMissing(pullRequest)) return@locked null
        // 숨은 이름표([headRef])는 병합 검사가 본 커밋을 뜻하므로 병합이 정해진 뒤에 옮긴다. 충돌하거나 거절되면 그대로 둔다
        val merged = prepare(pullRequest, refName = null)
        if (expectedSource != null && merged.right != expectedSource) throw SourceMovedException(pullRequest.fromBranch.orEmpty())
        if (merged.conflict) return@locked null
        if (method == MergeMethod.MERGE && publishesIntoTopic(pullRequest, merged)) return@locked null
        val to = requireNotNull(pullRequest.toProject)
        val attempt = MergeAttempt(false, merged.commits, merged.left, merged.right)
        // 이름표가 없는 `default`는 옮길 것이 없어 갱신할 때 견줄 수 없으므로 새 커밋을 만들기 직전에 본다(움직였어도 커밋은 남고 끝이 둘이 될 뿐이다)
        repositories.open(owner(to), name(to)).use { hg -> if (HgRevisions.resolve(hg, pullRequest.toBranch) != merged.left) throw TargetMovedException(pullRequest.toBranch.orEmpty()) }
        val created = when (method) {
            MergeMethod.MERGE -> listOf(createMerge(pullRequest, merged, user(sender), mergeMessage(pullRequest, merged, commitTitle, commitMessage, MergeMethod.MERGE)))
            // 스쿼시: 같은 병합 결과 트리에 부모가 받는 머리 하나뿐인 커밋이다. 작성자는 풀 리퀘스트 작성자이다(Mercurial에는 커미터가 따로 없다)
            MergeMethod.SQUASH -> listOf(createSquash(pullRequest, merged, contributorUser(pullRequest, sender), mergeMessage(pullRequest, merged, commitTitle, commitMessage, MergeMethod.SQUASH)))
            MergeMethod.REBASE -> rebase(pullRequest, merged) ?: return@locked null
        }
        val node = created.last()
        // 병합을 끝내지 못하면 새로 만든 커밋을 모두 숨긴다. 같은 프로젝트의 브랜치끼리면 부모가 secret이 아니라 그대로 두면 `clone`에 나타난다
        val abandon = { created.filter { it != merged.left }.forEach { refs.hide(owner(to), name(to), it) } }
        if (intoTopic(pullRequest)) {
            // topic으로 병합한 결과는 리뷰 전이므로 draft로 올려 `clone`, `pull`에 보이게만 한다(D-150). 이름표는 만들지 않는다
            refs.expose(owner(to), name(to), node)
            recordSource(pullRequest, merged.right)
            return@locked MergeUpdate(attempt, node)
        }
        // 받는 이름표를 옮긴 뒤 새 커밋과 가져온 체인지셋을 공개로 올려 `clone`, `pull`에 보이게 한다. 병합을 계산하는 사이에 받는 쪽이 움직였으면 덮어쓰지 않는다(A-695)
        val branch = MergeMessages.shortName(pullRequest.toBranch)
        // `default`는 이름 붙은 브랜치라 공개된 새 커밋이 곧 그 끝이다. 이름표를 만들지 않는다
        val moved = repositories.open(owner(to), name(to)).use { hg ->
            (branch != HgRepositories.DEFAULT_BRANCH || branch in HgRevisions.bookmarks(hg)).also { if (it) moveBookmark(hg, branch, merged.left, node, abandon) }
        }
        try {
            // `default`는 이름표가 없어 옮기면서 견줄 수 없다. 공개하는 순간 끝이 되므로, 병합을 계산한 뒤 다른 머리가 생겼으면 공개하지 않는다(A-720)
            refs.publish(owner(to), name(to), node, if (moved) null else { hg -> !divergedSince(hg, merged.defaultHeads, node) })
        } catch (e: io.github.search5.hg4j.errors.HgRejectedException) {
            runCatching(abandon).onFailure { e.addSuppressed(it) }
            if (!moved && (e.kind() == io.github.search5.hg4j.errors.HgErrorKind.HOOK || e.kind() == io.github.search5.hg4j.errors.HgErrorKind.CONCURRENT)) throw TargetMovedException(branch, e)
            if (moved) runCatching { repositories.open(owner(to), name(to)).use { hg -> moveBookmark(hg, branch, node, merged.left) {} } }.onFailure { e.addSuppressed(it) }
            throw e
        } catch (e: Exception) {
            // 이름표만 옮겨 두면 공개되지 않은 커밋을 가리킨 채 요청은 열려 있게 된다. 이름표를 되돌린다
            if (moved) runCatching { repositories.open(owner(to), name(to)).use { hg -> moveBookmark(hg, branch, node, merged.left) {} } }.onFailure { e.addSuppressed(it) }
            runCatching(abandon).onFailure { e.addSuppressed(it) }
            throw e
        }
        recordSource(pullRequest, merged.right)
        MergeUpdate(attempt, node)
    }

    /** 병합을 계산할 때의 머리 [before]에 없던 `default`의 머리가 생겼고, 그것이 병합 결과 [node]의 조상도 아니면 `true`이다. 전부터 갈라져 있던 머리는 따지지 않는다. */
    private fun divergedSince(hg: Hg, before: Set<String>, node: String): Boolean =
        HgTopics.openPlainHeads(hg, HgRepositories.DEFAULT_BRANCH).any { it !in before && it != node && !HgChangesets.isAncestor(hg.includingSecret(), it, node) }

    /** 병합한 커밋을 숨은 이름표에 적는다. 병합은 끝났으므로 실패해도 병합을 실패로 알리지 않는다. */
    private fun recordSource(pullRequest: PullRequest, node: String) {
        val to = requireNotNull(pullRequest.toProject)
        try {
            refs.point(owner(to), name(to), headRef(pullRequest), node)
        } catch (e: Exception) {
            log.warn("병합한 풀 리퀘스트 {}의 보내는 커밋을 기록하지 못했다", pullRequest.id, e)
        }
    }

    override fun sourceTip(pullRequest: PullRequest): String? {
        val from = requireNotNull(pullRequest.fromProject)
        return repositories.open(owner(from), name(from)).use { hg -> HgRevisions.resolve(hg, pullRequest.fromBranch) }
    }

    override fun fetchedSource(pullRequest: PullRequest): String? = requireNotNull(pullRequest.toProject).let { to -> refs.resolve(owner(to), name(to), headRef(pullRequest)) }

    /** 이름표 [branch]를 [from]에서 [target]으로 옮긴다. 그사이 다른 곳으로 움직였으면 옮기지 않고 [rejected]를 부른 뒤 [TargetMovedException]이다. */
    private fun moveBookmark(hg: Hg, branch: String, from: String, target: String, rejected: () -> Unit) {
        try {
            hg.includingSecret().bookmark().setName(branch).setTarget(NodeId.fromHex(target)).setExpectedTarget(NodeId.fromHex(from)).setForce(true).call()
        } catch (e: io.github.search5.hg4j.errors.HgRejectedException) {
            rejected()
            throw TargetMovedException(branch, e)
        }
    }

    /**
     * 이름표로 병합해도 새 커밋은 받는 머리의 이름 붙은 브랜치를 잇고, 병합 커밋 방식이면 보내는 쪽의 `default` 커밋도 공개된다. 어느 쪽이든 `default`의 끝이 움직인다.
     */
    override fun alsoMoves(pullRequest: PullRequest, method: MergeMethod): List<dev.yona.domain.vcs.MovedRef> {
        if (intoTopic(pullRequest) || targetMissing(pullRequest) || MergeMessages.shortName(pullRequest.toBranch) == HgRepositories.DEFAULT_BRANCH) return emptyList()
        val to = requireNotNull(pullRequest.toProject); val from = requireNotNull(pullRequest.fromProject)
        return repositories.open(owner(to), name(to)).use { target ->
            val left = HgRevisions.resolve(target, pullRequest.toBranch) ?: return emptyList()
            if (HgChangesets.read(target, left)?.branch == HgRepositories.DEFAULT_BRANCH) return listOf(dev.yona.repository.hg.HgMovedRefs.default(target, left))
            // 스쿼시와 리베이스는 보내는 쪽의 커밋을 공개하지 않고 받는 브랜치에 새 커밋만 만든다
            if (method != MergeMethod.MERGE) return emptyList()
            repositories.open(owner(from), name(from)).use { source ->
                val right = HgRevisions.resolve(source, pullRequest.fromBranch) ?: return emptyList()
                val sent = HgChangesets.range(source, right, listOf(left)).filter { it.branch == HgRepositories.DEFAULT_BRANCH }
                val nodes = sent.map { it.node }
                val known = HgChangesets.readAll(target, nodes).keys
                val unpublished = HgChangesets.unpublished(target, known).toSet()
                // 받는 저장소에 이미 공개된 커밋은 이미 `default`에 있다. 병합 검사가 미리 가져온 커밋은 있어도 secret이다
                if (nodes.all { it in known && it !in unpublished }) emptyList()
                else {
                    val heads = dev.yona.repository.hg.HgTopics.plainHeads(target, HgRepositories.DEFAULT_BRANCH)
                    val follows = heads.isEmpty() || heads.any { head -> HgChangesets.exists(source, head) && HgChangesets.isAncestor(source, head, right) }
                    listOf(dev.yona.repository.hg.HgMovedRefs.default(follows))
                }
            }
        }
    }

    /** 병합 커밋과 스쿼시 커밋의 메시지이다. 제목과 본문을 직접 정하지 않았으면 기본 글이다([MergeMessages]). */
    private fun mergeMessage(pullRequest: PullRequest, merged: Merged, title: String?, body: String?, method: MergeMethod): String {
        if (title.isNullOrBlank() && body.isNullOrBlank()) {
            return if (method == MergeMethod.MERGE) MergeMessages.message(pullRequest, merged.commits) else {
                val defaults = MergeMessages.defaults(pullRequest, method, merged.commits.map { it.shortMessage })
                MergeMessages.compose(defaults.first, defaults.second, pullRequest)
            }
        }
        val defaults = MergeMessages.defaults(pullRequest, method, merged.commits.map { it.shortMessage })
        return MergeMessages.compose(title?.takeIf { it.isNotBlank() } ?: defaults.first, body?.takeIf { it.isNotBlank() } ?: defaults.second, pullRequest)
    }

    private fun user(person: MergePerson) = "${person.name} <${person.email}>"

    private fun contributorUser(pullRequest: PullRequest, fallback: MergePerson): String {
        val contributor = pullRequest.contributor
        return user(MergePerson(contributor?.name ?: contributor?.loginId ?: fallback.name, contributor?.email ?: fallback.email))
    }

    /**
     * 원래 체인지셋을 오래된 것부터 받는 쪽 머리 위에 하나씩 다시 적용한다(hg4j `GraftInMemory`, 작업 파일 없이). 작성자, 날짜, 메시지는 그대로이고, 받는 쪽이
     * topic이면 새 체인지셋마다 그 topic을 적는다. 새 체인지셋의 노드를 만든 순서대로 돌려주고(만든 것이 없으면 받는 머리 하나), 충돌하거나 병합 체인지셋이 섞여 있으면 아무것도 바꾸지 않고 `null`이다.
     */
    private fun rebase(pullRequest: PullRequest, merged: Merged): List<String>? {
        if (merged.commits.any { it.parentCount != 1 }) return null
        val to = requireNotNull(pullRequest.toProject)
        return repositories.open(owner(to), name(to)).use { hg ->
            val command = graft(hg, merged)
            // 그래프트는 원본의 extra를 옮기지 않으므로 받는 topic을 여기서 적는다
            topicOf(hg, pullRequest, merged.left)?.let { command.addExtra(TOPIC, it.toByteArray()) }
            when (val outcome = command.call()) {
                // 모두 건너뛰면 받는 쪽이 이미 다 가지고 있는 것이라 받는 머리를 그대로 둔다
                is GraftOutcome.Applied -> outcome.steps().mapNotNull { it.result()?.toHex() }.ifEmpty { listOf(merged.left) }
                is GraftOutcome.NoChange -> listOf(merged.left)
                is GraftOutcome.Conflicted -> null
            }
        }
    }

    /** 가져온 커밋을 오래된 것부터 받는 머리 위에 다시 적용하는 명령이다. 원본이 secret이라 secret 포함 핸들로 만든다. */
    private fun graft(hg: Hg, merged: Merged) = hg.includingSecret().graft().setDestination(NodeId.fromHex(merged.left))
        .setSources(merged.commits.reversed().map { NodeId.fromHex(it.id) })

    /** 리베이스를 할 수 없는 이유이다: 병합 체인지셋이 섞여 있으면 `merge-commits`, 한 체인지셋이라도 충돌하면 `conflict`, 할 수 있으면 `null`이다. */
    override fun rebaseBlocked(pullRequest: PullRequest): String? = locked(pullRequest) {
        if (targetMissing(pullRequest)) return@locked null
        val merged = prepare(pullRequest, refName = null)
        if (merged.commits.isEmpty() || merged.commits.size > REBASE_CHECK_LIMIT) return@locked null
        if (merged.commits.any { it.parentCount != 1 }) return@locked "merge-commits"
        val to = requireNotNull(pullRequest.toProject)
        repositories.open(owner(to), name(to)).use { hg ->
            if (graft(hg, merged).setDryRun(true).call() is GraftOutcome.Conflicted) "conflict" else null
        }
    }

    override fun mergeCommitBlocked(pullRequest: PullRequest): Boolean {
        if (!intoTopic(pullRequest) || targetMissing(pullRequest)) return false
        return locked(pullRequest) { publishesIntoTopic(pullRequest, prepare(pullRequest, refName = null)) }
    }

    override fun targetMissing(pullRequest: PullRequest): Boolean {
        if (!intoTopic(pullRequest)) return false
        val to = requireNotNull(pullRequest.toProject)
        return repositories.open(owner(to), name(to)).use { hg -> HgRevisions.resolve(hg, pullRequest.toBranch) == null }
    }

    private fun intoTopic(pullRequest: PullRequest): Boolean = HgTopics.isTopicBranch(pullRequest.toProject?.vcs, pullRequest.toBranch)

    /** 받는 쪽이 topic이면 그 topic 이름이다. 받는 머리 [head]에 적힌 값이다. */
    private fun topicOf(hg: Hg, pullRequest: PullRequest, head: String): String? =
        if (intoTopic(pullRequest)) HgChangesets.read(hg, head)?.draftTopic else null

    /** topic으로 병합 커밋을 만들면 topic 없는 커밋이 받는 저장소에 새로 공개되는지이다. 받는 쪽에 아직 없는 커밋이 보내는 쪽에서 draft topic이 아니면 그렇다. */
    private fun publishesIntoTopic(pullRequest: PullRequest, merged: Merged): Boolean {
        if (!intoTopic(pullRequest)) return false
        val to = requireNotNull(pullRequest.toProject); val from = requireNotNull(pullRequest.fromProject)
        val unpublished = repositories.open(owner(to), name(to)).use { hg -> HgChangesets.unpublished(hg, merged.commits.map { it.id }) }
        if (unpublished.isEmpty()) return false
        return repositories.open(owner(from), name(from)).use { hg ->
            val source = HgChangesets.readAll(hg, unpublished)
            unpublished.any { source[it]?.draftTopic == null }
        }
    }

    override fun commitsBetween(pullRequest: PullRequest, from: String, to: String): List<CommitInfo> = commits.range(requireNotNull(pullRequest.toProject), from, to)

    override fun headRef(pullRequest: PullRequest): String = refs.headRef(requireNotNull(pullRequest.id))

    override fun mergedRef(pullRequest: PullRequest): String = refs.mergedRef(requireNotNull(pullRequest.id))

    /**
     * 보내는 쪽 머리를 받는 저장소로 가져오고(secret, [refName]이 있으면 그 이름표로 가리킨다) 받는 쪽 머리와 병합해 본다. 병합 커밋은 만들지 않는다.
     */
    private fun prepare(pullRequest: PullRequest, refName: String?): Merged {
        val to = requireNotNull(pullRequest.toProject); val from = requireNotNull(pullRequest.fromProject)
        val fromNode = repositories.open(owner(from), name(from)).use { hg -> HgRevisions.resolve(hg, pullRequest.fromBranch) }
            ?: throw IllegalArgumentException("Ref '${pullRequest.fromBranch}' does not exist in Mercurial repository '${owner(from)}/${name(from)}'")
        refs.fetch(owner(to), name(to), owner(from), name(from), fromNode, refName)
        // 받는 머리와 한 번에 읽는다. 나누어 읽으면 그사이 생긴 머리를 전부터 있던 것으로 안다
        val (target, defaultHeads) = repositories.open(owner(to), name(to)).use { hg -> HgRevisions.resolve(hg, pullRequest.toBranch) to HgTopics.openPlainHeads(hg, HgRepositories.DEFAULT_BRANCH) }
        val toNode = target
            ?: throw IllegalArgumentException("Ref '${pullRequest.toBranch}' does not exist in Mercurial repository '${owner(to)}/${name(to)}'")
        val conflict = repositories.open(owner(to), name(to)).use { hg ->
            hg.includingSecret().treeMerge().setOurs(NodeId.fromHex(toNode)).setTheirs(NodeId.fromHex(fromNode)).call().conflicts().isNotEmpty()
        }
        return Merged(conflict, commits.range(to, toNode, fromNode), toNode, fromNode, defaultHeads)
    }

    /** 병합 체인지셋을 만든다. 부모는 (받는 쪽 머리, 보내는 쪽 머리) 둘이다. */
    private fun createMerge(pullRequest: PullRequest, merged: Merged, user: String, message: String = MergeMessages.message(pullRequest, merged.commits)): String =
        writeMergeCommit(pullRequest, merged, user, message, squash = false)

    private fun createSquash(pullRequest: PullRequest, merged: Merged, user: String, message: String): String =
        writeMergeCommit(pullRequest, merged, user, message, squash = true)

    private fun writeMergeCommit(pullRequest: PullRequest, merged: Merged, user: String, message: String, squash: Boolean): String {
        val to = requireNotNull(pullRequest.toProject)
        return repositories.open(owner(to), name(to)).use { hg ->
            val all = hg.includingSecret()
            val command = if (squash) all.squash() else all.merge()
            command.setP1(NodeId.fromHex(merged.left)).setP2(NodeId.fromHex(merged.right)).setUser(HgUser(user)).setMessage(message)
                .setDate(OffsetDateTime.now()).setAllowAncestorMerge(true)
            topicOf(hg, pullRequest, merged.left)?.let { command.addExtra(TOPIC, it.toByteArray()) }
            when (val outcome = command.call()) {
                is MergeOutcome.Created -> requireNotNull(outcome.node()).toHex()
                // 받는 머리와 결과가 같은 스쿼시는 커밋을 만들지 않는다
                is MergeOutcome.NoChange -> merged.left
                is MergeOutcome.Conflicted -> error("병합 시험은 충돌이 아니었는데 병합 커밋에서 충돌했다: ${outcome.files()}")
            }
        }
    }

    private fun parentsOf(project: dev.yona.domain.project.Project, node: String): List<String> =
        repositories.open(owner(project), name(project)).use { hg -> HgChangesets.read(hg, node)?.parents.orEmpty() }

    private fun owner(project: dev.yona.domain.project.Project) = requireNotNull(project.owner)

    private fun name(project: dev.yona.domain.project.Project) = requireNotNull(project.name)

    private fun <T> locked(pullRequest: PullRequest, action: () -> T): T {
        val lock = locks.computeIfAbsent(requireNotNull(pullRequest.toProject?.id)) { ReentrantLock() }
        lock.lock()
        try {
            return action()
        } finally {
            lock.unlock()
        }
    }

    private companion object {
        /** 리베이스 가능 여부를 시험하는 커밋 수의 상한이다. 넘으면 시험하지 않는다(Git과 같다, D-41 7번). */
        const val REBASE_CHECK_LIMIT = 200

        /** topic을 적는 changeset extra의 이름이다. */
        const val TOPIC = "topic"
    }
}
