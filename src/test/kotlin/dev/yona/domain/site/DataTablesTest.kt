package dev.yona.domain.site

import dev.yona.schema.SchemaMetadata.schemaOrNull
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 내보내기와 가져오기의 테이블 명세(`DataTables`)가 v1.6과 같은 모양이고 실제 스키마의 테이블과 컬럼을 가리키는지 검증한다. */
class DataTablesTest : AbstractIntegrationTest() {

    @Autowired private lateinit var dataSource: DataSource

    @Test
    fun `테이블은 84개이고(v1_6의 47개와 추가한 테이블 37개) 이름 순서로 정렬되어 있다`() {
        assertEquals(84, DataTables.all.size)
        assertEquals(DataTables.all.map { it.name }.sorted(), DataTables.all.map { it.name })
        assertEquals("API_TOKEN", DataTables.all.first().name)
        assertEquals("WEBHOOK_THREAD", DataTables.all.last().name)
    }

    @Test
    fun `스키마의 모든 테이블이 교환 표에 있거나 일부러 뺀 목록에 있다 (R-56-2, 새 테이블을 만들고 표에 빠뜨리는 일을 막는다)`() {
        // 일부러 뺀 테이블이다. 계정 연결과 일회성 값은 이전하지 않는다(A-375). 연속 실패 횟수와 잠금(attempt_record)은 15분 안에 사라지는 값이라 이전하지 않는다
        val excluded = setOf("linked_account", "user_credential", "user_verification", "device_authorization", "device_authorization_scope", "attempt_record")
        // 이전하지 않는 테이블이 사용자를 가리키면 가져온 뒤 비워야 한다. 번호의 주인이 바뀌어 남은 행이 다른 사람에게 붙는다
        assertEquals(excluded - "attempt_record", DataTables.CLEARED_WITH_USERS.toSet(), "이전하지 않는 테이블은 가져온 뒤 비우는 목록(DataTables.CLEARED_WITH_USERS)에도 있어야 한다")
        val known = DataTables.all.map { it.sqlName }.toSet()
        val schema = mutableSetOf<String>()
        dataSource.connection.use { c ->
            c.metaData.getTables(c.catalog, with(dev.yona.schema.SchemaMetadata) { c.schemaOrNull() } /* Cubrid 드라이버는 getSchema를 지원하지 않아 접속 사용자 이름을 쓴다 */, null, arrayOf("TABLE")).use { rs -> while (rs.next()) schema += rs.getString("TABLE_NAME").lowercase() }
        }
        val missing = schema.filter { it !in known && it !in excluded && !it.startsWith("flyway") && !it.startsWith("databasechange") }
        assertEquals(emptyList(), missing.sorted(), "교환 표에 없는 테이블이 있다. 표에 더하거나 이 시험의 목록에 이유와 함께 더한다")
    }

    @Test
    fun `조인 테이블과 한 행짜리 설정 테이블과 사이트 설정과 OAuth 인가만 시퀀스가 없다`() {
        assertEquals(
            setOf(
                "API_TOKEN_SCOPE", "AUDIT_STREAM_CURSOR", "POSTING_ISSUE_LABEL", "COMMENT_THREAD_N4USER", "ISSUE_COMMENT_VOTER", "ISSUE_ISSUE_LABEL", "ISSUE_VOTER", "LDAP_SETTINGS", "NOTIFICATION_EVENT_N4USER",
                "OAUTH_AUTHORIZATION", "OIDC_SSO_SETTINGS", "ORGANIZATION_OAUTH_POLICY", "SAML2_SSO_SETTINGS", "PROJECT_LABEL", "PULL_REQUEST_ASSIGNEE", "PULL_REQUEST_ISSUE_LABEL", "PULL_REQUEST_REVIEWERS", "PULL_REQUEST_REVIEW_REQUEST", "SITE_SETTING", "USER_ENROLLED_ORGANIZATION", "USER_ENROLLED_PROJECT"
            ),
            DataTables.all.filter { !it.hasSequence }.map { it.name }.toSet()
        )
    }

    @Test
    fun `특수한 컬럼 이름과 종류가 v1_6과 같다`() {
        val attachment = DataTables.find("attachment")!!
        // v1.6는 `content_type` 키로 썼다. v2는 `container_type`으로 쓰고 옛 키도 읽는다(R-56-8)
        assertEquals("container_type", attachment.columns.first { it.name == "container_type" }.key)
        assertEquals("content_type", attachment.columns.first { it.name == "container_type" }.legacyKey)
        assertEquals(DataType.DATE, attachment.columns.first { it.name == "created_date" }.type)
        assertEquals(DataType.STRING_LONG, attachment.columns.first { it.name == "container_id" }.type)
        // v1.6의 11개에 빠졌던 `is_guest`, `english_name`, `token`이 더해져 14개이다(R-56-1)
        assertEquals(14, DataTables.find("N4USER")!!.columns.size)
        // v1.6의 19개에 추가 개발 항목 X-28의 `rebase_blocked`와 병합 검사 기록 두 개(A-714)가 더해져 22개이다
        assertEquals(22, DataTables.find("PULL_REQUEST")!!.columns.size)
        assertEquals(65, DataTables.all.sumOf { table -> table.columns.count { it.nullableLong } })
    }

    @Test
    fun `모든 테이블과 컬럼이 실제 스키마에 있다`() {
        // 테이블마다 드라이버의 메타데이터를 다시 훑지 않고 한 번에 읽는다(Cubrid는 이 반복이 느리고 서버가 조회를 중단시키기도 했다, A-607)
        val actual = dev.yona.schema.SchemaMetadata.actualColumns(dataSource)
        for (table in DataTables.all) {
            val columns = actual[table.sqlName.lowercase()]?.keys.orEmpty()
            assertTrue(columns.isNotEmpty(), "테이블이 없다: ${table.name}")
            for (column in table.columns) assertTrue(column.name.lowercase() in columns, "컬럼이 없다: ${table.name}.${column.name}")
        }
    }

    @Test
    fun `내보내는 테이블의 실제 컬럼이 빠짐없이 들어 있다`() {
        val actual = dev.yona.schema.SchemaMetadata.actualColumns(dataSource)
        val missing = DataTables.all.flatMap { table -> (actual[table.sqlName.lowercase()]?.keys.orEmpty() - table.columns.map { it.name.lowercase() }.toSet()).map { "${table.name}.$it" } }
        // 아직 제출하지 않은 리뷰는 행을 내보내지 않으므로 표시도 없다(X-26)
        assertEquals(listOf("COMMENT_THREAD.pending_date", "REVIEW_COMMENT.pending_date"), missing)
    }
}
