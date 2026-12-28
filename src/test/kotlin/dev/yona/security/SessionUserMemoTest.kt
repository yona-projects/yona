package dev.yona.security

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** 요청 하나 동안 권한 판정을 기억하는 [SessionUserMemo]를 검증한다. 원본은 v1.6 `User.java`의 판정 기억 필드이다. */
class SessionUserMemoTest {

    @Test
    fun `사이트 관리자 여부는 처음 계산한 값을 유지한다`() {
        val memo = SessionUserMemo()
        assertEquals(true, memo.siteManager { true })
        assertEquals(true, memo.siteManager { false })
    }

    @Test
    fun `프로젝트 매니저와 조직 판정은 대상별로 따로 기억한다`() {
        val memo = SessionUserMemo()
        assertEquals(true, memo.projectManager(10L) { true })
        assertEquals(false, memo.projectManager(11L) { false })
        assertEquals(true, memo.projectManager(10L) { false })
        assertEquals(true, memo.orgMember(5L, "ORG_ADMIN") { true })
        assertEquals(false, memo.orgMember(5L, "ORG_MEMBER") { false })
        assertEquals(true, memo.orgMember(5L, "ORG_ADMIN") { false })
    }
}
