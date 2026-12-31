package dev.yona.audit

import dev.yona.schema.SchemaMetadata
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals

/** v1.6에서 옮기는 안내(`v16-migration-guide.md` 3절)의 새 테이블과 열이 코드의 목록([SchemaMetadata])과 같은지 검증한다. 안내를 보고 DB를 점검하는 사람이 모르는 테이블을 만나지 않게 한다. */
class MigrationGuideSchemaTest {

    private val section = File("yona-v2-wiki/architecture/v16-migration-guide.md").readText().substringAfter("## 3. 스키마 변화").substringBefore("\n## ")
    private fun names(text: String) = Regex("`(\\w+)`").findAll(text).map { it.groupValues[1] }

    @Test
    fun `새 테이블의 이름과 개수가 코드와 같다`() {
        val (count, body) = Regex("""\*\*새 테이블 (\d+)개\*\*(.*?)\n\*\*""", RegexOption.DOT_MATCHES_ALL).find(section)!!.destructured
        assertEquals(SchemaMetadata.INTENDED_ADDITIONS.sorted() to SchemaMetadata.INTENDED_ADDITIONS.size, names(body).toList().sorted() to count.toInt())
    }

    @Test
    fun `기존 테이블에 더해지는 열의 이름과 개수가 코드와 같다`() {
        val (count, body) = Regex("""더해지는 컬럼 (\d+)개\*\*(.*)""", RegexOption.DOT_MATCHES_ALL).find(section)!!.destructured
        val documented = body.lines().filter { it.startsWith("| `") }.flatMap { row -> val cells = row.split("|"); val table = names(cells[1]).single(); names(cells[2]).map { "$table.$it" } }
        val expected = SchemaMetadata.INTENDED_ADDED_COLUMNS.flatMap { (table, columns) -> columns.map { "$table.$it" } }
        assertEquals(expected.sorted() to expected.size, documented.sorted() to count.toInt())
    }
}
