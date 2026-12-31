package dev.yona.schema

import dev.yona.schema.SchemaMetadata.schemaOrNull
import dev.yona.schema.SchemaMetadata.tableNames
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TestDatabase
import dev.yona.support.withOtherCubridUser
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import javax.sql.DataSource
import kotlin.test.assertEquals

/**
 * 추가 개발 항목이 더한 테이블의 구조를 검증한다(`SchemaMetadata.INTENDED_ADDITIONS`). `-Dyona.it.db=h2|postgres|mariadb|mssql|cubrid`로 DB를 바꿔 반복한다.
 * X-14(D-34): `pull_request_assignee`(풀 리퀘스트, 사용자)와 `pull_request_issue_label`(풀 리퀘스트, 이슈 라벨)은 두 컬럼 모두 NULL이 아니고
 * 각각 대상 테이블의 `id`를 가리키며, 두 컬럼이 기본 키라서 한 쌍은 한 번만 들어간다.
 */
class AddedTablesSchemaTest : AbstractIntegrationTest() {

    @Autowired
    private lateinit var dataSource: DataSource

    @Value("\${spring.datasource.url}")
    private lateinit var url: String

    @Test
    fun `담당자 연결 테이블의 컬럼과 외래 키와 유일 인덱스`() = check("pull_request_assignee", "user_id", "n4user")

    @Test
    fun `리뷰 요청 연결 테이블의 컬럼과 외래 키와 유일 인덱스 (X-27, D-37)`() = check("pull_request_review_request", "user_id", "n4user")

    @Test
    fun `팀 리뷰 요청 연결 테이블의 컬럼과 외래 키와 유일 인덱스 (X-44 T6)`() = check("pull_request_review_team_request", "team_id", "team")

    @Test
    fun `라벨 연결 테이블의 컬럼과 외래 키와 유일 인덱스`() = check("pull_request_issue_label", "issue_label_id", "issue_label")

    /** 테이블의 기본 키 컬럼이다. DB마다 테이블 이름의 대소문자가 달라 찾아서 쓴다. */
    private fun primaryKey(table: String): Set<String> = dataSource.connection.use { c ->
        val actual = c.tableNames().first { it.equals(table, ignoreCase = true) }
        val columns = mutableSetOf<String>()
        c.metaData.getPrimaryKeys(c.catalog, c.schemaOrNull(), actual).use { rs -> while (rs.next()) columns += rs.getString("COLUMN_NAME").lowercase() }
        columns
    }

    private fun check(table: String, second: String, secondTable: String) {
        val columns = SchemaMetadata.actualColumns(dataSource)[table] ?: error("$table 테이블이 없다")
        assertEquals(setOf("pull_request_id", second), columns.keys)
        columns.values.forEach { assertEquals(false, it.nullable) }
        val foreignKeys = SchemaMetadata.actualForeignKeys(dataSource)[table].orEmpty().values.map { it.referencedTable }.toSet()
        assertEquals(setOf("pull_request", secondTable), foreignKeys)
        assertEquals(setOf("pull_request_id", second), primaryKey(table), "두 컬럼이 기본 키이므로 한 쌍은 한 번만 들어간다")
    }

    @Test
    fun `리뷰 테이블의 컬럼과 외래 키와 기본 키 (X-12, D-35)`() {
        val columns = SchemaMetadata.actualColumns(dataSource)["pull_request_review"] ?: error("pull_request_review 테이블이 없다")
        assertEquals(
            setOf("id", "pull_request_id", "author_id", "author_login_id", "verdict", "contents", "created_date", "dismissed_date", "dismissed_by_login_id", "dismissed_reason"),
            columns.keys
        )
        assertEquals(false, columns.getValue("id").nullable)
        assertEquals(setOf("pull_request"), SchemaMetadata.actualForeignKeys(dataSource)["pull_request_review"].orEmpty().values.map { it.referencedTable }.toSet())
        assertEquals(setOf("id"), primaryKey("pull_request_review"))
        assertEquals(setOf("id"), SchemaMetadata.actualAutoIncrement(dataSource)["pull_request_review"])
    }

