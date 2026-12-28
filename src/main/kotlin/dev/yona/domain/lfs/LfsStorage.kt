package dev.yona.domain.lfs

import dev.yona.domain.project.Project
import dev.yona.repository.DataDirectory
import org.springframework.stereotype.Component
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/**
 * Git LFS 객체를 파일 시스템에 두는 저장소이다(추가 개발 항목 X-8, `decisions.md` D-79).
 *
 * 객체는 프로젝트마다 `<데이터 디렉터리>/repo/lfs/<소유자>/<이름>/objects/<oid 앞 2자>/<다음 2자>/<oid>`에 둔다. `repo/git`, `repo/svn`과 같은
 * `repo/<종류>/<소유자>/<이름>` 규칙을 따르는 형제 디렉터리이고, 저장소 종류와 무관하게 프로젝트와 oid만 안다(Mercurial을 붙일 때 그대로 쓴다).
 * oid는 내용의 SHA-256 소문자 16진수 64자이다. 올릴 때는 임시 파일에 받으면서 해시와 길이를 세고, 맞을 때만 제자리로 옮겨 놓는다(원자적 이동).
 */
@Component
class LfsStorage(private val dataDirectory: DataDirectory) {

    /** [store]의 결과이다. */
    sealed interface StoreResult {
        /** 저장했다. [created]가 거짓이면 이미 있던 객체이다. */
        data class Stored(val size: Long, val created: Boolean) : StoreResult

        /** 내용의 SHA-256이 oid와 다르다. */
        data object HashMismatch : StoreResult

        /** 내용이 허용한 최대 크기를 넘었다. */
        data object TooLarge : StoreResult
    }

    /** 프로젝트의 사용량이다. */
    data class Usage(val objects: Long, val bytes: Long)

    /** 프로젝트의 LFS 루트 디렉터리이다(없을 수 있다). */
    fun directoryOf(project: Project): File = directoryOf(requireNotNull(project.owner), requireNotNull(project.name))

    /** 소유자와 이름으로 구한 LFS 루트 디렉터리이다. 이름이 저장소 밖을 가리키지 않는지 확인한다. */
    fun directoryOf(owner: String, name: String): File {
        val base = File(dataDirectory.root(), "repo/lfs").canonicalFile
        val directory = File(base, "$owner/$name").canonicalFile
        require(directory.path.startsWith(base.path + File.separator)) { "LFS 디렉터리가 저장소 밖을 가리킵니다: $owner/$name" }
        return directory
    }

    /** [oid] 객체의 파일이다(없을 수 있다). [oid]가 올바르지 않으면 [IllegalArgumentException]이다. */
    fun objectFile(project: Project, oid: String): File {
        require(validOid(oid)) { "올바르지 않은 oid입니다" }
        return File(directoryOf(project), "objects/${oid.substring(0, 2)}/${oid.substring(2, 4)}/$oid")
    }

    /** 객체가 있으면 `true`이다. */
    fun exists(project: Project, oid: String): Boolean = validOid(oid) && objectFile(project, oid).isFile

    /** 객체의 크기(바이트)이다. 없으면 `null`이다. */
    fun sizeOf(project: Project, oid: String): Long? = if (validOid(oid)) objectFile(project, oid).takeIf { it.isFile }?.length() else null

