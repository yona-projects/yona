package dev.yona.domain.user

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

/** 사이트 관리자 저장소이다. */
interface SiteAdminRepository : JpaRepository<SiteAdmin, Long> {

    /** 사용자가 사이트 관리자로 등록되어 있는지 확인한다 (v1.6 `SiteAdmin.exists`). */
    fun existsByAdminId(userId: Long): Boolean

    /** 사이트 관리자로 등록된 모든 사용자의 번호이다. */
    @Query("select sa.admin.id from SiteAdmin sa")
    fun findAllAdminIds(): List<Long>

    /** [userIds] 가운데 사이트 관리자로 등록된 사용자의 번호를 조회한다. */
    @Query("select sa.admin.id from SiteAdmin sa where sa.admin.id in :userIds")
    fun findAdminIds(userIds: Collection<Long>): List<Long>

    /** [userId]와 상태가 [excluded]인 사용자를 뺀 사이트 관리자 수를 센다. */
    @Query("select count(distinct sa.admin.id) from SiteAdmin sa where sa.admin.id <> :userId and (sa.admin.state is null or sa.admin.state not in :excluded)")
    fun countOthers(userId: Long, excluded: Collection<dev.yona.domain.enumeration.UserState>): Long
}
