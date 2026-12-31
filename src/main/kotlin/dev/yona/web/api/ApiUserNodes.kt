package dev.yona.web.api

import dev.yona.access.MembershipConditions
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.domain.user.UserDisplay
import dev.yona.security.AvatarService
import dev.yona.web.HttpPreference
import jakarta.persistence.EntityManager
import jakarta.servlet.http.HttpServletRequest
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Component

/**
 * 자동 완성 API가 함께 쓰는 사용자 후보 검색과 JSON 노드 구성이다. v1.6 `IssueApi`의 `getUserExpressionList`, `addUserToUsers`,
 * `addUserToUsersWithCustomName`, `gatheringUsersFromExpressionList`에 해당한다.
 */
@Component
class ApiUserNodes(
    private val avatars: AvatarService,
    private val entityManager: EntityManager,
    private val messages: MessageSource
) {

    /**
     * 활성 사용자를 로그인 ID, 이름, 영문 이름에서 찾는다. [type]이 있으면 그 항목이 [query]와 같은 사용자만이다. 자판을 누를 때마다 부르므로 보여 줄 [MAX_FETCH_USERS]명까지만 읽고
     * 전체 수는 따로 센다(v1.6 `setMaxRows`).
     */
    fun search(query: String, type: String?): Found<User> = search(query, type, "", emptyMap())

    /**
     * [search]와 같이 찾되 [project]의 담당자가 될 수 있는 사용자만이다. 공개 프로젝트는 누구나 되고, 그 밖에는 구성원과 읽기 이상의 팀으로 들어온 사람과 조직 구성원만 된다. 비공개 프로젝트의 조직 구성원은 조직 관리자만이고,
     * [siteManager]는 보는 사람이 사이트 관리자일 때 그 사람이며 구성원이 아니어도 된다. 검색하기 전의 목록([dev.yona.domain.issue.IssueListService.assignableUsers])과 같다(I-536, I-575).
     * v1.6은 전체 사용자에서 앞의 [MAX_FETCH_USERS]명을 고른 뒤 구성원을 걸러, 뒤에 가입한 구성원은 이름을 정확히 넣어도 나오지 않고 전체 수에 구성원이 아닌 사람까지 셌다.
     */
    fun searchCandidates(project: Project, query: String, type: String?, siteManager: User? = null): Found<User> {
        if (project.isPublic()) return search(query, type)
        val projectId = requireNotNull(project.id)
        val inProject = MembershipConditions.readableBy("u", "projectId", withSiteManagers = false) + siteManager?.let { " or u.id = ${it.id}" }.orEmpty()
        val organizationId = project.organization?.id ?: return search(query, type, " and ($inProject)", mapOf("projectId" to projectId))
        return search(
            query, type, " and ($inProject or ${MembershipConditions.belongsTo("u", "organizationId", "adminRole".takeIf { project.isPrivate() })})",
            mapOf("projectId" to projectId, "organizationId" to organizationId) + if (project.isPrivate()) mapOf("adminRole" to dev.yona.domain.enumeration.RoleType.ORG_ADMIN.id) else emptyMap()
        )
    }

    /** [narrowing]은 `u`에 더할 조건(` and ...`)이고 [parameters]는 그 조건의 값이다. */
    private fun search(query: String, type: String?, narrowing: String, parameters: Map<String, Any>): Found<User> {
        val where = if (type.isNullOrBlank()) {
            "(lower(u.loginId) like lower(concat('%', :q, '%')) escape '\\' or lower(u.name) like lower(concat('%', :q, '%')) escape '\\' or lower(u.englishName) like lower(concat('%', :q, '%')) escape '\\')"
        } else {
            val field = TYPES[type] ?: return Found(emptyList(), 0)
            "u.$field = :q"
        }
        val value = if (type.isNullOrBlank()) dev.yona.util.LikeEscape.escape(query) else query
        return found("User u where u.state = :state and $where$narrowing", "u", User::class.java, mapOf<String, Any>("state" to UserState.ACTIVE, "q" to value) + parameters)
    }

    /** 이름에 [query]가 들어 있는 공개 프로젝트를 번호 순서로 [MAX_FETCH_USERS]개까지 찾는다. */
    fun searchPublicProjects(query: String): Found<Project> = found(
        "Project p where p.projectScope = :scope and lower(p.name) like lower(concat('%', :q, '%')) escape '\\'", "p", Project::class.java,
        mapOf("scope" to dev.yona.domain.enumeration.ProjectScope.PUBLIC, "q" to dev.yona.util.LikeEscape.escape(query))
    )

    /** 검색 결과의 앞부분과 조건에 맞는 전체 수이다. */
    class Found<T>(val items: List<T>, val total: Long)

    private fun <T : Any> found(from: String, alias: String, type: Class<T>, parameters: Map<String, Any>): Found<T> {
        val items = entityManager.createQuery("select $alias from $from order by $alias.id", type).also { q -> parameters.forEach { (k, v) -> q.setParameter(k, v) } }.setMaxResults(MAX_FETCH_USERS).resultList
        // 한 쪽을 다 채우지 못했으면 그것이 전부이다
        if (items.size < MAX_FETCH_USERS) return Found(items, items.size.toLong())
        return Found(items, entityManager.createQuery("select count($alias) from $from", java.lang.Long::class.java).also { q -> parameters.forEach { (k, v) -> q.setParameter(k, v) } }.singleResult.toLong())
    }

    /** 사용자 노드를 이미 같은 노드가 없을 때만 덧붙인다. */
    fun userNode(user: User, viewer: User?, nodes: MutableList<Map<String, Any?>>) {
        val node = linkedMapOf<String, Any?>(
            "loginId" to user.loginId, "name" to UserDisplay.of(user, viewer?.lang), "pureNameOnly" to UserDisplay.pureName(user, viewer?.lang),
            "avatarUrl" to avatars.avatarUrl(user), "type" to "user"
        )
        if (node !in nodes) nodes += node
    }

    /**
     * 담당자 상자가 이미 정해진 담당자의 이름과 사진을 물을 때(`type=loginId`)의 답이다. [found] 가운데 아이디가 정확히 [query]인 사람을 앞에 둔다. [assigned]에 있으면 잠긴 계정처럼 더 고를 수 없는
     * 사람이어도 넣는다. 화면은 첫 사람을 쓴다(I-642).
     */
    fun exactFirst(found: List<User>, assigned: () -> List<User>, query: String, type: String?): List<User> {
        if (type != "loginId") return found
        val exact = found.firstOrNull { it.loginId == query } ?: assigned().firstOrNull { it.loginId == query } ?: return found
        return listOf(exact) + found.filter { it.id != exact.id }
    }

    /** 이름을 바꿔 보여 주는 노드이다("나에게 할당" 등). 아바타는 비운다. */
    fun customNode(loginId: String?, name: String, nodes: MutableList<Map<String, Any?>>) {
        val node = linkedMapOf<String, Any?>("loginId" to loginId, "name" to name, "avatarUrl" to "")
        if (node !in nodes) nodes += node
    }

    /** `Accept`에 JSON이 들어 있는지 본다. */
    fun acceptsJson(request: HttpServletRequest): Boolean = HttpPreference.acceptsType(request.getHeader(HttpHeaders.ACCEPT), "application/json")

    /** 현재 언어의 메시지이다. 없으면 키 그대로이다. */
    fun message(key: String): String = messages.getMessage(key, null, key, LocaleContextHolder.getLocale()) ?: key

    /** JSON 본문 응답이다. */
    fun json(body: Any): ResponseEntity<*> = ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body)

    companion object {
        /** 화면의 자동 완성 입력란이 한 번에 보여 주는 개수와 같다 (v1.6 `UserApp.MAX_FETCH_USERS`). */
        const val MAX_FETCH_USERS = 10

        /** `type`으로 지정할 수 있는 항목이다. 화면은 `loginId`만 쓴다([decisions.md] A-24). */
        val TYPES = mapOf("loginId" to "loginId", "name" to "name", "email" to "email", "englishName" to "englishName")
    }
}
