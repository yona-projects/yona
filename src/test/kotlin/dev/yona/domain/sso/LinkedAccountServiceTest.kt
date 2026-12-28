package dev.yona.domain.sso

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.LinkedAccount
import dev.yona.domain.user.LinkedAccountRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserCredential
import dev.yona.domain.user.UserCredentialRepository
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 외부 계정 연결의 해제(`decisions.md` D-80 18, 22번)가 자격 증명을 남기지 않는지 검증한다. */
@Transactional
class LinkedAccountServiceTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: LinkedAccountService
    @Autowired private lateinit var credentials: UserCredentialRepository
    @Autowired private lateinit var linked: LinkedAccountRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var em: jakarta.persistence.EntityManager

    private fun user() = System.nanoTime().let { users.save(User(loginId = "la$it", name = "la", email = "la$it@example.com", state = UserState.ACTIVE)) }

    private fun link(user: User, vararg providers: String): List<LinkedAccount> {
        val credential = credentials.save(UserCredential(user = user, loginId = user.loginId, email = user.email, name = "IdP 이름", active = true))
        return providers.map { linked.save(LinkedAccount(userCredential = credential, providerKey = it, providerUserId = "https://idp.example|${System.nanoTime()}")) }
    }

    @Test
    fun `연결을 해제하면 남은 연결이 없는 자격 증명도 지운다`() {
        val user = user(); val account = link(user, "sso-oidc").single()
        assertEquals(LinkedAccountService.Result.UNLINKED, service.unlinkOwn(user, account.id!!)); em.flush(); em.clear()
        assertTrue(credentials.findByUserId(user.id!!).isEmpty(), "해제한 IdP 계정의 이름과 이메일이 남지 않는다")
        link(user, "sso-oidc"); link(user, "sso-saml2")
        assertEquals(2, service.unlinkAllSso(user, user)); em.flush(); em.clear()
        assertTrue(credentials.findByUserId(user.id!!).isEmpty())
    }

    @Test
    fun `같은 자격 증명에 다른 연결이 남아 있으면 자격 증명을 지우지 않는다`() {
        val user = user(); link(user, "sso-oidc", "github"); link(user, "ldap")
        assertEquals(1, service.unlinkAllSso(user, user)); em.flush(); em.clear()
        assertEquals(2, credentials.findByUserId(user.id!!).size)
        assertEquals(setOf("github", "ldap"), credentials.findByUserId(user.id!!).flatMap { linked.findByUserCredentialId(it.id!!) }.map { it.providerKey }.toSet())
    }

    @Test
    fun `목록에 보일 사용자들 가운데 SSO 연결이 있는 사용자를 한 번에 찾는다`() {
        val sso = user().also { link(it, "sso-oidc"); link(it, "sso-saml2") }; val social = user().also { link(it, "github") }; val directory = user().also { link(it, "ldap") }; val outside = user().also { link(it, "sso-oidc") }
        assertEquals(setOf(sso.id), service.ssoUserIds(listOf(sso.id!!, social.id!!, directory.id!!, sso.id!!))); assertEquals(emptySet(), service.ssoUserIds(emptyList()))
        for (user in listOf(sso, social, directory, outside)) assertEquals(service.hasSso(user), user.id in service.ssoUserIds(listOf(user.id!!)))
    }
}
