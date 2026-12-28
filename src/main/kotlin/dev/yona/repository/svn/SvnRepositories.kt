package dev.yona.repository.svn

import dev.yona.repository.DataDirectory
import dev.yona.repository.LargeRawFile
import org.springframework.stereotype.Component
import org.tmatesoft.svn.core.SVNDepth
import org.tmatesoft.svn.core.SVNDirEntry
import org.tmatesoft.svn.core.SVNProperties
import org.tmatesoft.svn.core.SVNProperty
import org.tmatesoft.svn.core.SVNErrorCode
import org.tmatesoft.svn.core.SVNException
import org.tmatesoft.svn.core.SVNLogEntry
import org.tmatesoft.svn.core.SVNNodeKind
import org.tmatesoft.svn.core.SVNURL
import org.tmatesoft.svn.core.internal.delta.SVNDeltaCombiner
import org.tmatesoft.svn.core.internal.io.fs.FSRepository
import org.tmatesoft.svn.core.internal.io.fs.FSRepositoryFactory
import org.tmatesoft.svn.core.io.SVNRepository
import org.tmatesoft.svn.core.io.SVNRepositoryFactory
import org.tmatesoft.svn.core.wc.SVNClientManager
import org.tmatesoft.svn.core.wc.SVNRevision
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Date

/**
 * Subversion 커밋 하나이다. v1.6 `playRepository.SvnCommit`(`app/playRepository/SvnCommit.java`)에 해당한다.
 *
 * @property id 리비전 번호(문자열)
 * @property authorName 작성자의 로그인 ID(`svn:author`). 없으면 `null`
 * @property message 커밋 메시지
 * @property date 커밋 시각
 */
data class SvnCommit(val id: String, val authorName: String?, val message: String?, val date: Date?) {

    /** 메시지의 첫 줄이다. 메시지가 없으면 빈 문자열이다. 앞뒤는 Java `String.trim()`처럼 U+0020 이하의 문자만 지운다(Kotlin `trim()`은 NBSP, U+3000 등도 지운다). */
    val shortMessage: String
        get() = if (message.isNullOrEmpty()) "" else message.trim { it <= ' ' }.split("\n").firstOrNull().orEmpty()

    /** 리비전 번호를 줄여 쓰지 않는다(Subversion의 짧은 ID는 번호 그대로이다). */
    val shortId: String get() = id

    /** 첫 리비전이 아니면 부모가 하나이다. */
    val parentCount: Int get() = if (id.toLong() > 1) 1 else 0

    companion object {
        fun of(entry: SVNLogEntry) = SvnCommit(entry.revision.toString(), entry.author, entry.message, entry.date)
    }
}

/**
 * 폴더 안의 항목 하나이다. v1.6 `SVNDirEntry`에서 코드 브라우저가 쓰는 값이다.
 *
 * @property directory 폴더이면 `true`
 * @property revision 마지막으로 바꾼 리비전
 * @property message 그 리비전의 커밋 메시지
 */
data class SvnEntry(val name: String, val directory: Boolean, val revision: Long, val author: String?, val date: Date?, val message: String?, val size: Long)

/**
 * 파일 하나의 내용과 마지막 커밋 정보이다. v1.6 `SVNRepository.fileAsJson`이 읽는 값이다.
 *
 * @property revision 마지막으로 바꾼 리비전(`svn:entry:committed-rev`)
 * @property bytes 파일 내용이다. 읽을 때 정한 한도보다 큰 파일이면 앞부분뿐이므로 [size]와 견주어 판단한다
 * @property date 마지막으로 바꾼 시각(`svn:entry:committed-date`을 밀리초로 바꾼 값)이다. 날짜가 없는 리비전이면 `null`이다
 */
data class SvnFile(val bytes: ByteArray, val size: Long, val revision: String?, val author: String?, val date: Long?, val message: String?)

/**
 * Subversion 저장소의 위치를 정하고 SVNKit으로 만들고 지우고 읽는다. v1.6 `playRepository.SVNRepository`
 * (`app/playRepository/SVNRepository.java`)의 저장소 조작, 파일 읽기, 이력, 패치에 해당한다 (D-13).
 *
 * 저장소는 `<데이터 디렉터리>/repo/svn/<소유자>/<이름>`에 있다. 리비전은 `HEAD`(최신) 또는 번호이다.
 * 메서드마다 SVNKit 세션을 열고 닫는다.
 */
@Component
class SvnRepositories(private val dataDirectory: DataDirectory) {

