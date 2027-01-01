package dev.yona.domain.site

import dev.yona.domain.board.ReadmePosts
import dev.yona.domain.pullrequest.PullRequestRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.stereotype.Component

/**
 * 저장된 옛 값을 지금의 규칙에 맞춘다. 멱등하다. 서버를 시작할 때와 사이트의 자료를 가져온 뒤([DataService])에 같은 일을 한다([repair]). 목록을 여기 하나만 두어 한쪽에만 더하는 일이 없게 한다(I-739).
 *
 * - `refs/heads/`를 뺀 짧은 이름으로 담긴 풀 리퀘스트의 브랜치를 전체 이름으로 바꾼다(I-706). 2.0.0-rc2까지의 REST는 받은 이름을 그대로 담았다. `HEAD`는 브랜치의 이름이 아니므로 그대로 둔다(A-710).
 * - README 글의 본문을 저장소의 README로 맞춘다(I-726). v1.6은 푸시해도 저장된 본문을 바꾸지 않았다.
 */
@Component
class StoredDataRepair(private val pullRequests: PullRequestRepository, private val readmePosts: ReadmePosts) : ApplicationRunner {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 서버를 시작할 때는 [repair]에 더해 병합 중 표시를 모두 끈다(A-717). 병합 도중에 서버가 멈추면 표시가 남고, 시작할 때는 도는 검사가 없으므로 모두 남은 것이다. */
    override fun run(args: ApplicationArguments) {
        val cleared = pullRequests.clearMerging()
        if (cleared > 0) log.info("Cleared leftover merging marks of {} pull requests", cleared)
        repair()
    }

    /** 옛 값을 바로잡는다. */
    fun repair() {
        val renamed = pullRequests.completeFromBranches() + pullRequests.completeToBranches()
        if (renamed > 0) log.info("Completed {} short branch names of pull requests", renamed)
        readmePosts.refreshAll()
    }
}
