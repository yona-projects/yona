package dev.yona.domain.sso

import dev.yona.config.YonaProperties
import dev.yona.domain.audit.AuditActor
import dev.yona.domain.audit.AuditActorType
import dev.yona.domain.audit.AuditEvent
import dev.yona.domain.audit.AuditRecorder
import dev.yona.domain.twofactor.SecretCipher
import dev.yona.domain.user.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper
import java.util.Date

/**
 * SSO 설정의 읽기와 저장이다(추가 개발 항목 X-16, `decisions.md` D-80). 설정은 관리자 화면(데이터베이스)에만 있다. OIDC는 저장할 때 연결을 확인하고(발견 문서의 발급자가 설정과 같아야 한다)
 * 결과를 캐시한다. 비밀 값은 `SecretCipher`(용도 `yona.sso.secret`)로 암호화하고 감사 기록에는 남기지 않는다.
 */
@Service
class SsoSettingsService(
    private val oidcSettings: OidcSsoSettingsRepository,
    private val saml2Settings: Saml2SsoSettingsRepository,
    private val discoveryClient: OidcDiscoveryClient,
    private val properties: YonaProperties,
    private val audit: AuditRecorder,
    private val siteSettings: dev.yona.domain.site.SiteSettingRepository,
    private val transactions: TransactionTemplate
) {

    private val cipher by lazy { SecretCipher(properties.secret, "yona.sso.secret") }
    private val mapper = JsonMapper.builder().build()

    /** 켠 SSO(OIDC 또는 SAML 2)가 하나라도 있으면 `true`이다. */
    @Transactional(readOnly = true)
    fun anyEnabled(): Boolean = oidc().enabled == true || saml2().enabled == true

    /**
     * 지금 켜져 있는 SSO([enabledNow])를 끄면 아무도 로그인할 수 없게 되는지이다. SSO 전용 모드이고 다른 SSO([otherEnabled])가 꺼져 있으면 그렇다. 전용 모드는 켤 때만 켜진 SSO가 있는지
     * 확인하므로([dev.yona.domain.site.SiteSettingService.setSsoOnly]) 끄는 저장도 막아야 한다.
     */
    private fun turnsOffLastProvider(enable: Boolean, enabledNow: Boolean?, otherEnabled: Boolean?): Boolean =
        !enable && enabledNow == true && otherEnabled != true && siteSettings.findById(dev.yona.domain.site.SiteSettingService.SSO_ONLY).orElse(null)?.value == "true"

    /** OIDC 설정이다. 저장한 적이 없으면 꺼진 기본값이다(저장하지 않는다). */
    @Transactional(readOnly = true)
    fun oidc(): OidcSsoSettings = oidcSettings.findById(ROW).orElseGet { OidcSsoSettings() }

    /** 계정을 맞추는 규칙이다. */
    @Transactional(readOnly = true)
    fun oidcPolicy(): SsoPolicy = oidc().let { SsoPolicy(it.autoCreate != false, it.linkByEmail != false, it.allowUnverifiedEmail == true, it.nameSync == true) }

    /** 풀어 둔 클라이언트 비밀 값이다. 없으면 `null`이다. */
    @Transactional(readOnly = true)
    fun oidcClientSecret(): String? = oidc().clientSecret?.takeIf { it.isNotBlank() }?.let { String(cipher.decrypt(it)) }

    /** 저장할 때 확인한 발견 값이다. 없으면 `null`이다. */
    @Transactional(readOnly = true)
    fun oidcDiscovery(): OidcDiscovery? = oidc().discoveryJson?.let { runCatching { mapper.readValue(it, OidcDiscovery::class.java) }.getOrNull() }

    /**
     * OIDC 설정을 저장한다. 사용을 켤 때는 발급자 주소 형식(https, 루프백만 http), 클라이언트 ID와 비밀 값, 범위(`openid`를 담아야 한다), 연결 확인(발견 문서)이 모두 맞아야 한다. 끄는 저장은 연결을 확인하지 않는다.
     * 확인한 발견 값과 확인 시각은 실제로 확인했을 때만 바꾸고, 발급자가 바뀌면 이전 발급자의 값을 지운다. 열보다 긴 값은 받지 않는다.
     * 발견 문서를 받는 동안에는 트랜잭션을 열지 않는다. 열어 두면 응답하지 않는 IdP를 기다리는 동안 데이터베이스 연결을 쥔다. 값의 확인은 저장하는 트랜잭션에서 다시 한다.
     * SSO 전용 모드에서 마지막으로 켜진 SSO이면 끌 수 없다([SsoSaveError.LAST_PROVIDER]).
     * [actor]는 바꾼 관리자이다(감사 기록의 행위자).
     */
    fun saveOidc(form: OidcSsoForm, actor: User?): SsoSaveResult {
        inTransaction { oidcProblem(form) }?.let { return SsoSaveResult.Rejected(it) }
        val discovery = if (form.enabled) discoveryClient.fetch(form.issuerUri.trim()).let { it.discovery ?: return SsoSaveResult.Rejected(requireNotNull(it.error)) } else null
        return requireNotNull(transactions.execute { storeOidc(form, discovery, actor) })
    }

    private fun <T> inTransaction(action: () -> T): T? = transactions.execute { action() }

    /** 연결을 확인하지 않고 알 수 있는 [form]의 문제이다. 없으면 `null`이다. */
    private fun oidcProblem(form: OidcSsoForm): SsoSaveError? {
        val issuer = form.issuerUri.trim()
        SsoAddresses.problem(issuer)?.let { if (form.enabled || issuer.isNotEmpty()) return it }
        if (issuer.length > 500 || form.clientId.trim().length > 255 || form.scopes.trim().length > 255 || listOf(form.emailClaim, form.nameClaim, form.loginIdClaim).any { it.trim().length > 100 }) return SsoSaveError.TOO_LONG
        if (form.clientSecret?.takeIf { it.isNotBlank() }?.let { cipher.encrypt(it.toByteArray()).length > 2000 } == true) return SsoSaveError.TOO_LONG
        val scopes = scopesOf(form)
        if (form.enabled && ("openid" !in scopes || scopes.any { !SCOPE.matches(it) })) return SsoSaveError.INVALID_SCOPES
        val existing = oidcSettings.findById(ROW).orElse(null)
        if (turnsOffLastProvider(form.enabled, existing?.enabled, saml2().enabled)) return SsoSaveError.LAST_PROVIDER
        if (form.enabled && (form.clientId.isBlank() || (form.clientSecret.isNullOrBlank() && existing?.clientSecret.isNullOrBlank()))) return SsoSaveError.MISSING_CLIENT
        return null
    }

    /** 범위를 나눈 것이다. 비어 있으면 기본값이다. */
    private fun scopesOf(form: OidcSsoForm): List<String> = form.scopes.ifBlank { DEFAULT_SCOPES }.split(' ', ',').filter { it.isNotBlank() }

    private fun storeOidc(form: OidcSsoForm, discovery: OidcDiscovery?, actor: User?): SsoSaveResult {
        oidcProblem(form)?.let { return SsoSaveResult.Rejected(it) }
        val issuer = form.issuerUri.trim(); val secret = form.clientSecret?.takeIf { it.isNotBlank() }
        val existing = oidcSettings.findById(ROW).orElse(null)
        val row = existing ?: OidcSsoSettings()
        if (row.issuerUri != issuer) { row.discoveryJson = null; row.discoveryCheckedDate = null }
        row.enabled = form.enabled; row.displayName = form.displayName.trim().take(100); row.issuerUri = issuer; row.clientId = form.clientId.trim()
        secret?.let { row.clientSecret = cipher.encrypt(it.toByteArray()) }
        row.scopes = form.scopes.trim().ifEmpty { DEFAULT_SCOPES }; row.emailClaim = form.emailClaim.trim().ifEmpty { "email" }; row.nameClaim = form.nameClaim.trim().ifEmpty { "name" }
        row.loginIdClaim = form.loginIdClaim.trim(); row.autoCreate = form.autoCreate; row.linkByEmail = form.linkByEmail; row.allowUnverifiedEmail = form.allowUnverifiedEmail
        row.nameSync = form.nameSync; row.initiateEnabled = form.initiateEnabled; row.clockSkewSeconds = form.clockSkewSeconds.coerceIn(0, 600)
        if (discovery != null) { row.discoveryJson = mapper.writeValueAsString(discovery); row.discoveryCheckedDate = Date() }
        row.updatedDate = Date()
        oidcSettings.save(row)
        audit.record(
            AuditEvent(
                "site.sso_changed", targetType = "site", details = mapOf(
                    "protocol" to "oidc", "enabled" to form.enabled, "issuer" to issuer, "client_id" to row.clientId, "secret_changed" to (secret != null), "auto_create" to form.autoCreate,
                    "link_by_email" to form.linkByEmail, "allow_unverified_email" to form.allowUnverifiedEmail, "initiate_enabled" to form.initiateEnabled
                ),
                actor = actor?.let { AuditActor(AuditActorType.USER, it.id, it.loginId) }
            )
        )
        return SsoSaveResult.Saved(row)
    }

    /**
     * 저장된 OIDC 설정의 연결을 다시 확인한다(발견 문서를 받아 발급자를 맞춰 본다). 맞으면 캐시한 발견 값과 확인 시각을 새로 고치고 `null`을, 아니면 오류를 돌려준다.
     * 문서를 받는 동안에는 트랜잭션을 열지 않는다.
     */
    fun checkOidc(): SsoSaveError? {
        val issuer = inTransaction { oidcSettings.findById(ROW).orElse(null)?.issuerUri.orEmpty() }.orEmpty()
        SsoAddresses.problem(issuer)?.let { return it }
        val found = discoveryClient.fetch(issuer)
        val discovery = found.discovery ?: return found.error
        transactions.executeWithoutResult {
            // 기다리는 동안 관리자가 발급자를 바꿨으면 이전 발급자의 값을 새 발급자에 붙이지 않는다
            oidcSettings.findById(ROW).orElse(null)?.takeIf { it.issuerUri == issuer }?.let { row ->
                row.discoveryJson = mapper.writeValueAsString(discovery); row.discoveryCheckedDate = Date(); oidcSettings.save(row)
            }
        }
        return null
    }

    // --- SAML 2 ---

    /** SAML 2 설정이다. 저장한 적이 없으면 꺼진 기본값이다(저장하지 않는다). */
    @Transactional(readOnly = true)
    fun saml2(): Saml2SsoSettings = saml2Settings.findById(ROW).orElseGet { Saml2SsoSettings() }

    /** 계정을 맞추는 규칙이다. SAML의 이메일은 늘 확인된 것으로 보므로 확인되지 않은 이메일의 허용 여부는 쓰지 않는다. */
    @Transactional(readOnly = true)
    fun saml2Policy(): SsoPolicy = saml2().let { SsoPolicy(autoCreate = it.autoCreate != false, linkByEmail = it.linkByEmail != false, nameSync = it.nameSync == true) }

    /** IdP가 서명에 쓰는 인증서들이다. */
    @Transactional(readOnly = true)
    fun saml2IdpCertificates(): List<java.security.cert.X509Certificate> = parseCertificates(saml2().idpCertificates.orEmpty()) ?: emptyList()

    /** 풀어 둔 SP 비밀 키이다. 없으면 `null`이다. */
    @Transactional(readOnly = true)
    fun saml2SpPrivateKey(): java.security.PrivateKey? = saml2().spPrivateKey?.takeIf { it.isNotBlank() }?.let { Saml2Certificates.parsePrivateKey(String(cipher.decrypt(it))) }

    /** 교체 중인 이전 SP 비밀 키이다. 없으면 `null`이다. */
    @Transactional(readOnly = true)
    fun saml2SpPreviousPrivateKey(): java.security.PrivateKey? = saml2().spPreviousPrivateKey?.takeIf { it.isNotBlank() }?.let { Saml2Certificates.parsePrivateKey(String(cipher.decrypt(it))) }

    /**
     * SAML 2 설정을 저장한다. 사용을 켤 때는 IdP의 발급자와 로그인 주소(https, 루프백만 http)와 인증서가 맞아야 하고, 요청 서명은 SP 키가 있어야 켤 수 있다.
     * SSO 전용 모드에서 마지막으로 켜진 SSO이면 끌 수 없다([SsoSaveError.LAST_PROVIDER]).
     */
    @Transactional
    fun saveSaml2(form: Saml2SsoForm, actor: User?): SsoSaveResult {
        val entityId = form.idpEntityId.trim(); val ssoUrl = form.idpSsoUrl.trim()
        val existing = saml2Settings.findById(ROW).orElse(null)
        if (turnsOffLastProvider(form.enabled, existing?.enabled, oidc().enabled)) return SsoSaveResult.Rejected(SsoSaveError.LAST_PROVIDER)
        if (form.enabled) {
            if (entityId.isEmpty() || ssoUrl.isEmpty()) return SsoSaveResult.Rejected(SsoSaveError.MISSING_IDP)
        }
        if (ssoUrl.isNotEmpty()) SsoAddresses.problem(ssoUrl, allowQuery = true)?.let { return SsoSaveResult.Rejected(it) }
        if (tooLong(entityId, ssoUrl) || form.spEntityId.trim().length > 500 || listOf(form.nameIdFormat, form.emailAttribute, form.nameAttribute, form.loginIdAttribute).any { it.trim().length > 200 }) return SsoSaveResult.Rejected(SsoSaveError.TOO_LONG)
        val certificates = form.idpCertificates.trim()
        if (form.enabled || certificates.isNotEmpty()) {
            val parsed = parseCertificates(certificates)
            if (parsed.isNullOrEmpty()) return SsoSaveResult.Rejected(SsoSaveError.INVALID_CERTIFICATE)
        }
        if (form.signRequests && existing?.spCertificate.isNullOrBlank()) return SsoSaveResult.Rejected(SsoSaveError.SP_KEY_REQUIRED)
        val row = existing ?: Saml2SsoSettings()
        row.enabled = form.enabled; row.displayName = form.displayName.trim().take(100); row.idpEntityId = entityId; row.idpSsoUrl = ssoUrl
        row.idpSsoBinding = if (form.idpSsoBinding.equals("POST", ignoreCase = true)) "POST" else "REDIRECT"; row.idpCertificates = certificates
        row.spEntityId = form.spEntityId.trim().ifEmpty { null }; row.nameIdFormat = form.nameIdFormat.trim().ifEmpty { null }
        row.emailAttribute = form.emailAttribute.trim().ifEmpty { "email" }; row.nameAttribute = form.nameAttribute.trim().ifEmpty { "name" }; row.loginIdAttribute = form.loginIdAttribute.trim().ifEmpty { null }
        row.autoCreate = form.autoCreate; row.linkByEmail = form.linkByEmail; row.nameSync = form.nameSync
        row.initiateEnabled = form.initiateEnabled; row.signRequests = form.signRequests; row.clockSkewSeconds = form.clockSkewSeconds.coerceIn(0, 600); row.updatedDate = Date()
        saml2Settings.save(row)
        record(actor, mapOf("protocol" to "saml2", "enabled" to form.enabled, "idp_entity_id" to entityId, "idp_sso_url" to ssoUrl, "sign_requests" to form.signRequests, "initiate_enabled" to form.initiateEnabled,
            "auto_create" to form.autoCreate, "link_by_email" to form.linkByEmail))
        return SsoSaveResult.Saved(row)
    }

    /** IdP 메타데이터(XML)에서 발급자, 로그인 주소, 서명 인증서를 읽는다. 로그인 주소는 HTTP-Redirect를 우선하고 없으면 HTTP-POST이다. DOCTYPE이 든 XML은 거절한다. */
    fun importSaml2Metadata(xml: String): Saml2MetadataImport {
        if (xml.length > MAX_METADATA) return Saml2MetadataImport.Invalid()
        return try {
            org.springframework.security.saml2.core.OpenSamlInitializationService.initialize()
            val document = org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport.getParserPool()!!.parse(java.io.ByteArrayInputStream(xml.toByteArray()))
            val element = document.documentElement
            val entity = org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport.getUnmarshallerFactory().getUnmarshaller(element)?.unmarshall(element) as? org.opensaml.saml.saml2.metadata.EntityDescriptor
                ?: return Saml2MetadataImport.Invalid()
            val idp = entity.getIDPSSODescriptor(org.opensaml.saml.common.xml.SAMLConstants.SAML20P_NS) ?: return Saml2MetadataImport.Invalid()
            val redirect = idp.singleSignOnServices.firstOrNull { it.binding == org.opensaml.saml.common.xml.SAMLConstants.SAML2_REDIRECT_BINDING_URI }
            val post = idp.singleSignOnServices.firstOrNull { it.binding == org.opensaml.saml.common.xml.SAMLConstants.SAML2_POST_BINDING_URI }
            val chosen = redirect ?: post ?: return Saml2MetadataImport.Invalid()
            val certificates = idp.keyDescriptors.filter { it.use == null || it.use == org.opensaml.security.credential.UsageType.SIGNING || it.use == org.opensaml.security.credential.UsageType.UNSPECIFIED }
                .flatMap { org.opensaml.xmlsec.keyinfo.KeyInfoSupport.getCertificates(it.keyInfo) }.map { Saml2Certificates.toPem(it) }
            val id = entity.entityID?.takeIf { it.isNotBlank() } ?: return Saml2MetadataImport.Invalid()
            val location = chosen.location?.takeIf { it.isNotBlank() } ?: return Saml2MetadataImport.Invalid()
            if (certificates.isEmpty()) return Saml2MetadataImport.Invalid(SsoSaveError.INVALID_CERTIFICATE)
            Saml2MetadataImport.Imported(id, location, if (redirect != null) "REDIRECT" else "POST", certificates)
        } catch (e: Exception) {
            Saml2MetadataImport.Invalid()
        }
    }

    /**
     * IdP 메타데이터에서 읽은 값으로 발급자, 로그인 주소, 로그인 요청 방식, 서명 인증서를 채운다. 사용 여부와 나머지 설정은 바꾸지 않는다(관리자가 확인한 뒤 켠다).
     */
    @Transactional
    fun applySaml2Metadata(imported: Saml2MetadataImport.Imported, actor: User?): SsoSaveResult {
        SsoAddresses.problem(imported.ssoUrl, allowQuery = true)?.let { return SsoSaveResult.Rejected(it) }
        if (tooLong(imported.entityId, imported.ssoUrl)) return SsoSaveResult.Rejected(SsoSaveError.TOO_LONG)
        val row = saml2Settings.findById(ROW).orElseGet { Saml2SsoSettings() }
        row.idpEntityId = imported.entityId; row.idpSsoUrl = imported.ssoUrl; row.idpSsoBinding = imported.binding; row.idpCertificates = imported.certificatesPem.joinToString("\n"); row.updatedDate = Date()
        saml2Settings.save(row)
        record(actor, mapOf("protocol" to "saml2", "metadata_imported" to true, "idp_entity_id" to imported.entityId, "idp_sso_url" to imported.ssoUrl))
        return SsoSaveResult.Saved(row)
    }

    /** SP 키쌍(RSA 3072, 자체 서명 인증서 5년)을 새로 만든다. 이미 키가 있으면 이전 키로 옮겨 함께 둔다(IdP가 새 인증서를 올릴 때까지, `decisions.md` D-80 21번). */
    @Transactional
    fun generateSpKeys(commonName: String, actor: User?): SsoSaveResult {
        val material = Saml2Certificates.generate(commonName)
        return storeSpKeys(material.privateKeyPem, material.certificatePem, actor, "generated")
    }

    /** 외부에서 만든 SP 키와 인증서(PEM)를 올린다. 짝이 맞아야 한다. 이미 키가 있으면 이전 키로 옮긴다. */
    @Transactional
    fun uploadSpKeys(privateKeyPem: String, certificatePem: String, actor: User?): SsoSaveResult {
        val key = runCatching { Saml2Certificates.parsePrivateKey(privateKeyPem) }.getOrNull()
        val certificate = runCatching { Saml2Certificates.parseCertificate(certificatePem) }.getOrNull()
        if (key == null || certificate == null) return SsoSaveResult.Rejected(SsoSaveError.INVALID_KEY)
        if (!Saml2Certificates.matches(key, certificate)) return SsoSaveResult.Rejected(SsoSaveError.KEY_MISMATCH)
        return storeSpKeys(privateKeyPem.trim() + "\n", certificatePem.trim() + "\n", actor, "uploaded")
    }

    /** 교체 중인 이전 SP 키를 지운다(IdP가 새 인증서로 바꾼 것을 확인한 뒤). */
    @Transactional
    fun removePreviousSpKeys(actor: User?) {
        val row = saml2Settings.findById(ROW).orElse(null) ?: return
        if (row.spPreviousCertificate == null && row.spPreviousPrivateKey == null) return
        row.spPreviousCertificate = null; row.spPreviousPrivateKey = null; row.updatedDate = Date()
        saml2Settings.save(row); record(actor, mapOf("protocol" to "saml2", "sp_keys" to "previous_removed"))
    }

    private fun storeSpKeys(privateKeyPem: String, certificatePem: String, actor: User?, how: String): SsoSaveResult {
        val row = saml2Settings.findById(ROW).orElseGet { Saml2SsoSettings() }
        if (!row.spCertificate.isNullOrBlank()) { row.spPreviousCertificate = row.spCertificate; row.spPreviousPrivateKey = row.spPrivateKey }
        row.spPrivateKey = cipher.encrypt(privateKeyPem.toByteArray()); row.spCertificate = certificatePem; row.spKeyCreatedDate = Date(); row.updatedDate = Date()
        saml2Settings.save(row)
        record(actor, mapOf("protocol" to "saml2", "sp_keys" to how, "sp_fingerprint" to Saml2Certificates.describe(Saml2Certificates.parseCertificate(certificatePem)).fingerprintSha256))
        return SsoSaveResult.Saved(row)
    }

    /** PEM 인증서 글(여러 개)을 읽는다. 하나라도 틀리면 `null`이다. */
    private fun parseCertificates(pem: String): List<java.security.cert.X509Certificate>? {
        if (pem.isBlank()) return emptyList()
        val blocks = Regex("-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----", RegexOption.DOT_MATCHES_ALL).findAll(pem).map { it.value }.toList()
        if (blocks.isEmpty() || pem.replace(Regex("-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----", RegexOption.DOT_MATCHES_ALL), "").isNotBlank()) return null
        return blocks.map { runCatching { Saml2Certificates.parseCertificate(it) }.getOrNull() ?: return null }
    }

    private fun record(actor: User?, details: Map<String, Any?>) = audit.record(
        AuditEvent("site.sso_changed", targetType = "site", details = details, actor = actor?.let { AuditActor(AuditActorType.USER, it.id, it.loginId) })
    )

    /** IdP의 발급자나 로그인 주소가 열보다 길면 `true`이다. */
    private fun tooLong(entityId: String, ssoUrl: String): Boolean = entityId.length > 500 || ssoUrl.length > 1000

    private companion object {
        const val ROW = 1L
        const val MAX_METADATA = 1024 * 1024
        const val DEFAULT_SCOPES = "openid profile email"

        /** 범위 하나에 쓸 수 있는 글자이다(RFC 6749 3.3). */
        val SCOPE = Regex("[\\x21\\x23-\\x5B\\x5D-\\x7E]+")
    }
}