    init {
        FSRepositoryFactory.setup()
    }

    /** 모든 Subversion 저장소가 들어 있는 디렉터리이다. DAV 서블릿이 `<이 디렉터리>/<소유자>/`를 부모 경로로 쓴다. */
    fun rootDirectory(): File = File(dataDirectory.root(), REPO_PREFIX)

    /** 저장소 디렉터리이다. */
    fun directoryOf(owner: String, name: String): File = File(File(dataDirectory.root(), REPO_PREFIX), "$owner/$name")

    /** 저장소를 만든다 (v1.6 `SVNRepositoryFactory.createLocalRepository(dir, true, false)`). */
    fun create(owner: String, name: String) {
        SVNRepositoryFactory.createLocalRepository(directoryOf(owner, name), true, false)
    }

    /** 저장소 디렉터리를 지운다. 없으면 아무 일도 하지 않는다. */
    fun delete(owner: String, name: String) {
        directoryOf(owner, name).deleteRecursively()
    }

    /** 저장소 디렉터리를 다른 소유자나 이름의 위치로 옮긴다. 원래 디렉터리가 없으면 성공이고, 옮기지 못하면 `false`이다 (v1.6 `SVNRepository.move`). */
    fun move(owner: String, name: String, newOwner: String, newName: String): Boolean {
        val source = directoryOf(owner, name)
        val target = directoryOf(newOwner, newName)
        source.setWritable(true)
        return try {
            if (source.exists()) {
                target.parentFile.mkdirs()
                java.nio.file.Files.move(source.toPath(), target.toPath())
            }
            true
        } catch (e: java.io.IOException) {
            false
        }
    }

    /** 브랜치는 `HEAD` 하나뿐이다 (v1.6 `getRefNames`). */
    fun refNames(): List<String> = listOf(HEAD)

    /** 기본 브랜치는 항상 `HEAD`이다 (v1.6 `getDefaultBranch`). */
    fun defaultBranch(): String = HEAD

    /** [read]가 없는 리비전을 물었으면 그 오류를 `null`로 바꾼다. 화면은 없는 경로와 같이 404로 답한다. */
    private inline fun <T> reading(owner: String, name: String, read: (SVNRepository) -> T?): T? = session(owner, name) { repository ->
        try {
            read(repository)
        } catch (e: SVNException) {
            if (e.errorMessage.errorCode == SVNErrorCode.FS_NO_SUCH_REVISION) null else throw e
        }
    }

    private inline fun <T> session(owner: String, name: String, block: (SVNRepository) -> T): T {
        val repository = SVNRepositoryFactory.create(SVNURL.fromFile(directoryOf(owner, name)))
        try {
            return block(repository)
        } finally {
            repository.closeSession()
        }
    }

    private fun revisionOf(revision: String): Long = if (revision == HEAD) -1L else revision.toLong()

    /** 최신 리비전 번호이다. 저장소가 없으면 예외이다. */
    fun latestRevision(owner: String, name: String): Long = session(owner, name) { it.latestRevision }

    /** 커밋이 하나도 없으면 `true`이다 (v1.6 `isEmpty`). */
    fun isEmpty(owner: String, name: String): Boolean = latestRevision(owner, name) == 0L

    /**
     * [path]가 폴더이면 항목 목록(SVNKit가 돌려주는 순서 그대로, v1.6 `getMetaDataFromPath`처럼 정렬하지 않는다)을, 아니면 `null`이다.
     * [revision]은 번호이고 `null`이면 최신이다. v1.6은 리비전을 알려 줘도 항상 최신에서 읽었다(R-62-2).
     */
    fun entries(owner: String, name: String, path: String, revision: Long? = null): List<SvnEntry>? = reading(owner, name) { entriesIn(it, path, revision ?: -1L) }

    private fun entriesIn(repository: SVNRepository, path: String, number: Long): List<SvnEntry>? {
        if (repository.checkPath(path, number) != SVNNodeKind.DIR) return null
        val found = repository.getDir(path, number, SVNProperties(), SVNDirEntry.DIRENT_ALL, null as Collection<*>?)
        return found.map { entry ->
            entry as SVNDirEntry
            SvnEntry(entry.name, entry.kind == SVNNodeKind.DIR, entry.revision, entry.author, entry.date, entry.commitMessage, entry.size)
        }
    }

    /** [path]의 종류이다. 리비전은 번호이고 `null`이면 최신이다. 없는 리비전이면 `NONE`이다. */
    fun kindOf(owner: String, name: String, path: String, revision: Long? = null): SVNNodeKind =
        reading(owner, name) { it.checkPath(path, revision ?: -1) } ?: SVNNodeKind.NONE

