package dev.yona.repository.hg

import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.errors.HgLookupException
import io.github.search5.hg4j.model.PathEntry
import io.github.search5.hg4j.model.TreeEntry
import io.github.search5.hg4j.query.ArchiveFormat
import dev.yona.config.YonaProperties
import dev.yona.domain.project.Project
import dev.yona.domain.vcs.VcsType
import dev.yona.io.CharsetDetection
import dev.yona.repository.CodeAuthors
import dev.yona.repository.CodeReader
import dev.yona.repository.LargeRawFile
import dev.yona.security.AvatarService
import dev.yona.util.SiteUrls
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.stereotype.Component
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.SortedMap
import java.util.TreeMap

/**
 * Mercurial 저장소의 폴더와 파일 정보를 hg4j로 읽는 [CodeReader] 구현이다(X-7, D-86). 결과는 Git의 [dev.yona.repository.GitCodeReader]와 같은 맵 모양이라
 * 코드 화면과 JSON 응답이 그대로 쓴다.
 *
 * - 폴더는 리비전의 매니페스트(파일 목록)를 폴더 단위로 묶는다. 항목마다 마지막으로 바꾼 커밋은 리비전의 조상을 최근 순으로 걸으며 그 항목의 파일을
 *   바꾼 첫 체인지셋을 찾는다(체인지셋의 바뀐 파일 목록으로 판정한다). 병합 체인지셋은 바꾼 파일 목록이 거의 비어 있어 병합에서 합쳐진 변경은 그 이전의
 *   체인지셋으로 보인다.
 * - 폴더 하나만 담은 폴더는 건너뛰어 `one/two`처럼 합친 이름으로 나온다(Git과 같다). 이 판단은 보고 있는 리비전의 파일로 한다.
 * - 항목의 커밋 번호는 12자 짧은 노드이고, 파일 화면의 커밋 번호는 보고 있는 리비전의 40자 노드이다.
 * - 압축은 hg4j의 zip을 받아 저장소 이름 폴더와 `.hg_archival.txt`를 뺀다(Git의 내려받기와 같은 내용만 담는다).
 */
