package dev.yona.domain.apitoken

import dev.yona.domain.deviceauth.DeviceAuthorization
import dev.yona.domain.deviceauth.DeviceAuthorizationRepository
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.CommittedRows
import dev.yona.support.TestDatabase
import jakarta.persistence.EntityManagerFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.util.Date
import javax.sql.DataSource
import kotlin.test.assertEquals

/**
 * 이전 빌드가 쉼표로 이은 문자열로 저장한 범위(`api_token.scopes`, `device_authorization.scopes`)를 범위 행으로 옮기는 이관을 검증한다.
 * 새 엔티티에는 그 열이 없으므로 시험이 열을 직접 만들었다가 지운다. DDL은 트랜잭션에 묶이지 않으므로 이 시험은 트랜잭션 없이 돌고, 커밋한 행은 시험 뒤에 지운다.
 */
class ScopeColumnMigratorTest : AbstractIntegrationTest() {

    @Autowired private lateinit var migrator: ScopeColumnMigrator
    @Autowired private lateinit var tokens: ApiTokenRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var devices: DeviceAuthorizationRepository
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var entityManagerFactory: EntityManagerFactory

    private lateinit var committed: CommittedRows
    private val tables = listOf("api_token", "device_authorization")

    @BeforeEach
    fun addOldColumn() {
        committed = CommittedRows(dataSource, entityManagerFactory)
        // MSSQL은 열을 더할 때 `column` 낱말을 쓰지 않는다
        val add = if (TestDatabase.current == TestDatabase.MSSQL) "add" else "add column"
        tables.forEach { jdbc.execute("alter table $it $add scopes varchar(1000)") }
    }

    @AfterEach
    fun dropOldColumn() {
        committed.deleteNew()
        tables.forEach { jdbc.execute("alter table $it drop column scopes") }
    }

    private fun token(raw: String?, legacy: Boolean): Long {
        val owner = users.save(User(loginId = "sc${System.nanoTime()}", name = "sc", email = "sc${System.nanoTime()}@example.com", state = UserState.ACTIVE))
        val t = tokens.save(ApiToken(user = owner, name = "t", tokenHash = TokenHasher.sha256Hex("sc${System.nanoTime()}"), isLegacy = legacy, createdDate = Date()))
        jdbc.update("update api_token set scopes = ? where id = ?", raw, t.id)
        return t.id!!
    }

    /** 옛 열에 [raw]가 적힌 기기 인증 요청이다. */
    private fun device(raw: String): Long {
        val stamp = System.nanoTime().toString()
        val id = devices.save(DeviceAuthorization(deviceCodeHash = TokenHasher.sha256Hex(stamp), userCode = stamp.takeLast(12), clientName = "cli", createdDate = Date())).id!!
        jdbc.update("update device_authorization set scopes = ? where id = ?", raw, id)
        return id
    }

    private fun rows(id: Long): List<String> = jdbc.query("select scope from api_token_scope where api_token_id = ?", { rs, _ -> rs.getString(1) }, id).sorted()

    @Test
    fun `쉼표 문자열의 범위를 행으로 옮기고 옛 열은 비운다`() {
        val id = token("repo,user", legacy = false)
        assertEquals(1L, migrator.pending())
        assertEquals(1, migrator.migrate())
        assertEquals(listOf("repo", "user"), rows(id))
        assertEquals(null, jdbc.query("select scopes from api_token where id = ?", { rs, _ -> rs.getString(1) }, id).single())
        assertEquals(0L, migrator.pending())
    }

    @Test
    fun `기기 인증 요청의 범위는 적힌 순서대로 옮기고 옛 열은 비운다`() {
        val id = device("user,repo,read:org")
        assertEquals(1L, migrator.pending())
        assertEquals(1, migrator.migrate())
        val position = TestDatabase.q("position")
        val saved = jdbc.query("select $position, scope from device_authorization_scope where device_authorization_id = ? order by $position", { rs, _ -> rs.getInt(1) to rs.getString(2) }, id)
        assertEquals(listOf(0 to "user", 1 to "repo", 2 to "read:org"), saved)
        assertEquals(listOf("user", "repo", "read:org"), devices.findById(id).get().scopes.toList(), "엔티티로 읽어도 같은 순서이다")
        assertEquals(null, jdbc.query("select scopes from device_authorization where id = ?", { rs, _ -> rs.getString(1) }, id).single())
        assertEquals(0L, migrator.pending())
    }

    @Test
    fun `모든 범위가 적힌 옛 토큰은 범위 행 없이 범위 제한 없음으로 옮긴다`() {
        val id = token(ApiScopes.format(ApiScopes.selectable(siteManager = true)), legacy = true)
        migrator.migrate()
        assertEquals(emptyList(), rows(id))
    }

    @Test
    fun `이미 범위 행이 있으면 다시 만들지 않고 몇 번을 돌려도 같다`() {
        val id = token("repo", legacy = false)
        jdbc.update("insert into api_token_scope (api_token_id, scope) values (?, 'user')", id)
        migrator.migrate(); migrator.migrate()
        assertEquals(listOf("user"), rows(id), "행이 이미 있는 토큰은 그대로 둔다")
    }
}
