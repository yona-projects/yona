package dev.yona.bootstrap

import dev.yona.config.YonaProperties
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.UserPasswordService
import dev.yona.support.AbstractIntegrationTest
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 기본 비밀 키로 한 번 기동한 뒤 비밀 키를 설정으로 준 사이트에 공개된 초기 비밀번호(`admin00`)가 남지 않는지 검증한다. 초기 데이터는 처음 기동할 때만 넣으므로
 * 그 뒤의 기동에서도 관리자의 비밀번호가 배포본의 값인지 확인해야 한다.
 */
@Transactional
class DefaultAdminPasswordTest : AbstractIntegrationTest() {

    @Autowired private lateinit var entityManager: EntityManager
    @Autowired private lateinit var properties: YonaProperties
    @Autowired private lateinit var passwords: UserPasswordService
    @Autowired private lateinit var users: UserRepository

    private fun admin(): User = users.findByLoginId("admin")!!

    /** 처음 기동할 때 저장하는 v1.6의 고정 해시로 되돌린다. */
    private fun distributed() = admin().also { it.passwordSalt = "[B@1032a4"; it.password = "5v4TVjzLo1bqullT1CU4/bENUNOUfX97WpdunGLvJvw="; users.saveAndFlush(it) }

    private fun boot(secret: String, initial: String = "") = InitialDataLoader(entityManager, properties.copy(secret = secret, initialAdminPassword = initial), passwords).load()

    @Test
    fun `비밀 키를 나중에 설정으로 준 사이트도 다음 기동에서 공개된 초기 비밀번호를 바꾼다`() {
        distributed()
        boot("operator-secret")
        assertFalse(passwords.matches(admin(), "admin00"), "공개된 비밀번호로 로그인할 수 없어야 한다")
    }

    @Test
    fun `지정한 초기 비밀번호가 있으면 그 값으로 바꾼다`() {
        distributed()
        boot("operator-secret", initial = "Operator-Chosen-1")
        assertTrue(passwords.matches(admin(), "Operator-Chosen-1"))
    }

    @Test
    fun `공개된 비밀번호로 로그인해 해시만 argon2id로 바뀐 계정도 바꾼다`() {
        val admin = distributed()
        passwords.set(admin, "admin00"); users.saveAndFlush(admin)
        boot("operator-secret")
        assertFalse(passwords.matches(admin(), "admin00"))
    }

    @Test
    fun `비밀 키가 아직 기본값이면 설정 화면이 정하므로 그대로 둔다`() {
        val before = distributed().password
        boot("")
        assertEquals(before, admin().password)
    }

    @Test
    fun `관리자가 바꾼 비밀번호는 건드리지 않는다`() {
        val admin = distributed()
        passwords.set(admin, "changed-by-admin-1"); users.saveAndFlush(admin)
        val before = admin.password
        boot("operator-secret")
        assertEquals(before, admin().password)
    }
}
