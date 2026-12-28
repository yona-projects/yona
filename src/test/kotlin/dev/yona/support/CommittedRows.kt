package dev.yona.support

import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.ConnectionCallback
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Connection
import java.sql.Types
import javax.sql.DataSource

/**
 * 커밋이 필요한 시험이 만든 행을 시험 뒤에 지우는 도우미이다. 통합 시험은 데이터베이스를 함께 쓰므로 커밋한 행이 남으면 전체를 세거나 `findAll`로 고르는 다른 시험의 결과가 실행 순서에 따라
 * 달라진다. 만들 때 모든 표의 가장 큰 번호를 기억하고, [deleteNew]가 그보다 번호가 큰 행과 그 행을 가리키는 연결 표의 행을 지운다.
 *
 * 다음은 지우지 않는다: 번호 열이 없는 표의 행(연결 표 제외), 이미 있던 행을 고친 것, 앞의 행과 이어지는 감사 기록(`audit_`으로 시작하는 표).
 */
class CommittedRows(dataSource: DataSource) {

    /** 번호가 있는 표 하나이다. [last]는 만들 때의 가장 큰 번호이다. */
    private class Numbered(val name: String, val last: Long)

    /** [table]의 [column]이 [parent] 표의 번호를 가리킨다. */
    private class Reference(val table: String, val column: String, val parent: String)

    private val jdbc = JdbcTemplate(dataSource)
    private val numbered: Map<String, Numbered>
    private val references: List<Reference>

    init {
        val found = jdbc.execute(ConnectionCallback { connection -> read(connection) })!!
        numbered = found.first.associate { it.lowercase() to Numbered(it, jdbc.queryForObject("select coalesce(max(id), 0) from $it", Long::class.java)!!) }
        references = found.second
    }

    private fun read(connection: Connection): Pair<List<String>, List<Reference>> {
        val meta = connection.metaData; val tables = mutableListOf<String>(); val withId = mutableListOf<String>(); val links = mutableListOf<Reference>()
        meta.getTables(connection.catalog, connection.schema, "%", arrayOf("TABLE", "BASE TABLE")).use { while (it.next()) tables += it.getString("TABLE_NAME") }
        tables.removeAll { it.lowercase().startsWith("audit_") }
        for (table in tables) {
            meta.getColumns(connection.catalog, connection.schema, table, "%").use {
                while (it.next()) if (it.getString("COLUMN_NAME").equals("id", true) && it.getInt("DATA_TYPE") in listOf(Types.BIGINT, Types.INTEGER, Types.NUMERIC)) withId += table
            }
            meta.getImportedKeys(connection.catalog, connection.schema, table).use { while (it.next()) links += Reference(table, it.getString("FKCOLUMN_NAME"), it.getString("PKTABLE_NAME").lowercase()) }
        }
        return withId.distinct() to links
    }

    /** 만든 뒤에 생긴 행을 모두 지운다. 트랜잭션 밖에서 부른다. 외래 키 때문에 아직 지울 수 없는 표는 가리키는 행을 지운 뒤에 다시 지운다. */
    fun deleteNew() {
        for (link in references) numbered[link.parent]?.let { parent -> if (link.table.lowercase() !in numbered) jdbc.update("delete from ${link.table} where ${link.column} > ?", parent.last) }
        // 원본을 가리키는 포크처럼 같은 표의 행끼리 가리키면 한꺼번에 지울 때 막히므로 먼저 연결을 끊는다
        for (link in references) numbered[link.parent]?.let { parent -> if (link.table.lowercase() == link.parent) jdbc.update("update ${link.table} set ${link.column} = null where id > ?", parent.last) }
        var left = numbered.values.toList()
        while (left.isNotEmpty()) {
            var failure: DataAccessException? = null
            val blocked = left.filter { table -> try { jdbc.update("delete from ${table.name} where id > ?", table.last); false } catch (e: DataAccessException) { failure = e; true } }
            if (blocked.size == left.size) throw checkNotNull(failure)
            left = blocked
        }
    }
}
