package dev.yona.domain.project

import org.junit.jupiter.api.Test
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
    private val locks = ProjectNameLocks(projects, organizations)

    private fun complete() {
        val registered = TransactionSynchronizationManager.getSynchronizations()
        TransactionSynchronizationManager.clearSynchronization()
        registered.forEach { it.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK) }
    }

    @Test
    fun `같은 이름은 앞의 트랜잭션이 되돌리기까지 마친 뒤에 잠긴다`() {
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        TransactionSynchronizationManager.initSynchronization()
        locks.holdUntilCompletion("alice", "app")
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun getOrder() = 0
            override fun afterCompletion(status: Int) { Thread.sleep(100); order += "되돌림" }
        })
        val second = CompletableFuture.runAsync {
            TransactionSynchronizationManager.initSynchronization()
            locks.holdUntilCompletion("Alice", "APP"); order += "두 번째"; complete()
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
            CompletableFuture.runAsync { TransactionSynchronizationManager.initSynchronization(); locks.holdUntilCompletion(owner, name); complete() }
        }
        others.forEach { assertFailsWith<TimeoutException> { it.get(200, TimeUnit.MILLISECONDS) } }
        complete(); others.forEach { it.get(5, TimeUnit.SECONDS) }

        // 대소문자만 바뀌어도 저장소의 자리가 다르다
        for (stale in listOf(Project(id = 1L, owner = "alice", name = "app", vcs = "Subversion"), Project(id = 1L, owner = "alice", name = "App", vcs = "GIT"), Project(id = 2L, owner = "alice", name = "app", vcs = "GIT"))) {
            TransactionSynchronizationManager.initSynchronization()
            assertFailsWith<ProjectChangedException> { locks.holdMoving(stale) }
            complete()
        }
    }

    @Test
    fun `조직 이름을 바꾸면 그 주인의 다른 작업을 모두 막고, 같은 주인의 다른 작업끼리는 막지 않는다`() {
        val organization = Organization(id = 7L, name = "team")
        `when`(organizations.findNameById(7L)).thenReturn("team")
        fun start(owner: String, name: String) = CompletableFuture.runAsync { TransactionSynchronizationManager.initSynchronization(); locks.holdUntilCompletion(owner, name); complete() }
        TransactionSynchronizationManager.initSynchronization()
        locks.holdUntilCompletion("team", "first")
        start("team", "second").get(5, TimeUnit.SECONDS)
        complete()

        TransactionSynchronizationManager.initSynchronization()
        assertEquals(emptyList(), locks.holdOrganization(organization, "crew"))
        val waiting = listOf(start("team", "second"), start("crew", "third"))
        waiting.forEach { assertFailsWith<TimeoutException> { it.get(200, TimeUnit.MILLISECONDS) } }
        complete(); waiting.forEach { it.get(5, TimeUnit.SECONDS) }

        `when`(organizations.findNameById(7L)).thenReturn("crew")
        TransactionSynchronizationManager.initSynchronization()
        assertFailsWith<ProjectChangedException> { locks.holdUntilCompletion("team", "second", organization) }
        complete()
    }

    @Test
    fun `트랜잭션 밖에서는 쓰지 못한다`() {
        assertFailsWith<IllegalStateException> { locks.holdUntilCompletion("a", "b") }
    }
}
