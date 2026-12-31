package dev.yona.schema

import dev.yona.support.TestDatabase
import org.springframework.core.io.ClassPathResource
import java.sql.Connection
import java.sql.Types
import javax.sql.DataSource

/** 한 컬럼의 구조이다. 비교에 쓰는 값만 담는다. */
data class ColumnInfo(val nullable: Boolean, val type: ColumnType)

/** 한 인덱스의 구조이다. 컬럼 순서가 의미를 가진다. */
data class IndexInfo(val unique: Boolean, val columns: List<String>, val descending: Set<String> = emptySet())

/** 한 외래 키의 구조이다. 삭제 규칙은 `CASCADE`, `SET NULL`, `RESTRICT` 중 하나이다. */
data class ForeignKeyInfo(val referencedTable: String, val deleteRule: String)

/**
 * DB마다 이름이 다른 컬럼 타입을 비교 가능한 종류로 줄인 값이다.
 *
 * v1.6은 MariaDB 타입(`bigint(20)`, `tinyint(1)`, `longtext`, `datetime`)을 쓰고, 같은 JPA 매핑이 DB마다
 * 다른 타입(`bool`, `text`, `timestamp(6)`)으로 만들어지므로 의미가 같은 타입을 한 종류로 본다.
 * `VARCHAR`만 길이를 정확히 비교한다.
 */
sealed interface ColumnType {
    data object BigInt : ColumnType
    data object Integer : ColumnType
    data object SmallInt : ColumnType
    data object Boolean : ColumnType
    data object Text : ColumnType
    data object Timestamp : ColumnType
    data object Date : ColumnType
    data class Varchar(val length: Int) : ColumnType
    data class Other(val jdbcType: Int, val name: String) : ColumnType
}

/**
 * 테이블 구조 전체를 `테이블 이름 -> 구조` 형태로 읽는 도구이다. 이름은 모두 소문자로 맞춘다.
 *
 * 기준(v1.6) 쪽은 `src/test/resources/schema/` 아래의 TSV 파일에서, 실제 쪽은 JDBC 메타데이터에서 읽는다.
 */
object SchemaMetadata {

    /**
     * v1.6 최종 스키마에 없지만 추가 개발 항목(D-28)에서 일부러 더한 테이블이다. 더할 때는 `decisions.md`에 근거를 적고 여기에 올린다.
     * - X-27 풀 리퀘스트 리뷰 요청(D-37): `pull_request_review_request`
     * - X-14 풀 리퀘스트의 담당자와 라벨(D-34): `pull_request_assignee`, `pull_request_issue_label`
     * - X-12 풀 리퀘스트 리뷰 판정(D-35): `pull_request_review`
     * - X-5 개인용 API 토큰(D-36): `api_token`
     * - X-37i 기기 인증(D-52, A-281): `device_authorization`
     * - X-4 GPG 서명 검증(D-65): `gpg_key`
     * - X-3 SSH 공개키와 배포 키(D-66): `ssh_key`, `deploy_key`
     * - X-39 조직의 OAuth 앱 정책(D-78): `organization_oauth_policy`, `organization_oauth_approval`
     * - X-2 2단계 인증(D-69): `two_factor_credential`, `two_factor_backup_code`, `known_device`
     * - X-2 화면에서 바꾸는 사이트 설정(D-69): `site_setting`
     * - X-1 OAuth2 인증 서버(D-71): `oauth_client`, `oauth_authorization`, `oauth_consent`
     * - 토큰 범위를 범위마다 한 행으로 저장(D-126): `api_token_scope`, `device_authorization_scope`
     * - X-8 Git LFS의 파일 잠금(D-79): `lfs_lock`
     * - X-16 엔터프라이즈 SSO(D-80): `oidc_sso_settings`, `saml2_sso_settings`
     * - 관리자 화면의 LDAP 설정(D-82): `ldap_settings`
     * - X-34 브랜치 보호 규칙 묶음(D-46): `ruleset`
     * - X-9 감사 로그(D-62)와 외부 전송 위치(D-63): `audit_log`, `audit_chain_head`, `audit_stream_cursor`
     * - 로그인과 기기 코드의 실패 횟수와 잠금(A-464): `attempt_record`
     * - X-44 조직 팀(D-84): `team`, `team_user`, `team_project`, `pull_request_review_team_request`
     */
    val INTENDED_ADDITIONS: Set<String> = setOf("pull_request_assignee", "pull_request_issue_label", "pull_request_review", "organization_oauth_policy", "organization_oauth_approval", "lfs_lock", "oidc_sso_settings", "saml2_sso_settings", "ldap_settings", "api_token", "pull_request_review_request", "ruleset", "device_authorization", "audit_log", "audit_chain_head", "audit_stream_cursor", "gpg_key", "ssh_key", "deploy_key", "two_factor_credential", "two_factor_backup_code", "known_device", "site_setting", "oauth_client", "oauth_authorization", "oauth_consent", "api_token_scope", "device_authorization_scope", "attempt_record", "team", "team_user", "team_project", "pull_request_review_team_request")

