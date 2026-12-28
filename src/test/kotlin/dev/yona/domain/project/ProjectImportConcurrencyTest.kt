package dev.yona.domain.project

import com.zaxxer.hikari.HikariDataSource
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** 응답하지 않는 서버에서 가져오는 동안의 동작을 검증한다(A-699). 연결만 받고 아무것도 보내지 않는 서버를 쓴다. */
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-import-concurrency", "yona.import-allow-local-sources=true"])
class ProjectImportConcurrencyTest : AbstractIntegrationTest() {

    @org.junit.jupiter.api.AfterEach
    fun removeData() { java.io.File("build/tmp/it-import-concurrency").deleteRecursively() }

    @Autowired private lateinit var service: ProjectImportService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var dataSource: DataSource

    @Test
    fun `복제하는 동안 데이터베이스 연결을 쓰지 않고 같은 이름의 두 번째 가져오기는 거절한다`() {
        val name = "imc${System.nanoTime()}"
        val user = users.save(User(loginId = name, name = name, email = "$name@example.com", state = UserState.ACTIVE))
        val accepted = LinkedBlockingQueue<Socket>()
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            Thread.ofVirtual().start { runCatching { while (true) accepted += server.accept() } }
            val form = ProjectImportForm(name, "slow", null, "PRIVATE", "http://127.0.0.1:${server.localPort}/x.git", null, null, setOf("code"))
            val before = active()
            val first = CompletableFuture.supplyAsync { service.import(form, user) }
            val connection = assertNotNull(accepted.poll(20, TimeUnit.SECONDS), "복제를 시작해야 한다")
            assertEquals(before, active(), "복제하는 동안 데이터베이스 연결을 붙들지 않는다")
            val second = assertIs<ImportResult.Rejected>(CompletableFuture.supplyAsync { service.import(form, user) }.get(20, TimeUnit.SECONDS))
            assertEquals(listOf("project.name.duplicate"), second.errors.fields()["name"])
            server.close(); connection.close(); accepted.forEach { it.close() }
            // 연결이 끊기면 클라이언트가 스스로 다시 연결한다. 서버가 닫히는 순간 맺어진 연결은 위에서 닫히지 않으므로 끝날 때까지 닫는다. 그러지 않으면 아주 가끔 제한 시간까지 기다린다
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (!first.isDone && System.nanoTime() < until) accepted.poll(50, TimeUnit.MILLISECONDS)?.close()
            assertIs<ImportResult.Rejected>(first.get(1, TimeUnit.SECONDS))
        }
        users.delete(user)
    }

    private fun active() = dataSource.unwrap(HikariDataSource::class.java).hikariPoolMXBean.activeConnections
}
