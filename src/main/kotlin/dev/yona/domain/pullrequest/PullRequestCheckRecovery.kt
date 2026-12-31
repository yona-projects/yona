package dev.yona.domain.pullrequest

import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.stereotype.Component

/**
 * 서버를 시작할 때 풀 리퀘스트에 남은 옛 값을 바로잡는다. 멱등하다.
 *
 * - 병합 중 표시를 모두 끈다(A-717). 검사나 병합 도중에 서버가 멈추면 표시가 남아 화면이 계속 병합 중으로 보인다. 시작할 때는 도는 검사가 없으므로 모두 남은 것이다.
 * - `refs/heads/`를 뺀 짧은 이름으로 담긴 브랜치를 전체 이름으로 바꾼다(I-706). 2.0.0-rc2까지의 REST는 받은 이름을 그대로 담았다. 그대로 두면 브랜치 삭제와 되살리기, 겹치는 요청 찾기가 저장소의 이름과 맞지
 *   않는다. `HEAD`는 브랜치의 이름이 아니므로 그대로 둔다(A-710).
 */
@Component
class PullRequestCheckRecovery(private val pullRequests: PullRequestRepository) : ApplicationRunner {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun run(args: ApplicationArguments) {
        val cleared = clear()
        if (cleared > 0) log.info("Cleared leftover merging marks of {} pull requests", cleared)
        val renamed = completeBranchNames()
        if (renamed > 0) log.info("Completed {} short branch names of pull requests", renamed)
    }

    /** 표시를 끄고, 끈 요청의 수를 돌려준다. */
    fun clear(): Int = pullRequests.clearMerging()

    /** 짧은 브랜치 이름을 전체 이름으로 바꾸고, 바꾼 이름의 수를 돌려준다. */
    fun completeBranchNames(): Int = pullRequests.completeFromBranches() + pullRequests.completeToBranches()
}
