package dev.yona.web.api

import dev.yona.domain.vcs.FileChangeType
import dev.yona.repository.diff.FileDiff
import org.eclipse.jgit.diff.EditList
import org.eclipse.jgit.diff.HistogramDiff
import org.eclipse.jgit.diff.RawText
import org.eclipse.jgit.diff.RawTextComparator
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import java.time.Clock
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 풀 리퀘스트 변경 파일의 JSON([PullRequestJson.file])을 검증한다. `patch`는 patch 도구가 읽을 수 있는 통합 diff이고, 내용을 담지 못했으면 `truncated`가 참이다. */
class PullRequestJsonFileTest {

    private val json = PullRequestJson(mock(), mock(), Clock.systemUTC(), mock(), mock())

    private fun diff(type: FileChangeType, a: String?, b: String?) = FileDiff().apply {
        changeType = type; pathA = "f.txt"; pathB = "f.txt"
        this.a = a?.let { RawText(it.toByteArray()) }; this.b = b?.let { RawText(it.toByteArray()) }
        if (type == FileChangeType.MODIFY) editList = HistogramDiff().diff(RawTextComparator.DEFAULT, this.a, this.b) as EditList
    }

    @Test
    fun `읽지 못한 큰 파일은 바뀐 줄이 없는 것이 아니라 잘린 것으로 알린다`() {
        for (error in listOf(FileDiff.Error.A_SIZE_EXCEEDED, FileDiff.Error.B_SIZE_EXCEEDED, FileDiff.Error.OTHERS_SIZE_EXCEEDED)) {
            val node = json.file(FileDiff().apply { changeType = FileChangeType.MODIFY; pathA = "f.txt"; pathB = "f.txt"; addError(error) })
            assertEquals(true, node["truncated"], "$error"); assertNull(node["patch"])
        }
    }

    @Test
    fun `추가하거나 지운 파일도 파일별 한도를 넘으면 내용을 담지 않는다`() {
        val large = "a\n".repeat(FileDiff.LINE_LIMIT + 1)
        val added = json.file(diff(FileChangeType.ADD, null, large))
        assertEquals(true, added["truncated"]); assertNull(added["patch"]); assertEquals(FileDiff.LINE_LIMIT + 1, added["additions"])
        val removed = json.file(diff(FileChangeType.DELETE, large, null))
        assertEquals(true, removed["truncated"]); assertNull(removed["patch"]); assertEquals(FileDiff.LINE_LIMIT + 1, removed["deletions"])
        val small = json.file(diff(FileChangeType.ADD, null, "x\ny\n"))
        assertEquals(false, small["truncated"]); assertEquals("@@ -0,0 +1,2 @@\n+x\n+y", small["patch"])
    }

    @Test
    fun `줄이 없는 쪽의 시작은 0이고 빈 파일의 추가와 삭제에는 헝크가 없다`() {
        assertEquals("@@ -0,0 +1,2 @@\n+x\n+y", json.file(diff(FileChangeType.MODIFY, "", "x\ny\n"))["patch"])
        assertEquals("@@ -1,2 +0,0 @@\n-x\n-y", json.file(diff(FileChangeType.MODIFY, "x\ny\n", ""))["patch"])
        for (type in listOf(FileChangeType.ADD, FileChangeType.DELETE)) {
            val node = json.file(if (type == FileChangeType.ADD) diff(type, null, "") else diff(type, "", null))
            assertEquals("", node["patch"]); assertEquals(false, node["truncated"])
        }
    }
}
