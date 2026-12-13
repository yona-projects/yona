package dev.yona.repository.hg

import io.github.search5.hg4j.errors.HgException
import io.github.search5.hg4j.errors.HgInternalException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/** 관리 화면에 보이는 Mercurial 저장소의 상태이다. [code]는 화면과 메시지 키에 쓰는 이름이다. */
enum class HgRepositoryState(val code: String) {
    /** 그대로 쓸 수 있다. */
    OK("ok"),

    /** 끝나지 않은 쓰기가 남아 있어 `recover` 전까지 쓰기가 거절된다. */
    INTERRUPTED("interrupted"),

    /** 되돌리다 만 표지가 남아 있어 쓰기가 거절되고 `recover`로는 풀리지 않는다. */
    HALF_ROLLED_BACK("halfrolledback"),

    /** 저장소를 열 수 없다(없거나, 만들다 말았거나, 깨졌다). */
    BROKEN("broken")
}

/**
 * Mercurial 저장소의 상태를 읽고 복구하거나 다시 만든다(D-147). 서버가 쓰는 도중에 죽으면 저장소에 `journal`이 남고, 만드는 도중에 죽으면 열 수 없는 `.hg`가 남는다.
 * 권한은 호출하는 쪽에서 먼저 검사한다.
 */
@Component
class HgMaintenance(private val repositories: HgRepositories) {

    private val log = LoggerFactory.getLogger(javaClass)

    fun state(owner: String, name: String): HgRepositoryState = try {
        repositories.open(owner, name).use { hg ->
            val health = hg.health().call()
            when {
                health.interrupted() -> HgRepositoryState.INTERRUPTED
                health.rollbackMarker() != null -> HgRepositoryState.HALF_ROLLED_BACK
                else -> HgRepositoryState.OK
            }
        }
    } catch (e: Exception) {
        unreadable(owner, name, e)
    }

    /** 남은 쓰기를 되돌린다. 되돌릴 것이 있었고 저장소가 다시 쓸 수 있게 됐으면 `true`이다. */
    fun recover(owner: String, name: String): Boolean = try {
        repositories.open(owner, name).use { hg ->
            val result = hg.recover().call()
            result.recovered() && !result.markerKept()
        }
    } catch (e: HgException) {
        log.warn("Mercurial 저장소 {}/{}를 복구하지 못했다", owner, name, e)
        false
    } catch (e: HgInternalException) {
        log.warn("Mercurial 저장소 {}/{}를 복구하지 못했다", owner, name, e)
        false
    }

    /**
     * 저장소 폴더를 LFS 파일까지 지우고 빈 저장소를 새로 만든다. 코드와 이력은 되살릴 수 없다.
     *
     * @throws IllegalStateException 폴더를 다 지우지 못했을 때
     */
    fun recreate(owner: String, name: String) {
        repositories.delete(owner, name)
        check(!repositories.directoryOf(owner, name).exists()) { "저장소 폴더를 지우지 못했다: $owner/$name" }
        repositories.create(owner, name)
    }

    private fun unreadable(owner: String, name: String, cause: Exception): HgRepositoryState {
        log.warn("Mercurial 저장소 {}/{}를 읽지 못했다", owner, name, cause)
        return HgRepositoryState.BROKEN
    }
}
