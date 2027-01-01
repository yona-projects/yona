package dev.yona.domain.team

import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.MessageSource
import java.util.Locale
import kotlin.test.assertEquals

/** 팀 화면의 영어 문구를 검증한다. */
class TeamMessagesTest : AbstractIntegrationTest() {

    @Autowired private lateinit var messages: MessageSource

    private fun text(key: String, locale: Locale, vararg arguments: Any) = messages.getMessage(key, arguments, locale)

    @Test
    fun `영어의 수는 하나일 때 단수이고, 팀이 쓰는 이름의 안내도 조직을 그룹이라고 부른다 (I-477, I-478)`() {
        val english = Locale.forLanguageTag("en-US")
        assertEquals(listOf("0 members", "1 member", "2 members"), (0..2).map { text("team.count.members", english, it) })
        assertEquals(listOf("0 projects", "1 project", "2 projects"), (0..2).map { text("team.count.projects", english, it) })
        assertEquals("A team in this group already uses this name.", text("project.name.duplicate.team", english))
    }
}
