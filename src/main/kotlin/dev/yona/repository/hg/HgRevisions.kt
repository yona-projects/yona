package dev.yona.repository.hg


import io.github.search5.hg4j.NodeId
import io.github.search5.hg4j.RevisionSelector
import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.api.ResolveCommand
import io.github.search5.hg4j.errors.HgLookupException

/**
 * Mercurial 저장소에서 리비전 문자열을 커밋 번호(40자 16진수 노드)로 풀고 이름표와 태그를 읽는다. hg4j도 이름을 풀지만 풀 리퀘스트의
 * 예약 이름표와 브랜치를 가리는 이름표까지 풀므로, 이름은 여기서 풀고 hg4j에는 번호와 16진수만 맡긴다.
 *
 * 풀이 순서는 다음과 같다: 비어 있거나 `HEAD`이면 기본 위치, `refs/heads/<브랜치>`, `refs/tags/<태그>`, `default`와 topic 브랜치(`topic/…`), 이름표, 태그, 그 밖의
 * 이름 붙은 브랜치, `tip`, 숫자(로컬 리비전 번호), 40자 노드와 16진수 접두어(하나로 정해질 때만). `default`와 topic이 태그보다 먼저인 것은 리뷰 전인 topic의
 * `.hgtags`에 적은 같은 이름의 태그가 진짜 브랜치를 가리지 못하게 하려는 것이다. 이름표와 태그가 번호나 접두어보다 먼저인 것은 Mercurial과 같다.
 */
object HgRevisions {

    /**
     * 화면과 API가 브랜치로 다루는 이름표와 가리키는 노드이다. 예약 이름표(풀 리퀘스트의 숨은 참조)와, 이름 붙은 브랜치 `default`나 topic(`topic/…`)과 이름이 같은
     * 이름표는 뺀다. 그런 이름표를 브랜치로 보이면 진짜 `default`나 topic으로 여겨져 보호 규칙을 피한다(A-712). push도 거절한다([HgHooks]).
     */
    fun bookmarks(hg: Hg): Map<String, String> = allBookmarks(hg).filterKeys { !it.startsWith(HgRepositories.RESERVED_BOOKMARK_PREFIX) && !shadowsBranch(it) }

    /** 이름표 [name]이 이름 붙은 브랜치 `default`나 topic 브랜치의 이름을 가리면 `true`이다. */
    fun shadowsBranch(name: String): Boolean = name == HgRepositories.DEFAULT_BRANCH || name.startsWith(HgTopics.PREFIX)

    /** 예약 이름표까지 든 모든 이름표이다. 예약 이름표는 비공개(secret) 풀 리퀘스트 head를 가리킬 수 있어 secret을 포함해 읽는다. */
    fun allBookmarks(hg: Hg): Map<String, String> = hg.includingSecret().bookmarks().call().associate { it.name to it.node.toHex() }

    /** 이름 붙은 브랜치 `default`의 끝(secret과 draft topic 제외)이며 그런 커밋이 없으면 `null`이다. */
    fun defaultTip(hg: Hg): String? = branchTip(hg, HgRepositories.DEFAULT_BRANCH)

    /** Yona가 브랜치로 보이는 이름과 가리키는 노드이다. 기본 브랜치 `default`, draft topic([HgTopics]), 이름표이다. `default`와 topic의 이름을 가리는 이름표는 [bookmarks]가 뺀다. */
    fun branchHeads(hg: Hg): Map<String, String> {
        val drafts = HgTopics.drafts(hg)
        val default = HgTopics.plainHeads(hg, HgRepositories.DEFAULT_BRANCH, drafts).firstOrNull()
        return listOfNotNull(default?.let { HgRepositories.DEFAULT_BRANCH to it }).toMap() + HgTopics.branches(hg, drafts) + bookmarks(hg)
    }

    /** [branchHeads]의 이름만이다. */
    fun branchNames(hg: Hg): Collection<String> = branchHeads(hg).keys

    /** 태그 이름과 가리키는 노드이다. 태그는 늘 열린 머리들에서 읽으며 가상 태그 `tip`은 뺀다. */
    fun tags(hg: Hg): Map<String, String> = hg.tags().call().filter { it.name != "tip" }.associate { it.name to it.node.toHex() }

