package dev.yona.repository.hg

import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.model.PathEntry
import dev.yona.domain.project.Project
import dev.yona.domain.vcs.VcsType
import dev.yona.io.CharsetDetection
import dev.yona.repository.TextReader
import org.springframework.stereotype.Component

/**
 * Mercurial 저장소의 파일을 기본 위치(`default` 브랜치의 끝, 없으면 저장소의 끝) 기준으로 텍스트로 읽는 [TextReader] 구현이다.
 * README는 최상위의 `README.md`, `readme.md` 순이고, 게시글용 README는 최상위에서 정렬 순서로 처음 만나는 네 가지 이름 중 하나이다(Git과 같다).
 */
@Component
class HgTextReader(private val hg: HgRepositories) : TextReader {

    override val type: VcsType get() = VcsType.MERCURIAL

    private fun open(project: Project) = hg.open(requireNotNull(project.owner), requireNotNull(project.name))

    override fun readText(project: Project, path: String): String? = open(project).use { h ->
        val node = HgRevisions.head(h) ?: return null
        if (!isFile(h, node, path)) return null
        decode(content(h, node, path))
    }

    override fun readmeFileName(project: Project): String? = open(project).use { h ->
        val node = HgRevisions.head(h) ?: return null
        CANDIDATES.firstOrNull { isFile(h, node, it) }
    }

    override fun readme(project: Project): String? = open(project).use { h ->
        val node = HgRevisions.head(h) ?: return null
        val name = CANDIDATES.firstOrNull { isFile(h, node, it) } ?: return null
        decode(content(h, node, name))
    }

    /** 게시글 화면이 README 글의 본문으로 보여 주는 README이다. 인코딩은 UTF-8로 읽는다. */
    override fun readmeForPosting(project: Project): String? = open(project).use { h ->
        val node = HgRevisions.head(h) ?: return null
        val name = ANY_README.sorted().firstOrNull { isFile(h, node, it) } ?: return null
        String(content(h, node, name), Charsets.UTF_8)
    }

    private fun isFile(h: Hg, node: String, path: String): Boolean {
        val entry = h.includingSecret().manifest().setRevision(HgRevisions.nodeId(node)!!).setPath(path).findOne()
        return entry is PathEntry.File && entry.entry().path() == path
    }

    private fun content(h: Hg, node: String, path: String): ByteArray = h.includingSecret().cat().setRevision(HgRevisions.nodeId(node)!!).setPath(path).call()

    private fun decode(bytes: ByteArray): String = String(bytes, java.nio.charset.Charset.forName(CharsetDetection.detect(bytes)))

    private companion object {
        val CANDIDATES = listOf("README.md", "readme.md")
        val ANY_README = setOf("README.md", "readme.md", "README.markdown", "readme.markdown")
    }
}
