package dev.yona.domain.oauth2server

import jakarta.persistence.*
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.Date

/**
 * OAuth 인가 한 건이다(추가 개발 항목 X-1, `decisions.md` D-71). 사용자가 앱에 접근을 허용한 기록으로, 인가 코드, 액세스 토큰, 갱신 토큰의 **해시**와 만료, 승인한 범위를 담는다.
 * 토큰 값 자체는 저장하지 않는다(개인용 토큰과 같은 방식). 열은 Spring Authorization Server의 JDBC 저장 구조를 따르되 해시 열이다.
 *
 * @property id 인가 번호(UUID)
 * @property clientRowId 앱의 행 번호(`oauth_client.id`)
 * @property userId 승인한 사용자 번호(소유자 이름의 숫자 값)
 * @property attributes 인가 요청의 속성(JSON). PKCE 값과 요청 내용이 든다
 * @property state 요청의 `state`
 * @property previousRefreshTokenHash 바로 앞에 쓰던 갱신 토큰의 해시이다. 갱신 토큰은 쓸 때마다 바뀌므로, 이 값이 다시 오면 이미 쓴 토큰이 재사용된 것(탈취 의심)이라 인가 전체를 취소한다. 더 앞의 토큰은 토큰에 든 인가 번호로 알아본다
 */
@Entity
@Table(
    name = "oauth_authorization",
    indexes = [
        Index(name = "ix_oauth_authorization_client", columnList = "client_row_id"),
        Index(name = "ix_oauth_authorization_user", columnList = "user_id"),
        Index(name = "ix_oauth_authorization_code", columnList = "code_hash"),
        Index(name = "ix_oauth_authorization_access", columnList = "access_token_hash"),
        Index(name = "ix_oauth_authorization_refresh", columnList = "refresh_token_hash"),
        Index(name = "ix_oauth_authorization_prev_refresh", columnList = "previous_refresh_token_hash")
    ]
)
class OAuthAuthorization(
    @Id @Column(length = 100)
    var id: String? = null,
    @Column(name = "client_row_id")
    var clientRowId: Long? = null,
    @Column(name = "user_id")
    var userId: Long? = null,
    @Column(name = "grant_type", length = 100)
    var grantType: String? = null,
    @Column(name = "authorized_scopes", length = 1000)
    var authorizedScopes: String? = null,
    @Column(length = dev.yona.domain.LONG_TEXT)
    var attributes: String? = null,
    @Column(length = 500)
    var state: String? = null,
    @Column(name = "code_hash", length = 64)
    var codeHash: String? = null,
    @Column(name = "code_issued_date")
    var codeIssuedDate: Date? = null,
    @Column(name = "code_expires_date")
    var codeExpiresDate: Date? = null,
    @Column(name = "code_metadata", length = dev.yona.domain.LONG_TEXT)
    var codeMetadata: String? = null,
    @Column(name = "access_token_hash", length = 64)
    var accessTokenHash: String? = null,
    @Column(name = "access_token_issued_date")
    var accessTokenIssuedDate: Date? = null,
    @Column(name = "access_token_expires_date")
    var accessTokenExpiresDate: Date? = null,
    @Column(name = "access_token_metadata", length = dev.yona.domain.LONG_TEXT)
    var accessTokenMetadata: String? = null,
    @Column(name = "access_token_scopes", length = 1000)
    var accessTokenScopes: String? = null,
    @Column(name = "refresh_token_hash", length = 64)
    var refreshTokenHash: String? = null,
    @Column(name = "refresh_token_issued_date")
    var refreshTokenIssuedDate: Date? = null,
    @Column(name = "refresh_token_expires_date")
    var refreshTokenExpiresDate: Date? = null,
    @Column(name = "refresh_token_metadata", length = dev.yona.domain.LONG_TEXT)
    var refreshTokenMetadata: String? = null,
    @Column(name = "previous_refresh_token_hash", length = 64)
    var previousRefreshTokenHash: String? = null,
    @Column(name = "created_date")
    var createdDate: Date? = null
)

/** 승인 기록 없이 토큰만 받은 인가에서 앱 목록에 필요한 값이다. */
interface IssuedWithoutConsent {
    val clientRowId: Long
    val authorizedScopes: String?
    val createdDate: Date?
}

/** [OAuthAuthorization] 저장소이다. */
interface OAuthAuthorizationRepository : JpaRepository<OAuthAuthorization, String> {

    /** 인가를 쓰기 잠금으로 읽는다. 읽은 뒤 저장할 때까지 다른 요청이 같은 인가를 바꾸거나 지우지 못한다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from OAuthAuthorization a where a.id = :id")
    fun findForUpdate(@Param("id") id: String): OAuthAuthorization?

    /** 인가를 지우고 지운 수를 돌려준다. 동시에 지우는 요청이 있어 이미 없으면 예외 없이 0이다. */
    @Modifying(flushAutomatically = true)
    @Query("delete from OAuthAuthorization a where a.id = :id")
    fun deleteRow(@Param("id") id: String): Int

    fun findByState(state: String): OAuthAuthorization?

    fun findByCodeHash(hash: String): OAuthAuthorization?

    fun findByAccessTokenHash(hash: String): OAuthAuthorization?

