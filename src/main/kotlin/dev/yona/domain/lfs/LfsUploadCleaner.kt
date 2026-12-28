package dev.yona.domain.lfs

import dev.yona.observability.JobMetrics
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * 끝내지 않은 LFS 업로드를 한 시간마다 지운다. 받는 중인 업로드는 프로젝트의 용량 한도에 들어가므로, 클라이언트가 그만둔 것을 남겨 두면 디스크와 한도를 계속
 * 차지한다. 남겨 두는 기간은 [LfsStorage.UNFINISHED_KEEP]이다.
 */
@Component
class LfsUploadCleaner(private val storage: LfsStorage, private val jobs: JobMetrics) {

    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(initialDelay = 10 * 60 * 1000, fixedDelay = 60 * 60 * 1000)
    fun scheduled() {
        try {
            val purged = jobs.run("lfs_uploads_cleanup") { storage.purgeUnfinished() }
            if (purged > 0) log.info("끝나지 않은 LFS 업로드 {}개를 지웠다", purged)
        } catch (e: Exception) {
            log.warn("끝나지 않은 LFS 업로드를 정리하지 못했다", e)
        }
    }
}
