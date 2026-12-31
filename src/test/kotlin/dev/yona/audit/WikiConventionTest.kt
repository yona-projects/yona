package dev.yona.audit

import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals

/** 개발 위키가 규약(`yona-v2-wiki/CLAUDE.md`)을 대로 모든 페이지의 머리말에 네 항목이 있는지 검증한다(I-134). */
class WikiConventionTest {

    private val root = File("yona-v2-wiki")
    private val pages = root.walkTopDown().filter { it.isFile && it.extension == "md" && it.name != "CLAUDE.md" }.toList()
    private val articles = pages.filter { it.parentFile != root || it.name !in setOf("index.md", "log.md") }

    @Test
    fun `모든 페이지에 제목과 종류와 출처와 고친 날짜가 있다`() {
        val missing = articles.mapNotNull { page ->
            val head = page.readText().takeIf { it.startsWith("---\n") }?.substringAfter("---\n")?.substringBefore("\n---").orEmpty().lines()
            listOf("title", "type", "sources", "updated").filter { key -> head.none { it.startsWith("$key:") } }.takeIf { it.isNotEmpty() }?.let { "${page.relativeTo(root)}: $it" }
        }
        assertEquals(emptyList(), missing)
    }
}
