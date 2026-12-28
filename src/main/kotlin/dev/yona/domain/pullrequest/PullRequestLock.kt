package dev.yona.domain.pullrequest

import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType

/**
 * [pullRequest]의 행을 잠그고 지금 저장된 값으로 다시 읽는다. 병합, 병합 검사, 화면의 수정이 엇갈려도 나중 것이 먼저 것의 결과를 보고 정하게 한다(A-717).
 * 트랜잭션 안에서, 저장할 값을 정하기 직전에 부른다. 이미 바꾼 값은 먼저 저장하므로 잃지 않는다. 영속 상태가 아니면 아무 일도 하지 않는다.
 */
internal fun EntityManager.lockLatest(pullRequest: PullRequest) {
    if (!contains(pullRequest)) return
    flush()
    refresh(pullRequest, LockModeType.PESSIMISTIC_WRITE)
}
