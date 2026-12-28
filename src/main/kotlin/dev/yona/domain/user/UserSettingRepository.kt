package dev.yona.domain.user

import org.springframework.data.jpa.repository.JpaRepository

/** 사용자 설정 저장소이다. */
interface UserSettingRepository : JpaRepository<UserSetting, Long> {

    /**
     * 사용자의 설정을 조회한다. 설정을 한 번도 저장하지 않았으면 `null`이다 (v1.6 `UserSetting.findByUser`).
     * 사용자마다 한 행만 두는 제약이 스키마에 없어 처음 저장하는 요청이 겹치면 행이 둘이 될 수 있으므로 항상 먼저 만든 행을 쓴다.
     */
    fun findByUserId(userId: Long): UserSetting? = findFirstByUserIdOrderById(userId)

    /** 사용자의 설정 중 먼저 만든 행이다. */
    fun findFirstByUserIdOrderById(userId: Long): UserSetting?
}
