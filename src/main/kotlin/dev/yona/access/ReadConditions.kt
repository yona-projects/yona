package dev.yona.access

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.user.User
import dev.yona.security.OAuthOrgPolicyGuard
import jakarta.persistence.Query
import org.springframework.stereotype.Component

/**
 * 읽을 수 있는 것만 남기는 JPQL 조건과 그 매개변수이다. 매개변수의 이름은 모두 `read`로 시작한다.
 *
 * @property clause `where`에 `and`로 이어 붙이는 조건이다. 괄호로 싸여 있다
 */
class ReadCondition(val clause: String, val parameters: Map<String, Any>) {

    /** [query]에 이 조건의 매개변수를 채운다. */
    fun bind(query: Query) = parameters.forEach { (name, value) -> query.setParameter(name, value) }
}

/**
 * [AccessControl]의 읽기 판정을 질의의 조건으로 옮긴 것이다. 여러 프로젝트를 훑는 목록과 검색이 항목을 하나씩 판정하지 않고 쪽과 개수를 데이터베이스에서 구할 때 쓴다.
 * [AccessControl.isAllowed]의 읽기 규칙을 바꾸면 여기도 함께 바꿔야 한다. 이슈의 초안은 다루지 않으므로 부르는 쪽이 뺀다.
 */
@Component
class ReadConditions(private val accessControl: AccessControl, private val orgPolicy: OAuthOrgPolicyGuard, private val properties: dev.yona.config.YonaProperties) {

    /** [viewer]가 읽을 수 있는 프로젝트이다. [path]는 질의에서 프로젝트를 가리키는 경로(`p`, `i.project` 등)이다. */
    fun project(viewer: User, path: String): ReadCondition = Builder(viewer).run { build(path, if (siteManager) null else readableProject(path)) }

    /**
     * [viewer]에게 목록으로 보일 수 있는 프로젝트이다. 읽을 수 있어도 사이트가 프로젝트 목록을 숨기면(`yona.hide-project-listing`) 공개 프로젝트는 구성원, 읽기 이상의 팀으로 들어온 사람, 소속 조직의 구성원에게만
     * 목록과 검색에 나온다(R-50-4). 이름을 아는 프로젝트를 여는 것은 막지 않으므로 한 건을 읽는 판정에는 쓰지 않는다. 숨기지 않으면 항상 참이다.
     */
    fun listedProject(viewer: User, path: String): ReadCondition = Builder(viewer).run {
        if (!properties.hideProjectListing || siteManager) return ReadCondition("(1 = 1)", emptyMap())
        parameters["readPublic"] = ProjectScope.PUBLIC
        ReadCondition("($path.projectScope <> :readPublic or ${reader(path)} or ${organizationMember(path)})", parameters)
    }

    /**
     * [viewer]가 읽을 수 있는 이슈이다. 프로젝트를 읽을 수 있는 사람에 더해 공유자(부모 이슈의 공유자 포함), 공개 프로젝트에서 이슈를 쓰거나 맡은 게스트도 읽는다.
     * 비공개나 보호 프로젝트를 읽을 수 없게 된 작성자와 담당자는 읽지 못한다.
     * [path]는 질의에서 이슈를 가리키는 별칭이다.
     */
    fun issue(viewer: User, path: String): ReadCondition = Builder(viewer).run {
        if (siteManager) return build("$path.project", null)
        parameters["readPublic"] = ProjectScope.PUBLIC
        build(
            "$path.project",
            readableProject("$path.project") + " or ($path.project.projectScope = :readPublic and ($path.authorId = :readUser" +
                " or $path.assignee.id in (select readAssignee.id from Assignee readAssignee where readAssignee.user.id = :readUser)))" +
                " or exists (select 1 from IssueSharer readSharer where readSharer.user.id = :readUser and (readSharer.issue.id = $path.id or readSharer.issue.id = $path.parent.id))"
        )
    }

    /**
     * [viewer]가 풀 리퀘스트를 읽을 수 있는 프로젝트이다. 코드 접근을 구성원으로 제한한 프로젝트는 읽을 수 있어도 구성원과 직접 추가한 팀만 풀 리퀘스트를 본다(R-159, X-44).
     * [path]는 질의에서 받는 프로젝트를 가리키는 경로이다.
     */
    fun pullRequestProject(viewer: User, path: String): ReadCondition = Builder(viewer).run {
        val open = "($path.isCodeAccessibleMemberOnly is null or $path.isCodeAccessibleMemberOnly = false)"
        // 막힌 조직의 프로젝트는 구성원의 요청이어도 익명과 같게 본다([AccessControl.isCodeHidden])
        val denied = blocked(path)?.let { "(not ($it) or $open)" }
        val readable = if (siteManager) null else "(${readableProject(path)}) and ($open or ${codeMember(path)})"
        build(path, listOfNotNull(readable, denied).joinToString(" and ").ifEmpty { null })
    }

    private inner class Builder(private val viewer: User) {
        val siteManager = accessControl.isSiteManager(viewer)
        val parameters = linkedMapOf<String, Any>()

        fun reader(path: String): String {
            parameters["readUser"] = requireNotNull(viewer.id)
            return MembershipConditions.reader(path, "readUser")
        }

        fun codeMember(path: String): String {
            parameters["readUser"] = requireNotNull(viewer.id)
            return MembershipConditions.codeMember(path, "readUser")
        }

        fun organizationMember(path: String): String {
            parameters["readUser"] = requireNotNull(viewer.id)
            return MembershipConditions.inOrganization(path, "readUser")
        }

        /** 공개 프로젝트(게스트는 뺀다), 구성원이거나 읽기 이상의 팀에 있는 프로젝트, 관리하는 조직의 프로젝트, 속한 조직의 비공개가 아닌 프로젝트이다. */
        fun readableProject(path: String): String {
            parameters["readOrgAdmin"] = RoleType.ORG_ADMIN.id
            parameters["readPrivate"] = ProjectScope.PRIVATE
            val public = if (viewer.isGuest == true) "" else "$path.projectScope = :readPublic or ".also { parameters["readPublic"] = ProjectScope.PUBLIC }
            return public + reader(path) +
                " or ${MembershipConditions.inAdministeredOrganization(path, "readUser", "readOrgAdmin")}" +
                " or ($path.projectScope <> :readPrivate and ${organizationMember(path)})"
        }

        /** 읽기 조건에 조직의 OAuth 앱 정책(X-39, D-78)을 더한다. 막힌 조직의 프로젝트는 사이트 관리자에게도 익명에게 보이는 만큼만 보인다. */
        fun build(path: String, readable: String?): ReadCondition {
            val clauses = listOfNotNull(readable?.let { "($it)" }, masked(path))
            return ReadCondition(if (clauses.isEmpty()) "(1 = 1)" else clauses.joinToString(" and ", "(", ")"), parameters)
        }

        /** [path]가 이 요청의 앱을 막는 조직의 프로젝트인 조건이다. 막는 조직이 없으면 `null`이다. */
        fun blocked(path: String): String? {
            val denied = orgPolicy.deniedOrganizationIds()
            if (denied.isEmpty()) return null
            parameters["readDenied"] = denied
            return "coalesce($path.organization.id, -1L) in :readDenied"
        }

        private fun masked(path: String): String? {
            val blocked = blocked(path) ?: return null
            if (accessControl.isAnonymousNotAllowed()) return "not ($blocked)"
            parameters["readPublic"] = ProjectScope.PUBLIC
            return "not ($blocked and $path.projectScope <> :readPublic)"
        }
    }
}
