package dev.yona.repository.hg

import dev.yona.domain.project.Project
import dev.yona.domain.vcs.VcsType
import dev.yona.repository.CommitInfo
import dev.yona.repository.CommitReader
import io.github.search5.hg4j.api.Hg
import org.springframework.stereotype.Component
import java.util.Date

/**
 * Mercurial 저장소의 커밋을 hg4j로 읽는 [CommitReader] 구현이다(X-7, D-86). 결과는 Git, Subversion과 같은 [CommitInfo]이다.
 *
 * - 커밋 번호는 40자 노드이고 짧은 번호는 12자이다(Mercurial의 관례). 리비전 번호(`0`, `1`…)는 저장소마다 달라 공유되지 않으므로 결과에 쓰지 않는다.
 * - 사용자 문자열은 `이름 <이메일>`로 읽는다. 이메일이 없으면 작성자는 문자열 전체이고 이메일은 비어 있다. Mercurial에는 커미터가 따로 없어 작성자와 같다.
 * - 이력은 리비전에서 거슬러 오른 조상을 최근 리비전 순으로 모은다. 경로를 주면 그 파일이나 폴더를 바꾼 체인지셋만 모은다(병합 체인지셋은 바꾼
 *   파일 목록이 거의 비어 있어 경로를 주면 빠진다).
 */
@Component
class HgCommitReader(private val hg: HgRepositories) : CommitReader {

    override val type: VcsType get() = VcsType.MERCURIAL

    private fun open(project: Project) = hg.open(requireNotNull(project.owner), requireNotNull(project.name))

    override fun history(project: Project, page: Int, size: Int, revision: String?, path: String?): List<CommitInfo>? = open(project).use { h ->
        val node = HgRevisions.resolve(h, revision) ?: return null
        val wanted = path?.trim('/')?.takeIf { it.isNotEmpty() }
        val signatures = HgSignatures.visibleAt(h, node)
        HgChangesets.history(h, node, wanted, page.toLong() * size, size).map { info(it, signatures) }
    }

    override fun commit(project: Project, revision: String): CommitInfo? = open(project).use { h ->
        val found = HgRewrites.readable(h, revision) ?: return null
        HgChangesets.read(found.hg, found.node)?.let { info(it, HgSignatures.visibleAt(h, HgRevisions.head(h))) }
    }

    /** [revision]이 다시 쓴 커밋이면 그것을 대신하는 커밋들의 40자 노드이고, 그렇지 않으면 빈 목록이다. */
    fun rewrittenTo(project: Project, revision: String): List<String> = open(project).use { h ->
        if (HgRevisions.resolve(h, revision) != null) emptyList() else HgRewrites.rewritten(h, revision)?.successors.orEmpty()
    }

    override fun commits(project: Project, ids: Collection<String>): Map<String, CommitInfo> =
        commits(project, ids) { h, _ -> HgSignatures.visibleAt(h, HgRevisions.head(h)) }

    /**
     * 서명은 서명한 커밋의 후손에 담기므로 [ids] 가운데 머리에서 보이는 `.hgsigs`로 판정한다(푸시의 [HgSignedCommits]와 같은 기준). 풀 리퀘스트의 서명은 병합하기
     * 전에는 `default`에서 보이지 않는다. 서명 파일만 바꾸는 커밋은 서명하지 않아도 되는 것으로 표시한다.
     */
    override fun commitsToVerify(project: Project, ids: Collection<String>): Map<String, CommitInfo> =
        commits(project, ids, markExempt = true) { h, changesets ->
            val parents = changesets.values.flatMap { it.parents }.toSet()
            changesets.keys.filter { it !in parents }.fold(emptyMap()) { all, head -> HgSignatures.visibleAt(h, head) + all }
        }

