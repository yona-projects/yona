package dev.yona.domain.team

import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.MessageSource
import java.util.Locale
import kotlin.test.assertEquals

/** 팀 화면의 문구를 언어마다 검증한다. */
class TeamMessagesTest : AbstractIntegrationTest() {

    @Autowired private lateinit var messages: MessageSource

    private val locales = listOf("en-US", "ko-KR", "ja-JP", "ru-RU", "uz-UZ").map(Locale::forLanguageTag)
    private fun text(key: String, locale: Locale, vararg arguments: Any) = messages.getMessage(key, arguments, locale)

    @Test
    fun `쓸 수 없는 이름의 안내에 길이의 한도와 예약된 끝이 있다 (I-471)`() {
        assertEquals(emptyList(), locales.filterNot { locale -> text("team.error.invalidName", locale).let { "246" in it && "82" in it && ".wiki" in it } })
    }

    @Test
    fun `영어의 수는 하나일 때 단수이고, 팀이 쓰는 이름의 안내도 조직을 그룹이라고 부른다 (I-477, I-478)`() {
        val english = locales.first()
        assertEquals(listOf("0 members", "1 member", "2 members"), (0..2).map { text("team.count.members", english, it) })
        assertEquals(listOf("0 projects", "1 project", "2 projects"), (0..2).map { text("team.count.projects", english, it) })
        assertEquals("A team in this group already uses this name.", text("project.name.duplicate.team", english))
    }
}
