package dev.yona.domain.upgrade

import dev.yona.domain.apitoken.ApiTokenService
import dev.yona.domain.apitoken.ScopeColumnMigrator
import dev.yona.domain.enumeration.State
import dev.yona.domain.project.ReviewerSettingMigration
import dev.yona.domain.pullrequest.PullRequestReviewBackfill
import dev.yona.domain.pullrequest.PullRequestStartup
import jakarta.persistence.EntityManager
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * v1.6 데이터베이스를 이어받을 때 필요한 데이터 보정 네 가지와, 이전 빌드로 만든 DB의 범위 문자열 이관, 설정 파일의 LDAP 이관을 한 번에 돌리는 이관이다. 서버를 시작할 때 자동으로 돌지 않으므로
 * 서버를 끈 상태에서 이관 명령(`--yona.migrate=v16`, [V16MigrationCommand])으로 실행한다. 사이트 데이터 가져오기는 가져온 직후 같은 보정을 계속 돌린다.
 *
 * 여섯 가지 모두 몇 번을 돌려도 결과가 같다(멱등). 순서는 다음과 같고, 뒤 단계가 앞 단계의 결과를 쓰므로 바꾸면 안 된다.
 *
 * 1. 범위 문자열 이관: 이전 빌드가 쉼표로 이은 문자열로 저장한 토큰 범위를 범위 행으로 옮긴다([ScopeColumnMigrator], D-126). 옛 토큰 이관(3번)보다 먼저 돌아야 한다.
 * 2. 풀 리퀘스트 번호 정리: 번호가 빈 요청에 번호를 붙이고 `REJECTED`를 `CLOSED`로 바꾼다([PullRequestStartup], v1.6 `PullRequest.onStart`).
 * 3. 옛 사용자 토큰 이관: `n4user.token`을 해시해 `api_token` 행으로 옮긴다([ApiTokenService.migrateLegacyTokens], 추가 개발 항목 X-5).
 * 4. 리뷰어 설정 이관: 프로젝트별 리뷰어 수 설정을 브랜치별 규칙 묶음으로 옮긴다([ReviewerSettingMigration], X-33, X-34).
 * 5. 승인 리뷰 채우기: 승인 집합에만 있는 승인에 리뷰를 만들고, 새 규칙으로 병합 요건을 잃은 요청을 안내한다([PullRequestReviewBackfill], X-12).
 *    안내는 4번이 만든 규칙 묶음을 보므로 4번 뒤에 돌아야 한다(이전에는 시작할 때 리뷰어 설정 이관이 먼저 돌았다).
 * 6. LDAP 사이트 설정 이관: 설정 파일로 켜 둔 LDAP을 사이트 설정(`ldap_settings`)으로 옮긴다([LdapSettingsMigration], D-82). 다른 단계와 겹치지 않는다.
 */
@Component
class V16DataMigration(
    private val pullRequests: PullRequestStartup,
    private val apiTokens: ApiTokenService,
    private val scopeColumns: ScopeColumnMigrator,
    private val reviewerSettings: ReviewerSettingMigration,
    private val approvals: PullRequestReviewBackfill,
    private val ldap: LdapSettingsMigration,
    private val entityManager: EntityManager
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 이관 결과이다. 건수는 이번 실행에서 바꾼 수이며, 이미 이관된 데이터에서는 모두 0이다.
     *
     * @property scopeRowsMoved 문자열에서 범위 행으로 옮긴 토큰과 기기 인증 요청 수
     * @property tokensMigrated 새 구조로 옮긴 옛 사용자 토큰 수
     * @property reviewerSettingsMigrated 규칙 묶음으로 옮긴 프로젝트 수
     * @property approvalsCreated 새로 만든 승인 리뷰 수
     * @property noticesSent 병합 요건을 잃어 안내한 열린 풀 리퀘스트 수
     * @property ldapSettingsMigrated 설정 파일의 LDAP을 사이트 설정으로 옮긴 수(0 또는 1)
     */
    data class Result(
        val scopeRowsMoved: Int, val tokensMigrated: Int, val reviewerSettingsMigrated: Int, val approvalsCreated: Int, val noticesSent: Int, val ldapSettingsMigrated: Int = 0
    )

    /**
     * 아직 이관하지 않은 데이터의 건수이다.
     *
     * @property pullRequests 번호가 비었거나 `REJECTED` 상태인 풀 리퀘스트 수
     * @property legacyTokens 새 구조로 옮기기 전의 사용자 토큰 수
     * @property reviewerSettings 리뷰어 수 설정이 켜진 채 남은 프로젝트 수
     * @property missingApprovals 승인 집합에만 있고 승인 리뷰가 없는 행 수
     * @property scopeColumns 아직 문자열로 남은 토큰과 기기 인증 요청의 범위 수
     * @property ldapSettings 설정 파일로 켜 두었지만 사이트 설정으로 옮기지 않은 LDAP 수(0 또는 1)
     */
    data class Pending(
        val pullRequests: Long, val legacyTokens: Long, val reviewerSettings: Long, val missingApprovals: Long, val scopeColumns: Long = 0, val ldapSettings: Long = 0
    ) {
        /** 모든 항목의 합이다. 0이면 이관할 것이 없다. */
        val total: Long get() = pullRequests + legacyTokens + reviewerSettings + missingApprovals + scopeColumns + ldapSettings
    }

    /** 여섯 단계를 정해진 순서로 돌리고 바꾼 건수를 돌려준다. 하나가 실패하면 전부 되돌린다. */
    @Transactional
    fun migrate(): Result {
        val scopes = scopeColumns.migrate()
        pullRequests.regulate()
        val tokens = apiTokens.migrateLegacyTokens()
        val settings = reviewerSettings.migrate()
        val created = approvals.backfill()
        val notices = approvals.noticeIgnoredAuthorApprovals()
        val ldapMoved = ldap.migrate()
        log.info("Migrated v1.6 data: scopeRows={}, tokens={}, reviewerSettings={}, approvalReviews={}, notices={}, ldapSettings={}", scopes, tokens, settings, created, notices, ldapMoved)
        return Result(scopes, tokens, settings, created, notices, ldapMoved)
    }

    /** 이관하지 않은 데이터의 건수를 센다. 아무것도 바꾸지 않는다. */
    @Transactional(readOnly = true)
    fun pending(): Pending {
        fun count(jpql: String, vararg params: Pair<String, Any>): Long =
            entityManager.createQuery(jpql, java.lang.Long::class.java).also { q -> params.forEach { (k, v) -> q.setParameter(k, v) } }.singleResult.toLong()
        return Pending(
            pullRequests = count("select count(p) from PullRequest p where p.number is null or p.state = :rejected", "rejected" to State.REJECTED),
            legacyTokens = count("select count(u) from User u where u.token is not null and u.token <> ''"),
            reviewerSettings = count("select count(p) from Project p where p.isUsingReviewerCount = true"),
            missingApprovals = approvals.countMissing(),
            scopeColumns = scopeColumns.pending(),
            ldapSettings = ldap.pending()
        )
    }
}
