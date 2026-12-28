package dev.yona.bootstrap

import dev.yona.support.TestDatabase
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import dev.yona.security.LocalAuthenticator
import dev.yona.security.LoginResult
import dev.yona.support.AbstractIntegrationTest
import org.springframework.jdbc.core.JdbcTemplate
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * v1.6의 `conf/initial-data.yml`(users, roles, siteAdmins)과 같은 초기 데이터가 적재되는지 확인한다.
 *
 * `User.SITE_MANAGER_ID = 1`과 `Role` id 1~7은 v1.6 코드가 하드코딩해서 쓰는 계약이다.
 */
class InitialDataLoaderTest : AbstractIntegrationTest() {

    @Autowired
    private lateinit var jdbc: JdbcTemplate

    @Autowired
    private lateinit var loader: InitialDataLoader

    @Autowired
    private lateinit var authenticator: LocalAuthenticator

    @Test
    fun `역할 7개가 v1_6과 같은 id와 이름으로 적재된다`() {
        val roles = jdbc.queryForList("select id, name, active from ${TestDatabase.q("role")} order by id")
            .map { Triple((it["ID"] as Number).toLong(), it["NAME"], it["ACTIVE"].let { v -> if (v is Number) v.toInt() != 0 else v }) }
        assertEquals(
            listOf(
                Triple(1L, "manager", true), Triple(2L, "member", true), Triple(3L, "sitemanager", true),
                Triple(4L, "anonymous", true), Triple(5L, "guest", true), Triple(6L, "org_admin", true),
                Triple(7L, "org_member", true)
            ),
            roles
        )
    }

    @Test
    fun `관리자 계정이 id 1로 적재되고 사이트 관리자로 등록된다`() {
        val admin = jdbc.queryForMap("select * from n4user where id = 1")
        assertEquals("Site Admin", admin["NAME"])
        assertEquals("admin", admin["LOGIN_ID"])
        // 같은 JVM의 다른 시험이 admin으로 로그인하면 옛 해시가 argon2id로 올라가므로(비밀번호 해시 업그레이드) 둘 다 받는다
        val legacy = admin["PASSWORD"] == "5v4TVjzLo1bqullT1CU4/bENUNOUfX97WpdunGLvJvw=" && admin["PASSWORD_SALT"] == "[B@1032a4"
        val upgraded = (admin["PASSWORD"] as String).startsWith("\$argon2id\$")
        assertTrue(legacy || upgraded, "v1.6 해시이거나 로그인으로 올라간 argon2id여야 한다: ${admin["PASSWORD"]}")
        assertEquals("ACTIVE", admin["STATE"])
        assertEquals("project.yona@gmail.com", admin["EMAIL"])
        assertEquals(1, jdbc.queryForObject("select count(*) from site_admin where admin_id = 1", Int::class.java))
    }

    @Test
    fun `초기 관리자는 v1_6의 기본 패스워드 admin00으로 로그인할 수 있다`() {
        val result = authenticator.authenticate("admin", "admin00")
        assertIs<LoginResult.Success>(result)
        assertEquals(1L, result.user.id)
    }

    @Test
    fun `이미 사용자가 있으면 다시 적재하지 않는다`() {
        // 데이터베이스를 함께 쓰는 다른 시험이 남긴 사용자가 있을 수 있으므로 전후의 수를 비교한다
        fun users() = jdbc.queryForObject("select count(*) from n4user", Int::class.java)!!
        val before = users()
        assertTrue(before >= 1, "시작할 때 관리자 계정이 적재되어 있다")
        loader.load()
        assertEquals(before, users())
        assertEquals(7, jdbc.queryForObject("select count(*) from ${TestDatabase.q("role")}", Int::class.java))
    }
}