    /** 파일의 내용과 마지막 커밋 정보이다. [revision]은 번호이고 `null`이면 최신이다(v1.6은 항상 최신, R-62-2). 파일이 아니면 `null`이다.
     * [maxBytes]보다 큰 파일은 다 읽지 않고 앞 [HEAD_BYTES]바이트만 담는다. */
    fun file(owner: String, name: String, path: String, revision: Long? = null, maxBytes: Long = Long.MAX_VALUE): SvnFile? = reading(owner, name) { repository ->
        // 여러 번 읽는 사이에 새 커밋이 들어와도 한 리비전의 값이 되게 번호를 정해 읽는다
        val number = revision ?: repository.latestRevision
        if (repository.checkPath(path, number) != SVNNodeKind.FILE) return null
        val info = repository.info(path, number)
        val properties = SVNProperties()
        repository.getFile(path, number, properties, null)
        SvnFile(
            stream(repository, path, number).use { if (info.size > maxBytes) it.readNBytes(HEAD_BYTES) else it.readAllBytes() },
            info.size, properties.getStringValue(SVNProperty.COMMITTED_REVISION), properties.getStringValue(SVNProperty.LAST_AUTHOR), info.date?.time, info.commitMessage
        )
    }

    /** [path] 파일의 [number] 리비전 내용을 조금씩 읽는 입력이다. [repository]의 세션을 닫기 전에 다 읽어야 한다. */
    private fun stream(repository: SVNRepository, path: String, number: Long): java.io.InputStream =
        (repository as FSRepository).fsfs.createRevisionRoot(number).getFileStreamForPath(SVNDeltaCombiner(), repository.getRepositoryPath(path))

    /** 파일 내용이다. 파일이 아니거나 없으면 `null`이다. [revision]은 `HEAD` 또는 번호이다 (v1.6 `getRawFile`). */
    fun rawFile(owner: String, name: String, revision: String, path: String): ByteArray? = reading(owner, name) { repository ->
        val number = revisionOf(revision)
        if (repository.checkPath(path, number) != SVNNodeKind.FILE) return null
        ByteArrayOutputStream().also { repository.getFile(path, number, null, it) }.toByteArray()
    }

    /**
     * 파일이 [threshold]바이트보다 크면 메모리에 올리지 않고 흘려보낼 수 있게 크기와 앞부분, 스트림 열기를 돌려준다. 그 이하이거나 파일이 없으면 `null`이다(그때는
     * [rawFile]을 쓴다). 세션은 돌려준 값을 닫을 때 닫는다.
     */
    fun largeRawFile(owner: String, name: String, revision: String, path: String, threshold: Long): LargeRawFile? {
        val repository = SVNRepositoryFactory.create(SVNURL.fromFile(directoryOf(owner, name)))
        var opened: LargeRawFile? = null
        try {
            val number = if (revision == HEAD) repository.latestRevision else revision.toLong()
            if (repository.checkPath(path, number) != SVNNodeKind.FILE) return null
            val size = repository.info(path, number).size
            if (size <= threshold) return null
            val prefix = stream(repository, path, number).use { it.readNBytes(HEAD_BYTES) }
            opened = LargeRawFile(size, prefix, { repository.closeSession() }) { stream(repository, path, number) }
            return opened
        } catch (e: SVNException) {
            if (e.errorMessage.errorCode == SVNErrorCode.FS_NO_SUCH_REVISION) return null
            throw e
        } finally {
            if (opened == null) repository.closeSession()
        }
    }

