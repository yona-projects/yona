package dev.yona.domain.notification

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.OrganizationUserRepository
import dev.yona.domain.project.ProjectService
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.team.Team
import dev.yona.domain.team.TeamRepository
import dev.yona.domain.team.TeamUserRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.SessionPermissions
import dev.yona.markdown.AutoLinkRenderer
import dev.yona.markdown.MarkdownRenderer
import org.jsoup.Jsoup
import org.jsoup.nodes.TextNode
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 멘션 기록 저장소이다. */
interface MentionRepository : JpaRepository<Mention, Long> {

    /** 글이나 댓글에 걸린 멘션을 찾는다. */
    fun findByResourceTypeAndResourceId(resourceType: ResourceType, resourceId: String): List<Mention>
}

/**
 * 본문의 `@멘션`을 읽어 멘션 기록(`mention`)을 맞춘다. v1.6 `NotificationEvent.getMentionedUsers`와
 * `Mention.update`(`app/models/NotificationEvent.java:1518-1580`, `app/models/Mention.java`)에 해당한다.
 *
 * `@아이디`는 그 사용자, `@조직이름`은 조직 구성원 모두, `@소유자/프로젝트`는 프로젝트 구성원 모두, `@조직/팀`은 팀 구성원 모두를 뜻한다(팀은 X-44). 이름을 읽는 규칙은 [MentionNames]에 있다.
 * 코드 안의 이름은 링크가 되지 않는 것처럼 부르지도 않는다(D-172. v1.6은 불렀다). 알림을 끈 팀은 아무도 부르지 않는다. 글을 읽을 수 없는 사람은 여기서 거르지 않고 [NotificationEvents]가 알림을 저장하기 직전에 거른다.
 */
