package dev.yona.security

import java.util.concurrent.ConcurrentHashMap

/**
 * 한 사용자에 대해 처음 계산한 권한 판정을 요청 하나 동안 기억한다([SessionPermissions]). v1.6 `User`의 `siteManager`, `projectManagerMemo`, `orgMembersMemo` 필드에 해당한다.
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
