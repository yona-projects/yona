package dev.yona.repository.hg

import io.github.search5.hg4j.api.Hg
import java.io.ByteArrayOutputStream
import io.github.search5.hg4j.model.FileKind
import io.github.search5.hg4j.model.ManifestEntry
import dev.yona.domain.project.Project
import dev.yona.domain.vcs.ContentTooLargeException
import dev.yona.domain.vcs.DiffSource
import dev.yona.domain.vcs.FileChange
import dev.yona.domain.vcs.FileChangeType
import dev.yona.domain.vcs.TextDiffAlgorithm
import dev.yona.domain.vcs.VcsType
import dev.yona.repository.DiffReader
import org.springframework.stereotype.Component

/**
 * Mercurial 저장소의 커밋 사이 변경 목록을 매니페스트(파일 목록) 비교로 구하는 [DiffReader] 구현이다(X-7, D-86). 글 비교는 하지 않는다.
 * 그것은 종류와 무관하게 [dev.yona.repository.diff.DiffService]가 한다.
 *
 * - 양쪽 매니페스트에서 파일의 노드와 실행, 심볼릭 링크 표시가 다른 것을 찾는다: 한쪽에만 있으면 추가나 삭제, 다르면 수정(권한만 바뀌어도 수정).
 * - 이름 바꿈과 복사는 Git처럼 내용을 닮은 정도로 찾지 않고 Mercurial이 커밋에 남긴 **복사 기록**으로 안다. 추가된 파일의 파일 이력(filelog)에
 *   복사 원본이 있고 그 원본이 앞쪽에 있으면, 원본이 같은 비교에서 사라졌을 때 이름 바꿈, 남아 있으면 복사이다.
 * - 병합 체인지셋은 첫 부모와 비교한다. 서로 다른 저장소(포크)의 두 커밋도 비교할 수 있다.
 * - 모드 비트는 일반 파일 `0x81A4`(100644), 실행 파일 `0x81ED`(100755), 심볼릭 링크 `0xA000`(120000)이다.
 */
@Component
class HgDiffReader(private val hg: HgRepositories) : DiffReader {

    override val type: VcsType get() = VcsType.MERCURIAL

    private fun open(project: Project) = hg.open(requireNotNull(project.owner), requireNotNull(project.name))

    override fun commitDiff(project: Project, revision: String): DiffSource? {
        val h = open(project)
        try {
            val found = HgRewrites.readable(h, revision) ?: return null.also { h.close() }
            val changeset = HgChangesets.read(found.hg, found.node) ?: return null.also { h.close() }
            val parent = changeset.parents.firstOrNull()
            return source(h, found.hg, parent, found.hg, found.node)
        } catch (e: Exception) {
            h.close()
            throw e
        }
    }

    override fun diff(project: Project, revA: String, revB: String): DiffSource {
        val h = open(project)
        try {
            val a = HgRewrites.readable(h, revA)
            val b = HgRewrites.readable(h, revB)
            return source(h, a?.hg ?: h, a?.node, b?.hg ?: h, b?.node)
        } catch (e: Exception) {
            h.close()
            throw e
        }
    }

    override fun diff(projectA: Project, revA: String, projectB: Project, revB: String): DiffSource {
        val a = open(projectA)
        val b = try { open(projectB) } catch (e: Exception) { a.close(); throw e }
        try {
            val left = HgRewrites.readable(a, revA)
            val right = HgRewrites.readable(b, revB)
            return HgDiffSource(left?.node, right?.node, changes(left?.hg ?: a, left?.node, right?.hg ?: b, right?.node), listOf(a, b))
        } catch (e: Exception) {
            a.close(); b.close()
            throw e
        }
    }

    private class HgDiffSource(
        override val commitA: String?, override val commitB: String?, override val changes: List<FileChange>, private val handles: List<Hg>
    ) : DiffSource {
        override val algorithm: TextDiffAlgorithm get() = TextDiffAlgorithm.HISTOGRAM
        override fun close() { handles.forEach { runCatching { it.close() } } }
    }

