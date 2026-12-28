package dev.yona.web.welcome

import dev.yona.domain.user.UserRepository
import dev.yona.security.SiteSecret
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionSystemException
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse

/**
 * 최초 기동 설정에서 관리자 계정을 저장하지 못하면 비밀 키도 정해지지 않아야 한다. 비밀 키만 정해지면 다음 기동부터 설정 화면이 뜨지 않고 관리자는 공개된 초기
 * 비밀번호로 남는다. 커밋의 성패를 보아야 하므로 바깥 트랜잭션 없이 돌린다.
 */
class SiteSecretCommitTest : AbstractIntegrationTest() {

    companion object {
        private val tempDir: String = File("build/tmp/yona-secret-commit-test").apply { deleteRecursively(); mkdirs() }.absolutePath

        @JvmStatic
        @DynamicPropertySource
        fun dataDirectory(registry: DynamicPropertyRegistry) { registry.add("yona.data-dir") { tempDir } }
    }

    @Autowired private lateinit var secret: SiteSecret
    @Autowired private lateinit var users: UserRepository
    @MockitoSpyBean private lateinit var transactions: PlatformTransactionManager

    private fun file() = File(tempDir, "config/secret.properties")

    @BeforeEach
    fun invalid() { file().delete(); secret.reset(invalid = true) }

    @AfterEach
    fun reset() { Mockito.reset(transactions); file().delete(); secret.reset(invalid = false) }

    /** 커밋할 때 데이터베이스 연결이 끊긴 것처럼 되돌리고 예외를 던진다. */
    private fun failCommit() {
        Mockito.doAnswer { transactions.rollback(it.getArgument(0)); throw TransactionSystemException("연결이 끊겼다") }.`when`(transactions).commit(Mockito.any())
    }

    @Test
    fun `계정을 저장하지 못하면 비밀 키 파일을 쓰지 않고 다시 설정할 수 있다`() {
        val before = users.findByLoginId("admin")!!.password
        assertFails { secret.configure("가".repeat(300), "admin-long@example.com", "Secret-pass-1") }
        assertFalse(file().exists(), "비밀 키가 정해지면 다음 기동에 설정 화면이 뜨지 않는다")
        assertFalse(secret.restartRequired)
        assertEquals(before, users.findByLoginId("admin")!!.password)
    }

    @Test
    fun `커밋이 실패하면 쓴 비밀 키 파일을 지운다`() {
        failCommit()
        assertFails { secret.configure("관리자", "admin-commit@example.com", "Secret-pass-1") }
        assertFalse(file().exists()); assertFalse(secret.restartRequired)
    }

    @Test
    fun `커밋이 실패하면 전에 있던 설정 파일의 내용을 되돌린다`() {
        file().parentFile.mkdirs(); file().writeText("yona.secret=\n")
        failCommit()
        assertFails { secret.configure("관리자", "admin-commit@example.com", "Secret-pass-1") }
        assertEquals("yona.secret=\n", file().readText()); assertFalse(secret.restartRequired)
    }
}