    /**
     * v1.6 최종 스키마의 기존 테이블에 추가 개발 항목이 일부러 더한 컬럼이다(테이블 이름 -> 컬럼 이름들). 더할 때는 `decisions.md`에 근거를 적고 여기에 올린다.
     * - X-12 풀 리퀘스트 리뷰 판정(D-35 5번): `project.is_dismissing_stale_approvals`
     * - X-28 병합 방식(D-41): `project.allow_merge_commit`, `allow_squash_merge`, `allow_rebase_merge`, `default_merge_method`, `pull_request.rebase_blocked`(리베이스할 수 없는 이유, D-41 7번)
     * - 병합 검사가 끝까지 본 커밋과 받는 브랜치(A-714): `pull_request.checked_commit_id`, `checked_to_branch`
     * - X-26 임시 저장 리뷰(D-38): `comment_thread.pending_date`, `review_comment.pending_date`, `review_comment.edited_date`(리뷰 댓글 고치기, D-38 7번)
     * - X-17 프로젝트 위키 켜기와 끄기(D-61): `project_menu_setting.wiki`
     * - X-44 조직 팀(D-84): `organization.members_can_create_teams`
     */
    val INTENDED_ADDED_COLUMNS: Map<String, Set<String>> = mapOf("pull_request" to setOf("rebase_blocked", "checked_commit_id", "checked_to_branch"), "project" to setOf("is_dismissing_stale_approvals", "allow_merge_commit", "allow_squash_merge", "allow_rebase_merge", "default_merge_method"), "comment_thread" to setOf("pending_date"), "review_comment" to setOf("pending_date", "edited_date"), "project_menu_setting" to setOf("wiki"), "organization" to setOf("members_can_create_teams"))

    /** v1.6 컬럼 타입 문자열(MariaDB `column_type`)을 [ColumnType]으로 바꾼다. */
    private fun parseV16Type(columnType: String): ColumnType = when {
        columnType.startsWith("bigint") -> ColumnType.BigInt
        columnType.startsWith("int") -> ColumnType.Integer
        columnType == "tinyint(1)" -> ColumnType.Boolean
        columnType.startsWith("tinyint") -> ColumnType.SmallInt
        columnType.startsWith("varchar") -> ColumnType.Varchar(columnType.substringAfter('(').substringBefore(')').toInt())
        columnType == "longtext" -> ColumnType.Text
        columnType == "datetime" -> ColumnType.Timestamp
        columnType == "date" -> ColumnType.Date
        else -> error("알 수 없는 v1.6 타입: $columnType")
    }

    /** 실제 DB 컬럼의 JDBC 타입을 [ColumnType]으로 바꾼다. */
    private fun parseActualType(jdbcType: Int, typeName: String, size: Int): ColumnType = when (jdbcType) {
        Types.BIGINT -> ColumnType.BigInt
        Types.INTEGER -> ColumnType.Integer
        Types.SMALLINT, Types.TINYINT -> ColumnType.SmallInt
        Types.BIT, Types.BOOLEAN -> ColumnType.Boolean
        Types.LONGVARCHAR, Types.CLOB, Types.LONGNVARCHAR -> ColumnType.Text
        Types.VARCHAR, Types.NVARCHAR -> if (size >= LONG_TEXT_THRESHOLD) ColumnType.Text else ColumnType.Varchar(size)
        Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> ColumnType.Timestamp
        Types.DATE -> ColumnType.Date
        else -> ColumnType.Other(jdbcType, typeName)
    }

