package dev.yona.domain.user

import dev.yona.domain.enumeration.UserState
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.CommittedRows
import jakarta.persistence.EntityManagerFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals

/** 대표 이메일을 바꾸는 요청이 겹칠 때(저장 단추나 메일의 링크를 두 번 누를 때)를 실제로 커밋하며 검증한다(D-165). */
@TestPropertySource(properties = ["yona.smtp.mock=true"])
class EmailChangeTest : AbstractIntegrationTest() {

    @Autowired private lateinit var account: AccountService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var emails: EmailRepository
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var entityManagerFactory: EntityManagerFactory

    private val stamp = System.nanoTime()
    private lateinit var rows: CommittedRows
    private lateinit var user: User

    @BeforeEach
    fun setUp() {
        rows = CommittedRows(dataSource, entityManagerFactory)
        user = users.save(User(loginId = "ec$stamp", name = "변경", email = "ec$stamp@example.com", state = UserState.ACTIVE))
    }

    @AfterEach
    fun tearDown() = rows.deleteNew()

    private fun <T> twice(task: () -> T): List<T> {
        val barrier = CyclicBarrier(2); val pool = Executors.newFixedThreadPool(2)
        try { return (1..2).map { pool.submit<T> { barrier.await(10, TimeUnit.SECONDS); task() } }.map { it.get(30, TimeUnit.SECONDS) } } finally { pool.shutdownNow() }
    }

    @Test
    fun `같은 새 이메일을 겹쳐 저장해도 오류가 나지 않고 확인을 기다리는 행은 하나이다`() = repeat(5) { n ->
        val results = twice { account.updateProfile(users.findById(user.id!!).get(), "변경", "new$n-$stamp@example.com", null) }
        assertEquals(listOf(null, null), results.map { it.denied })
        assertEquals(1, emails.findByUserIdOrderById(user.id!!).count { it.email == "new$n-$stamp@example.com" })
    }

    @Test
    fun `확인 링크를 겹쳐 열면 한 번만 확인되고 나머지는 이미 쓴 링크로 답한다`() = repeat(5) { n ->
        val address = "link$n-$stamp@example.com"
        account.updateProfile(users.findById(user.id!!).get(), "변경", address, null)
        val row = emails.findByUserIdOrderById(user.id!!).single { it.email == address }
        assertEquals(listOf(false, true), twice { account.confirmEmail(emails.findById(row.id!!).orElse(row), row.token!!) }.sorted())
        assertEquals(address, users.findById(user.id!!).get().email)
    }
}
