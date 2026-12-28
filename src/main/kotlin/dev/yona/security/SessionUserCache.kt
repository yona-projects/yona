package dev.yona.security

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

/**
 * 로그인한 사용자를 서버에 기억하는 캐시이다. v1.6 `CacheStore.yonaUsers`(`app/utils/CacheStore.java`, 최대 2000명)의 대응이다.
 *
 * v1.6은 세션 쿠키에 사용자 번호만 담고 사용자 객체는 이 캐시에서 찾아, 캐시에 없는 사용자의 세션은 무효였고 권한 판정도 로그인 동안 기억했다(R-106). **지금은 둘 다 아니다.**
 *
 * - 세션이 유효한지는 [YonaAuthenticationFilter]가 요청마다 데이터베이스의 계정 상태와 비밀번호로 정한다. 이 캐시에 없는 사용자는 다시 넣을 뿐이므로, **[invalidate]로는 세션을 끊지 못한다.**
 * - 권한 판정은 [SessionPermissions]가 요청 하나 안에서만 기억한다. 이 캐시의 항목이 가진 기억([memoOf])을 읽는 운영 코드는 없다.
 *
 * 남은 쓰임은 v1.6이 항목을 새로 만들던 시점([remember])의 기록과 적중 지표([bindMetrics])뿐이다.
 *
 * API 토큰으로 식별한 사용자는 v1.6에서도 요청마다 DB에서 새로 읽으므로 이 캐시를 거치지 않는다.
 *
 * @param maximumSize 기억할 최대 사용자 수이다. v1.6 `MAXIMUM_CACHED_YONA_USER_ENTRY`와 같은 2000이다.
 */
@Component
class SessionUserCache(maximumSize: Long = MAXIMUM_ENTRIES) {

    private val entries: Cache<Long, SessionUserMemo> = Caffeine.newBuilder().maximumSize(maximumSize).recordStats().build()

    /** 적중 지표(`cache.gets{cache=[name]}` 등)를 [registry]에 등록한다(X-10 C5d). */
    fun bindMetrics(registry: io.micrometer.core.instrument.MeterRegistry, name: String) {
        io.micrometer.core.instrument.binder.cache.CaffeineCacheMetrics.monitor(registry, entries, name)
    }

    /** 사용자를 새로 기억한다. 이미 있으면 항목을 교체해 기억한 판정을 비운다 (v1.6 `CacheStore.yonaUsers.put`). */
    fun remember(userId: Long) {
        entries.put(userId, SessionUserMemo())
    }

    /** 사용자를 잊는다 (v1.6 `CacheStore.yonaUsers.invalidate`). 세션은 끊기지 않고 다음 요청에서 다시 기억된다. */
    fun invalidate(userId: Long) {
        entries.invalidate(userId)
    }

    /** 사용자가 기억되어 있으면 `true`이다. */
    fun contains(userId: Long): Boolean = entries.getIfPresent(userId) != null

    /** 사용자의 판정 기억이다. 기억되어 있지 않으면 `null`이다. */
    fun memoOf(userId: Long): SessionUserMemo? = entries.getIfPresent(userId)

    /** 밀려난 항목을 즉시 정리한다. 시험에서 최대 개수 동작을 확인할 때 쓴다. */
    fun cleanUp() {
        entries.cleanUp()
    }

    companion object {
        /** 기억할 최대 사용자 수이다 (v1.6 `CacheStore.MAXIMUM_CACHED_YONA_USER_ENTRY`). */
        const val MAXIMUM_ENTRIES = 2000L
    }
}

/**
 * 한 사용자에 대해 처음 계산한 권한 판정을 기억한다. v1.6 `User`의 `siteManager`, `projectManagerMemo`, `orgMembersMemo` 필드에 해당한다.
 *
 * 프로젝트 멤버 여부(`isMemberOf(Project)`)는 v1.6에서도 기억하지 않으므로 여기에 두지 않는다.
 */
class SessionUserMemo {

    @Volatile
    private var siteManager: Boolean? = null
    private val projectManagers = ConcurrentHashMap<Long, Boolean>()
    private val orgMembers = ConcurrentHashMap<String, Boolean>()

    /** 사이트 관리자 여부이다. 처음 부를 때만 [compute]로 계산한다. */
    fun siteManager(compute: () -> Boolean): Boolean = siteManager ?: compute().also { siteManager = it }

    /** 프로젝트 매니저 여부이다. 프로젝트마다 처음 부를 때만 [compute]로 계산한다. */
    fun projectManager(projectId: Long, compute: () -> Boolean): Boolean =
        projectManagers[projectId] ?: compute().also { projectManagers[projectId] = it }

    /** 조직의 해당 역할 소속 여부이다. (조직, 역할)마다 처음 부를 때만 [compute]로 계산한다. */
    fun orgMember(organizationId: Long, roleType: String, compute: () -> Boolean): Boolean {
        val key = "$organizationId:$roleType"
        return orgMembers[key] ?: compute().also { orgMembers[key] = it }
    }
}
