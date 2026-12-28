package dev.yona.domain.project

import dev.yona.domain.user.UserRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 이름 잠금이 트랜잭션이 끝날 때까지 유지되고, 저장소를 되돌리는 일보다 나중에 풀리는지 검증한다(A-708). */
class ProjectNameLocksTest {

    private val projects = mock(ProjectRepository::class.java)
    private val organizations = mock(OrganizationRepository::class.java)
    private val users = mock(UserRepository::class.java)
    /** 등록된 주인의 이름이다. */
    private val owners = mutableSetOf("alice", "bob", "team", "crew")
    private val locks = ProjectNameLocks(projects, organizations, users)

    init {
        `when`(users.findLoginIdsIgnoreCase(anyString())).thenAnswer { call -> owners.filter { it.equals(call.getArgument<String>(0), ignoreCase = true) } }
    }

    /** 바뀐 것이 있어 거절했는지([busy]가 `false`), 다른 작업을 기다리다 거절했는지(`true`)까지 확인한다. */
    private fun assertRefused(busy: Boolean, task: () -> Unit) = assertEquals(busy, assertFailsWith<ProjectChangedException> { task() }.busy)

    @AfterEach
    fun release() { if (TransactionSynchronizationManager.isSynchronizationActive()) complete() }

    private fun complete() {
        val registered = TransactionSynchronizationManager.getSynchronizations()
        TransactionSynchronizationManager.clearSynchronization()
        registered.forEach { it.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK) }
    }

    @Test
    fun `같은 이름은 앞의 트랜잭션이 되돌리기까지 마친 뒤에 잠긴다`() {
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        TransactionSynchronizationManager.initSynchronization()
        locks.holdUntilCompletion("alice", "app", null)
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun getOrder() = 0
            override fun afterCompletion(status: Int) { Thread.sleep(100); order += "되돌림" }
        })
        val second = CompletableFuture.runAsync {
            TransactionSynchronizationManager.initSynchronization()
            locks.holdUntilCompletion("alice", "APP", null); order += "두 번째"; complete()
        }
        assertFailsWith<TimeoutException> { second.get(200, TimeUnit.MILLISECONDS) }
        complete(); second.get(5, TimeUnit.SECONDS)
        assertEquals(listOf("되돌림", "두 번째"), order)
    }

    @Test
    fun `옮길 때는 지금 이름과 새 이름을 함께 잠그고, 읽은 뒤에 바뀌었으면 거절한다`() {
        val project = Project(id = 1L, owner = "alice", name = "app", vcs = "GIT")
        `when`(projects.findPlaces(listOf(1L))).thenReturn(listOf(ProjectPlace(1L, "alice", "app", "GIT")))
        TransactionSynchronizationManager.initSynchronization()
        locks.holdMoving(project, "bob" to "app2")
        val others = listOf("alice" to "app", "bob" to "app2").map { (owner, name) ->
            CompletableFuture.runAsync { TransactionSynchronizationManager.initSynchronization(); locks.holdUntilCompletion(owner, name, null); complete() }
        }
        others.forEach { assertFailsWith<TimeoutException> { it.get(200, TimeUnit.MILLISECONDS) } }
        complete(); others.forEach { it.get(5, TimeUnit.SECONDS) }

        // 대소문자만 바뀌어도 저장소의 자리가 다르다
        for (stale in listOf(Project(id = 1L, owner = "alice", name = "app", vcs = "Subversion"), Project(id = 1L, owner = "alice", name = "App", vcs = "GIT"), Project(id = 2L, owner = "alice", name = "app", vcs = "GIT"))) {
            TransactionSynchronizationManager.initSynchronization()
            assertRefused(busy = false) { locks.holdMoving(stale) }
            complete()
        }
    }

    @Test
    fun `조직 이름을 바꾸면 그 주인의 다른 작업을 모두 막고, 같은 주인의 다른 작업끼리는 막지 않는다`() {
        val organization = Organization(id = 7L, name = "team")
        `when`(organizations.findNameById(7L)).thenReturn("team")
        fun start(owner: String, name: String) = CompletableFuture.runAsync { TransactionSynchronizationManager.initSynchronization(); locks.holdUntilCompletion(owner, name, null); complete() }
        TransactionSynchronizationManager.initSynchronization()
        locks.holdUntilCompletion("team", "first", null)
        start("team", "second").get(5, TimeUnit.SECONDS)
        complete()

        TransactionSynchronizationManager.initSynchronization()
        assertEquals(emptyList(), locks.holdOrganization(organization, "crew"))
        val waiting = listOf(start("team", "second"), start("crew", "third"))
        waiting.forEach { assertFailsWith<TimeoutException> { it.get(200, TimeUnit.MILLISECONDS) } }
        complete(); waiting.forEach { it.get(5, TimeUnit.SECONDS) }

        // 이름이 바뀌었거나 등록된 표기와 다르면 거절한다
        owners -= "team"
        for (owner in listOf("team", "Crew")) {
            TransactionSynchronizationManager.initSynchronization()
            assertRefused(busy = false) { locks.holdUntilCompletion(owner, "second", null) }
            complete()
        }
    }

    @Test
    fun `정한 시간 안에 잠그지 못하면 이미 잠근 것을 풀고 거절한다`() {
        locks.waitMillis = 200
        val organization = Organization(id = 7L, name = "team")
        `when`(organizations.findNameById(7L)).thenReturn("team")
        fun <T> elsewhere(task: () -> T): T = CompletableFuture.supplyAsync { TransactionSynchronizationManager.initSynchronization(); try { task() } finally { complete() } }.get(5, TimeUnit.SECONDS)
        // 오래 걸리는 포크가 조직이 새로 쓸 이름을 함께 잠그고 있다. `team`을 혼자 잠근 뒤 `crew`에서 실패한다(자물쇠의 차례는 주인의 해시로 정해진다)
        TransactionSynchronizationManager.initSynchronization()
        locks.holdUntilCompletion("crew", "long", null)
        elsewhere { assertRefused(busy = true) { locks.holdOrganization(organization, "crew") } }
        elsewhere { assertRefused(busy = true) { locks.holdUntilCompletion("crew", "long", null) } }
        // 거절된 요청이 자물쇠를 남기지 않아 다른 작업은 바로 된다
        elsewhere { locks.holdUntilCompletion("team", "other", null) }
        elsewhere { locks.holdUntilCompletion("crew", "other", null) }
        complete()
        elsewhere { locks.holdOrganization(organization, "crew") }
    }

    @Test
    fun `읽어 둔 조직의 이름이 바뀌고 다른 사람이 옛 이름을 차지했으면 거절한다`() {
        val organization = Organization(id = 7L, name = "team")
        `when`(organizations.findNameById(7L)).thenReturn("crew") // `team`은 이제 다른 사용자의 로그인 ID이다
        val project = Project(id = 1L, owner = "alice", name = "app", vcs = "GIT")
        `when`(projects.findPlaces(listOf(1L))).thenReturn(listOf(ProjectPlace(1L, "alice", "app", "GIT")))
        TransactionSynchronizationManager.initSynchronization()
        assertRefused(busy = false) { locks.holdUntilCompletion("team", "app", organization) }
        complete()
        TransactionSynchronizationManager.initSynchronization()
        assertRefused(busy = false) { locks.holdMoving(project, "team" to "app", organization) }
        complete()
        // 조직을 찾지 못했는데 그 이름의 조직이 새로 생겼다. 사용자가 아니므로 거절한다
        owners -= "team"
        TransactionSynchronizationManager.initSynchronization()
        assertRefused(busy = false) { locks.holdUntilCompletion("team", "app", null) }
    }

    @Test
    fun `기다리다 중단되면 중단 표시를 남기고 거절한다`() {
        TransactionSynchronizationManager.initSynchronization()
        locks.holdUntilCompletion("team", "long", null)
        val result = CompletableFuture<Pair<Throwable?, Boolean>>()
        val waiting = Thread.ofPlatform().start {
            TransactionSynchronizationManager.initSynchronization()
            val failure = runCatching { locks.holdUntilCompletion("team", "long", null) }.exceptionOrNull()
            result.complete(failure to Thread.currentThread().isInterrupted); Thread.interrupted(); complete()
        }
        Thread.sleep(200); waiting.interrupt()
        val (failure, interrupted) = result.get(5, TimeUnit.SECONDS)
        assertEquals(true, (failure as? ProjectChangedException)?.busy); assertEquals(true, interrupted)
    }

    @Test
    fun `트랜잭션 밖에서는 쓰지 못한다`() {
        assertFailsWith<IllegalStateException> { locks.holdUntilCompletion("a", "b", null) }
    }
}
