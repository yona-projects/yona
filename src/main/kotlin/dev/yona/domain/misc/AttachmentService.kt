package dev.yona.domain.misc

import dev.yona.domain.enumeration.ResourceType
import dev.yona.io.MediaTypes
import dev.yona.repository.DataDirectory
import org.apache.tika.mime.MimeTypeException
import org.apache.tika.mime.MimeTypes
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.NotDirectoryException
import java.security.MessageDigest
import java.util.Date

/**
 * 첨부 파일을 저장하고 지운다. v1.6 `models.Attachment`의 저장, 삭제, 조회 메서드에 해당한다.
 *
 * 파일 내용은 SHA-256 해시를 이름으로 삼아 업로드 디렉터리(`<데이터 디렉터리>/uploads`)에 한 벌만 두고, 이름과 컨테이너 같은
 * 정보는 DB(`attachment`)에 저장한다. 같은 내용을 여러 컨테이너나 이름으로 올려도 파일은 하나이며, 그 해시를 쓰는 마지막
 * 첨부가 지워질 때 파일도 지운다.
 *
 * v1.6의 컨테이너별 목록 캐시(`AttachmentCache`)는 두지 않는다. 동작은 같고 조회만 매번 DB에서 한다.
 */
@Service
@Transactional
class AttachmentService(
    private val attachments: AttachmentRepository,
    private val dataDirectory: DataDirectory
) {

    /** 올리는 중인 해시와 그 요청의 수이다. 파일을 지울지 정하는 동안에도 이 객체로 잠근다. */
    private val uploads = HashMap<String, Int>()

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    /**
     * 저장한 결과이다.
     *
     * @property attachment 저장된(또는 이미 있던) 첨부
     * @property created 새로 만들었으면 `true`, 같은 첨부가 이미 있어 새로 만들지 않았으면 `false`
     */
    data class Stored(val attachment: Attachment, val created: Boolean)

    /** 업로드 디렉터리이다. */
    fun uploadDirectory(): File = File(dataDirectory.root(), UPLOAD_DIRECTORY)

    /**
     * 파일을 업로드 디렉터리로 옮기고 컨테이너에 첨부한다. [file]은 옮겨지므로 이 메서드를 부른 뒤에는 남아 있지 않다.
     *
     * 같은 이름과 해시를 가진 첨부가 이미 컨테이너에 있으면 새로 만들지 않는다.
     *
     * @param name 파일 이름. `null`이면 시각과 감지한 확장자로 만든다. 255자를 넘으면 확장자를 남기고 줄인다
     * @param ownerLoginId 올린 사용자의 로그인 ID
     */
    fun store(file: File, name: String?, containerType: ResourceType, containerId: Long, ownerLoginId: String?): Stored {
        val hash = sha256(file)
        uploading(hash)
        return save(moveIntoUploadDirectory(file, hash), name, containerType, containerId, ownerLoginId)
    }

    /** 스트림의 내용을 임시 파일로 받아 [store]와 같이 저장한다. */
    fun store(input: InputStream, name: String?, containerType: ResourceType, containerId: Long, ownerLoginId: String?): Stored {
        val temp = File.createTempFile("yona", null)
        try {
            input.use { source -> temp.outputStream().use { source.copyTo(it) } }
            return store(temp, name, containerType, containerId, ownerLoginId)
        } finally {
            temp.delete()
        }
    }

    /** 컨테이너에 붙은 첨부를 번호 순으로 조회한다 (v1.6 `Attachment.findByContainer`). */
    @Transactional(readOnly = true)
    fun findByContainer(containerType: ResourceType, containerId: Long): List<Attachment> =
        attachments.findByContainerTypeAndContainerIdOrderById(containerType, containerId)

    /** 같은 종류의 컨테이너 여러 개의 첨부를 컨테이너 번호별로 모은다. */
    @Transactional(readOnly = true)
    fun findByContainers(containerType: ResourceType, containerIds: Collection<Long>): Map<Long, List<Attachment>> =
        containerIds.distinct().chunked(1000).flatMap { attachments.findByContainerTypeAndContainerIdInOrderById(containerType, it) }.groupBy { requireNotNull(it.containerId) }

    /** [fromType], [fromId] 컨테이너의 첨부를 모두 [toType], [toId]로 옮기고 옮긴 개수를 돌려준다 (v1.6 `Attachment.moveAll`). */
    @Transactional
    fun moveAll(fromType: ResourceType, fromId: Long, toType: ResourceType, toId: Long): Int {
        val found = attachments.findByContainerTypeAndContainerIdOrderById(fromType, fromId)
        found.forEach { moveTo(it, toType, toId) }
        return found.size
    }

    /**
     * 사용자의 임시 첨부 중 [selectedIds]에 든 것만 [toType], [toId]로 옮기고 찾은 첨부의 개수를 돌려준다
     * (v1.6 `Attachment.moveOnlySelected`). 사이트 관리자는 임시 첨부가 아닌 것도 옮길 수 있고, 숫자가 아닌 번호는 건너뛴다.
     */
    @Transactional
    fun moveOnlySelected(fromUserId: Long, selectedIds: List<String>, toType: ResourceType, toId: Long, siteManager: Boolean): Int {
        val found = attachments.findAllById(selectedIds.mapNotNull { it.trim().toLongOrNull() })
        for (attachment in found) {
            if ((attachment.containerId == fromUserId && attachment.containerType == ResourceType.USER) || siteManager) {
                moveTo(attachment, toType, toId)
            }
        }
        return found.size
    }

    /**
     * 첨부를 지운다. 같은 해시를 쓰는 다른 첨부가 없으면 업로드 디렉터리의 파일도 지운다.
     *
     * 파일은 트랜잭션이 커밋된 뒤에 지운다. 먼저 지우면 이슈나 프로젝트를 지우다 실패해 되돌릴 때 첨부 정보만 살아나고 파일은 되살릴 수 없다(A-701).
     */
    fun delete(attachment: Attachment) {
        attachments.delete(attachment)
        attachments.flush()
        deleteUnusedFile(attachment)
    }

    /**
     * 아직 사용자의 임시 첨부일 때만 지우고 지웠는지 돌려준다. 목록을 읽은 뒤 글을 저장해 이슈나 글로 옮긴 첨부는 지우지 않는다. 첨부마다 따로 커밋하도록 바깥 트랜잭션 없이 부른다.
     */
    fun deleteTemporary(attachment: Attachment): Boolean {
        if (attachments.deleteByIdAndContainerType(requireNotNull(attachment.id), ResourceType.USER) == 0) return false
        deleteUnusedFile(attachment)
        return true
    }

    private fun deleteUnusedFile(attachment: Attachment) {
        val hash = attachment.hash ?: return
        if (attachments.existsByHash(hash)) return
        deleteFilesAfterCommit(setOf(hash))
    }

    /**
     * 이 트랜잭션이 끝날 때까지 [hash]를 올리는 중으로 표시한다. 커밋하기 전의 첨부는 지우는 쪽에서 보이지 않으므로, 표시가 없으면 같은 내용의 마지막 첨부를 지우는 요청이
     * 방금 올린 파일을 지운다.
     */
    private fun uploading(hash: String) {
        synchronized(uploads) { uploads.merge(hash, 1, Int::plus) }
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            private var marked = true

            private fun release() {
                if (marked) synchronized(uploads) { uploads.computeIfPresent(hash) { _, count -> if (count > 1) count - 1 else null } }
                marked = false
            }

            // 커밋하면 첨부가 보이므로 바로 푼다. 같은 트랜잭션에서 올리고 지운 파일은 이어서 도는 [deleteFilesAfterCommit]이 지운다
            override fun afterCommit() = release()

            override fun afterCompletion(status: Int) = release()
        })
    }

    /** 커밋한 뒤 [hashes]의 파일을 지운다. 같은 내용을 올리는 요청이 진행 중이면 지우지 않는다. 그 요청이 되돌려지면 쓰는 첨부가 없는 파일이 남을 수 있다. */
    private fun deleteFilesAfterCommit(hashes: Set<String>) {
        if (hashes.isEmpty()) return
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() = hashes.forEach { hash ->
                // 그사이 같은 내용을 다시 올렸으면 남긴다. 파일을 지우지 못해도 이미 커밋한 삭제를 실패로 만들지 않는다
                try {
                    synchronized(uploads) {
                        if (hash !in uploads && !attachments.existsByHash(hash)) Files.deleteIfExists(File(uploadDirectory(), hash).toPath())
                    }
                } catch (e: Exception) {
                    log.warn("Could not delete the uploaded file {}", hash, e)
                }
            }
        })
    }

    /** 첨부를 다른 컨테이너로 옮긴다 (v1.6 `Attachment.moveTo`). */
    fun moveTo(attachment: Attachment, containerType: ResourceType, containerId: Long) {
        attachment.containerType = containerType
        attachment.containerId = containerId
        attachments.save(attachment)
    }

    /** 컨테이너에 붙은 첨부를 모두 지운다 (v1.6 `Attachment.deleteAll`). */
    fun deleteAll(containerType: ResourceType, containerId: Long) {
        findByContainer(containerType, containerId).forEach { delete(it) }
    }

    /** 여러 컨테이너에 붙은 첨부를 모두 지운다. 결과는 컨테이너마다 [deleteAll]을 부른 것과 같지만 컨테이너와 첨부마다 질의하지 않는다. */
    fun deleteAll(containerType: ResourceType, containerIds: Collection<Long>) {
        val found = containerIds.chunked(IN_LIMIT).flatMap { attachments.findByContainerTypeAndContainerIdInOrderById(containerType, it) }
        found.mapNotNull { it.id }.chunked(IN_LIMIT).forEach { attachments.deleteRows(it) }
        val hashes = found.mapNotNull { it.hash }.toSet()
        deleteFilesAfterCommit(hashes - hashes.chunked(IN_LIMIT).flatMap { attachments.findUsedHashes(it) }.toSet())
    }

    /** 해당 해시의 첨부가 하나라도 있는지 확인한다. */
    @Transactional(readOnly = true)
    fun exists(hash: String): Boolean = attachments.existsByHash(hash)

    /** 업로드 디렉터리에 해당 해시의 파일이 있는지 확인한다. */
    fun fileExists(hash: String): Boolean = File(uploadDirectory(), hash).isFile

    /** 첨부의 실제 파일이다. 없을 수도 있다. */
    fun fileOf(attachment: Attachment): File = File(uploadDirectory(), attachment.hash.orEmpty())

    private fun save(file: File, name: String?, containerType: ResourceType, containerId: Long, ownerLoginId: String?): Stored {
        // v1.6 `Attachment.save`는 인자 `fileName`이 아니라 아직 비어 있는 필드 `name`으로 감지해 파일 이름 힌트 없이 내용만으로 정했다.
        // 업로드한 파일 이름을 힌트로 넘겨, 내용이 평문인 `.css`도 `text/css`로 정한다 (R-86).
        val mime = detectMediaType(file, name)
        val attachment = Attachment(
            containerType = containerType,
            containerId = containerId,
            // v1.6 Ebean은 애노테이션이 없는 java.util.Date를 DATE로 저장하므로 시각은 0시이다
            createdDate = Date.from(java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant()),
            hash = file.name,
            size = file.length(),
            ownerLoginId = ownerLoginId,
            mimeType = mime,
            name = name?.let(::fitName) ?: (System.currentTimeMillis().toString() + extensionOf(mime))
        )
        val same = attachments.findByNameAndHashAndContainerTypeAndContainerId(
            requireNotNull(attachment.name), requireNotNull(attachment.hash), containerType, containerId
        ).firstOrNull { it.name == attachment.name } // 정렬 규칙에 따라 대소문자만 다른 이름도 찾아온다
        if (same != null) return Stored(same, false)
        return Stored(attachments.save(attachment), true)
    }

    /** 이름을 열의 길이([MAX_NAME_LENGTH])에 맞춘다. 길면 확장자를 남기고 앞부분을 자르며, 짝을 이룬 글자(이모지 등)의 반쪽은 남기지 않는다. */
    private fun fitName(name: String): String {
        if (name.length <= MAX_NAME_LENGTH) return name
        val dot = name.lastIndexOf('.')
        val extension = if (dot > 0 && name.length - dot <= MAX_EXTENSION_LENGTH) name.substring(dot) else ""
        val head = name.substring(0, MAX_NAME_LENGTH - extension.length)
        return (if (head.last().isHighSurrogate()) head.dropLast(1) else head) + extension
    }

    private fun extensionOf(mime: String): String = try {
        // v1.6은 감지한 종류(문자셋 매개변수 포함)로 확장자를 찾고, 찾지 못하면 확장자 없이 이름을 만든다.
        "." + MimeTypes.getDefaultMimeTypes().forName(mime).extension.removePrefix(".")
    } catch (e: MimeTypeException) {
        ""
    }

    private fun moveIntoUploadDirectory(file: File, hash: String): File {
        val directory = uploadDirectory()
        directory.mkdirs()
        if (!directory.isDirectory) throw NotDirectoryException("'${directory.absolutePath}' is not a directory.")
        val target = File(directory, hash)
        if (!file.renameTo(target)) {
            file.copyTo(target, overwrite = true)
            file.delete()
        }
        return target
    }

    /**
     * 내용과 이름으로 종류를 감지한다. 큰 파일을 통째로 메모리에 올리지 않도록 앞의 [DETECT_BYTES]까지만 본다(A-702). 그보다 큰 텍스트는 여러 바이트 글자의 중간에서
     * 잘리지 않게 마지막 줄바꿈까지로 문자 집합을 감지한다.
     */
    private fun detectMediaType(file: File, name: String?): String {
        val head = file.inputStream().use { it.readNBytes(DETECT_BYTES) }
        val end = if (file.length() > head.size) head.lastIndexOf('\n'.code.toByte()) + 1 else head.size
        return MediaTypes.detect(if (end in 1 until head.size) head.copyOf(end) else head, name)
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        /** 종류를 감지할 때 읽는 최대 바이트이다. */
        const val DETECT_BYTES = 16 * 1024 * 1024
        const val UPLOAD_DIRECTORY = "uploads"

        /** `attachment.name` 열의 길이이다. */
        const val MAX_NAME_LENGTH = 255

        /** 긴 이름을 줄일 때 확장자로 보고 남기는 최대 길이이다(점 포함). */
        const val MAX_EXTENSION_LENGTH = 20

        /** 한 질의에 넣는 값의 최대 개수이다(A-704). */
        const val IN_LIMIT = 1000
    }
}
