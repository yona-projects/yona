package dev.yona.repository.hg

import io.github.search5.hg4j.Phase
import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.model.Changeset

/**
 * 화면과 정책이 쓰는 체인지셋 값이다. [timestamp]는 초 단위 시각, [parents]는 부모 노드(0개에서 2개)이다. [topic]은 체인지셋에 적힌 topic이고
 * [draft]는 phase가 draft인지이다.
 */
class HgChangeset(
    val node: String, val author: String, val timestamp: Long, val files: List<String>, val message: String, val parents: List<String>, val branch: String,
    val topic: String? = null, val draft: Boolean = false
) {
    /** draft인 동안의 topic이다. public이거나 topic이 없으면 `null`이다. */
    val draftTopic: String? get() = topic.takeIf { draft }
}

/**
 * hg4j의 체인지셋 조회를 모은다. 모두 secret을 포함해 읽는다. 노드를 이미 안다는 것은 호출하는 쪽이 권한을 검사하고 그 체인지셋을 고른 뒤라는 뜻이며,
 * 풀 리퀘스트의 head는 secret이라 기본 범위에서는 보이지 않는다.
 */
object HgChangesets {

    fun of(changeset: Changeset): HgChangeset = HgChangeset(
        changeset.node().toHex(), changeset.user().text(), changeset.date().toEpochSecond(), changeset.files(), changeset.description(),
        listOf(changeset.parent1(), changeset.parent2()).filter { !it.isZero }.map { it.toHex() }, changeset.branch().value,
        changeset.extra()["topic"]?.takeIf { it.isNotEmpty() }, changeset.phase() == Phase.DRAFT
    )

    /** [node]의 체인지셋이며 저장소에 없으면 `null`이다. */
    fun read(hg: Hg, node: String): HgChangeset? = readAll(hg, listOf(node))[node]

    /** [nodes]의 체인지셋을 노드별로 돌려준다. 없는 노드는 빠진다. */
    fun readAll(hg: Hg, nodes: Collection<String>): Map<String, HgChangeset> {
        val ids = nodes.mapNotNull { HgRevisions.nodeId(it) }
        if (ids.isEmpty()) return emptyMap()
        return hg.includingSecret().changesets().setNodes(ids).call().values.map(::of).associateBy { it.node }
    }

    /** [nodes] 가운데 public이 아닌(draft나 secret인) 것이다. */
    fun unpublished(hg: Hg, nodes: Collection<String>): List<String> {
        val ids = nodes.mapNotNull { HgRevisions.nodeId(it) }
        if (ids.isEmpty()) return emptyList()
        return hg.includingSecret().changesets().setNodes(ids).call().values.filter { it.phase() != Phase.PUBLIC }.map { it.node().toHex() }
    }

    /** [nodes] 가운데 secret인 것이다. 저장소에 없는 노드는 결과에 없다. */
    fun secret(hg: Hg, nodes: Collection<String>): List<String> {
        val ids = nodes.mapNotNull { HgRevisions.nodeId(it) }
        if (ids.isEmpty()) return emptyList()
        return hg.includingSecret().changesets().setNodes(ids).call().values.filter { it.phase() == Phase.SECRET }.map { it.node().toHex() }
    }

    /** [node]가 저장소에 있으면 `true`이다. */
    fun exists(hg: Hg, node: String): Boolean = read(hg, node) != null

    /** [node]와 그 조상(최신 번호 순)을 [limit]개까지 읽는다. [path]를 주면 그 파일이나 폴더를 바꾼 것만 센다. */
    fun history(hg: Hg, node: String, path: String? = null, skip: Long = 0, limit: Int = Int.MAX_VALUE): List<HgChangeset> {
        val start = HgRevisions.nodeId(node) ?: return emptyList()
        val command = hg.includingSecret().log().setStart(start).setSkip(skip).setMaxCount(limit)
        if (path != null) command.setPath(path)
        return command.call().use { cursor -> cursor.map(::of) }
    }

    /** [include]와 그 조상 가운데 [exclude]의 조상이 아닌 것(최신 번호 순)이다. [exclude]가 없는 저장소의 노드이면 조상 전부이다. */
    fun range(hg: Hg, include: String, exclude: Collection<String> = emptyList()): List<HgChangeset> {
        val top = HgRevisions.nodeId(include) ?: return emptyList()
        if (!exists(hg, include)) return emptyList()
        val known = readAll(hg, exclude).keys.mapNotNull { HgRevisions.nodeId(it) }
        if (known.isEmpty()) return history(hg, include)
        return hg.includingSecret().range().setInclude(top).setExclude(known).call().use { cursor -> cursor.map(::of) }
    }

    /** [ancestor]가 [descendant]의 조상(자신 포함)이면 `true`이다. 어느 하나가 저장소에 없으면 `false`이다. */
    fun isAncestor(hg: Hg, ancestor: String, descendant: String): Boolean {
        if (!exists(hg, ancestor) || !exists(hg, descendant)) return false
        return hg.includingSecret().ancestry().setAncestor(HgRevisions.nodeId(ancestor)!!).setDescendant(HgRevisions.nodeId(descendant)!!).call()
    }
}
