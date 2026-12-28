package dev.yona.domain.user

import org.springframework.data.jpa.repository.JpaRepository

/** 사용자의 보조 이메일 저장소이다. */
interface EmailRepository : JpaRepository<Email, Long> {

    /** 이메일 주소와 인증 여부가 같은 행이 있는지 확인한다 (v1.6 `Email.exists`). */
    fun existsByEmailIgnoreCaseAndValid(email: String, valid: Boolean): Boolean

    /** [userId]가 아닌 사용자의 보조 이메일인지 인증 여부와 관계없이 확인한다. */
    fun existsByEmailIgnoreCaseAndUserIdNot(email: String, userId: Long): Boolean

    /** 이메일 주소와 인증 여부가 같은 행을 조회한다. */
    fun findByEmailIgnoreCaseAndValid(email: String, valid: Boolean): List<Email>

    /** 소문자로 바꾼 주소가 [addresses]에 있는 인증된 보조 이메일이다. */
    @org.springframework.data.jpa.repository.Query("select e from Email e where lower(e.email) in :addresses and e.valid = true order by e.id")
    fun findValidByLowerEmailIn(addresses: Collection<String>): List<Email>

    /** 행을 쓰기 잠금으로 읽는다. 이미 지워졌으면 `null`이다. 영속성 컨텍스트에 이미 있는 엔티티의 값은 새로 고치지 않는다. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select e from Email e where e.id = :id")
    fun lockById(id: Long): Email?

    /**
     * [address]를 추가만 하고 인증하지 않은 행을 누구의 것이든 지운다(대소문자 무시). 읽어서 엔티티로 지우면 그 사이 다른 요청이 먼저 지운 행에서 실패하므로 삭제문으로 지운다.
     * 번호는 잠그지 않는 조회로 먼저 찾는다. 주소를 삭제문의 조건으로 쓰면 색인을 쓰지 못해 MariaDB, MySQL, MSSQL이 관계없는 행까지 잠그며 훑고, 자기 행을 쥔 두 요청이 교착된다.
     */
    fun deleteUnverified(address: String) {
        val ids = findUnverifiedIds(address)
        if (ids.isNotEmpty()) deleteUnverifiedByIds(ids)
    }

    /** [deleteUnverified]가 지울 행의 번호이다. */
    @org.springframework.data.jpa.repository.Query("select e.id from Email e where lower(e.email) = lower(:address) and e.valid = false")
    fun findUnverifiedIds(address: String): List<Long>

    /** [ids] 가운데 아직 인증하지 않은 행을 지운다. 바꾼 것을 먼저 쓰고 지운다. */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("delete from Email e where e.id in :ids and e.valid = false")
    fun deleteUnverifiedByIds(ids: Collection<Long>): Int

    /** 사용자의 보조 이메일을 조회한다. */
    fun findByUserIdOrderById(userId: Long): List<Email>
}

/** 가입 인증 정보 저장소이다. */
interface UserVerificationRepository : JpaRepository<UserVerification, Long> {

    /** 로그인 ID와 인증 코드가 모두 맞는 인증 정보를 조회한다 (v1.6 `UserVerification.findbyLoginIdAndVerificationCode`). */
    fun findFirstByLoginIdAndVerificationCode(loginId: String, verificationCode: String): UserVerification?
}

/** 소셜 로그인 자격 증명 저장소이다. */
interface UserCredentialRepository : JpaRepository<UserCredential, Long> {

    /** 사용자의 자격 증명을 조회한다 (v1.6 `UserCredential.findByUserId`). */
    fun findByUserId(userId: Long): List<UserCredential>

    /**
     * 제공자와 제공자 쪽 사용자 ID로 연결된 활성 자격 증명을 찾는다 (v1.6 `UserCredential.findByAuthUserIdentity`). SAML과 OIDC의 사용자 ID는 대소문자를
     * 구별하므로, 데이터베이스의 정렬 규칙이 대소문자를 무시해도 그대로 같은 것만 돌려준다. 그렇지 않으면 남의 계정으로 로그인된다.
     */
    fun findActiveByProvider(providerKey: String, providerUserId: String): List<UserCredential> =
        findLinksByProvider(providerKey, providerUserId).filter { it.providerUserId == providerUserId }.mapNotNull { it.userCredential }

    /** [userId]의 활성 연결 가운데 [providerKey]로 맺은 것에 적힌 이메일이다. 오래된 것부터이고 이메일이 없는 것은 뺀다. */
    @org.springframework.data.jpa.repository.Query("select c.email from LinkedAccount a join a.userCredential c where c.user.id = :userId and c.active = true and a.providerKey = :providerKey and c.email is not null order by c.id")
    fun findLinkedEmails(providerKey: String, userId: Long): List<String>

    /** [findActiveByProvider]의 질의이다. 사용자 ID의 대소문자까지 같은지는 확인하지 않는다. */
    @org.springframework.data.jpa.repository.Query(
        "select a from LinkedAccount a join fetch a.userCredential c where c.active = true and a.providerKey = :providerKey and a.providerUserId = :providerUserId order by c.id"
    )
    fun findLinksByProvider(providerKey: String, providerUserId: String): List<LinkedAccount>
}

/** 소셜 로그인 제공자별 연결 계정 저장소이다. */
interface LinkedAccountRepository : JpaRepository<LinkedAccount, Long> {

    /** 자격 증명에 연결된 계정을 조회한다. */
    fun findByUserCredentialId(userCredentialId: Long): List<LinkedAccount>

    /** [userIds] 가운데 SSO(`sso-`로 시작하는 제공자)로 연결된 사용자의 번호이다. */
    @org.springframework.data.jpa.repository.Query("select distinct u.id from LinkedAccount a join a.userCredential c join c.user u where u.id in :userIds and a.providerKey like 'sso-%'")
    fun findSsoUserIds(userIds: Collection<Long>): List<Long>
}
