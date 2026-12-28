package dev.yona.repository.hg

import io.github.search5.hg4j.NodeId
import io.github.search5.hg4j.Phase
import io.github.search5.hg4j.api.Hg

/**
 * topic(hg-evolve의 가벼운 기능 브랜치)을 읽고 다룬다(D-148). topic은 체인지셋에 `topic` 값으로 적히며 그 체인지셋이 draft인 동안에만 뜻이 있다.
 * public이 되면 topic은 사라지고 그 커밋은 이름 붙은 브랜치의 커밋이다.
 *
 * Yona는 draft인 topic을 `topic/<브랜치>/<이름>` 브랜치로 보인다(Heptapod와 같은 이름이다). topic이 없는 커밋은 push를 받은 뒤 바로 public으로 바꾸므로
 * 저장소에 draft로 남는 것은 topic 커밋뿐이다.
 */
object HgTopics {

    /** topic 브랜치 이름의 접두어이다. */
    const val PREFIX = "topic/"

    /** [branch](전체 ref 이름도 된다)가 [vcs] 프로젝트의 topic 브랜치이면 `true`이다. */
    fun isTopicBranch(vcs: String?, branch: String?): Boolean =
        vcs == "Mercurial" && branch != null && branch.removePrefix(HgRepositories.HEADS).startsWith(PREFIX)

    /** draft인 topic 체인지셋 전부이다. 머리에서 draft인 부모만 따라 내려가므로 비용은 draft와 머리의 수에 비례한다. secret은 뺀다. */
    fun drafts(hg: Hg): List<HgChangeset> = allDrafts(hg, heads(hg)).filter { it.draftTopic != null }

    /** [heads]에서 이어진 draft 체인지셋 전부이다. */
    private fun allDrafts(hg: Hg, heads: List<String>): Collection<HgChangeset> {
        val found = LinkedHashMap<String, HgChangeset>()
        var frontier = heads
        while (frontier.isNotEmpty()) {
            val draft = HgChangesets.readAll(hg, frontier).values.filter { it.draft && found.put(it.node, it) == null }
            frontier = draft.flatMap { it.parents }.filter { it !in found }.distinct()
        }
        return found.values
    }

    /** topic 브랜치 이름과 그 머리이다. 머리가 여럿이면 가장 늦게 커밋한 것이다. */
    fun branches(hg: Hg, drafts: List<HgChangeset> = drafts(hg)): Map<String, String> =
        drafts.groupBy { name(it) }.mapValues { (_, members) ->
            val parents = members.flatMap { it.parents }.toSet()
            members.filter { it.node !in parents }.maxBy { it.timestamp }.node
        }

    /** 이 체인지셋의 topic 브랜치 이름이다. draft인 topic 체인지셋에만 쓴다. */
    fun name(changeset: HgChangeset): String = "$PREFIX${changeset.branch}/${changeset.draftTopic}"

    /**
     * 이름 붙은 브랜치 [branch]에서 draft topic을 뺀 머리들이며 나중에 생긴(로컬 리비전 번호가 큰) 것이 앞이다. 맨 앞이 Mercurial이 말하는 브랜치 끝이다.
     * topic이 가려 머리가 아니게 된 커밋도 머리로 본다. 관련 없는 topic이 있고 없음에 따라 끝이나 머리의 수가 달라지지 않는다. 그런 커밋이 없으면 비어 있다.
     */
    fun plainHeads(hg: Hg, branch: String, drafts: List<HgChangeset> = drafts(hg)): List<String> {
        val open = hg.branches().call().firstOrNull { it.branch.value == branch }?.let { found -> hg.branches().setBranch(found.branch).call().map { it.node.toHex() } }.orEmpty()
        if (drafts.isEmpty()) return open
        val candidates = HgChangesets.readAll(hg, (open + drafts.flatMap { it.parents }).distinct()).values
            .filter { it.branch == branch && it.draftTopic == null }.map { it.node }
        val heads = candidates.filter { one -> candidates.none { other -> other != one && HgChangesets.isAncestor(hg, one, other) } }
        return if (heads.all { it in open }) open.filter { it in heads } else HgRevisions.newestFirst(hg, heads)
    }

    /** 이름 붙은 브랜치 [branch]의 열린 머리 가운데 draft topic이 아닌 것 전부이다. [plainHeads]와 달리 갈라진 머리도 모두 담는다. */
    fun openPlainHeads(hg: Hg, branch: String): Set<String> {
        val open = hg.branches().call().filter { it.branch.value == branch }.flatMap { found -> hg.branches().setBranch(found.branch).call().map { it.node.toHex() } }
        return HgChangesets.readAll(hg, open).values.filter { it.draftTopic == null }.mapTo(HashSet()) { it.node }
    }

    /** [nodes] 가운데 topic이 없는 draft를 public으로 바꾼다. 그 조상도 함께 public이 된다. */
    fun publishPlain(hg: Hg, nodes: Collection<String>) {
        val plain = HgChangesets.readAll(hg, nodes).values.filter { it.draft && it.draftTopic == null }.map { it.node }
        publish(hg, plain)
    }

    /** 저장소에 있는 topic 없는 draft를 모두 public으로 바꾼다. 그 조상인 topic도 함께 public이 된다. 저장소를 가져온 직후에 쓴다. */
    fun publishAllPlain(hg: Hg) = publish(hg, allDrafts(hg, heads(hg, closed = true)).filter { it.draftTopic == null }.map { it.node })

    /**
     * 저장소에 남아 있던 topic 없는 draft를 public으로 바꾼다. 전에 가져왔거나 push 뒤처리를 하지 못한 저장소를 바로잡는다. 리뷰 전인 topic 위에 있는 것은 그
     * topic까지 public이 되므로 그대로 둔다.
     */
    fun publishLeftovers(hg: Hg) {
        val drafts = allDrafts(hg, heads(hg, closed = true))
        val children = drafts.flatMap { child -> child.parents.map { it to child.node } }.groupBy({ it.first }, { it.second })
        val onTopic = HashSet<String>()
        var frontier = drafts.filter { it.draftTopic != null }.map { it.node }
        while (frontier.isNotEmpty()) frontier = frontier.filter { onTopic.add(it) }.flatMap { children[it].orEmpty() }
        publish(hg, drafts.map { it.node }.filter { it !in onTopic })
    }

    /** [nodes]와 그 조상을 public으로 바꾼다. 비어 있으면 아무 일도 하지 않는다. */
    fun publish(hg: Hg, nodes: Collection<String>) {
        if (nodes.isEmpty()) return
        hg.includingSecret().phase().setRevisions(nodes.map { NodeId.fromHex(it) }).setPhase(Phase.PUBLIC).call()
    }

    /** 모든 이름 붙은 브랜치의 머리이다. [closed]이면 닫은 머리도 넣는다. */
    private fun heads(hg: Hg, closed: Boolean = false): List<String> = hg.branches().setIncludeClosed(closed).call().flatMap { branch ->
        hg.branches().setBranch(branch.branch).setIncludeClosed(closed).call().map { it.node.toHex() }
    }
}