    /**
     * 두 타입이 같은 종류인지 판단한다. MariaDB의 `tinyint(1)`은 불린과 1바이트 정수를 구별하지 않으므로
     * [ColumnType.Boolean]과 [ColumnType.SmallInt]는 같은 종류로 본다.
     */
    fun sameType(expected: ColumnType, actual: ColumnType): Boolean = expected == actual ||
        (setOf(expected, actual) == setOf(ColumnType.Boolean, ColumnType.SmallInt))

    /** H2가 외래 키마다 자동으로 만드는 인덱스 이름이다(예: `fk4h5lxq7yijsep9ukboaih46ws_index_1`, 조인 테이블은 `fkokf9...`). */
    private val H2_FOREIGN_KEY_INDEX = Regex("fk[0-9a-z]{20,30}(_index_[0-9a-f]+)?")

    /** H2는 유니크 제약의 인덱스 이름 뒤에 `_INDEX_번호`를 붙인다. */
    private val H2_UNIQUE_INDEX_SUFFIX = Regex("_index_[0-9a-f]+$")

    /** 이 크기 이상의 `VARCHAR`는 `longtext`에 해당하는 큰 문자열로 본다. */
    private const val LONG_TEXT_THRESHOLD = 65_535

    private fun resource(name: String) =
        ClassPathResource("schema/$name").inputStream.bufferedReader().readLines().map { it.split('\t') }

    /** v1.6의 컬럼 구조를 읽는다. 컬럼 순서는 비교하지 않는다. */
    fun v16Columns(): Map<String, Map<String, ColumnInfo>> =
        resource("v16-columns.tsv").groupBy({ it[0].lowercase() }, {
            it[1].lowercase() to ColumnInfo(it[4] == "YES", parseV16Type(it[3]))
        }).mapValues { it.value.toMap() }

    /**
     * 이름을 바꿔 만드는 인덱스이다(`테이블 -> (v1.6 이름 -> v2 이름)`).
     *
     * MariaDB는 인덱스 이름이 테이블 안에서만 유일하면 되지만 PostgreSQL과 H2는 스키마 전체에서 유일해야 한다.
     * v1.6의 22.sql은 `ix_issue_parent_id`와 `ix_posting_parent_id`를 댓글 테이블에도 같은 이름으로 만들었으므로
     * 댓글 테이블의 인덱스에만 `comment`를 넣어 구별한다. 컬럼 구성은 v1.6과 같다.
     */
    private val RENAMED_INDEXES = mapOf(
        "issue_comment" to mapOf("ix_issue_parent_id" to "ix_issue_comment_parent_id"),
        "posting_comment" to mapOf("ix_posting_parent_id" to "ix_posting_comment_parent_id")
    )

    /**
     * v1.6에서 내림차순으로 만든 인덱스이다(`테이블 -> 인덱스 이름 -> 내림차순 컬럼`). 1~32번 evolutions 전체에서 `DESC`가 있는 인덱스는 이 하나뿐이다
     * (`conf/evolutions/default/3.sql:3`). 인덱스 목록 TSV는 MariaDB의 `information_schema`에서 뽑은 것이라 방향을 믿을 수 없어 따로 둔다.
     */
    private val V16_DESCENDING = mapOf("notification_event" to mapOf("ix_notification_event_created" to setOf("created")))

    /** v1.6의 PK를 제외한 인덱스를 `테이블 -> (인덱스 이름 -> 구조)`로 읽는다. */
    fun v16Indexes(): Map<String, Map<String, IndexInfo>> =
        resource("v16-indexes.tsv").filter { it[1] != "PRIMARY" }
            .groupBy { it[0].lowercase() to it[1].lowercase() }
            .map { (key, rows) -> (key.first to (RENAMED_INDEXES[key.first]?.get(key.second) ?: key.second)) to IndexInfo(rows.first()[2] == "0", rows.sortedBy { it[3].toInt() }.map { it[4].lowercase() }, V16_DESCENDING[key.first]?.get(key.second).orEmpty()) }
            .groupBy({ it.first.first }, { it.first.second to it.second })
            .mapValues { it.value.toMap() }

