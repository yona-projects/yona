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
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 대표 이메일을 바꾸는 요청이 겹칠 때(저장 단추나 메일의 링크를 두 번 누를 때)를 실제로 커밋하며 검증한다(D-165). */
@TestPropertySource(properties = ["yona.smtp.mock=true"])
class EmailChangeTest : AbstractIntegrationTest() {

    @Autowired private lateinit var account: AccountService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var emails: EmailRepository
    @Autowired private lateinit var transactions: PlatformTransactionManager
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

    /** 컨트롤러처럼 바깥 트랜잭션에서 먼저 읽은 엔티티로 부른다. 읽은 값은 잠금을 기다리는 사이에 낡는다. */
    private fun <T> twiceInTransaction(prepare: () -> Email?, task: (User, Email?) -> T): List<T> {
        val barrier = CyclicBarrier(2); val pool = Executors.newFixedThreadPool(2)
        try {
            return (1..2).map { pool.submit<T> { TransactionTemplate(transactions).execute { val u = users.findById(user.id!!).get(); val e = prepare(); barrier.await(10, TimeUnit.SECONDS); task(u, e) }!! } }.map { it.get(30, TimeUnit.SECONDS) }
        } finally { pool.shutdownNow() }
    }

    @Test
    fun `인증한 주소를 겹쳐 저장해도 자기 주소를 중복으로 거부하지 않는다`() = repeat(5) { n ->
        val address = "own$n-$stamp@example.com"; emails.save(Email(user = user, email = address, valid = true))
        assertEquals(listOf(null, null), twiceInTransaction({ null }) { u, _ -> listOf(account.updateProfile(u, "변경", address, null).denied) }.map { it.single() })
        assertEquals(address, users.findById(user.id!!).get().email)
    }

    @Test
    fun `이메일 추가, 대표 설정, 삭제를 겹쳐 눌러도 오류가 나지 않는다`() = repeat(5) { n ->
        val address = "add$n-$stamp@example.com"
        assertEquals(setOf(null, "user.email.duplicate"), twiceInTransaction({ null }) { u, _ -> listOf(account.addEmail(u, address)) }.map { it.single() }.toSet())
        val row = emails.findByUserIdOrderById(user.id!!).single { it.email == address }.also { it.valid = true; emails.save(it) }
        twiceInTransaction({ emails.findById(row.id!!).get() }) { u, e -> account.setAsMainEmail(u, e!!); true }
        assertEquals(address, users.findById(user.id!!).get().email)
        val old = emails.findByUserIdOrderById(user.id!!).last()
        twiceInTransaction({ emails.findById(old.id!!).get() }) { _, e -> account.deleteEmail(e!!); true }
        assertEquals(0, emails.findByUserIdOrderById(user.id!!).count { it.id == old.id })
    }

    @Test
    fun `확인 메일의 재전송이 겹친 링크 확인을 되돌리지 않는다`() = repeat(5) { n ->
        val address = "race$n-$stamp@example.com"; account.addEmail(users.findById(user.id!!).get(), address)
        val row = emails.findByUserIdOrderById(user.id!!).single { it.email == address }; account.requestValidationEmail(row)
        val token = emails.findById(row.id!!).get().token!!
        val order = java.util.concurrent.atomic.AtomicInteger()
        val confirmed = twiceInTransaction({ emails.findById(row.id!!).get() }) { _, e -> if (order.getAndIncrement() == 0) account.confirmEmail(e!!, token) else { account.requestValidationEmail(e!!); false } }
        assertEquals(confirmed.any { it }, emails.findById(row.id!!).get().valid)
    }

    @Test
    fun `v1_6이 만든 확인 토큰은 대표 이메일로 올리는 링크로 잘못 읽지 않는다`() {
        val row = emails.save(Email(user = user, email = "legacy-$stamp@example.com", valid = false, token = "7".repeat(50)))
        account.requestValidationEmail(row)
        val token = emails.findById(row.id!!).get().token!!
        assertTrue(account.confirmEmail(emails.findById(row.id!!).get(), token))
        assertEquals(user.email, users.findById(user.id!!).get().email); assertEquals(true, emails.findById(row.id!!).get().valid)
    }
}
