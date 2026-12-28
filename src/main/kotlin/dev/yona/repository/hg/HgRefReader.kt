package dev.yona.repository.hg

import io.github.search5.hg4j.api.Hg
import dev.yona.domain.project.Project
import dev.yona.domain.vcs.VcsType
import dev.yona.repository.DefaultBranchDeletionException
import dev.yona.repository.RefHead
import dev.yona.repository.RefReader
import dev.yona.repository.TagAuthor
import dev.yona.repository.TagCreation
import dev.yona.repository.TagInfo
import org.springframework.stereotype.Component
import java.util.Date

/**
 * Mercurial 저장소의 브랜치와 태그를 hg4j로 읽는 [RefReader] 구현이다(X-7, D-86, D-147). Yona는 Mercurial의 **이름 붙은 브랜치 `default`와 이름표(bookmark)를
 * 브랜치로** 보인다. 다른 이름 붙은 브랜치는 커밋에 영구히 새겨지고 닫을 수만 있어 Git 브랜치와 맞지 않으므로 목록에 두지 않는다.
 *
 * - 브랜치 이름은 `refs/heads/<이름>`이다. 기본 브랜치는 늘 `default`이다.
 * - 태그는 `refs/tags/<태그>`이다. Mercurial 태그는 `.hgtags` 파일의 한 줄이라 주석 태그의 메시지와 태그 단 사람이 없다(경량 태그로 본다).
 * - 태그 만들기와 지우기는 `.hgtags`를 고친 체인지셋을 만들어 한다([HgTagWriter], A-389).
 */
@Component
class HgRefReader(private val hg: HgRepositories, private val tagWriter: HgTagWriter) : RefReader {

    override val type: VcsType get() = VcsType.MERCURIAL

    private fun open(project: Project) = hg.open(requireNotNull(project.owner), requireNotNull(project.name))

    override fun branches(project: Project): List<RefHead> = open(project).use { h ->
        val heads = HgRevisions.branchHeads(h)
        val changesets = HgChangesets.readAll(h, heads.values)
        heads.mapNotNull { (name, node) -> changesets[node]?.let { head(HgRepositories.HEADS + name, it) } }.sortedByDescending { it.committerDate }
    }

    override fun headBranch(project: Project): RefHead? = open(project).use { h ->
        HgRevisions.defaultTip(h)?.let { return@use head(h, HgRepositories.HEADS + HgRepositories.DEFAULT_BRANCH, it) }
        // `default`가 아닌 이름 붙은 브랜치에만 커밋이 있으면 저장소의 끝을 `HEAD`라는 이름으로 보인다. 커밋이 없으면 `null`이다
        val node = HgRevisions.tip(h) ?: return@use null
        head(h, "HEAD", node)
    }

    /** 이름표를 지운다. 이름 붙은 브랜치 `default`는 지울 수 없으므로 [DefaultBranchDeletionException]이다. */
    override fun deleteBranch(project: Project, branchName: String) {
        val name = branchName.removePrefix(HgRepositories.HEADS)
        open(project).use { h ->
            if (name == HgRepositories.DEFAULT_BRANCH && name !in HgRevisions.bookmarks(h)) throw DefaultBranchDeletionException(branchName)
            h.includingSecret().bookmark().setName(name).setDelete(true).call()
        }
    }

    override fun deleteBranchAt(project: Project, branchName: String, expected: String): Boolean {
        val name = branchName.removePrefix(HgRepositories.HEADS)
        return open(project).use { h ->
            if (name !in HgRevisions.bookmarks(h)) return false
            try {
                h.includingSecret().bookmark().setName(name).setDelete(true).setExpectedTarget(io.github.search5.hg4j.NodeId.fromHex(expected)).call()
                true
            } catch (e: io.github.search5.hg4j.errors.HgRejectedException) {
                // 확인한 뒤에 이름표가 움직였거나 지워졌다
                if (e.kind() != io.github.search5.hg4j.errors.HgErrorKind.CONCURRENT && e.kind() != io.github.search5.hg4j.errors.HgErrorKind.BOOKMARK) throw e
                false
            }
        }
    }

    override fun createBranch(project: Project, branchName: String, startPoint: String) {
        open(project).use { h ->
            val node = requireNotNull(HgRevisions.resolve(h, startPoint)?.let { HgRevisions.nodeId(it) }) { "시작 위치가 없습니다: $startPoint" }
            // 이미 있는 이름표를 옮기지 않는다. hg4j는 후손으로 옮기는 것을 강제로 보지 않아 그냥 두면 보호 규칙 없이 움직인다
            require(!HgRevisions.shadowsBranch(branchName)) { "브랜치나 topic의 이름은 이름표로 쓸 수 없습니다: $branchName" }
            h.includingSecret().bookmark().setName(branchName).setTarget(node).setExpectedAbsent(true).call()
        }
    }

    private fun head(h: Hg, name: String, node: String): RefHead? = HgChangesets.read(h, node)?.let { head(name, it) }

    private fun head(name: String, changeset: HgChangeset) =
        RefHead(name, changeset.node, changeset.node.take(SHORT_ID), Date(changeset.timestamp * 1000L))

    override fun tags(project: Project): List<TagInfo> = open(project).use { h ->
        val tags = HgRevisions.tags(h)
        val changesets = HgChangesets.readAll(h, tags.values)
        tags.map { (name, node) -> tagInfo(name, changesets[node]) }
            .sortedWith(compareBy<TagInfo>({ it.sortDate == null }, { -(it.sortDate?.time ?: 0L) }, { it.shortName }))
    }

    override fun findTag(project: Project, shortName: String): TagInfo? = open(project).use { h ->
        val node = HgRevisions.tags(h)[shortName] ?: return null
        tagInfo(shortName, HgChangesets.read(h, node))
    }

    private fun tagInfo(name: String, changeset: HgChangeset?): TagInfo {
        return TagInfo(
            name = HgRepositories.TAGS + name, shortName = name, annotated = false, message = null, taggerName = null, taggerDate = null,
            commitId = changeset?.node, commitDate = changeset?.let { Date(it.timestamp * 1000L) }, shortIdLength = SHORT_ID
        )
    }

    /** 태그 체인지셋을 만들어 태그를 단다. [message]가 있으면 그 체인지셋의 설명이다(Mercurial에는 주석 태그가 없다). 자세한 방식은 [HgTagWriter]이다. */
    override fun createTag(project: Project, name: String, target: String?, message: String?, tagger: TagAuthor): TagCreation {
        val error = tagWriter.create(requireNotNull(project.owner), requireNotNull(project.name), name, target, message, tagger)
        return TagCreation(if (error == null) findTag(project, name) else null, error)
    }

    /** 태그 체인지셋을 만들어 태그를 지운다(작성자는 [remover], 없으면 [TAG_REMOVER]이다. `.hgtags`에 영 노드 줄이 남는다). 그런 태그가 없으면 `false`이다. */
    override fun deleteTag(project: Project, shortName: String, remover: TagAuthor?): Boolean =
        tagWriter.delete(requireNotNull(project.owner), requireNotNull(project.name), shortName, remover ?: TAG_REMOVER)

    private companion object {
        const val SHORT_ID = 12

        /** 지우는 사용자를 알 수 없을 때(내부 호출) 쓰는 작성자이다. */
        val TAG_REMOVER = TagAuthor("Yona", "yona@localhost")
    }
}
