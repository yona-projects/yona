package dev.yona.domain.project

import dev.yona.domain.user.UserRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.locks.ReentrantReadWriteLock

/**
 * 같은 `소유자/이름`을 동시에 차지하지 못하게 한다(A-708). 만들기, 가져오기, 포크, 이름 변경, 이전은 이름이 비었는지 보고 저장소 디렉터리를 만들거나 옮기는데, 데이터베이스에 유일 제약이
 * 없어(v1.6과 같은 테이블) 겹치면 한쪽이 다른 쪽의 저장소를 지운다. 이름은 잠근 뒤에 비었는지 확인한다.
 *
 * 이미 있는 프로젝트의 저장소를 옮기거나 지우는 작업(이름 변경, 이전, 저장소 종류 변경, 삭제)은 지금 이름도 잠그고, 잠근 뒤 그 사이 바뀌지 않았는지 확인한다([holdMoving]). 확인하지 않으면 읽어 둔
 * 이름이나 종류로 엉뚱한 저장소를 옮기거나 지운다(A-761).
 *
 * 조직 이름 변경은 그 조직의 모든 프로젝트를 옮기므로 주인 전체를 혼자 잠근다([holdOrganization]). 다른 작업은 주인을 함께 잠가(서로는 기다리지 않는다) 그 사이 옛 조직 이름 아래에 프로젝트를
 * 새로 두지 못하게 한다.
 *
 * 한 서버 프로세스 안에서만 막는다. 주인과 이름은 자물쇠 [STRIPES]개씩에 나누어 맡기고, 주인을 모두 잠근 뒤 이름을 정해진 순서로 잠근다. 서로 기다리다 멈추지 않도록 한 트랜잭션에서 한 번만,
 * **행이나 파일을 바꾸기 전에** 불러야 한다. 행을 바꾼 채 기다리면 이름을 잠근 쪽이 그 행을 기다릴 수 있고, 한쪽이 JVM의 자물쇠라 데이터베이스가 교착으로 알아차리지 못해 둘 다 멈춘다.
 *
 * 잠근 뒤의 확인에서 먼저 끝난 요청이 보여야 하므로 `READ_COMMITTED`(기본값) 트랜잭션에서 부른다.
 */
@Component
class ProjectNameLocks(private val projects: ProjectRepository, private val organizations: OrganizationRepository, private val users: UserRepository) {

    /** 잠그기를 기다리는 가장 긴 시간(밀리초)이다. 기다리는 요청은 데이터베이스 연결을 쥐고 있어, 오래 걸리는 포크 하나에 줄이 길어지면 상관없는 화면도 연결을 얻지 못한다. */
    internal var waitMillis = 15_000L

    private val owners = Array(STRIPES) { ReentrantReadWriteLock() }
    private val names = Array(STRIPES) { ReentrantLock() }

    /**
     * 새 프로젝트를 둘 [owner] 아래의 [name]을 지금 트랜잭션이 끝날 때까지 잠근다. [owner]는 등록된 표기 그대로여야
     * 하고, 조직이면 그 이름을 읽은 [organization]을, 사용자이면 `null`을 준다.
     *
     * @throws ProjectChangedException [owner]가 지금 [organization]의 이름이나 등록된 로그인 ID가 아닐 때(기다리는 사이에 조직 이름이 바뀐 때 등)나 [waitMillis] 안에 잠그지 못했거나 기다리다 중단됐을 때
     * @throws IllegalStateException 트랜잭션이 없을 때
     */
    fun holdUntilCompletion(owner: String, name: String, organization: Organization?) {
        hold(listOf(owner to name))
        requireOwner(owner, name, organization)
    }

    /**
     * [project]의 지금 이름과 새로 차지할 이름 [target](주인과 이름)을 지금 트랜잭션이 끝날 때까지 함께 잠근다. 잠근 뒤 [project]의 주인, 이름, 저장소 종류가 읽었을 때와 같은지 확인한다.
     * 주인이 바뀌면 [holdUntilCompletion]처럼 새 주인도 확인한다. 새 주인이 조직이면 [organization]을 준다.
     *
     * @throws ProjectChangedException 잠그기를 기다리는 사이에 다른 요청이 [project]를 바꾸거나 지웠거나, 새 주인이 지금 [organization]의 이름이나 등록된 로그인 ID가 아니거나, [waitMillis] 안에 잠그지 못했거나 기다리다 중단됐을 때
     */
    fun holdMoving(project: Project, target: Pair<String, String>? = null, organization: Organization? = null) {
        hold(listOfNotNull(requireNotNull(project.owner) to requireNotNull(project.name), target))
        requireSame(listOf(project))
        if (target != null && target.first != project.owner) requireOwner(target.first, target.second, organization)
    }