    /** 코드 화면의 기본 위치이다. `default` 브랜치의 끝, 그 브랜치가 없으면 저장소의 끝이며 비어 있으면 `null`이다. */
    fun head(hg: Hg): String? = defaultTip(hg) ?: tip(hg)

    /** 저장소의 끝(secret 제외)이며 비어 있으면 `null`이다. */
    fun tip(hg: Hg): String? = hg.tip().call().takeIf { !it.isZero }?.toHex()

    private fun branchTip(hg: Hg, branch: String): String? = HgTopics.plainHeads(hg, branch).firstOrNull()

    /**
     * 화면과 API가 받은 리비전 글을 노드로 푼다. 순서는 [HgRevisions]의 설명과 같다.
     * 40자 노드와 [SECRET_PREFIX_LENGTH]자 이상의 16진 접두어는 비공개(secret)인 풀 리퀘스트 head도 가리킬 수 있게 secret을 포함해 푼다. 권한은 호출하는 쪽에서
     * 이미 검사한 뒤이다. 리비전 번호와 짧은 접두어는 차례로 넣어 볼 수 있어, 아직 풀 리퀘스트로 내지 않은 비공개 커밋이 드러나지 않게 secret을 뺀다.
     */
    fun resolve(hg: Hg, spec: String?): String? {
        if (spec.isNullOrEmpty() || spec == "HEAD") return head(hg)
        if (spec.startsWith(HgRepositories.HEADS)) return branchHeads(hg)[spec.removePrefix(HgRepositories.HEADS)]
        if (spec.startsWith(HgRepositories.TAGS)) return tags(hg)[spec.removePrefix(HgRepositories.TAGS)]
        if (shadowsBranch(spec)) branchHeads(hg)[spec]?.let { return it }
        bookmarks(hg)[spec]?.let { return it }
        tags(hg)[spec]?.let { return it }
        branchTip(hg, spec)?.let { return it }
        if (spec.equals("tip", ignoreCase = true)) return tip(hg)
        if (NUMBER.matches(spec)) spec.toLongOrNull()?.let { number -> lookup { hg.resolve().setSelector(RevisionSelector.Rev(number)) } }?.let { return it }
        if (!HEX.matches(spec)) return null
        return lookup { hg.resolve().setHexPrefixOnly(spec.lowercase()) } ?: if (LONG_HEX.matches(spec)) lookup { hg.includingSecret().resolve().setHexPrefixOnly(spec.lowercase()) } else null
    }

    /** [nodes]를 로컬 리비전 번호가 큰 것(나중에 생긴 것)부터 늘어놓는다. 저장소의 끝에서 거슬러 오르며 찾으므로 비용은 끝까지의 거리에 비례한다. */
    fun newestFirst(hg: Hg, nodes: Collection<String>): List<String> {
        val remaining = LinkedHashSet(nodes)
        val ordered = ArrayList<String>()
        for (node in fromEnd(hg)) {
            if (remaining.size < 2) break
            if (remaining.remove(node)) ordered += node
        }
        return ordered + remaining
    }

    /** 저장소의 모든 체인지셋(secret과 가려진 것 포함)을 로컬 리비전 번호가 큰 것부터 하나씩 읽는다. */
    fun fromEnd(hg: Hg): Sequence<String> {
        val all = hg.includingSecretAndHidden()
        return generateSequence(-1L) { it - 1 }.map { number -> lookup { all.resolve().setSelector(RevisionSelector.Rev(number)) } }.takeWhile { it != null }.filterNotNull()
    }

    private inline fun lookup(command: () -> ResolveCommand): String? = try {
        command().call().takeIf { !it.isZero }?.toHex()
    } catch (e: HgLookupException) {
        null
    }

    /** 문자열이 40자 16진 노드이면 [NodeId]이고 아니면 `null`이다. */
    fun nodeId(hex: String): NodeId? = if (HEX40.matches(hex)) NodeId.fromHex(hex) else null

    private val NUMBER = Regex("-?[0-9]+")
    private val HEX = Regex("[0-9a-fA-F]{1,40}")
    private val HEX40 = Regex("[0-9a-fA-F]{40}")

    /** secret인 커밋도 찾아 주는 가장 짧은 접두어의 길이이다. 화면이 쓰는 짧은 커밋 번호와 같다. */
    private const val SECRET_PREFIX_LENGTH = 12
    private val LONG_HEX = Regex("[0-9a-fA-F]{$SECRET_PREFIX_LENGTH,40}")
}
