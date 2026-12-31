package dev.yona.audit

import dev.yona.support.AppSources
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals

/** 쓰지 않는 import가 없는지 검증한다(I-133). 남아 있으면 그 파일이 다루지 않는 것까지 다루는 것처럼 보인다. */
class UnusedImportTest {

    @Test
    fun `쓰지 않는 import가 없다`() {
        val unused = listOf("src/main/kotlin", "src/test/kotlin").flatMap { AppSources.files(File(it), "kt") }.flatMap { file ->
            val (imports, code) = file.readLines().partition { it.startsWith("import ") }; val words = Regex("""\w+""").findAll(code.joinToString("\n")).map { it.value }.toSet()
            imports.map { it.removePrefix("import ").trim() }.filterNot { it.endsWith("*") || it.substringAfterLast(" as ").substringAfterLast('.').trim('`') in words }.map { "${file.name}: $it" }
        }
        assertEquals(emptyList(), unused)
    }
}
