package dev.yona.domain.sso

import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** IdP의 응답을 기다리는 동안 데이터베이스 연결을 쥐지 않는지 검증한다. 시험 트랜잭션이 이를 가리므로 트랜잭션 없이 부르고, 저장한 설정과 감사 기록은 끝에 지운다. */
class SsoSettingsTransactionTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: SsoSettingsService
    @Autowired private lateinit var repository: OidcSsoSettingsRepository
    @Autowired private lateinit var logs: dev.yona.domain.audit.AuditLogRepository
    @Autowired private lateinit var heads: dev.yona.domain.audit.AuditChainHeadRepository
    @Autowired private lateinit var transactions: TransactionTemplate
    @MockitoBean private lateinit var client: OidcDiscoveryClient

    @AfterEach
    fun clean() { repository.deleteAll(); transactions.executeWithoutResult { logs.deleteAllInBatch(); heads.deleteAllInBatch() } }

    @Test
    fun `발견 문서를 받는 동안에는 트랜잭션을 열지 않는다`() {
        val opened = mutableListOf<Boolean>()
        `when`(client.fetch(anyString())).thenAnswer {
            opened += TransactionSynchronizationManager.isActualTransactionActive()
            OidcDiscoveryClient.Result(OidcDiscovery("https://idp.example", "https://idp.example/a", "https://idp.example/t", "https://idp.example/j"))
        }
        val form = OidcSsoForm(true, "회사", "https://idp.example", "client", "secret", "openid", "email", "name", "", true, true, false, false, false, 60)
        assertIs<SsoSaveResult.Saved>(service.saveOidc(form, null)); assertNull(service.checkOidc())
        assertEquals(listOf(false, false), opened)
        assertEquals("https://idp.example/t", service.oidcDiscovery()?.tokenEndpoint); assertEquals(1, logs.findAll().count { it.action == "site.sso_changed" })
    }
}
