package dev.yona.domain.pullrequest

import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.stereotype.Component

/** 서버를 시작할 때 병합 중 표시를 모두 끈다(A-717). 검사나 병합 도중에 서버가 멈추면 표시가 남아 화면이 계속 병합 중으로 보인다. 시작할 때는 도는 검사가 없으므로 모두 남은 것이다. */
@Component
class PullRequestCheckRecovery(private val pullRequests: PullRequestRepository) : ApplicationRunner {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun run(args: ApplicationArguments) {
        val cleared = clear()
        if (cleared > 0) log.info("Cleared leftover merging marks of {} pull requests", cleared)
    }

    /** 표시를 끄고, 끈 요청의 수를 돌려준다. */
    fun clear(): Int = pullRequests.clearMerging()
}