@Component
class HgCodeReader(
    private val hg: HgRepositories,
    private val userLookup: dev.yona.domain.user.UserLookup,
    private val avatars: AvatarService,
    private val messages: MessageSource,
    private val properties: YonaProperties,
    private val siteUrls: SiteUrls
) : CodeReader {

    override val type: VcsType get() = VcsType.MERCURIAL

    private fun open(project: Project) = hg.open(requireNotNull(project.owner), requireNotNull(project.name))

    /** 커밋이 하나도 없으면 비어 있다. */
    override fun isEmpty(project: Project): Boolean = open(project).use { HgRevisions.tip(it) == null }

    override fun metaData(project: Project, revision: String?, path: String, authors: CodeAuthors): Map<String, Any?>? = open(project).use { h ->
        val readable = HgRewrites.readable(h, revision) ?: return null
        val node = readable.node
        val clean = path.trim('/')
        if (clean.isEmpty()) return folder(readable.hg, project, node, "", authors)
        when (val found = find(readable.hg, node, clean)) {
            is PathEntry.File -> file(readable.hg, project, node, clean, authors)
            is PathEntry.Folder -> folder(readable.hg, project, node, clean, authors)
            else -> null
        }
    }

    override fun isIntermediateFolder(project: Project, path: String): Boolean = open(project).use { h ->
        val clean = path.trim('/')
        if (clean.isEmpty()) return false
        val node = HgRevisions.head(h) ?: return false
        children(h, node, clean).let { it.size == 1 && it.single() is TreeEntry.Folder }
    }

    override fun rawFile(project: Project, revision: String, path: String): ByteArray? = open(project).use { h ->
        val readable = HgRewrites.readable(h, revision) ?: return null
        val node = readable.node
        if (find(readable.hg, node, path) !is PathEntry.File) return null
        // `call()`은 큰 파일을 거절하므로 크기를 가리지 않고 읽는다. 메모리에 올리면 안 되는 크기는 [largeRawFile]이 먼저 맡는다
        ByteArrayOutputStream().also { cat(readable.hg, node, path).copyTo(it) }.toByteArray()
    }

    /** 이 크기(바이트)를 넘는 파일은 메모리에 올리지 않고 흘려보낸다. Git과 같은 한도이다. */
    internal var largeFileThreshold: Long = HgDiffReader.CONTENT_LIMIT

    override fun largeRawFile(project: Project, revision: String, path: String): LargeRawFile? {
        val h = open(project)
        var opened: LargeRawFile? = null
        try {
            val readable = HgRewrites.readable(h, revision) ?: return null
            if (find(readable.hg, readable.node, path) !is PathEntry.File) return null
            val size = cat(readable.hg, readable.node, path).size()
            if (size <= largeFileThreshold) return null
            opened = LargeRawFile(size, cat(readable.hg, readable.node, path).readHead(MIME_SNIFF_BYTES), h) { cat(readable.hg, readable.node, path).openStream() }
            return opened
        } finally {
            if (opened == null) h.close()
        }
    }

    override fun archive(project: Project, branch: String, out: OutputStream) {
        open(project).use { h ->
            val readable = HgRewrites.readable(h, branch) ?: return
            readable.hg.includingSecret().archive().setRevision(HgRevisions.nodeId(readable.node)!!).setOutput(out).setFormat(ArchiveFormat.ZIP).setPrefix(".").setMeta(false).call()
        }
    }

    // --- 폴더 ---

    private fun find(h: Hg, node: String, path: String): PathEntry? =
        h.includingSecret().manifest().setRevision(HgRevisions.nodeId(node)!!).setPath(path).findOne()

    private fun cat(h: Hg, node: String, path: String) = h.includingSecret().cat().setRevision(HgRevisions.nodeId(node)!!).setPath(path)

    /** [base] 폴더 바로 아래의 항목이다. 폴더가 없으면 빈 목록이다. 마지막 변경 체인지셋까지 구한다. */
    private fun children(h: Hg, node: String, base: String, withLastChange: Boolean = false): List<TreeEntry> = try {
        val command = h.includingSecret().tree().setRevision(HgRevisions.nodeId(node)!!).setIncludeLastChange(withLastChange)
        if (base.isNotEmpty()) command.setFolder(base)
        command.call().use { cursor -> cursor.toList() }
    } catch (e: HgLookupException) {
        emptyList()
    }

    private fun folder(h: Hg, project: Project, node: String, base: String, authors: CodeAuthors): Map<String, Any?>? {
        val entries = children(h, node, base, withLastChange = true)
        if (entries.isEmpty()) return null
        val lastChanges = HgChangesets.readAll(h, entries.mapNotNull { it.lastChange()?.toHex() })
        val jumped = jumpedFolders(h, node, base, entries)
        val found: SortedMap<String, Map<String, Any?>> = TreeMap()
        for (item in entries) {
            val changeset = lastChanges[item.lastChange()?.toHex()] ?: continue
            val isFolder = item is TreeEntry.Folder
            val entry = linkedMapOf<String, Any?>("type" to if (isFolder) "folder" else "file")
            describe(entry, changeset, project, authors)
            found[jumped[item.name()].takeIf { isFolder } ?: item.name()] = entry
        }
        if (found.isEmpty()) return null
        return linkedMapOf("type" to "folder", "data" to found)
    }

    /** 폴더 항목에 마지막으로 바꾼 체인지셋의 정보를 채운다. */
    private fun describe(entry: MutableMap<String, Any?>, changeset: HgChangeset, project: Project, authors: CodeAuthors) {
        val (name, email) = HgAuthors.parse(changeset.author)
        val user = authors.find(email, userLookup::findByEmail)
        val shortId = changeset.node.take(SHORT_ID)
        entry["msg"] = changeset.message.substringBefore("\n\n").replace('\n', ' ').trim()
        entry["avatar"] = authors.avatar(user, email) { avatar(user, email) }
        entry["userName"] = user?.name ?: messages.getMessage("user.notExists.name", null, LocaleContextHolder.getLocale())
        entry["userLoginId"] = user?.loginId.orEmpty()
        entry["createdDate"] = changeset.timestamp * 1000L
        entry["author"] = name
        entry["commitId"] = shortId
        entry["commitUrl"] = siteUrls.path(dev.yona.util.UrlPaths.projectPath(project.owner, project.name) + "/commit/$shortId")
    }

    /**
     * 작성자 아바타 주소이다. 등록하지 않은 커미터는 **커밋 이메일**의 Gravatar(크기 34)이고, 등록한 사용자는 업로드한 아바타 또는 그 사용자 이메일의
     * Gravatar이다(Git과 같다).
     */
    private fun avatar(user: dev.yona.domain.user.User?, commitEmail: String?): String =
        if (user == null) avatars.gravatarUrl(commitEmail, AVATAR_SIZE) else avatars.avatarUrl(user)

    /**
     * [entries]의 폴더 이름마다 폴더 하나만 담은 폴더를 건너뛰어 이어 붙인 이름이다. 예: `one`이 `two`만 담고 `two`가 `c.txt`를 담으면 `one/two`("folder jumping").
     * 폴더마다 다시 묻지 않고 [base] 아래의 트리를 한 번만 훑는다.
     */
    private fun jumpedFolders(h: Hg, node: String, base: String, entries: List<TreeEntry>): Map<String, String> {
        if (entries.none { it is TreeEntry.Folder }) return emptyMap()
        val command = h.includingSecret().tree().setRevision(HgRevisions.nodeId(node)!!).setUnlimitedDepth()
        if (base.isNotEmpty()) command.setFolder(base)
        val result = HashMap<String, String>()
        // 지금 훑는 폴더에서 첫 자식만 따라 내려간 폴더들과, 그 폴더마다 지금까지 만난 자식의 수이다
        val spine = ArrayList<TreeEntry.Folder>()
        val children = ArrayList<Int>()
        fun finish() {
            val top = spine.firstOrNull() ?: return
            var last = 0
            while (children[last] == 1 && last + 1 < spine.size) last++
            result[top.name()] = spine.take(last + 1).joinToString("/") { it.name() }
            spine.clear(); children.clear()
        }
        command.call().use { cursor ->
            for (entry in cursor) {
                val above = entry.depth() - 1
                if (above == 0) finish()
                else if (above > spine.size || !entry.path().startsWith(spine[above - 1].path() + "/")) continue
                else children[above - 1]++
                if (entry is TreeEntry.Folder && spine.size == above) { spine += entry; children += 0 }
            }
        }
        finish()
        return result
    }

    private fun file(h: Hg, project: Project, node: String, path: String, authors: CodeAuthors): Map<String, Any?> {
        val changeset = HgChangesets.history(h, node, path, limit = 1).firstOrNull() ?: requireNotNull(HgChangesets.read(h, node))
        val (authorName, email) = HgAuthors.parse(changeset.author)
        val user = authors.find(email, userLookup::findByEmail)
        val time = changeset.timestamp * 1000L
        val short = changeset.message.substringBefore("\n\n").replace('\n', ' ').trim()
        val result = linkedMapOf<String, Any?>("type" to "file", "msg" to short)
        result["author"] = authorName
        result["avatar"] = authors.avatar(user, email) { avatar(user, email) }
        result["userName"] = user?.name ?: messages.getMessage("user.notExists.name", null, LocaleContextHolder.getLocale())
        result["userLoginId"] = user?.loginId.orEmpty()
        result["createdDate"] = time
        result["commitMessage"] = short
        result["commiter"] = authorName
        result["commitDate"] = time
        // Git처럼 파일 화면의 커밋 번호는 보고 있는 리비전의 전체 번호이다
        result["commitId"] = node
        // 화면에 낼 수 있는 크기를 넘는 파일은 앞부분만 읽어 이진 여부와 종류를 가린다
        val size = cat(h, node, path).size()
        val bytes = if (size > properties.codeBrowserMaxFileSize) cat(h, node, path).readHead(MIME_SNIFF_BYTES) else cat(h, node, path).call()
        result["size"] = size
        val binary = dev.yona.io.RawTextBinary.isBinary(bytes)
        result["isBinary"] = binary
        if (!binary && size <= properties.codeBrowserMaxFileSize) result["data"] = String(bytes, charset(CharsetDetection.detect(bytes)))
        result["mimeType"] = dev.yona.io.MediaTypes.detectRaw(bytes.copyOf(minOf(bytes.size, MIME_SNIFF_BYTES)), path.substringAfterLast('/'))
        return result
    }

    private companion object {
        const val SHORT_ID = 12
        const val AVATAR_SIZE = 34

        /** 파일 종류를 감지할 때 읽는 앞부분의 바이트 수이다. */
        const val MIME_SNIFF_BYTES = 65536
    }
}
