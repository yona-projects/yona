package dev.yona.security

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 비밀번호 재설정에 쓰는 일회용 값이 사용자마다 하나만 남고 만료된 것이 쌓이지 않는지 검증한다. */
class PasswordResetTokensTest {

    private val tokens = PasswordResetTokens()

    /** 이 객체가 메모리에 둔 맵들의 항목 수이다. */
    private fun remembered() = PasswordResetTokens::class.java.declaredFields.filter { Map::class.java.isAssignableFrom(it.type) }.sumOf { it.isAccessible = true; (it.get(tokens) as Map<*, *>).size }

    @Test
    fun `다시 요청하면 이전 값은 쓸 수 없고 기억에서도 사라진다`() {
        val first = tokens.issue("kim"); val one = remembered(); val second = tokens.issue("kim")
        assertFalse(tokens.isValid(first)); assertNull(tokens.loginIdOf(first)); assertTrue(tokens.isValid(second)); assertEquals("kim", tokens.loginIdOf(second))
        repeat(10) { tokens.issue("kim") }
        assertEquals(one, remembered())
        tokens.remove(tokens.issue("kim")); assertEquals(0, remembered())
    }

    @Test
    fun `만료된 값은 쓸 수 없고 새 요청이 올 때 지운다`() {
        val now = System.currentTimeMillis(); val hour = 3_600_000L
        val old = tokens.issue("lee", now); val one = remembered()
        assertTrue(tokens.isValid(old, now + hour)); assertFalse(tokens.isValid(old, now + hour + 1))
        tokens.issue("park", now + hour + 1); assertEquals(one, remembered())
    }
}
