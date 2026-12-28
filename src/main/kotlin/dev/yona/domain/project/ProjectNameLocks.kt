package dev.yona.domain.project

import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.concurrent.locks.ReentrantLock

/**
 * 같은 `소유자/이름`을 동시에 차지하지 못하게 한다(A-708). 만들기, 가져오기, 포크, 이름 변경, 이전, 조직 이름 변경은 이름이 비었는지 보고 저장소 디렉터리를 만들거나 옮기는데,
 * 데이터베이스에 유일 제약이 없어(v1.6과 같은 테이블) 겹치면 한쪽이 다른 쪽의 저장소를 지운다.
 *
 * 이미 있는 프로젝트의 저장소를 옮기거나 지우는 작업(이름 변경, 이전, 조직 이름 변경, 저장소 종류 변경, 삭제)은 지금 이름도 잠그고, 잠근 뒤 그 사이 바뀌지 않았는지 확인한다([holdMoving]). 확인하지 않으면 읽어 둔
 * 이름이나 종류로 엉뚱한 저장소를 옮기거나 지운다(A-761).
 *
 * 한 서버 프로세스 안에서만 막는다. 이름은 자물쇠 [STRIPES]개에 나누어 맡기고, 한 번에 받은 이름들은 정해진 순서로 잠근다. 서로 기다리다 멈추지 않도록 한 트랜잭션에서
 * 한 번만, **행이나 파일을 바꾸기 전에** 불러야 한다. 행을 바꾼 채 기다리면 이름을 잠근 쪽이 그 행을 기다릴 수 있고, 한쪽이 JVM의 자물쇠라 데이터베이스가 교착으로 알아차리지 못해 둘 다 멈춘다.
 *
 * 이름이 비었는지는 잠근 뒤에 확인한다. MariaDB의 기본 격리 수준에서는 트랜잭션의 첫 조회 때 본 내용만 보이므로, 잠그기 전에 조회하는 트랜잭션은 `READ_COMMITTED`로
 * 열어야 먼저 끝난 요청이 만든 프로젝트가 보인다.
 */
@Component
class ProjectNameLocks(private val projects: ProjectRepository) {

    private val locks = Array(STRIPES) { ReentrantLock() }

    /** 지금 트랜잭션이 끝날 때까지 [owner] 아래의 [name]을 잠근다. 트랜잭션이 없으면 [IllegalStateException]이다. */
    fun holdUntilCompletion(owner: String, name: String) = hold(listOf(owner to name))

    /**
     * [moving]의 지금 이름과 새로 차지할 이름 [targets](주인과 이름)를 지금 트랜잭션이 끝날 때까지 함께 잠근다. 잠근 뒤 [moving]의 주인, 이름, 저장소 종류가 읽었을 때와 같은지 확인한다.
     * 데이터베이스를 직접 보므로 먼저 끝난 요청이 보이도록 `READ_COMMITTED`(기본값)에서 부른다.
     *
     * @throws ProjectChangedException 잠그기를 기다리는 사이에 다른 요청이 [moving]을 바꾸거나 지웠을 때
     */
    fun holdMoving(moving: Collection<Project>, targets: Collection<Pair<String, String>> = emptyList()) {
        hold(moving.map { requireNotNull(it.owner) to requireNotNull(it.name) } + targets)
        val now = moving.map { requireNotNull(it.id) }.chunked(MAX_IDS).flatMap { projects.findPlaces(it) }.associateBy { it.id }
        // 데이터베이스의 비교는 정렬 규칙에 따라 대소문자를 구별하지 않는데 저장소의 디렉터리는 구별하므로 읽어서 견준다
        moving.firstOrNull { now[it.id] != ProjectPlace(requireNotNull(it.id), it.owner, it.name, it.vcs) }?.let { throw ProjectChangedException(it.owner, it.name) }
    }

    private fun hold(places: List<Pair<String, String>>) {
        check(TransactionSynchronizationManager.isSynchronizationActive()) { "트랜잭션 안에서만 쓴다" }
        val held = places.map { (owner, name) -> Math.floorMod("$owner/$name".lowercase().hashCode(), STRIPES) }.distinct().sorted().map { locks[it] }
        held.forEach { it.lock() }
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            // 되돌리기에서 저장소를 원래 자리로 옮기는 일([dev.yona.repository.RepositoryService.moveRepository])보다 나중에 푼다
            override fun getOrder(): Int = org.springframework.core.Ordered.LOWEST_PRECEDENCE
            override fun afterCompletion(status: Int) = held.forEach { it.unlock() }
        })
    }

    private companion object {
        const val STRIPES = 256
        /** 한 질의에 넘기는 번호의 수이다. */
        const val MAX_IDS = 1000
    }
}