    fun findByRefreshTokenHash(hash: String): OAuthAuthorization?

    fun findByPreviousRefreshTokenHash(hash: String): OAuthAuthorization?

    /** 토큰이 없고 [before]보다 오래된 인가(승인 도중에 끝난 요청)를 지운다. */
    @Modifying
    @Query("delete from OAuthAuthorization a where a.accessTokenHash is null and a.refreshTokenHash is null and a.createdDate < :before")
    fun deletePendingBefore(@Param("before") before: Date): Int

    /** 액세스 토큰과 갱신 토큰이 모두 [before]보다 전에 만료된 인가를 지운다. */
    @Modifying
    @Query("delete from OAuthAuthorization a where a.accessTokenExpiresDate < :before and (a.refreshTokenExpiresDate is null or a.refreshTokenExpiresDate < :before)")
    fun deleteExpiredBefore(@Param("before") before: Date): Int

    /** 사용자가 승인 기록 없이 토큰만 받은 앱의 인가이다. 최근에 만든 순서이고 목록에 필요한 열만 읽는다. */
    @Query(
        "select a.clientRowId as clientRowId, a.authorizedScopes as authorizedScopes, a.createdDate as createdDate from OAuthAuthorization a where a.userId = :userId and a.accessTokenHash is not null and a.clientRowId is not null " +
            "and not exists (select c.id from OAuthConsent c where c.userId = a.userId and c.clientRowId = a.clientRowId) order by a.createdDate desc, a.id desc"
    )
    fun findIssuedWithoutConsent(@Param("userId") userId: Long): List<IssuedWithoutConsent>

    @Modifying
    @Query("delete from OAuthAuthorization a where a.clientRowId = :clientRowId")
    fun deleteByClient(@Param("clientRowId") clientRowId: Long): Int

    @Modifying
    @Query("delete from OAuthAuthorization a where a.userId = :userId")
    fun deleteByUser(@Param("userId") userId: Long): Int

    @Modifying
    @Query("delete from OAuthAuthorization a where a.userId = :userId and a.clientRowId = :clientRowId")
    fun deleteByUserAndClient(@Param("userId") userId: Long, @Param("clientRowId") clientRowId: Long): Int
}

/**
 * 사용자가 앱에 승인한 범위이다(X-1, D-71). 같은 앱이 이미 허용한 범위만 다시 요청하면 승인 화면을 건너뛰는 데 쓴다.
 *
 * @property clientRowId 앱의 행 번호
 * @property userId 사용자 번호
 * @property scopes 승인한 범위(쉼표로 이음)
 */
@Entity
@Table(
    name = "oauth_consent",
    uniqueConstraints = [UniqueConstraint(name = "uq_oauth_consent", columnNames = ["client_row_id", "user_id"])],
    indexes = [Index(name = "ix_oauth_consent_user", columnList = "user_id")]
)
class OAuthConsent(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    @Column(name = "client_row_id")
    var clientRowId: Long? = null,
    @Column(name = "user_id")
    var userId: Long? = null,
    @Column(length = 1000)
    var scopes: String? = null,
    @Column(name = "created_date")
    var createdDate: Date? = null
)

/** 앱 하나와 그 앱을 승인한 조직 구성원 수이다. */
interface ClientMembers {
    val clientRowId: Long
    val members: Long
}

/** [OAuthConsent] 저장소이다. */
interface OAuthConsentRepository : JpaRepository<OAuthConsent, Long> {

    fun findByClientRowIdAndUserId(clientRowId: Long, userId: Long): OAuthConsent?

    /** 조직 구성원이 승인한 앱마다 승인한 구성원 수를 센다(조직 정책 화면의 후보, X-39). */
    @Query("select c.clientRowId as clientRowId, count(distinct c.userId) as members from OAuthConsent c where c.clientRowId is not null and c.userId in (select u.user.id from OrganizationUser u where u.organization.id = :organizationId) group by c.clientRowId")
    fun countMembersByClient(@Param("organizationId") organizationId: Long): List<ClientMembers>

    /** 조직 구성원 가운데 앱을 승인한 사람이 있으면 `true`이다. */
    @Query("select count(c) > 0 from OAuthConsent c where c.clientRowId = :clientRowId and c.userId in (select u.user.id from OrganizationUser u where u.organization.id = :organizationId)")
    fun existsByMember(@Param("organizationId") organizationId: Long, @Param("clientRowId") clientRowId: Long): Boolean

    fun countByClientRowId(clientRowId: Long): Long

    fun findByUserIdOrderByCreatedDateDescIdDesc(userId: Long): List<OAuthConsent>

    @Modifying
    @Query("delete from OAuthConsent c where c.clientRowId = :clientRowId")
    fun deleteByClient(@Param("clientRowId") clientRowId: Long): Int

    @Modifying
    @Query("delete from OAuthConsent c where c.userId = :userId")
    fun deleteByUser(@Param("userId") userId: Long): Int

    @Modifying
    @Query("delete from OAuthConsent c where c.userId = :userId and c.clientRowId = :clientRowId")
    fun deleteByUserAndClient(@Param("userId") userId: Long, @Param("clientRowId") clientRowId: Long): Int
}