    private fun commits(
        project: Project, ids: Collection<String>, markExempt: Boolean = false, signaturesOf: (Hg, Map<String, HgChangeset>) -> Map<String, dev.yona.domain.gpgkey.SignedPayload>
    ): Map<String, CommitInfo> {
        if (ids.isEmpty()) return emptyMap()
        return open(project).use { h ->
            // 전체 번호는 한 번에 읽는다. 이름이나 짧은 번호, 다시 쓴 커밋만 하나씩 푼다. 푸는 데마다 이름표와 태그와 머리를 모두 읽는다
            val direct = HgChangesets.readAll(h, ids)
            val nodes = ids.distinct().mapNotNull { id -> (if (id in direct) id else runCatching { HgRewrites.readable(h, id) }.getOrNull()?.node)?.let { id to it } }
            val all = h.includingSecretAndHidden()
            val changesets = HgChangesets.readAll(all, nodes.map { it.second })
            val signatures = signaturesOf(h, changesets)
            nodes.mapNotNull { (id, node) -> changesets[node]?.let { id to info(it, signatures).copy(signatureExempt = markExempt && HgSignatures.onlySigns(all, it)) } }.toMap()
        }
    }

    override fun pushedCommits(project: Project, oldId: String, newId: String): List<CommitInfo> = open(project).use { h ->
        if (oldId == dev.yona.domain.vcs.RefUpdate.NULL_ID) return listOfNotNull(HgChangesets.read(h, newId)?.let { info(it) })
        // 강제 갱신의 옛 머리는 amend나 rebase로 가려져 있을 수 있다. 못 읽으면 조상 전부가 새 커밋이 된다
        HgChangesets.range(h.includingSecretAndHidden(), newId, listOf(oldId)).map { info(it) }
    }

    /**
     * [to]에서 [from]의 조상을 뺀 커밋을 최근 순으로 돌려준다(Git의 `log from..to`). [from]과 [to]는 이름표, 태그, 노드 등 [HgRevisions.resolve]가 푸는
     * 값이다. 풀 수 없으면 빈 목록이다. 풀 리퀘스트가 가져오는 커밋을 모을 때 쓴다.
     */
    fun range(project: Project, from: String, to: String): List<CommitInfo> = open(project).use { h ->
        val fromNode = HgRevisions.resolve(h, from) ?: return emptyList()
        val toNode = HgRevisions.resolve(h, to) ?: return emptyList()
        HgChangesets.range(h, toNode, listOf(fromNode)).map { info(it) }
    }

    override fun parentOf(project: Project, revision: String): CommitInfo? = open(project).use { h ->
        val found = HgRewrites.readable(h, revision) ?: return null
        val first = HgChangesets.read(found.hg, found.node)?.parents?.firstOrNull() ?: return null
        HgChangesets.read(found.hg, first)?.let { info(it) }
    }

    /** 커밋 정보이다. [signatures]는 보고 있는 리비전에서 보이는 `.hgsigs`의 서명이다(노드 → 서명, [HgSignatures.visibleAt]). 없으면 서명 없음이다. */
    private fun info(changeset: HgChangeset, signatures: Map<String, dev.yona.domain.gpgkey.SignedPayload> = emptyMap()): CommitInfo {
        val (name, email) = HgAuthors.parse(changeset.author)
        val time = Date(changeset.timestamp * 1000L)
        val message = changeset.message
        return CommitInfo(
            id = changeset.node, shortId = changeset.node.take(SHORT_ID), shortMessage = shortMessage(message), message = message,
            authorName = name, authorEmail = email, authorDate = time, committerName = name, committerEmail = email, commitTime = time,
            parentCount = changeset.parents.size, signature = signatures[changeset.node]
        )
    }

    /** 메시지의 첫 문단이다. 줄바꿈은 공백으로 바꾼다(Git의 `shortMessage`와 같다). */
    private fun shortMessage(message: String): String = message.substringBefore("\n\n").replace('\n', ' ').trim()

    private companion object {
        /** Mercurial의 관례인 짧은 커밋 번호 길이이다. */
        const val SHORT_ID = 12
    }
}

/** Mercurial 사용자 문자열(`이름 <이메일>`)을 읽는다. */
object HgAuthors {

    private val NAMED = Regex("""^(.*?)\s*<([^<>]*)>\s*$""")

    /** `(이름, 이메일)`이다. 이메일이 없으면 이름은 문자열 전체이고 이메일은 비어 있다. 이메일 주소만 있으면 이름과 이메일이 모두 그 주소이다. */
    fun parse(author: String): Pair<String, String> {
        val named = NAMED.find(author)
        if (named != null) return named.groupValues[1].trim().ifEmpty { named.groupValues[2] } to named.groupValues[2]
        val bare = author.trim()
        return bare to if (bare.contains('@') && !bare.contains(' ')) bare else ""
    }
}
