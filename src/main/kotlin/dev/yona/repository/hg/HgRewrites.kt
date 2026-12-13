package dev.yona.repository.hg

import io.github.search5.hg4j.NodeId
import io.github.search5.hg4j.Phase
import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.model.SuccessorFate
import io.github.search5.hg4j.errors.HgException

/**
 * amend, rebase, 스쿼시로 다시 써서 가려진(obsolete) 커밋을 읽는 화면에서 다시 찾는다(D-149). 본문과 이슈 기록, 리뷰 댓글에 남은 옛 커밋 번호가 계속
 * 열리게 하기 위한 것이다.
 *
 * 다시 쓴 커밋만 찾는다. 버린(prune) 커밋, 후속이 모두 secret인 커밋, secret인 옛 커밋은 없는 것으로 본다. 읽기 경로에서만 쓰며 브랜치, 태그, 커밋,
 * 병합을 만드는 쓰기 경로는 [HgRevisions.resolve]를 그대로 써 가려진 커밋을 찾지 못한다.
 */
object HgRewrites {

    /** 풀어낸 커밋이다. [hg]는 [node]를 읽을 수 있는 핸들이며 가려진 커밋이면 가려진 것까지 보는 핸들이다. */
    class Readable(val hg: Hg, val node: String)

    /**
     * [spec]을 읽기 화면용으로 푼다. 먼저 [HgRevisions.resolve]로 풀고, 풀리지 않는 16진 커밋 번호이면 다시 쓴 커밋을 찾는다. 없으면 `null`이다.
     * 돌려주는 핸들은 [hg]와 자원을 함께 쓰므로 따로 닫지 않는다.
     */
    fun readable(hg: Hg, spec: String?): Readable? {
        HgRevisions.resolve(hg, spec)?.let { return Readable(hg, it) }
        val found = rewritten(hg, spec ?: return null) ?: return null
        return Readable(hg.includingSecretAndHidden(), found.node)
    }

    /** [spec]이 다시 쓴 커밋이면 그 노드와 그것을 대신하는 커밋들의 노드이고, 그렇지 않으면 `null`이다. */
    fun rewritten(hg: Hg, spec: String): Rewritten? {
        if (!HEX.matches(spec)) return null
        return try {
            val all = hg.includingSecretAndHidden()
            val node = all.resolve().setHexPrefixOnly(spec.lowercase()).call()
            val changeset = all.changesets().setNodes(listOf(node)).call().values.firstOrNull() ?: return null
            if (changeset.phase() == Phase.SECRET) return null
            val result = all.successors().setRevision(node).call()
            if (result.fate() !in REWRITTEN_FATES) return null
            val replacements = result.finalSets().flatten().map { it.node() }.distinct()
            val successors = all.changesets().setNodes(replacements).call().values.filter { it.phase() != Phase.SECRET }.map { it.node().toHex() }
            if (successors.isEmpty()) null else Rewritten(node.toHex(), successors)
        } catch (e: HgException) {
            null
        }
    }

    /** 다시 쓴 커밋 [node]와 그것을 대신하는 커밋 [successors]이다. */
    class Rewritten(val node: String, val successors: List<String>)

    private val HEX = Regex("[0-9a-fA-F]{7,40}")
    private val REWRITTEN_FATES = setOf(SuccessorFate.REWRITTEN, SuccessorFate.SPLIT, SuccessorFate.DIVERGED)
}