    /** Cubrid는 불리언을 `smallint`로 저장한다(`YonaCubridDialect`). */
    private fun assertBoolean(type: ColumnType) {
        if (TestDatabase.current == TestDatabase.CUBRID) assertEquals(ColumnType.SmallInt, type) else assertEquals(ColumnType.Boolean, type)
    }

    @Test
    fun `프로젝트의 리뷰 해제 설정 컬럼은 기본 켬이다 (X-12, D-35 5번)`() {
        val column = SchemaMetadata.actualColumns(dataSource).getValue("project").getValue("is_dismissing_stale_approvals")
        assertBoolean(column.type)
        assertEquals(true, SchemaMetadata.actualDefaults(dataSource).getValue("project")["is_dismissing_stale_approvals"]?.lowercase()?.let { it == "true" || it == "1" || it == "b'1'" })
    }

    @Test
    fun `프로젝트의 병합 방식 컬럼은 기존 행을 병합 커밋만 허용으로 채운다 (X-28, D-41)`() {
        val columns = SchemaMetadata.actualColumns(dataSource).getValue("project")
        assertBoolean(columns.getValue("allow_merge_commit").type)
        assertBoolean(columns.getValue("allow_squash_merge").type)
        assertBoolean(columns.getValue("allow_rebase_merge").type)
        val defaults = SchemaMetadata.actualDefaults(dataSource).getValue("project")
        fun truthy(v: String?) = v?.lowercase()?.let { it == "true" || it == "1" || it == "b'1'" }
        assertEquals(true, truthy(defaults["allow_merge_commit"]))
        assertEquals(false, truthy(defaults["allow_squash_merge"]))
        assertEquals(false, truthy(defaults["allow_rebase_merge"]))
        assertEquals(true, defaults["default_merge_method"]?.contains("merge"), defaults["default_merge_method"])
    }

    @Test
    fun `토큰 테이블의 컬럼과 외래 키와 유일 해시 (X-5, D-36)`() {
        val columns = SchemaMetadata.actualColumns(dataSource)["api_token"] ?: error("api_token 테이블이 없다")
        assertEquals(setOf("id", "user_id", "name", "token_hash", "token_prefix", "is_legacy", "created_date", "expires_date", "last_used_date"), columns.keys)
        assertEquals(setOf("n4user"), SchemaMetadata.actualForeignKeys(dataSource)["api_token"].orEmpty().values.map { it.referencedTable }.toSet())
        assertEquals(setOf("id"), primaryKey("api_token"))
        assertEquals(setOf("id"), SchemaMetadata.actualAutoIncrement(dataSource)["api_token"])
        val unique = SchemaMetadata.actualIndexes(dataSource)["api_token"].orEmpty().values.filter { it.unique }.map { it.columns }
        assertEquals(true, listOf("token_hash") in unique.map { it.toList() }, unique.toString())
    }

    @Test
    fun `기기 인증 테이블의 컬럼과 외래 키와 유일 코드 (X-37i, D-52)`() {
        val columns = SchemaMetadata.actualColumns(dataSource)["device_authorization"] ?: error("device_authorization 테이블이 없다")
        assertEquals(
            setOf("id", "device_code_hash", "user_code", "client_name", "request_ip", "status", "user_id", "created_date", "expires_date", "interval_seconds", "last_polled_date"), columns.keys
        )
        assertEquals(setOf("n4user"), SchemaMetadata.actualForeignKeys(dataSource)["device_authorization"].orEmpty().values.map { it.referencedTable }.toSet())
        assertEquals(setOf("id"), primaryKey("device_authorization"))
        assertEquals(setOf("id"), SchemaMetadata.actualAutoIncrement(dataSource)["device_authorization"])
        val unique = SchemaMetadata.actualIndexes(dataSource)["device_authorization"].orEmpty().values.filter { it.unique }.map { it.columns.toList() }
        assertEquals(true, listOf("device_code_hash") in unique && listOf("user_code") in unique, unique.toString())
    }

