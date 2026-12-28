package dev.yona.domain.user

import dev.yona.domain.audit.AuditEvent
import dev.yona.domain.audit.AuditRecorder
import dev.yona.domain.enumeration.UserState
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.CommittedRows
import jakarta.persistence.EntityManagerFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.MessageSource
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 대표 이메일을 바꾸는 요청이 겹칠 때(저장 단추나 메일의 링크를 두 번 누를 때)를 실제로 커밋하며 검증한다(D-165). */
@TestPropertySource(properties = ["yona.smtp.mock=true"])
@AutoConfigureMockMvc
class EmailChangeTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var account: AccountService
    @Autowired private lateinit var messages: MessageSource
    @MockitoSpyBean private lateinit var audit: AuditRecorder
    @Autowired private lateinit var users: UserRepository
    @MockitoSpyBean private lateinit var emails: EmailRepository
    @Autowired private lateinit var transactions: PlatformTransactionManager
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var entityManagerFactory: EntityManagerFactory

    private val stamp = System.nanoTime()
    private lateinit var rows: CommittedRows
    private lateinit var user: User

    @BeforeEach
    fun setUp() {
        rows = CommittedRows(dataSource, entityManagerFactory)
        user = newUser("ec$stamp")
    }

    private fun newUser(loginId: String): User {
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = loginId, name = "변경", email = "$loginId@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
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

    private fun session(who: User) = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", who.loginId!!).param("password", "1234")) }

    @Test
    fun `두 사용자가 같은 주소를 겹쳐 적으면 늦은 쪽은 오류 화면이 아니라 중복 안내를 받는다`() {
        val other = newUser("both$stamp"); val session = session(user); val pool = Executors.newSingleThreadExecutor()
        /** 다른 사용자가 [address]를 넣고 아직 커밋하지 않은 사이에 [path]로 같은 주소를 적은 결과이다. 상대의 행이 보이지 않아 쓰이지 않는 주소로 본 뒤에 상대가 커밋한다. */
        fun late(path: String, address: String): MvcResult {
            val inserted = CountDownLatch(1); val looked = CountDownLatch(1)
            Mockito.doAnswer { call -> call.callRealMethod().also { looked.countDown() } }.`when`(emails).deleteUnverified(address)
            val first = pool.submit { TransactionTemplate(transactions).executeWithoutResult {
                emails.saveAndFlush(Email(user = other, email = address, valid = false)); inserted.countDown()
                check(looked.await(10, TimeUnit.SECONDS)) { "요청이 주소를 확인하지 않았다" }
            } }
            assertTrue(inserted.await(10, TimeUnit.SECONDS), "상대가 주소를 넣지 못했다")
            return mockMvc.perform(post(path).session(session).param("name", "이름").param("email", address)).andReturn().also {
                first.get(10, TimeUnit.SECONDS)
                assertEquals(listOf(other.id), emails.findByEmailIgnoreCaseAndValid(address, false).map { row -> row.user?.id }, "먼저 넣은 쪽만 남는다")
            }
        }
        val duplicate = messages.getMessage("user.email.duplicate", null, Locale.ENGLISH)
        try {
            val added = late("/user/email", "add-$stamp@example.com")
            assertEquals(303, added.response.status); assertEquals(duplicate, added.flashMap["warning"])
            val saved = late("/user/edit", "edit-$stamp@example.com")
            assertEquals(400, saved.response.status); assertTrue(org.jsoup.Jsoup.parse(saved.response.contentAsString).toString().contains(duplicate), "중복이라고 안내한다")
            assertEquals("변경", users.findById(user.id!!).get().name)
        } finally { pool.shutdownNow() }
    }

    @Test
    fun `저장하다 이메일과 관계없는 제약에 걸리면 이메일 중복으로 안내하지 않는다`() {
        val session = session(user)
        Mockito.doThrow(DataIntegrityViolationException("감사 기록의 번호가 겹쳤다")).`when`(audit).record(anyEvent())
        val own = emails.save(Email(user = user, email = "own-$stamp@example.com", valid = true))
        for ((path, address) in listOf("/user/edit" to user.email!!, "/user/edit" to own.email!!, "/user/email" to "other-$stamp@example.com")) {
            assertEquals(500, mockMvc.perform(post(path).session(session).param("name", "새 이름").param("email", address)).andReturn().response.status, path)
        }
        assertEquals("변경", users.findById(user.id!!).get().name); assertEquals(listOf(own.email), emails.findByUserIdOrderById(user.id!!).map { it.email })
    }

    private fun anyEvent(): AuditEvent { Mockito.any(AuditEvent::class.java); return AuditEvent("any") }

    @Test
    fun `서로 다른 사용자가 동시에 확인하거나 대표 이메일을 바꿔도 교착되지 않는다`() = repeat(5) { n ->
        val people = listOf(user, newUser("pair$n-$stamp")); val barrier = CyclicBarrier(2); val pool = Executors.newFixedThreadPool(2)
        val rows = people.mapIndexed { i, u -> emails.save(Email(user = u, email = "pair$n-$i-$stamp@example.com", valid = false)).also { account.requestValidationEmail(it) } }
        fun both(task: (Int) -> Boolean) = (0..1).map { i -> pool.submit<Boolean> {
            TransactionTemplate(transactions).execute {
                // 자기 행을 쥔 채 만난다. 그 뒤 남의 행까지 훑으며 잠그면 서로 기다린다
                users.lockById(people[i].id!!); emails.lockById(rows[i].id!!); barrier.await(10, TimeUnit.SECONDS); task(i)
            }!!
        } }.map { it.get(30, TimeUnit.SECONDS) }
        try {
            assertEquals(listOf(true, true), both { i -> emails.findById(rows[i].id!!).get().let { account.confirmEmail(it, it.token!!) } })
            assertEquals(listOf(true, true), both { i -> account.setAsMainEmail(users.findById(people[i].id!!).get(), emails.findById(rows[i].id!!).get()) == null })
        } finally { pool.shutdownNow() }
    }

    @Test
    fun `이미 확인했거나 지워진 주소에는 확인 메일을 보내지 않았다고 답한다`() {
        val row = emails.save(Email(user = user, email = "done-$stamp@example.com", valid = false))
        assertEquals(true, account.requestValidationEmail(row))
        val verified = emails.save(emails.findById(row.id!!).get().also { it.valid = true })
        assertEquals(false, account.requestValidationEmail(verified)); emails.deleteById(row.id!!); assertEquals(false, account.requestValidationEmail(verified))
    }
}
