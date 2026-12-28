package dev.yona.repository.hg

import dev.yona.domain.vcs.MovedRef
import dev.yona.domain.vcs.RefUpdateType
import io.github.search5.hg4j.api.Hg

/**
 * 서버가 만든 커밋이 이름 붙은 브랜치 `default`를 어떻게 움직이는지 판단한다. 푸시의 [HgHooks]와 같은 기준이다(A-712).
 */
object HgMovedRefs {

    /** [parent] 위에 새 커밋을 만들면 `default`가 움직이는 방식이다. 지금 끝의 후손이 아니면 강제 갱신이다. */
    fun default(hg: Hg, parent: String): MovedRef {
        val heads = HgTopics.plainHeads(hg, HgRepositories.DEFAULT_BRANCH)
        return default(heads.isEmpty() || heads.any { HgChangesets.isAncestor(hg, it, parent) })
    }

    /** [follows]이면 지금 끝을 잇는 갱신이고, 아니면 강제 갱신이다. */
    fun default(follows: Boolean): MovedRef =
        MovedRef(HgPushUpdates.refOf(HgRepositories.DEFAULT_BRANCH), if (follows) RefUpdateType.UPDATE else RefUpdateType.FORCE_UPDATE)
}