    @Test
    fun `GPG 키 테이블의 컬럼과 외래 키와 유일 지문 (X-4, D-65)`() {
        val columns = SchemaMetadata.actualColumns(dataSource)["gpg_key"] ?: error("gpg_key 테이블이 없다")
        assertEquals(setOf("id", "user_id", "parent_id", "name", "fingerprint", "key_id", "public_key", "emails", "can_sign", "created_date", "expires_date"), columns.keys)
        assertEquals(setOf("n4user", "gpg_key"), SchemaMetadata.actualForeignKeys(dataSource)["gpg_key"].orEmpty().values.map { it.referencedTable }.toSet())
        assertEquals(setOf("id"), primaryKey("gpg_key"))
        assertEquals(setOf("id"), SchemaMetadata.actualAutoIncrement(dataSource)["gpg_key"])
        val unique = SchemaMetadata.actualIndexes(dataSource)["gpg_key"].orEmpty().values.filter { it.unique }.map { it.columns.toList() }
        assertEquals(true, listOf("fingerprint") in unique, unique.toString())
    }

    /** 번호가 기본 키인 연결 테이블의 열, 외래 키, 유일 인덱스, 뒤쪽 열의 인덱스를 확인한다. */
    private fun checkTeamTable(table: String, columns: Set<String>, parents: Set<String>, unique: List<String>, indexed: List<String>?) {
        assertEquals(columns, SchemaMetadata.actualColumns(dataSource)[table]?.keys, table)
        assertEquals(parents, SchemaMetadata.actualForeignKeys(dataSource)[table].orEmpty().values.map { it.referencedTable }.toSet(), table)
        assertEquals(setOf("id"), primaryKey(table)); assertEquals(setOf("id"), SchemaMetadata.actualAutoIncrement(dataSource)[table])
        val indexes = SchemaMetadata.actualIndexes(dataSource)[table].orEmpty().values
        assertEquals(true, indexes.any { it.unique && it.columns.toList() == unique }, "$table $indexes")
        if (indexed != null) assertEquals(true, indexes.any { it.columns.toList() == indexed }, "$table $indexes")
    }

    @Test
    fun `팀 테이블의 열과 외래 키와 유일 인덱스 (X-44, D-84)`() {
        checkTeamTable("team", setOf("id", "organization_id", "name", "description", "all_projects_permission", "notifications_enabled", "created_date"), setOf("organization"), listOf("organization_id", "name"), null)
        val columns = SchemaMetadata.actualColumns(dataSource).getValue("team")
        assertEquals(listOf<ColumnType>(ColumnType.Varchar(255), ColumnType.Varchar(255), ColumnType.Varchar(10)), listOf("name", "description", "all_projects_permission").map { columns.getValue(it).type })
    }

    @Test
    fun `팀 구성원과 팀 프로젝트 테이블의 열과 외래 키와 유일 인덱스 (X-44, D-84)`() {
        checkTeamTable("team_user", setOf("id", "team_id", "user_id", "role", "created_date"), setOf("team", "n4user"), listOf("team_id", "user_id"), listOf("user_id"))
        checkTeamTable("team_project", setOf("id", "team_id", "project_id", "permission", "created_date"), setOf("team", "project"), listOf("team_id", "project_id"), listOf("project_id"))
    }

    @Test
    fun `조직의 팀 만들기 설정은 비어 있을 수 있는 불리언이다 (X-44, D-84)`() {
        val column = SchemaMetadata.actualColumns(dataSource).getValue("organization")["members_can_create_teams"] ?: error("members_can_create_teams 열이 없다")
        assertBoolean(column.type); assertEquals(true, column.nullable)
    }

    @Test
    fun `Cubrid에서 다른 사용자의 테이블을 현재 스키마의 것으로 읽지 않는다`() {
        assumeTrue(TestDatabase.current == TestDatabase.CUBRID, "다른 사용자의 테이블이 메타데이터에 함께 보이는 DB여야 한다")
        withOtherCubridUser(url, mapOf("issue" to "id bigint primary key", "neighbor_only" to "id bigint primary key")) {
            val names = dataSource.connection.use { it.tableNames() }.map { it.lowercase() }
            assertEquals(1, names.count { it == "issue" })
            assertEquals(false, "neighbor_only" in names)
        }
    }
}
