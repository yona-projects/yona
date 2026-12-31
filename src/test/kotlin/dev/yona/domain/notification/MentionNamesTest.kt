package dev.yona.domain.notification

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** 본문에서 `@이름`을 읽는 규칙을 검증한다(`decisions.md` D-171, `architecture/team-stage-5.md` 2절). */
class MentionNamesTest {

    private fun read(body: String) = MentionNames.read(body).toList()

    @Test
    fun `이름은 이름에 쓸 수 없는 글자에서 끝나고 앞에 이름 글자가 붙어 있으면 멘션이 아니다`() {
        assertEquals(listOf("디자인", "design", "a_b.c-d"), read("@디자인 확인, (@design) \"@a_b.c-d\""))
        assertEquals(listOf("acme/디자인", "a/b/팀"), read("@acme/디자인, @a/b/팀!"))
        assertEquals(listOf("줄처음", "다음줄"), read("@줄처음\n@다음줄"))
        assertEquals(emptyList(), read("me@design.com 담당@design x_@y a.@b"))
        assertEquals(emptyList(), read("@ 이름, @"))
    }

    @Test
    fun `읽은 그대로를 먼저 찾고 끝의 마침표를 뺀 것과 영문 이름은 한글 앞까지를 이어서 찾는다`() {
        assertEquals(listOf("design"), MentionNames.candidates("design"))
        assertEquals(listOf("design.", "design"), MentionNames.candidates("design."))
        assertEquals(listOf("design...", "design"), MentionNames.candidates("design..."))
        assertEquals(listOf("design님", "design"), MentionNames.candidates("design님"))
        assertEquals(listOf("acme/web에게.", "acme/web에게", "acme/web"), MentionNames.candidates("acme/web에게."))
        assertEquals(listOf("디자인에게"), MentionNames.candidates("디자인에게"), "한글 이름에서 조사를 떼지 않는다")
        assertEquals(listOf("acme/디자인"), MentionNames.candidates("acme/디자인"), "조직만 남기지 않는다")
        assertEquals(emptyList(), MentionNames.candidates("..."))
    }
}