    /**
     * 이름을 [newName]으로 바꿀 [organization]의 옛 이름과 새 이름을 주인으로 둔 모든 작업을 지금 트랜잭션이 끝날 때까지 막고, 옮길 프로젝트를 돌려준다.
     *
     * @throws ProjectChangedException 잠그기를 기다리는 사이에 다른 요청이 조직의 이름이나 이미 읽어 둔 프로젝트를 바꿨거나, [waitMillis] 안에 잠그지 못했거나 기다리다 중단됐을 때
     */
    fun holdOrganization(organization: Organization, newName: String): List<Project> {
        hold(emptyList(), listOf(requireNotNull(organization.name), newName))
        if (organizations.findNameById(requireNotNull(organization.id)) != organization.name) throw ProjectChangedException(organization.name, null)
        return projects.findByOrganizationId(requireNotNull(organization.id)).also { requireSame(it) }
    }

    /** 데이터베이스의 비교는 정렬 규칙에 따라 대소문자를 구별하지 않는데 저장소의 디렉터리는 구별하므로 읽어서 견준다. */
    private fun requireSame(expected: List<Project>) {
        val now = expected.map { requireNotNull(it.id) }.chunked(MAX_IDS).flatMap { projects.findPlaces(it) }.associateBy { it.id }
        expected.firstOrNull { now[it.id] != ProjectPlace(requireNotNull(it.id), it.owner, it.name, it.vcs) }?.let { throw ProjectChangedException(it.owner, it.name) }
    }

    /**
     * [owner]가 읽어 둔 [organization]의 지금 이름이거나, 조직이 없으면 등록된 사용자의 로그인 ID인지 확인한다. 조직 이름은 바뀔 수 있고 옛 이름은 다른 사람이 차지할 수 있으므로, 그 이름이 등록되어 있는지만
     * 보면 프로젝트가 남의 이름 아래에 생긴다.
     */
    private fun requireOwner(owner: String, name: String, organization: Organization?) {
        val same = if (organization != null) organizations.findNameById(requireNotNull(organization.id)) == owner else owner in users.findLoginIdsIgnoreCase(owner)
        if (!same) throw ProjectChangedException(owner, name)
    }

    private fun hold(places: List<Pair<String, String>>, exclusiveOwners: List<String> = emptyList()) {
        check(TransactionSynchronizationManager.isSynchronizationActive()) { "트랜잭션 안에서만 쓴다" }
        val exclusive = exclusiveOwners.map { stripe(it) }.toSet()
        val held: List<Lock> = (exclusive + places.map { (owner, _) -> stripe(owner) }).sorted().map { if (it in exclusive) owners[it].writeLock() else owners[it].readLock() } +
            places.map { (owner, name) -> stripe("$owner/$name") }.distinct().sorted().map { names[it] }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis)
        val acquired = mutableListOf<Lock>()
        fun busy() = ProjectChangedException(places.firstOrNull()?.first ?: exclusiveOwners.first(), places.firstOrNull()?.second, busy = true)
        try {
            for (lock in held) {
                if (!lock.tryLock(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) throw busy()
                acquired += lock
            }
        } catch (e: ProjectChangedException) {
            acquired.forEach { it.unlock() }
            throw e
        } catch (e: InterruptedException) {
            acquired.forEach { it.unlock() }
            Thread.currentThread().interrupt()
            throw busy()
        }
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            // 되돌리기에서 저장소를 원래 자리로 옮기는 일([dev.yona.repository.RepositoryService.moveRepository])보다 나중에 푼다
            override fun getOrder(): Int = org.springframework.core.Ordered.LOWEST_PRECEDENCE
            override fun afterCompletion(status: Int) = held.forEach { it.unlock() }
        })
    }

    private fun stripe(key: String) = Math.floorMod(key.lowercase().hashCode(), STRIPES)

    private companion object {
        const val STRIPES = 256
        /** 한 질의에 넘기는 번호의 수이다. */
        const val MAX_IDS = 1000
    }
}
