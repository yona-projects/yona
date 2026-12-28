package dev.yona.domain.lfs

import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.site.SiteSettingService
import org.springframework.stereotype.Service

/** batch 요청의 객체 하나이다. */
data class LfsObjectRequest(val oid: String, val size: Long)

/** batch가 객체 하나에 내린 판단이다. */
sealed interface LfsPlan {
    val request: LfsObjectRequest

    /** 내려받을 수 있다. */
    data class Download(override val request: LfsObjectRequest) : LfsPlan

    /** 올려야 한다(서버에 없다). */
    data class Upload(override val request: LfsObjectRequest) : LfsPlan

    /** 올릴 필요가 없다(이미 있다). */
    data class Present(override val request: LfsObjectRequest) : LfsPlan

    /** 이 객체는 처리할 수 없다. [code]는 HTTP 상태와 같은 숫자이다. */
    data class Failure(override val request: LfsObjectRequest, val code: Int, val message: String) : LfsPlan
}

/**
 * LFS batch 판단과 한도를 맡는다(추가 개발 항목 X-8, `decisions.md` D-79). 프로젝트와 oid만 다루며 저장소 종류와 무관하다.
 * 내려받기는 있는 객체만, 올리기는 없는 객체만 동작을 준다. 객체 하나의 최대 크기와 프로젝트의 용량 한도를 넘는 올리기는 그 객체만 413 오류이다.
 */
@Service
class LfsService(private val storage: LfsStorage, private val settings: SiteSettingService, private val projects: ProjectRepository) {

    /** LFS를 쓸 수 있는 프로젝트이면 `true`이다(사이트 설정이 켜져 있고 저장소 종류가 지원된다). */
    fun available(project: Project): Boolean = settings.lfsEnabled() && LfsSupport.supports(project)

    /**
     * [oid] 객체가 있는 프로젝트를 찾는다. 자기 저장소를 먼저 보고, 없으면 포크의 원본, 그 원본의 원본 순으로 올라가며 읽기로 빌려 쓴다(D-79 4번). 어디에도 없으면 `null`이다.
     * 순환이나 지나치게 깊은 연결은 [MAX_FORK_DEPTH]에서 멈춘다.
     */
    fun locate(project: Project, oid: String): Project? {
        var current: Project? = project
        var depth = 0
        while (current != null && depth <= MAX_FORK_DEPTH) {
            if (storage.exists(current, oid)) return current
            current = current.originalProject
            depth++
        }
        return null
    }

    /** [oid] 객체의 크기이다. 자기 저장소나 원본 쪽에서 찾고 없으면 `null`이다. */
    fun sizeOf(project: Project, oid: String): Long? = locate(project, oid)?.let { storage.sizeOf(it, oid) }

    /**
     * 포크와의 연결을 끊기 전(원본 프로젝트를 지우거나 저장소 종류를 바꿀 때)에 부른다. 이 프로젝트를 원본으로 둔 포크마다 이 프로젝트의 객체를 포크로 가져가게 한다(D-79 4번).
     * 이 프로젝트도 포크이면 그 원본들에서 빌려 쓰던 객체까지 가져간다. 연결이 끊기면 포크가 거기까지 올라가 찾을 수 없다(A-703).
     */
    fun adoptForForks(project: Project) {
        val id = project.id ?: return
        val forks = projects.findByOriginalProjectId(id)
        if (forks.isEmpty()) return
        var source: Project? = project
        var depth = 0
        while (source != null && depth <= MAX_FORK_DEPTH) {
            for (fork in forks) if (fork.id != source.id) storage.adopt(source, fork)
            source = source.originalProject
            depth++
        }
    }

    /** [operation](`download` 또는 `upload`)의 [objects]를 판단한다. 같은 batch 안의 올리기와 받는 중인 업로드는 용량 한도에 누적해서 센다. */
    fun plan(project: Project, operation: String, objects: List<LfsObjectRequest>): List<LfsPlan> {
        val maxObject = settings.lfsMaxObjectSize()
        val quota = settings.lfsProjectQuota()
        val pending = if (operation == UPLOAD && quota > 0) HashMap(storage.pendingUploads(project)) else HashMap()
        var committed = if (operation == UPLOAD && quota > 0) storage.knownUsage(project).bytes + pending.values.sum() else 0L
        return objects.map { item ->
            when {
                !LfsStorage.validOid(item.oid) -> LfsPlan.Failure(item, 422, "Invalid oid")
                item.size < 0 -> LfsPlan.Failure(item, 422, "Invalid size")
                operation == DOWNLOAD -> {
                    val stored = sizeOf(project, item.oid)
                    when {
                        stored == null -> LfsPlan.Failure(item, 404, "Object does not exist")
                        stored != item.size -> LfsPlan.Failure(item, 422, "Object size does not match")
                        else -> LfsPlan.Download(item)
                    }
                }
                locate(project, item.oid) != null -> LfsPlan.Present(item)
                item.size > maxObject -> LfsPlan.Failure(item, 413, "Object exceeds the maximum size")
                quota > 0 && committed - (pending[item.oid] ?: 0L) + item.size > quota -> LfsPlan.Failure(item, 413, "Project exceeds the LFS storage quota")
                else -> { committed += item.size - (pending.put(item.oid, item.size) ?: 0L); LfsPlan.Upload(item) }
            }
        }
    }

    /** 올리기 [objects]를 판단하고, 올릴 객체마다 이어올리기(tus) 업로드를 만들어 그 길이만큼 용량을 잡아 둔다. */
    fun planResumable(project: Project, objects: List<LfsObjectRequest>): List<LfsPlan> = storage.reserving(project) {
        plan(project, UPLOAD, objects).onEach { if (it is LfsPlan.Upload) storage.tusCreate(project, it.request.oid, it.request.size) }
    }

    /** [length] 바이트짜리 이어올리기(tus) 업로드를 만든다. 한도를 넘으면 만들지 않고 `false`이다. */
    fun reserve(project: Project, oid: String, length: Long): Boolean = storage.reserving(project) {
        (length <= maxUploadBytes(project, oid)).also { if (it) storage.tusCreate(project, oid, length) }
    }

    /**
     * [oid]로 올릴 수 있는 최대 바이트이다. 객체 크기 한도와 남은 프로젝트 용량 가운데 작은 값이다. 남은 용량에서는 받는 중인 다른 업로드의 길이도 뺀다.
     */
    fun maxUploadBytes(project: Project, oid: String): Long {
        val quota = settings.lfsProjectQuota()
        val maxObject = settings.lfsMaxObjectSize()
        if (quota <= 0) return maxObject
        val pending = storage.pendingUploads(project).filterKeys { it != oid }.values.sum()
        return minOf(maxObject, (quota - storage.knownUsage(project).bytes - pending).coerceAtLeast(0))
    }

    /** 다 받은 [size] 바이트를 객체로 저장해도 한도를 넘지 않으면 `true`이다. 업로드를 만든 뒤 한도나 사용량이 바뀌었을 수 있어 저장하기 직전에 다시 본다. */
    fun accepts(project: Project, size: Long): Boolean {
        val quota = settings.lfsProjectQuota()
        return size <= settings.lfsMaxObjectSize() && (quota <= 0 || storage.knownUsage(project).bytes + size <= quota)
    }

    companion object {
        /** 포크 연결을 따라 올라가는 최대 깊이이다. */
        const val MAX_FORK_DEPTH = 16
        const val DOWNLOAD = "download"
        const val UPLOAD = "upload"
    }
}