    /**
     * [input]을 [oid] 객체로 저장한다. 읽으면서 SHA-256과 길이를 세고, 길이가 [maxBytes]를 넘으면 곧바로 멈춘다([StoreResult.TooLarge]).
     * 해시가 [oid]와 다르면 [StoreResult.HashMismatch]이다. 어느 경우에도 임시 파일은 남기지 않는다. 이미 있는 객체는 다시 쓰지 않는다.
     * [accepts]는 다 받은 크기를 객체로 옮겨도 되는지 마지막으로 묻는다. 거짓이면 [StoreResult.TooLarge]이다.
     */
    fun store(project: Project, oid: String, input: InputStream, maxBytes: Long, accepts: (Long) -> Boolean = { true }): StoreResult {
        val target = objectFile(project, oid)
        if (target.isFile) return StoreResult.Stored(target.length(), created = false)
        val temporary = File(directoryOf(project), "tmp/${UUID.randomUUID()}").also { it.parentFile.mkdirs() }
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            temporary.outputStream().buffered().use { output ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    size += read
                    if (size > maxBytes) return StoreResult.TooLarge
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != oid) return StoreResult.HashMismatch
            if (!commit(project, temporary, target, size, accepts)) return StoreResult.TooLarge
            return StoreResult.Stored(size, created = true)
        } finally {
            temporary.delete()
        }
    }

    /**
     * 다 받은 [file]을 객체 자리 [target]으로 옮긴다. 프로젝트마다 한 번에 하나씩 [accepts]를 묻고 옮기므로, 동시에 끝난 업로드들이 저마다 남은 용량을 보고 함께
     * 한도를 넘지 못한다. 옮기지 않았으면 `false`이다.
     */
    private fun commit(project: Project, file: File, target: File, size: Long, accepts: (Long) -> Boolean): Boolean =
        commitLocks.locked(directoryOf(project).path) {
            if (!target.isFile && !accepts(size)) return@locked false
            val added = !target.isFile
            target.parentFile.mkdirs()
            Files.move(file.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            if (added) counted.computeIfPresent(directoryOf(project).path) { _, known -> known.copy(usage = Usage(known.usage.objects + 1, known.usage.bytes + size)) }
            true
        }

    private val commitLocks = KeyedLocks()

    /** 세어 둔 사용량과 센 시각이다. */
    private data class Counted(val usage: Usage, val at: Long)

    private val counted = java.util.concurrent.ConcurrentHashMap<String, Counted>()

    /**
     * 용량 한도를 판단할 때 쓰는 프로젝트의 사용량이다. 올릴 때마다 모든 객체를 훑지 않게 한 번 센 값에 새로 저장한 크기를 더해 둔다. 서버 밖에서 파일을 지운 것도
     * 반영되게 [COUNT_KEEP]마다 다시 센다.
     */
    fun knownUsage(project: Project): Usage = commitLocks.locked(directoryOf(project).path) {
        counted[directoryOf(project).path]?.takeIf { System.currentTimeMillis() - it.at < COUNT_KEEP.toMillis() }?.usage ?: usage(project)
    }

    /**
     * 프로젝트의 LFS 디렉터리를 새 소유자와 이름 위치로 옮긴다(개명, 이전). 옮길 것이 없으면 `true`이다. 새 위치에 이미 있으면 `false`이다.
     * 저장소 디렉터리를 옮기는 곳([dev.yona.repository.RepositoryService.moveRepository])에서 함께 부른다.
     */
    fun move(oldOwner: String, oldName: String, newOwner: String, newName: String): Boolean {
        val source = directoryOf(oldOwner, oldName)
        if (!source.exists()) return true
        val target = directoryOf(newOwner, newName)
        if (target.exists()) return false
        target.parentFile.mkdirs()
        counted.remove(source.path); counted.remove(target.path)
        Files.move(source.toPath(), target.toPath())
        return true
    }

    /** 프로젝트의 LFS 디렉터리를 지운다. 없으면 아무 일도 하지 않는다. */
    fun delete(project: Project) { counted.remove(directoryOf(project).path); directoryOf(project).deleteRecursively() }

    /**
     * [from]의 객체 가운데 [to]에 없는 것을 [to]로 가져간다. 같은 파일 시스템이면 하드 링크로 디스크를 더 쓰지 않고, 안 되면 복사한다.
     * 원본 프로젝트를 지울 때 포크가 빌려 쓰던 객체를 포크가 갖게 한다(`decisions.md` D-79 4번).
     */
    fun adopt(from: Project, to: Project) {
        val objects = File(directoryOf(from), "objects")
        if (!objects.isDirectory) return
        objects.walkTopDown().filter { it.isFile }.forEach { source ->
            val target = objectFile(to, source.name)
            if (target.exists()) return@forEach
            target.parentFile.mkdirs()
            try {
                Files.createLink(target.toPath(), source.toPath())
            } catch (e: Exception) {
                // 복사하다 끊겨도 잘린 객체가 제자리에 남지 않게 다른 이름으로 쓴 뒤 옮긴다
                val copying = File(directoryOf(to), "tmp/${UUID.randomUUID()}").also { it.parentFile.mkdirs() }
                try {
                    Files.copy(source.toPath(), copying.toPath())
                    Files.move(copying.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                } finally {
                    copying.delete()
                }
            }
        }
        counted.remove(directoryOf(to).path)
    }

    // --- tus(이어올리기) ---

    /** tus로 받는 중인 업로드의 상태이다. [length]는 올릴 전체 길이, [offset]은 지금까지 받은 바이트이다. */
    data class TusState(val length: Long, val offset: Long)

    /** [tusAppend]의 결과이다. */
    sealed interface TusAppend {
        /** 이어 받았다. [offset]은 새 위치이다. */
        data class Progress(val offset: Long) : TusAppend

        /** 다 받았고 해시가 맞아 객체로 저장했다. */
        data class Completed(val size: Long) : TusAppend

        /** 보낸 위치가 지금까지 받은 위치와 다르다. [current]가 맞는 위치이다. */
        data class OffsetMismatch(val current: Long) : TusAppend

        /** 올리기로 한 길이를 넘는 내용이다. 이번 조각은 받지 않았다. */
        data object TooLong : TusAppend

        /** 다 받았는데 해시가 oid와 다르다. 받은 조각을 모두 버렸다. */
        data object HashMismatch : TusAppend

        /** 다 받았는데 저장할 용량이 없다. 받은 조각을 모두 버렸다. */
        data object OverQuota : TusAppend

        /** 만들지 않은 업로드이다. */
        data object NotFound : TusAppend
    }

    private val tusLocks = KeyedLocks()

    /** 요청 본문을 받는 중인 업로드의 잠금 이름이다. 본문이 다 올 때까지 [tusLocks]의 잠금을 쥐므로, 기다리면 안 되는 쪽이 이것으로 알아본다. */
    private val receiving: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private val reservationLocks = KeyedLocks()

    /** 이름마다 따로 잠그는 잠금이다. 쓰는 사람이 없는 이름은 바로 지워 메모리에 쌓이지 않는다. 같은 스레드는 다시 들어갈 수 있다. */
    private class KeyedLocks {
        private class Entry { var users = 0; val lock = java.util.concurrent.locks.ReentrantLock() }

        private val entries = java.util.concurrent.ConcurrentHashMap<String, Entry>()

        fun <T> locked(key: String, block: () -> T): T = using(key) { lock ->
            lock.lock()
            try { block() } finally { lock.unlock() }
        }

        /** 잠그고 [block]을 실행한다. 다른 쪽이 쥐고 있으면 기다리다가 [giveUp]이 참이 되면 실행하지 않고 돌아간다. */
        fun lockedUnless(key: String, giveUp: () -> Boolean, block: () -> Unit) = using(key) { lock ->
            while (!lock.tryLock(RETRY_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS)) if (giveUp()) return@using
            try { block() } finally { lock.unlock() }
        }

        private fun <T> using(key: String, action: (java.util.concurrent.locks.ReentrantLock) -> T): T {
            val entry = requireNotNull(entries.compute(key) { _, found -> (found ?: Entry()).also { it.users++ } })
            try {
                return action(entry.lock)
            } finally {
                entries.computeIfPresent(key) { _, found -> found.takeIf { --it.users > 0 } }
            }
        }

        private companion object { const val RETRY_MILLIS = 20L }
    }

    /** 남은 용량을 보고 업로드를 만드는 일을 프로젝트마다 한 번에 하나씩 한다. 동시에 온 요청이 같은 남은 용량을 나눠 쓰지 못하게 한다. */
    fun <T> reserving(project: Project, block: () -> T): T = reservationLocks.locked(directoryOf(project).path, block)

    /** 받는 중인 업로드의 oid와 올리기로 한 전체 길이이다. 아직 객체가 아니어서 [usage]에는 들어가지 않는다. */
    fun pendingUploads(project: Project): Map<String, Long> =
        File(directoryOf(project), "tus").listFiles { file -> file.name.endsWith(LENGTH) }.orEmpty().mapNotNull { file ->
            val oid = file.name.removeSuffix(LENGTH)
            val length = runCatching { file.readText().trim().toLongOrNull() }.getOrNull()
            if (length == null || !validOid(oid) || exists(project, oid)) null else oid to length
        }.toMap()

    private fun tusFiles(project: Project, oid: String): Pair<File, File> {
        require(validOid(oid)) { "올바르지 않은 oid입니다" }
        val dir = File(directoryOf(project), "tus")
        return File(dir, "$oid$PART") to File(dir, "$oid$LENGTH")
    }

    private fun <T> tusLocked(project: Project, oid: String, block: () -> T): T = tusLocked(directoryOf(project), oid, block)

    private fun <T> tusLocked(directory: File, oid: String, block: () -> T): T = tusLocks.locked(tusKey(directory, oid), block)

    private fun tusKey(directory: File, oid: String) = "${directory.path}:$oid"

    /** 업로드의 상태이다. 객체가 이미 있으면 다 받은 것으로 본다. 만들지 않았으면 `null`이다. */
    fun tusState(project: Project, oid: String): TusState? = tusLocked(project, oid) {
        sizeOf(project, oid)?.let { return@tusLocked TusState(it, it) }
        val (part, length) = tusFiles(project, oid)
        if (!part.isFile || !length.isFile) null else length.readText().trim().toLongOrNull()?.let { TusState(it, part.length()) }
    }

    /**
     * [length] 바이트짜리 업로드를 만든다. 이미 받고 있으면 그대로 둔다(같은 길이일 때). 이미 객체가 있으면 아무것도 하지 않는다.
     *
     * 다른 요청이 본문을 받는 중이면 길이와 관계없이 그 업로드를 그대로 두고 바로 돌아간다. 부르는 쪽은 프로젝트의 예약 잠금([reserving])을 쥐고 있어, 느린 업로드 하나를
     * 기다리면 그 프로젝트의 모든 업로드 준비가 함께 멈춘다. 용량은 받는 중인 업로드가 이미 잡아 두었다.
     */
    fun tusCreate(project: Project, oid: String, length: Long) {
        val (part, lengthFile) = tusFiles(project, oid)
        val key = tusKey(directoryOf(project), oid)
        tusLocks.lockedUnless(key, { key in receiving }) {
            if (exists(project, oid)) return@lockedUnless
            part.parentFile.mkdirs()
            if (part.isFile && lengthFile.isFile && lengthFile.readText().trim().toLongOrNull() == length) return@lockedUnless
            part.writeBytes(ByteArray(0)); lengthFile.writeText(length.toString())
        }
    }

    /**
     * [offset]에서 이어 [input]을 붙인다. 위치가 지금까지 받은 위치와 같아야 하고, 길이를 넘으면 이번 조각을 받지 않는다. 다 받으면 SHA-256을 확인해 객체로 옮긴다.
     * [accepts]는 [store]와 같이 다 받은 크기를 저장해도 되는지 마지막으로 묻는다. 거짓이면 조각을 버리고 [TusAppend.OverQuota]이다.
     */
    fun tusAppend(project: Project, oid: String, offset: Long, input: InputStream, accepts: (Long) -> Boolean = { true }): TusAppend = tusLocked(project, oid) {
        try { append(project, oid, offset, input, accepts) } finally { receiving.remove(tusKey(directoryOf(project), oid)) }
    }

    /** [tusAppend]의 본체이다. 업로드의 잠금을 쥔 채로 부른다. */
    private fun append(project: Project, oid: String, offset: Long, input: InputStream, accepts: (Long) -> Boolean): TusAppend {
        val (part, lengthFile) = tusFiles(project, oid)
        if (!part.isFile || !lengthFile.isFile) return TusAppend.NotFound
        val length = lengthFile.readText().trim().toLongOrNull() ?: return TusAppend.NotFound
        val current = part.length()
        if (offset != current) return TusAppend.OffsetMismatch(current)
        // 여기부터 본문이 다 올 때까지 잠금을 쥔다. 없는 업로드이면 바로 끝나므로 표시하지 않는다
        receiving.add(tusKey(directoryOf(project), oid))
        var written = 0L
        java.io.RandomAccessFile(part, "rw").use { file ->
            file.seek(current)
            val buffer = ByteArray(BUFFER)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (current + written + read > length) { file.setLength(current); return TusAppend.TooLong }
                file.write(buffer, 0, read); written += read
            }
        }
        val total = current + written
        if (total < length) return TusAppend.Progress(total)
        val digest = MessageDigest.getInstance("SHA-256")
        part.inputStream().use { stream -> val buffer = ByteArray(BUFFER); while (true) { val read = stream.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) } }
        if (digest.digest().joinToString("") { "%02x".format(it) } != oid) { part.delete(); lengthFile.delete(); return TusAppend.HashMismatch }
        if (!commit(project, part, objectFile(project, oid), total, accepts)) { part.delete(); lengthFile.delete(); return TusAppend.OverQuota }
        lengthFile.delete()
        return TusAppend.Completed(total)
    }

    /**
     * 모든 프로젝트에서 [UNFINISHED_KEEP] 동안 이어지지 않은 tus 업로드와 받다 만 임시 파일을 지우고 지운 개수를 돌려준다. 이어 받는 중인 업로드는 조각의
     * 시각이 새로워 남는다.
     */
    fun purgeUnfinished(now: Long = System.currentTimeMillis()): Int {
        val limit = now - UNFINISHED_KEEP.toMillis()
        val projects = File(dataDirectory.root(), "repo/lfs").canonicalFile.listFiles().orEmpty().flatMap { it.listFiles().orEmpty().toList() }
        return projects.sumOf { directory ->
            val uploads = File(directory, "tus").listFiles().orEmpty().map { it.name.removeSuffix(PART).removeSuffix(LENGTH) }.distinct().count { oid ->
                val part = File(directory, "tus/$oid$PART"); val length = File(directory, "tus/$oid$LENGTH")
                fun stale() = (if (part.exists()) part else length).lastModified() < limit
                // 이어 받는 요청이 잠금을 오래 쥘 수 있으므로 오래된 것만 잠그고 다시 본다
                stale() && tusLocked(directory, oid) { stale() && (part.delete() or length.delete()) }
            }
            uploads + File(directory, "tmp").listFiles().orEmpty().count { it.lastModified() < limit && it.delete() }
        }
    }

    /** 사이트 전체의 객체 수와 바이트이다(`repo/lfs` 아래 모든 프로젝트). */
    fun siteUsage(): Usage {
        val root = File(dataDirectory.root(), "repo/lfs")
        if (!root.isDirectory) return Usage(0, 0)
        return count(root.walkTopDown().filter { it.isFile && "/objects/" in it.path.replace(File.separatorChar, '/') })
    }

    /** 프로젝트의 객체 수와 바이트를 새로 센다. 화면에 보일 때 쓰고, 한도를 판단할 때는 [knownUsage]를 쓴다. */
    fun usage(project: Project): Usage = commitLocks.locked(directoryOf(project).path) {
        count(File(directoryOf(project), "objects").walkTopDown().filter { it.isFile }).also { counted[directoryOf(project).path] = Counted(it, System.currentTimeMillis()) }
    }

    private fun count(files: Sequence<File>): Usage = files.fold(Usage(0, 0)) { sum, file -> Usage(sum.objects + 1, sum.bytes + file.length()) }

    companion object {
        private const val BUFFER = 64 * 1024

        /** tus로 받는 중인 내용과 전체 길이를 적은 파일의 확장자이다. */
        private const val PART = ".part"
        private const val LENGTH = ".length"

        /** 세어 둔 사용량을 믿는 기간이다. */
        private val COUNT_KEEP: java.time.Duration = java.time.Duration.ofMinutes(10)

        /** 이어지지 않은 업로드를 남겨 두는 기간이다. */
        val UNFINISHED_KEEP: java.time.Duration = java.time.Duration.ofDays(1)

        private val OID = Regex("^[0-9a-f]{64}$")

        /** [oid]가 SHA-256 소문자 16진수 64자이면 `true`이다. */
        fun validOid(oid: String): Boolean = OID.matches(oid)
    }
}
