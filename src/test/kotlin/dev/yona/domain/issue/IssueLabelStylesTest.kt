package dev.yona.domain.issue

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** 라벨의 배경색과 글자색([IssueLabelStyles])을 검증한다. 저장된 값은 바꾸지 않고 화면에 쓸 때만 CSS가 읽는 모양으로 바꾼다. */
class IssueLabelStylesTest {

    @Test
    fun `샵 기호 없는 16진수는 CSS가 색으로 읽도록 기호를 붙인다`() {
        assertEquals(listOf("#f44336", "#abc", "#11223344"), listOf("f44336", "abc", "11223344").map(IssueLabelStyles::safeColor))
        assertEquals(listOf("#f44336", "red", "rgb(1, 2, 3)", "#ffffff", "#ffffff"), listOf("#f44336", "red", "rgb(1, 2, 3)", null, "red;}").map(IssueLabelStyles::safeColor))
        assertEquals(true, "background-color: #f44336;" in IssueLabelStyles.css(listOf(IssueLabel(id = 1, name = "n", color = "f44336"))))
    }

    @Test
    fun `글자색은 8자리 16진수와 색 이름과 여러 모양의 rgb의 밝기를 따른다`() {
        for (dark in listOf("#000000ff", "000000", "black", "Navy", "rebeccapurple", "rgb(0 0 0)", "rgba(10, 20, 30, 0.5)", "rgb(0%, 10%, 0%)", " black ")) assertEquals("white", IssueLabelStyles.textColor(dark), dark)
        for (light in listOf("#ffffff00", "white", "yellow", "LightGray", "rgb(255 255 255)", "rgb(100%, 100%, 100%)", "nosuchcolor", "")) assertEquals("dimgray", IssueLabelStyles.textColor(light), light)
    }

    @Test
    fun `이름이 16진수로도 읽히는 색은 기호를 붙인 16진수로 본다`() {
        assertEquals("#bad", IssueLabelStyles.safeColor("bad"))
        assertEquals("white", IssueLabelStyles.textColor("0bad0000"))
    }
}
