package dev.yona.repository.hg

import io.github.search5.hg4j.NodeId
import io.github.search5.hg4j.RevisionSelector
import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.errors.HgException
import io.github.search5.hg4j.model.SigLine
import dev.yona.domain.gpgkey.SignedPayload

/**
 * Mercurial 커밋의 서명을 읽는다(X-7 9c, `decisions.md` D-88). Mercurial의 서명(`hg sign`, `hgext/gpg`)은 **체인지셋의 노드(40자 16진수와 줄바꿈)만** 서명하고,
 * 그 서명은 저장소 안 `.hgsigs` 파일에 한 줄(`<노드> 0 <base64 서명>`)로 적어 **나중 커밋**에 담는다. 그래서 서명한 커밋 자신은 서명을 갖지 못하고, 어떤 커밋이
 * 서명됐는지는 **보고 있는 리비전에서 보이는 `.hgsigs`**로 정한다(`hg sigs`와 같은 기준, D-88 1번). 서명 검증은 Git과 같은 `GpgVerificationService`가 한다.
 */
object HgSignatures {

    /**
     * 리비전 [atNode]에서 보이는 `.hgsigs`가 담은 서명이다: 서명한 노드(40자) → 서명 원문과 서명. 한 노드에 서명이 여럿이면 앞의 것이다. `.hgsigs`가 없거나 읽을
     * 수 없는 줄은 서명 없음으로 보고 건너뛴다(한 줄이 깨졌다고 나머지 서명까지 버리지 않는다). [atNode]가 `null`이면 비어 있다.
     */
    fun visibleAt(hg: Hg, atNode: String?): Map<String, SignedPayload> {
        val node = atNode?.let { HgRevisions.nodeId(it) } ?: return emptyMap()
        val lines = try {
            hg.includingSecret().sigLinesAt().setRevision(RevisionSelector.Node(node)).call().use { cursor -> cursor.toList() }
        } catch (e: HgException) {
            return emptyMap()
        }
        val result = LinkedHashMap<String, SignedPayload>()
        for (line in lines) {
            // 알 수 없는 서명 버전이나 깨진 줄은 상태가 정상이 아니므로 건너뛴다
            val text = line.signingText() ?: continue
            if (line.state() == SigLine.State.OK) result.putIfAbsent(line.nodeField(), SignedPayload(text, line.signature()))
        }
        return result
    }

    /**
     * 체인지셋이 서명 파일(`.hgsigs`)만 바꾸는 커밋이면 `true`이다. 이런 커밋은 자기 자신을 서명할 수 없다(D-88 3번). 체인지셋에 적힌 바뀐 파일 목록은
     * 클라이언트가 쓴 글이라 사실과 다를 수 있으므로, 첫 부모와 매니페스트를 견주어 실제로 바뀐 파일도 확인한다.
     */
    fun onlySigns(hg: Hg, changeset: HgChangeset): Boolean {
        if (changeset.files.isEmpty() || changeset.files.any { it != SIGS_FILE }) return false
        val parent = changeset.parents.firstOrNull()?.let { HgRevisions.nodeId(it)!! } ?: NodeId.zero()
        return hg.includingSecret().status().setFrom(parent).setTo(HgRevisions.nodeId(changeset.node)!!).call().use { changed -> changed.all { it.path() == SIGS_FILE } }
    }

    /** 서명 파일의 이름이다. */
    const val SIGS_FILE = ".hgsigs"
}