    /** v1.6의 외래 키를 `테이블 -> (컬럼 -> 구조)`로 읽는다. */
    fun v16ForeignKeys(): Map<String, Map<String, ForeignKeyInfo>> =
        resource("v16-foreign-keys.tsv").groupBy({ it[0].lowercase() }, {
            it[2].lowercase() to ForeignKeyInfo(it[3].lowercase(), it[5])
        }).mapValues { it.value.toMap() }

    /**
     * 현재 스키마이다. Cubrid 드라이버는 `getSchema()`를 지원하지 않아 예외를 던진다. Cubrid는 사용자가 곧 스키마이므로 접속 사용자 이름을 쓴다.
     */
    internal fun Connection.schemaOrNull(): String? = try { schema } catch (_: java.sql.SQLException) { metaData.userName?.lowercase() }

    /** MSSQL의 `master` 데이터베이스에 있는 시스템 테이블이다. 시험 대상이 아니다. */
    private val SYSTEM_TABLES = Regex("msreplication_options|spt_.*")

    /** 현재 스키마에 있는 테이블의 이름이다. Cubrid 드라이버는 스키마 인자를 쓰지 않아 읽을 수 있는 다른 사용자의 테이블까지 돌려주므로 소유자를 확인해 거른다. */
    internal fun Connection.tableNames(): List<String> {
        val names = mutableListOf<String>()
        val schema = schemaOrNull()
        metaData.getTables(catalog, schema, "%", arrayOf("TABLE")).use { rs ->
            while (rs.next()) if (TestDatabase.current != TestDatabase.CUBRID || rs.getString("TABLE_SCHEM").equals(schema, ignoreCase = true)) names += rs.getString("TABLE_NAME")
        }
        return names
    }

    private fun <T> Connection.tables(read: (String) -> T): Map<String, T> =
        tableNames().filterNot { SYSTEM_TABLES.matches(it.lowercase()) }.associate { it.lowercase() to read(it) }

    /**
     * 연결을 열어 스키마를 읽는다. 전체 시험을 Cubrid로 돌리면 조회 도중 드라이버가 "Has been interrupted"를 던지고 그 연결이 계속 쓸 수 없게 되는 일이
     * 간헐적으로 있다(원인은 확인하지 못했다, A-607). 단독 실행에서는 나오지 않는다. 그 오류에 한해 새 연결로 세 번까지 다시 읽는다.
     */
    private fun <T> DataSource.readSchema(block: (Connection) -> T): T {
        var last: Exception? = null
        repeat(3) { attempt ->
            try {
                return connection.use(block)
            } catch (e: Exception) {
                val interrupted = generateSequence<Throwable>(e) { it.cause }.any { it.message?.contains("Has been interrupted") == true }
                if (!interrupted) throw e
                last = e
                Thread.sleep(500L * (attempt + 1))
            }
        }
        throw last!!
    }

    // --- Cubrid: 드라이버의 카탈로그 조회(테이블마다 모든 사용자를 훑는다) 대신 시스템 뷰와 SHOW CREATE TABLE로 읽는다(A-607) ---