    /**
     * 최신 리비전의 모든 폴더와 파일을 zip으로 [out]에 쓴다(내려받기). 폴더는 이름 끝에 `/`가 붙은 항목이고 파일은 내용 그대로이다.
     * v1.6은 아무것도 쓰지 않아 빈 파일이 내려갔다(R-62-3). 시작할 때의 리비전으로 끝까지 읽으므로 쓰는 동안 들어온 커밋은 섞이지 않는다.
     */
    fun exportZip(owner: String, name: String, out: java.io.OutputStream) = session(owner, name) { repository ->
        val number = repository.latestRevision
        java.util.zip.ZipOutputStream(out).use { zip ->
            fun walk(path: String) {
                for (entry in entriesIn(repository, path, number).orEmpty()) {
                    val child = if (path.isEmpty()) entry.name else "$path/${entry.name}"
                    if (entry.directory) {
                        zip.putNextEntry(java.util.zip.ZipEntry("$child/")); zip.closeEntry()
                        walk(child)
                    } else {
                        zip.putNextEntry(java.util.zip.ZipEntry(child))
                        stream(repository, child, number).use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            walk("")
        }
    }

    /** 최신 리비전에서 [path]가 파일이면 `true`이다. 리비전을 주면 그 리비전에서 확인한다. */
    fun isFile(owner: String, name: String, path: String, revision: String? = null): Boolean = kindOf(owner, name, path, revision?.toLong()) == SVNNodeKind.FILE

    /**
     * 최신 리비전부터 거슬러 오르며 [limit]개 단위의 [page]쪽 이력이다. [path]로 좁힐 수 있다.
     *
     * 한 쪽은 [limit]개이다. v1.6은 시작과 끝 리비전을 모두 포함해서 한 쪽에 `limit + 1`개가 나오고 다음 쪽의 첫 리비전과 겹쳤다(R-62-1).
     * 경로를 주면 그 경로를 바꾼 커밋만 세어 쪽을 나눈다. 최신 리비전에 없는 경로이면 비어 있다.
     */
    fun history(owner: String, name: String, page: Int, limit: Int, path: String?): List<SvnCommit> = session(owner, name) { repository ->
        if (path != null) return pathHistory(repository, page, limit, path)
        val paths = arrayOf("/")
        val start = repository.latestRevision - page.toLong() * limit
        var end = start - limit + 1
        if (end < 1) end = 1
        if (start < end) return emptyList()
        repository.log(paths, null, start, end, false, false).map { SvnCommit.of(it as SVNLogEntry) }
    }

    /**
     * [path]를 바꾼 커밋의 [page]쪽이다. 리비전 번호로 구간을 나누면 구간의 시작에 경로가 없어 오류가 나거나 변경이 없는 빈 쪽이 생기므로, 늘 최신에서
     * 시작해 앞쪽만큼 건너뛴다.
     */
    private fun pathHistory(repository: SVNRepository, page: Int, limit: Int, path: String): List<SvnCommit> {
        val latest = repository.latestRevision
        if (latest < 1) return emptyList()
        val skipped = page.toLong() * limit
        val found = ArrayList<SvnCommit>()
        var count = 0L
        try {
            repository.log(arrayOf("/$path"), latest, 1, false, false, skipped + limit) { entry -> if (count++ >= skipped) found += SvnCommit.of(entry) }
        } catch (e: SVNException) {
            if (e.errorMessage.errorCode != SVNErrorCode.FS_NOT_FOUND) throw e
        }
        return found
    }

    /** 리비전 하나의 커밋이다. 없는 리비전이면 `null`이다. 리비전 0은 저장소를 만들 때 생기는 빈 상태라 커밋이 아니고, 음수는 최신으로 읽히므로 둘 다 `null`이다. */
    fun commit(owner: String, name: String, revision: Long): SvnCommit? = if (revision < 1) null else reading(owner, name) { repository ->
        repository.log(arrayOf("/"), null, revision, revision, false, false).firstOrNull()?.let { SvnCommit.of(it as SVNLogEntry) }
    }

    /** 리비전 [revision]이 만든 변경을 통합 형식 패치로 돌려준다 (v1.6 `getPatch(commitId)`). */
    fun patch(owner: String, name: String, revision: String): String = patch(owner, name, revision.toLong() - 1, revision.toLong())

    /** 두 리비전 사이의 변경을 통합 형식 패치로 돌려준다 (v1.6 `getPatch(revA, revB)`). */
    fun patch(owner: String, name: String, revisionA: Long, revisionB: Long): String {
        val manager = SVNClientManager.newInstance()
        try {
            val out = ByteArrayOutputStream()
            manager.diffClient.doDiff(SVNURL.fromFile(directoryOf(owner, name)), null, SVNRevision.create(revisionA), SVNRevision.create(revisionB), SVNDepth.INFINITY, true, out)
            return out.toString(Charsets.UTF_8)
        } finally {
            manager.dispose()
        }
    }

    companion object {
        /** `repo/svn` 아래에 소유자와 이름 디렉터리를 둔다. */
        const val REPO_PREFIX = "repo/svn"

        /** 최신 리비전이다. */
        const val HEAD = "HEAD"

        /** 큰 파일에서 종류를 가리려고 읽는 앞부분의 바이트 수이다. */
        const val HEAD_BYTES = 65536
    }
}