    /** [owner]를 닫으면 자원이 풀린다. [a]와 [b]는 [owner]이거나 그 형제 핸들이다. */
    private fun source(owner: Hg, a: Hg, nodeA: String?, b: Hg, nodeB: String?): DiffSource =
        HgDiffSource(nodeA, nodeB, changes(a, nodeA, b, nodeB), listOf(owner))

    private fun changes(a: Hg, nodeA: String?, b: Hg, nodeB: String?): List<FileChange> {
        val before = nodeA?.let { manifest(a, it) } ?: emptyMap()
        val after = nodeB?.let { manifest(b, it) } ?: emptyMap()
        val added = after.keys.filter { it !in before }
        val removed = before.keys.filterTo(HashSet()) { it !in after }
        // 이름 바꿈과 복사: 추가된 파일의 복사 원본이 앞쪽에 있으면 원본에서 온 것이다
        // 앞쪽이 비었으면(첫 커밋) 복사 원본이 있을 수 없으므로 묻지 않는다
        val copies = (if (before.isEmpty()) emptyList() else added).mapNotNull { path -> copySource(b, nodeB, path)?.takeIf { it in before }?.let { path to it } }.toMap()
        val renamedSources = copies.filter { (_, from) -> from in removed }.values.toSet()

        val changes = ArrayList<FileChange>()
        for (path in (before.keys + after.keys).toSortedSet()) {
            val old = before[path]
            val new = after[path]
            when {
                old != null && new != null -> if (old.fileNode() != new.fileNode() || mode(old) != mode(new)) changes += change(FileChangeType.MODIFY, path, path, a, nodeA, old, b, nodeB, new)
                new != null -> {
                    val from = copies[path]
                    changes += when {
                        from == null -> change(FileChangeType.ADD, null, path, a, nodeA, null, b, nodeB, new)
                        from in renamedSources -> change(FileChangeType.RENAME, from, path, a, nodeA, before.getValue(from), b, nodeB, new)
                        else -> change(FileChangeType.COPY, from, path, a, nodeA, before.getValue(from), b, nodeB, new)
                    }
                }
                old != null -> if (path !in renamedSources) changes += change(FileChangeType.DELETE, path, null, a, nodeA, old, b, nodeB, null)
            }
        }
        return changes
    }

    private fun change(
        type: FileChangeType, pathA: String?, pathB: String?, a: Hg, nodeA: String?, old: ManifestEntry?, b: Hg, nodeB: String?, new: ManifestEntry?
    ) = FileChange(
        type, pathA, pathB, old?.let { mode(it) } ?: 0, new?.let { mode(it) } ?: 0,
        { if (pathA != null && nodeA != null) content(a, nodeA, pathA) else null },
        { if (pathB != null && nodeB != null) content(b, nodeB, pathB) else null }
    )

    private fun content(h: Hg, node: String, path: String): ByteArray {
        fun file() = h.includingSecret().cat().setRevision(HgRevisions.nodeId(node)!!).setPath(path)
        if (file().size() > CONTENT_LIMIT) throw ContentTooLargeException()
        return ByteArrayOutputStream().also { file().copyTo(it) }.toByteArray()
    }

    private fun manifest(h: Hg, node: String): Map<String, ManifestEntry> =
        h.includingSecret().manifest().setRevision(HgRevisions.nodeId(node)!!).call().use { cursor -> cursor.associateBy { it.path() } }

    private fun mode(entry: ManifestEntry): Int = when (entry.kind()) {
        FileKind.SYMLINK -> 0xA000
        FileKind.EXECUTABLE -> 0x81ED
        else -> 0x81A4
    }

    /** [node]에서 [path] 파일 개정에 기록된 복사 원본 경로이다. 없으면 `null`이다. */
    private fun copySource(h: Hg, node: String?, path: String): String? =
        node?.let { h.includingSecret().copySource().setRevision(HgRevisions.nodeId(it)!!).setPath(path).call()?.path() }

    companion object {
        /** 메모리에 올려 비교하는 파일 하나의 최대 크기이다. JGit이 한 번에 읽어 주는 큰 객체의 기본 한도와 같다. */
        const val CONTENT_LIMIT = 50L * 1024 * 1024
    }
}