@Service
class MentionService(
    private val mentions: MentionRepository,
    private val users: UserRepository,
    private val organizations: OrganizationRepository,
    private val organizationUsers: OrganizationUserRepository,
    private val projectService: ProjectService,
    private val projectUsers: ProjectUserRepository,
    private val teams: TeamRepository,
    private val teamUsers: TeamUserRepository,
    private val permissions: SessionPermissions,
    private val accessControl: AccessControl,
    private val markdown: MarkdownRenderer
) {

    /** 묶음의 구성원을 볼 수 있는지 따질 사람이다. [user]가 `null`이면 로그인하지 않은 사람이다. */
    private class Viewer(val user: User?)

    /**
     * [body]에서 멘션된 사용자를 나온 순서대로 모은다. 없는 이름은 건너뛴다. 같은 멘션은 한 번만 찾고 사용자, 조직, 팀은 한꺼번에 조회한다.
     * 서로 다른 멘션은 앞에서부터 [MAX_MENTIONS]개까지만 본다. 본문 하나로 질의를 끝없이 일으키지 못하게 하기 위해서이다.
     */
    @Transactional(readOnly = true)
    fun mentionedUsers(body: String): Set<User> = resolve(body, null)

    /**
     * [mentionedUsers]와 같지만 [viewer]가 구성원을 볼 수 없는 묶음은 펼치지 않는다: 속하지 않은 조직과 그 팀, 읽을 수 없는 프로젝트. 멘션된 사람을 화면에 보여 줄 때 쓴다. 그러지 않으면
     * 이름을 넣어 보는 것만으로 비공개 프로젝트와 조직의 구성원을 알 수 있다(로드맵 I-73).
     */
    @Transactional(readOnly = true)
    fun mentionedUsersVisibleTo(viewer: User?, body: String): Set<User> = resolve(body, Viewer(viewer))

    /**
     * [bodies]를 미리 변환해 [MarkdownRenderer]의 캐시에 둔다. 부른 사람을 읽으려면 본문을 변환해야 하는데 본문에 따라 몇 초가 걸릴 수 있다. 번호를 매기거나 풀 리퀘스트를 바꾸려고 행을 잠그기 **전에** 불러, 그동안
     * 같은 프로젝트의 다른 요청이 기다리지 않게 한다(I-311).
     */
    fun prepare(vararg bodies: String?) = bodies.forEach { if (it != null) wordsIn(it) }

    private fun resolve(body: String, viewer: Viewer?): Set<User> {
        val words = wordsIn(body).distinct().take(MAX_MENTIONS).associateWith { MentionNames.candidates(it) }
        val names = words.values.flatten().distinct()
        if (names.isEmpty()) return emptySet()
        val lower = names.map { it.lowercase() }.distinct()
        val userOf = users.lookupByLoginIds(names)
        val organizationIds = lower.chunked(IN_LIMIT).flatMap { organizations.findAllByLowerNames(it) }.associate { it.name?.lowercase() to requireNotNull(it.id) }
        val teamOf = teamsNamed(lower.filter { '/' in it })
        val teamMembers = teamOf.values.filter { it.notificationsEnabled != false }.mapNotNull { it.id }.chunked(IN_LIMIT).flatMap { teamUsers.findOfTeams(it) }.groupBy({ it.team?.id }, { requireNotNull(it.user) })
        fun inOrganization(id: Long?) = viewer == null || permissions.siteManager(viewer.user?.id) || permissions.belongsToOrganization(viewer.user?.id, id)

        /** [name]이 가리키는 사람이다. 그런 이름이 없으면 `null`이고, 있지만 부를 사람이 없으면 비어 있다. */
        fun people(name: String): List<User>? {
            teamOf[name.lowercase()]?.let { team -> return if (inOrganization(team.organization?.id)) teamMembers[team.id].orEmpty() else emptyList() }
            if ('/' in name) return projectService.findByOwnerAndProjectName(name.substringBeforeLast("/"), name.substringAfterLast("/"))?.let { project ->
                if (viewer != null && !accessControl.isAllowed(viewer.user, project.asResource(), Operation.READ)) emptyList() else projectUsers.findMembers(requireNotNull(project.id), RoleType.SITEMANAGER.id).mapNotNull { it.user }
            }
            val user = userOf(name)
            val organizationId = organizationIds[name.lowercase()] ?: return user?.let { listOf(it) }
            return (if (inOrganization(organizationId)) organizationUsers.findMembers(organizationId).mapNotNull { it.user } else emptyList()) + listOfNotNull(user)
        }

        val result = linkedMapOf<Long, User>()
        for (candidates in words.values) candidates.firstNotNullOfOrNull { people(it) }?.forEach { user -> user.id?.let { result.putIfAbsent(it, user) } }
        return LinkedHashSet(result.values)
    }

    /**
     * [body]에서 `@` 뒤의 글자를 나온 순서대로 읽는다. 화면과 같은 변환기로 그린 뒤 코드와 링크를 빼고 **글자 마디마다** 따로 읽어, 링크([dev.yona.markdown.AutoLinkRenderer])가 되는 이름과 같은 이름을 읽는다(I-74, I-85,
     * I-126). 마디를 이어 붙이면 목록의 앞 항목이나 강조한 낱말의 끝 글자가 `@` 바로 앞에 와서 멘션이 아니게 된다(I-161).
     */
    private fun wordsIn(body: String): List<String> {
        // 원문에서 이름을 읽어 건너뛸지 정하면 안 된다. `_@이름_`처럼 강조 기호가 이름 글자이기도 해서 변환해야 멘션이 된다
        if ('@' !in body) return emptyList()
        return Jsoup.parse(markdown.render(body)).nodeStream(TextNode::class.java).toList().filterNot { AutoLinkRenderer.isInside(it) }.flatMap { MentionNames.read(it.wholeText) }
    }

    /** [paths](소문자로 쓴 `조직/팀`)가 가리키는 팀이다. */
    private fun teamsNamed(paths: List<String>): Map<String, Team> = paths.chunked(IN_LIMIT / 2).flatMap { part ->
        teams.findNamed(part.map { it.substringBeforeLast("/") }.distinct(), part.map { it.substringAfterLast("/") }.distinct())
    }.associateBy { "${it.organization?.name}/${it.name}".lowercase() }

    /** 글이나 댓글을 지울 때 그 멘션 기록을 모두 지운다. */
    @Transactional
    fun deleteAll(resourceType: ResourceType, resourceId: String) {
        mentions.findByResourceTypeAndResourceId(resourceType, resourceId).forEach { mentions.delete(it) }
    }

    /**
     * 글(또는 댓글)의 멘션 기록을 본문에 맞춘다. 사라진 멘션은 지우고 새로 생긴 멘션만 더한다. [body]가 `null`이면 아무것도 하지 않는다.
     */
    @Transactional
    fun update(resourceType: ResourceType, resourceId: String, body: String?) {
        if (body == null) return
        val wanted = mentionedUsers(body).associateBy { it.id }.toMutableMap()
        for (mention in mentions.findByResourceTypeAndResourceId(resourceType, resourceId)) {
            if (wanted.remove(mention.user?.id) == null) mentions.delete(mention)
        }
        wanted.values.forEach { mentions.save(Mention(resourceType = resourceType, resourceId = resourceId, user = it)) }
    }

    private companion object {
        /** 한 본문에서 찾는 서로 다른 멘션의 최대 수이다. */
        const val MAX_MENTIONS = 1000

        /** 한 질의에 넣는 이름이나 번호의 최대 개수이다(A-704). */
        const val IN_LIMIT = 1000
    }
}