    private fun <T> Connection.queryRows(sql: String, read: (java.sql.ResultSet) -> T): List<T> =
        prepareStatement(sql).use { ps ->
            ps.setString(1, metaData.userName)
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(read(rs)) } }
        }

    /** Cubrid의 자료형 이름을 [ColumnType]으로 바꾼다. 이름 없는 `STRING`의 길이는 10억이라 큰 문자열로 본다. */
    private fun cubridType(dataType: String, precision: Int): ColumnType = when (dataType.uppercase()) {
        "BIGINT" -> ColumnType.BigInt
        "INTEGER" -> ColumnType.Integer
        "SHORT" -> ColumnType.SmallInt
        "CLOB" -> ColumnType.Text
        "STRING", "VARCHAR" -> if (precision >= LONG_TEXT_THRESHOLD) ColumnType.Text else ColumnType.Varchar(precision)
        "DATETIME", "TIMESTAMP" -> ColumnType.Timestamp
        "DATE" -> ColumnType.Date
        else -> ColumnType.Other(Types.OTHER, dataType)
    }

    private fun cubridColumns(c: Connection): Map<String, Map<String, ColumnInfo>> =
        c.queryRows("select class_name, attr_name, data_type, prec, is_nullable from db_attribute where owner_name = upper(?) and attr_type = 'INSTANCE'") {
            Triple(it.getString(1).lowercase(), it.getString(2).lowercase(), ColumnInfo(it.getString(5) != "NO", cubridType(it.getString(3), it.getInt(4))))
        }.groupBy({ it.first }, { it.second to it.third }).mapValues { it.value.toMap() }

    private fun cubridIndexes(c: Connection): Map<String, Map<String, IndexInfo>> {
        val unique = c.queryRows("select class_name, index_name, is_unique from db_index where owner_name = upper(?) and is_foreign_key = 'NO'") {
            Triple(it.getString(1).lowercase(), it.getString(2).lowercase(), it.getString(3) == "YES")
        }
        val keys = c.queryRows("select class_name, index_name, key_attr_name, key_order, asc_desc from db_index_key where owner_name = upper(?)") {
            listOf(it.getString(1).lowercase(), it.getString(2).lowercase(), it.getString(3).lowercase(), it.getInt(4).toString(), it.getString(5))
        }.groupBy { it[0] to it[1] }
        val primaryKeys = c.queryRows("select class_name, index_name from db_index where owner_name = upper(?) and is_primary_key = 'YES'") { it.getString(1).lowercase() to it.getString(2).lowercase() }.toSet()
        val result = HashMap<String, MutableMap<String, IndexInfo>>()
        c.queryRows("select class_name from db_class where owner_name = upper(?) and class_type = 'CLASS'") { it.getString(1).lowercase() }.forEach { result[it] = HashMap() }
        for ((table, name, isUnique) in unique) {
            val parts = keys[table to name]?.sortedBy { it[3].toInt() } ?: continue
            val columns = parts.map { it[2] }
            if ((table to name) in primaryKeys) continue
            result.getOrPut(table) { HashMap() }[name] = IndexInfo(isUnique, columns, parts.filter { it[4] == "DESC" }.map { it[2] }.toSet())
        }
        return result
    }

    private val CUBRID_FOREIGN_KEY = Regex("""FOREIGN KEY\s+\(([^)]*)\)\s+REFERENCES\s+\[(?:\w+\.)?(\w+)]\s+\(([^)]*)\)\s+ON DELETE (CASCADE|SET NULL|RESTRICT|NO ACTION)""")

    private fun cubridForeignKeys(c: Connection): Map<String, Map<String, ForeignKeyInfo>> {
        val tables = c.queryRows("select class_name from db_class where owner_name = upper(?) and class_type = 'CLASS'") { it.getString(1) }
        return tables.associate { table ->
            val ddl = c.createStatement().use { st -> st.executeQuery("show create table [${c.metaData.userName.lowercase()}].[$table]").use { rs -> rs.next(); rs.getString(2) } }
            table.lowercase() to buildMap {
                CUBRID_FOREIGN_KEY.findAll(ddl).forEach { m ->
                    val rule = when (m.groupValues[4]) { "CASCADE" -> "CASCADE"; "SET NULL" -> "SET NULL"; else -> "RESTRICT" }
                    m.groupValues[1].split(',').map { it.trim().trim('[', ']').lowercase() }.forEach { put(it, ForeignKeyInfo(m.groupValues[2].lowercase(), rule)) }
                }
            }
        }
    }

    /** 실제 DB의 컬럼 구조를 읽는다. */
    fun actualColumns(dataSource: DataSource): Map<String, Map<String, ColumnInfo>> =
        dataSource.readSchema { c ->
            if (c.isCubrid()) return@readSchema cubridColumns(c)
            c.tables { table ->
                buildMap {
                    c.metaData.getColumns(c.catalog, c.schemaOrNull(), table, "%").use { rs ->
                        while (rs.next()) {
                            put(
                                rs.getString("COLUMN_NAME").lowercase(),
                                ColumnInfo(
                                    rs.getInt("NULLABLE") != java.sql.DatabaseMetaData.columnNoNulls,
                                    parseActualType(rs.getInt("DATA_TYPE"), rs.getString("TYPE_NAME"), rs.getInt("COLUMN_SIZE"))
                                )
                            )
                        }
                    }
                }
            }
        }

    /** 실제 DB의 PK를 제외한 인덱스를 읽는다. */
    fun actualIndexes(dataSource: DataSource): Map<String, Map<String, IndexInfo>> =
        dataSource.readSchema { c ->
            if (c.isCubrid()) return@readSchema cubridIndexes(c)
            c.tables { table ->
                val primaryKey = buildList {
                    c.metaData.getPrimaryKeys(c.catalog, c.schemaOrNull(), table).use { rs ->
                        while (rs.next()) add(rs.getString("COLUMN_NAME").lowercase())
                    }
                }
                val byName = linkedMapOf<String, MutableList<Pair<Triple<Int, String, Boolean>, Boolean>>>()
                c.metaData.getIndexInfo(c.catalog, c.schemaOrNull(), table, false, false).use { rs ->
                    while (rs.next()) {
                        val column = rs.getString("COLUMN_NAME") ?: continue
                        byName.getOrPut(rs.getString("INDEX_NAME").lowercase()) { mutableListOf() }
                            .add(Triple(rs.getInt("ORDINAL_POSITION"), column.lowercase(), !rs.getBoolean("NON_UNIQUE")) to (rs.getString("ASC_OR_DESC") == "D"))
                    }
                }
                byName.filterKeys { !H2_FOREIGN_KEY_INDEX.matches(it) }
                    .mapKeys { (name, _) -> name.replace(H2_UNIQUE_INDEX_SUFFIX, "") }
                    .mapValues { (_, parts) ->
                        IndexInfo(
                            parts.first().first.third, parts.sortedBy { it.first.first }.map { it.first.second },
                            parts.filter { it.second }.map { it.first.second }.toSet()
                        )
                    }.filterValues { !(it.unique && it.columns == primaryKey) }
            }
        }

    /** 실제 DB의 외래 키를 읽는다. */
    fun actualForeignKeys(dataSource: DataSource): Map<String, Map<String, ForeignKeyInfo>> =
        dataSource.readSchema { c ->
            if (c.isCubrid()) return@readSchema cubridForeignKeys(c)
            c.tables { table ->
                buildMap {
                    c.metaData.getImportedKeys(c.catalog, c.schemaOrNull(), table).use { rs ->
                        while (rs.next()) {
                            put(
                                rs.getString("FKCOLUMN_NAME").lowercase(),
                                ForeignKeyInfo(
                                    rs.getString("PKTABLE_NAME").lowercase(),
                                    when (rs.getInt("DELETE_RULE")) {
                                        java.sql.DatabaseMetaData.importedKeyCascade -> "CASCADE"
                                        java.sql.DatabaseMetaData.importedKeySetNull -> "SET NULL"
                                        else -> "RESTRICT"
                                    }
                                )
                            )
                        }
                    }
                }
            }
        }

    // --- 기본값, 자동 증가, 외래 키 갱신 규칙 ---

    /** 기본값 문자열을 DB와 상관없이 비교할 수 있게 바꾼다. 불린은 `0`과 `1`로, 없음은 `null`로 본다. */
    private fun normalizeDefault(value: String?): String? = when (value?.lowercase()?.let { v -> v.trim().let { t -> if (t.startsWith("((") && t.endsWith("))")) t.removeSurrounding("((", "))") else t } }?.removeSurrounding("'")) {
        null, "null", "<null>" -> null
        "false", "b'0'", "0" -> "0"
        "true", "b'1'", "1" -> "1"
        else -> value
    }

    private fun columnRows() = resource("v16-columns.tsv")

    /** v1.6 컬럼의 기본값을 `테이블 -> (컬럼 -> 기본값)`으로 읽는다. 기본값이 없으면 `null`이다. 자동 증가 컬럼은 뺀다. */
    fun v16Defaults(): Map<String, Map<String, String?>> =
        columnRows().filter { !it[7].contains("auto_increment") }
            .groupBy({ it[0].lowercase() }, { it[1].lowercase() to normalizeDefault(it[5]) }).mapValues { it.value.toMap() }

    /** v1.6의 자동 증가 컬럼을 `테이블 -> 컬럼 집합`으로 읽는다. */
    fun v16AutoIncrement(): Map<String, Set<String>> =
        columnRows().filter { it[7].contains("auto_increment") }.groupBy({ it[0].lowercase() }, { it[1].lowercase() }).mapValues { it.value.toSet() }

    /** v1.6 외래 키의 갱신(`ON UPDATE`) 규칙을 `테이블 -> (컬럼 -> 규칙)`으로 읽는다. */
    fun v16UpdateRules(): Map<String, Map<String, String>> =
        resource("v16-foreign-keys.tsv").groupBy({ it[0].lowercase() }, { it[2].lowercase() to it[6] }).mapValues { it.value.toMap() }

    /** Cubrid 드라이버의 `getColumns`는 `COLUMN_DEF`와 `IS_AUTOINCREMENT` 열이 없어 시스템 카탈로그(`db_attribute`, `db_serial`)로 읽는다. */
    private fun Connection.isCubrid() = metaData.databaseProductName.contains("CUBRID", ignoreCase = true)

    /** 실제 DB 컬럼의 기본값(자동 증가 컬럼 제외)을 읽는다. */
    fun actualDefaults(dataSource: DataSource): Map<String, Map<String, String?>> =
        dataSource.readSchema { c ->
            if (c.isCubrid()) return@readSchema cubridDefaults(c)
            c.tables { table ->
                buildMap {
                    c.metaData.getColumns(c.catalog, c.schemaOrNull(), table, "%").use { rs ->
                        while (rs.next()) {
                            if (rs.getString("IS_AUTOINCREMENT") == "YES") continue
                            put(rs.getString("COLUMN_NAME").lowercase(), normalizeDefault(rs.getString("COLUMN_DEF")))
                        }
                    }
                }
            }
        }

    private fun cubridDefaults(c: Connection): Map<String, Map<String, String?>> {
        val autoIncrement = cubridAutoIncrement(c)
        val result = HashMap<String, MutableMap<String, String?>>()
        c.prepareStatement("select class_name, attr_name, default_value from db_attribute where owner_name = upper(?) and attr_type = 'INSTANCE'").use { ps ->
            ps.setString(1, c.metaData.userName)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    val table = rs.getString(1).lowercase(); val column = rs.getString(2).lowercase()
                    if (autoIncrement[table]?.contains(column) == true) continue
                    result.getOrPut(table) { HashMap() }[column] = normalizeDefault(rs.getString(3))
                }
            }
        }
        return result
    }

    private fun cubridAutoIncrement(c: Connection): Map<String, Set<String>> {
        val result = HashMap<String, MutableSet<String>>()
        c.prepareStatement("select class_name, attr_name from db_serial where class_name is not null and unique_name like ?").use { ps ->
            ps.setString(1, c.metaData.userName.lowercase() + ".%")
            ps.executeQuery().use { rs -> while (rs.next()) result.getOrPut(rs.getString(1).lowercase()) { HashSet() } += rs.getString(2).lowercase() }
        }
        return result
    }

    /** 실제 DB의 자동 증가 컬럼을 읽는다. */
    fun actualAutoIncrement(dataSource: DataSource): Map<String, Set<String>> =
        dataSource.readSchema { c ->
            if (c.isCubrid()) return@readSchema cubridAutoIncrement(c)
            c.tables { table ->
                buildSet {
                    c.metaData.getColumns(c.catalog, c.schemaOrNull(), table, "%").use { rs ->
                        while (rs.next()) if (rs.getString("IS_AUTOINCREMENT") == "YES") add(rs.getString("COLUMN_NAME").lowercase())
                    }
                }
            }
        }.filterValues { it.isNotEmpty() }

    /**
     * 실제 DB 외래 키의 갱신 규칙을 읽는다. `RESTRICT`와 `NO ACTION`은 PostgreSQL과 H2가 이름만 다르게 보고하는 같은 동작이므로
     * `RESTRICT`로 합친다.
     */
    fun actualUpdateRules(dataSource: DataSource): Map<String, Map<String, String>> =
        dataSource.readSchema { c ->
            c.tables { table ->
                buildMap {
                    c.metaData.getImportedKeys(c.catalog, c.schemaOrNull(), table).use { rs ->
                        while (rs.next()) {
                            put(
                                rs.getString("FKCOLUMN_NAME").lowercase(),
                                when (rs.getInt("UPDATE_RULE")) {
                                    java.sql.DatabaseMetaData.importedKeyCascade -> "CASCADE"
                                    java.sql.DatabaseMetaData.importedKeySetNull -> "SET NULL"
                                    java.sql.DatabaseMetaData.importedKeySetDefault -> "SET DEFAULT"
                                    else -> "RESTRICT"
                                }
                            )
                        }
                    }
                }
            }
        }
}
