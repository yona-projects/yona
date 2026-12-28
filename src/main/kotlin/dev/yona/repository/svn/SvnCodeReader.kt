package dev.yona.repository.svn

import dev.yona.domain.project.Project
import dev.yona.domain.vcs.VcsType
import dev.yona.repository.CodeAuthors
import dev.yona.repository.CodeReader
import dev.yona.repository.LargeRawFile
import org.springframework.stereotype.Component
import java.io.OutputStream

/**
 * Subversion 저장소의 폴더와 파일 정보를 읽는 [CodeReader] 구현이다. 폴더와 파일 정보는 [SvnCodeBrowser]가 만들고, 원본 내용과 내려받기는
 * [SvnRepositories]가 읽는다. 중간 폴더를 건너뛰지 않는다(v1.6 `SVNRepository.isIntermediateFolder`).
 */
@Component
class SvnCodeReader(private val svn: SvnRepositories, private val browser: SvnCodeBrowser) : CodeReader {

    override val type: VcsType get() = VcsType.SUBVERSION

    override fun isEmpty(project: Project): Boolean = svn.isEmpty(project.owner.orEmpty(), project.name.orEmpty())

    override fun metaData(project: Project, revision: String?, path: String, authors: CodeAuthors): Map<String, Any?>? =
        browser.metaData(project, revision, path, authors)

    override fun rawFile(project: Project, revision: String, path: String): ByteArray? {
        return svn.rawFile(project.owner.orEmpty(), project.name.orEmpty(), numberOf(revision) ?: return null, path)
    }

    override fun largeRawFile(project: Project, revision: String, path: String): LargeRawFile? =
        svn.largeRawFile(project.owner.orEmpty(), project.name.orEmpty(), numberOf(revision) ?: return null, path, LARGE_FILE_BYTES)

    private fun numberOf(revision: String): String? = if (revision == SvnRepositories.HEAD) revision else revision.toLongOrNull()?.toString()

    /** v1.6 `SVNRepository.getArchive`는 아무것도 쓰지 않아 빈 파일이 내려갔다. 최신 리비전의 내용을 zip으로 만든다(R-62-3). */
    override fun archive(project: Project, branch: String, out: OutputStream) = svn.exportZip(project.owner.orEmpty(), project.name.orEmpty(), out)

    private companion object {
        /** 이 크기(바이트)를 넘는 파일은 메모리에 올리지 않고 흘려보낸다. Git과 같은 한도이다. */
        const val LARGE_FILE_BYTES = 50L * 1024 * 1024
    }
}
