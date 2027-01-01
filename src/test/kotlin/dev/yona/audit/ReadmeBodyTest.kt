package dev.yona.audit

import dev.yona.support.AppSources
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals

/** README 표시가 있는 글의 본문은 저장소의 파일이다. 저장된 본문을 직접 읽으면 푸시한 뒤에 옛 글이 나오므로, 보이는 본문은 `ReadmePosts`로만 읽는지 확인한다(I-710~I-723). */
class ReadmeBodyTest {

    @Test
    fun `게시글에 저장된 본문은 정해진 곳에서만 직접 읽는다`() {
        val direct = AppSources.files(File("src/main/kotlin"), "kt").filter { file ->
            val code = file.readLines().filterNot { line -> line.trimStart().let { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") } }.joinToString("\n")
            Regex("""(?<![.\w])(?:posting|post)\??\.body\b|ReadmeTrue\(.*\?\.body\b""").containsMatchIn(code)
        }.map { it.nameWithoutExtension }
        assertEquals(
            // 글을 저장하거나 방금 저장한 글을 알리는 곳, 제목만 바꿀 때 저장된 본문을 그대로 돌려주는 곳, README 글을 먼저 거절하는 체크리스트, v1.6처럼 저장된 본문을 보이는 홈(A-791)이다
            sortedSetOf("BoardApiController", "BoardWriteController", "ExternalBoardWriteApiController", "NotificationListener", "NotificationReceivers", "PostingService", "ProjectHomeService", "ReadmePosts"),
            direct.toSortedSet()
        )
    }
}
