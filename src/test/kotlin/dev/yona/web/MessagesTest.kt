package dev.yona.web

import dev.yona.config.MessageSourceConfig
import dev.yona.config.YonaProperties
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.MessageSource
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.springframework.core.env.Environment
import org.springframework.mock.env.MockEnvironment

/**
 * v1.6의 다국어 메시지(`conf/messages*`)가 같은 키와 같은 문구로 제공되는지 검증한다.
 *
 * v1.6(Play 2.3)은 인자가 없는 메시지도 `MessageFormat`으로 해석하므로 작은따옴표는 `''`로 쓴다.
 * 같은 파일을 쓰려면 Spring도 모든 메시지를 `MessageFormat`으로 해석해야 한다.
 */
class MessagesTest : AbstractIntegrationTest() {

    @Autowired
    private lateinit var messages: MessageSource

    @Autowired
    private lateinit var environment: Environment

    @Autowired
    private lateinit var properties: ObjectProvider<YonaProperties>

    private fun text(key: String, locale: Locale, vararg args: Any) = messages.getMessage(key, args, locale)

    @Test
    fun `영어 기본 메시지가 제공된다`() {
        assertEquals("Log in", text("button.login", Locale.ENGLISH))
    }

    @Test
    fun `한국어 메시지가 제공된다`() {
        assertEquals("로그인", text("button.login", Locale.KOREA))
    }

    @Test
    fun `일본어, 러시아어, 우즈베크어 메시지 파일도 불러온다`() {
        assertEquals("ログイン", text("button.login", Locale.JAPAN))
        assertEquals("Авторизоваться", text("button.login", Locale.of("ru", "RU")))
        assertEquals("Kirish", text("button.login", Locale.of("uz", "UZ")))
    }

    @Test
    fun `메시지 인자가 치환된다`() {
        assertEquals("""Log in to <span class="highlight">Yona</span>""", text("title.loginFor", Locale.ENGLISH, "Yona"))
    }

    @Test
    fun `작은따옴표 두 개는 인자가 없어도 하나로 해석된다`() {
        // 원본: "Once you delete this comment, you won''t be able to recover it. ..."
        assertTrue(text("common.comment.delete.confirm", Locale.ENGLISH).startsWith("Once you delete this comment, you won't be able"))
        assertEquals("Wow, that's huge!<br>Please submit file smaller than 5MB.", text("error.toolargefile", Locale.ENGLISH, "5MB"))
    }

    @Test
    fun `번역이 없는 키는 시스템 로캘이 아니라 기본 영어 메시지로 대체된다`() {
        // 실제 번들은 모든 언어에 같은 키가 있으므로 시험용 번들을 쓴다. 영어 요청에는 언어 파일이 따로 없어(messages.properties가 영어이다) 시스템 로캘로 대체하면 한국어가 나온다
        val saved = Locale.getDefault()
        Locale.setDefault(Locale.KOREA)
        try {
            assertEquals("한국어 문구", sample("spring.messages.fallback-to-system-locale" to "true").getMessage("only.default", null, Locale.US), "대체를 켜면 시스템 로캘의 문구가 나오는 조건이다")
            val messages = sample()
            assertEquals("English text", messages.getMessage("only.default", null, Locale.US))
            assertEquals("English text", messages.getMessage("only.default", null, Locale.JAPAN))
            assertEquals("한국어 문구", messages.getMessage("only.default", null, Locale.KOREA))
        } finally { Locale.setDefault(saved) }
    }

    /** 제품의 `spring.messages.*` 설정을 그대로 쓰고 번들만 시험용으로 바꾼 메시지 소스이다. [overrides]는 설정을 덮어쓴다. */
    private fun sample(vararg overrides: Pair<String, String>): MessageSource {
        val settings = MockEnvironment()
        for (key in listOf("encoding", "fallback-to-system-locale", "always-use-message-format", "use-code-as-default-message")) {
            environment.getProperty("spring.messages.$key")?.let { settings.setProperty("spring.messages.$key", it) }
        }
        settings.setProperty("spring.messages.basename", "messages-fallback/sample")
        overrides.forEach { (key, value) -> settings.setProperty(key, value) }
        return MessageSourceConfig().messageSource(settings, properties)
    }
}
