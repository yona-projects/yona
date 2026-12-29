package dev.yona.domain.apitoken

import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TestDatabase
import dev.yona.support.withOtherCubridUser
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.assertEquals

/** 새로 만든 DB에는 옛 범위 열이 없다. 이관은 열이 없으면 아무것도 하지 않고 오류도 내지 않는다. */
class ScopeColumnMigratorNoColumnTest : AbstractIntegrationTest() {

    @Autowired private lateinit var migrator: ScopeColumnMigrator
    @Value("\${spring.datasource.url}") private lateinit var url: String
    @Value("\${spring.datasource.username}") private lateinit var username: String
    @Value("\${spring.datasource.password}") private lateinit var password: String

    @Test
    fun `옛 범위 열이 없으면 이관할 것도 오류도 없다`() {
        assertEquals(0L, migrator.pending())
        assertEquals(0, migrator.migrate())
    }

    /** MariaDB에서는 스키마가 곧 데이터베이스라, 접속 계정이 볼 수 있는 다른 데이터베이스의 열까지 찾을 수 있다. 데이터베이스를 만들려고 root로 접속한다(비밀번호는 사용자와 같다). */
    @Test
    fun `같은 서버의 다른 데이터베이스에만 옛 열이 있으면 이관할 것도 오류도 없다`() {
        assumeTrue(TestDatabase.current == TestDatabase.MARIADB, "다른 데이터베이스의 열이 함께 보이는 DB여야 한다")
        val other = "it_" + UUID.randomUUID().toString().replace("-", "").take(16)
        DriverManager.getConnection(url, "root", password).use { connection ->
            connection.createStatement().use { st ->
                st.execute("create database `$other`")
                try {
                    st.execute("grant all privileges on `$other`.* to '$username'@'%'")
                    listOf("api_token", "device_authorization").forEach { st.execute("create table `$other`.$it (id bigint primary key, scopes varchar(1000))") }
                    assertEquals(0L, migrator.pending())
                    assertEquals(0, migrator.migrate())
                } finally {
                    st.execute("drop database `$other`")
                }
            }
        }
    }

    @Test
    fun `읽을 수 있는 다른 사용자의 테이블에만 옛 열이 있으면 이관할 것도 오류도 없다`() {
        assumeTrue(TestDatabase.current == TestDatabase.CUBRID, "다른 사용자의 열이 함께 보이는 DB여야 한다")
        val columns = "id bigint primary key, scopes varchar(1000)"
        withOtherCubridUser(url, mapOf("api_token" to columns, "device_authorization" to columns)) {
            assertEquals(0L, migrator.pending())
            assertEquals(0, migrator.migrate())
        }
    }
}
