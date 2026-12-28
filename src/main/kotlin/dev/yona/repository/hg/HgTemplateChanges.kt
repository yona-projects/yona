package dev.yona.repository.hg

import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.model.PathEntry

/** 체인지셋이 저장소 최상위의 파일 하나를 바꾸는지 판정한다. */
object HgTemplateChanges {

    /**
     * [nodes] 가운데 [path] 파일을 바꾼 것이 하나라도 있으면 `true`이다. 파일이 첫 부모와 다르면 바꾼 것이며, 병합 체인지셋은 모든 부모와 달라야 바꾼 것으로
     * 본다(Git 푸시의 판정과 같다, A-565). 부모가 없는 첫 체인지셋은 파일이 있으면 바꾼 것이다. 한쪽 부모의 변경을 버린 병합도 바꾼 것이다.
     */
    fun any(hg: Hg, nodes: List<String>, path: String): Boolean {
        val changesets = HgChangesets.readAll(hg, nodes)
        return nodes.mapNotNull { changesets[it] }.any { changed(hg, it, path) || dropsInMerge(hg, it, path) }
    }

    /**
     * [kept]에는 없고 [dropped]에만 있는 체인지셋이 [path]를 바꾸어 둘의 파일이 다르면 `true`이다. [dropped]를 버리고 [kept]를 고르면 그 변경이 사라진다.
     */
    fun drops(hg: Hg, kept: String, dropped: String, path: String): Boolean =
        version(hg, kept, path) != version(hg, dropped, path) && HgChangesets.range(hg, dropped, listOf(kept)).any { changed(hg, it, path) }

    private fun changed(hg: Hg, changeset: HgChangeset, path: String): Boolean {
        val current = version(hg, changeset.node, path)
        return if (changeset.parents.isEmpty()) current != null else changeset.parents.all { version(hg, it, path) != current }
    }

    private fun dropsInMerge(hg: Hg, changeset: HgChangeset, path: String): Boolean {
        if (changeset.parents.size < 2) return false
        val current = version(hg, changeset.node, path)
        val (kept, others) = changeset.parents.partition { version(hg, it, path) == current }
        return kept.size == 1 && drops(hg, kept.single(), others.single(), path)
    }

    /** [node]의 [path] 파일 판본(파일 노드와 종류)이며 파일이 없으면 `null`이다. */
    private fun version(hg: Hg, node: String, path: String): String? {
        val entry = hg.includingSecret().manifest().setRevision(HgRevisions.nodeId(node)!!).setPath(path).findOne()
        return (entry as? PathEntry.File)?.entry()?.let { "${it.fileNode().toHex()} ${it.kind()}" }
    }
}
