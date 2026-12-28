package dev.yona.domain.project

import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.concurrent.locks.ReentrantLock

/**
 * 같은 `소유자/이름`을 동시에 차지하지 못하게 한다(A-708). 만들기, 가져오기, 포크, 이름 변경, 이전은 이름이 비었는지 보고 저장소 디렉터리를 만들거나 옮기는데,
 * 데이터베이스에 유일 제약이 없어(v1.6과 같은 테이블) 겹치면 한쪽이 다른 쪽의 저장소를 지운다.
 *
 * 한 서버 프로세스 안에서만 막는다. 이름은 자물쇠 [STRIPES]개에 나누어 맡기고, 한 번에 받은 이름들은 정해진 순서로 잠근다. 서로 기다리다 멈추지 않도록 한 트랜잭션에서
 * 한 번만 불러야 한다.
 *
 * 이름이 비었는지는 잠근 뒤에 확인한다. MariaDB의 기본 격리 수준에서는 트랜잭션의 첫 조회 때 본 내용만 보이므로, 잠그기 전에 조회하는 트랜잭션은 `READ_COMMITTED`로
 * 열어야 먼저 끝난 요청이 만든 프로젝트가 보인다.
 */
@Component
class ProjectNameLocks {

    private val locks = Array(STRIPES) { ReentrantLock() }

    /** 지금 트랜잭션이 끝날 때까지 [owner] 아래의 [names]를 잠근다. 트랜잭션이 없으면 [IllegalStateException]이다. */
    fun holdUntilCompletion(owner: String, vararg names: String) {
        check(TransactionSynchronizationManager.isSynchronizationActive()) { "트랜잭션 안에서만 쓴다" }
        val held = names.map { Math.floorMod("$owner/$it".lowercase().hashCode(), STRIPES) }.distinct().sorted().map { locks[it] }
        held.forEach { it.lock() }
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            // 되돌리기에서 저장소를 원래 자리로 옮기는 일([dev.yona.repository.RepositoryService.moveRepository])보다 나중에 푼다
            override fun getOrder(): Int = org.springframework.core.Ordered.LOWEST_PRECEDENCE
            override fun afterCompletion(status: Int) = held.forEach { it.unlock() }
        })
    }

    private companion object {
        const val STRIPES = 256
    }
}
