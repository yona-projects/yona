package dev.yona.bootstrap

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 최초 기동 때 초기 관리자 비밀번호를 정하는 규칙을 검증한다(보안 점검 H-7). */
class InitialAdminPasswordTest {

    @Test
    fun `비밀 키가 기본값이면 설정 화면이 정하므로 고정 해시를 그대로 둔다`() {
        assertNull(InitialAdminPassword.plan(secretInvalid = true, configured = "", random = { "x" }))
    }

    @Test
    fun `비밀 키를 미리 준 배포에서 비밀번호를 지정하지 않으면 무작위 값을 만든다`() {
        val plan = InitialAdminPassword.plan(secretInvalid = false, configured = "", random = { "generated" })!!
        assertEquals("generated", plan.raw)
        assertTrue(plan.generated)
    }

    @Test
    fun `운영자가 지정한 비밀번호가 있으면 그대로 쓰고 알리지 않는다`() {
        val plan = InitialAdminPassword.plan(secretInvalid = false, configured = "Operator-Chosen-1", random = { "generated" })!!
        assertEquals("Operator-Chosen-1", plan.raw)
        assertEquals(false, plan.generated)
    }

    @Test
    fun `무작위 비밀번호는 호출마다 다르고 v1_6 기본값이 아니며 충분히 길다`() {
        val a = InitialAdminPassword.randomPassword(); val b = InitialAdminPassword.randomPassword()
        assertNotEquals(a, b)
        assertNotEquals("admin00", a)
        assertTrue(a.length >= 20, a)
    }
}
