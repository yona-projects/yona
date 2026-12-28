package dev.yona.security

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.security.core.context.SecurityContextHolder
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 요청을 처리하는 동안 잠기거나 지워진 계정을 인증 방식과 관계없이 익명으로 다루는지 검증한다. */
class CurrentUserProviderTest {

    private val users = mock(UserRepository::class.java)
    private val provider = CurrentUserProvider(users)

    @AfterEach
    fun clear() = SecurityContextHolder.clearContext()

    @Test
    fun `요청 도중 잠기거나 지워진 계정은 익명이다`() {
        val user = User(id = 7, loginId = "kim", state = UserState.ACTIVE); `when`(users.findById(7L)).thenReturn(Optional.of(user))
        SecurityContextHolder.getContext().authentication = YonaAuthentication.of(user)
        assertEquals(7, provider.get().user?.id)
        for (state in listOf(UserState.LOCKED, UserState.DELETED)) { user.state = state; assertTrue(provider.get().isAnonymous, "$state") }
    }
}
