package dev.yona.domain.project

import dev.yona.security.SessionPermissions
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.comment.CommentThreadRepository
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.ThreadState
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.user.User
import org.springframework.stereotype.Service
import java.net.URLDecoder

/**
 * 프로젝트의 조회와 소속 판정, 프로젝트 메뉴에 보이는 개수를 담당한다.
 * v1.6 `Project`의 정적 메서드(`findByOwnerAndProjectName`, `findByPreviousPlaceOf`, `hasMember`)와
 * 각 모델의 개수 조회(`Issue.countIssues` 등)에 해당한다.
 *
 * v1.6은 프로젝트 조회 결과를 `CacheStore.projectMap`(`소유자:이름` → 프로젝트 번호)에 캐시한다. v1.6은 이름을 바꿔도 예전 이름의 항목을 지우지 않아
 * 예전 이름이 계속 같은 프로젝트를 열었다. v2는 캐시가 가리키는 프로젝트의 현재 소유자와 이름이 키와 다르면 항목을 버리고 옛 위치로 찾은 결과는
 * 캐시에 넣지 않는다(R-126). 프로젝트를 지울 때는 그 프로젝트를 가리키는 항목을 뺀다. 이름의 대소문자는 가리지 않고 항목 수는 [MAX_CACHED]개까지이다.
 */
@Service
class ProjectService(
    private val projects: ProjectRepository,
    private val projectUsers: ProjectUserRepository,
    private val permissions: SessionPermissions,
    private val issues: IssueRepository,
    private val postings: PostingRepository,
    private val pullRequests: PullRequestRepository,
    private val threads: CommentThreadRepository
) {

    /**
     * 소유자와 이름으로 프로젝트를 찾는다. 대소문자를 구별하지 않고 URL 인코딩된 값을 풀어서 비교한다.
     * 현재 이름으로 찾지 못하면 이름이나 소유자가 바뀌기 전의 위치로 찾는다.
     */
    fun findByOwnerAndProjectName(owner: String, projectName: String): Project? {
        val decodedOwner = decodeUrlString(owner)
        val decodedName = decodeUrlString(projectName)
        val key = cacheKey(decodedOwner, decodedName)
        val cachedId = projectMap[key]
        if (cachedId != null && cachedId != 0L) {
            // 캐시가 가리키는 프로젝트가 이미 없으면(v1.6는 지울 때 항목도 지운다) 항목을 버리고 다시 찾는다. 이름이나 소유자가 바뀌어 항목의 이름과
            // 더는 맞지 않을 때도 버린다. v1.6은 그대로 돌려주어 예전 이름이 계속 같은 프로젝트를 열고 같은 이름의 새 프로젝트를 가렸다(R-126)
            dev.yona.util.RequestMemo.entity("project:$cachedId") { projects.findById(cachedId).orElse(null) }
                ?.takeIf { it.owner.equals(decodedOwner, ignoreCase = true) && it.name.equals(decodedName, ignoreCase = true) }
                ?.let { return it }
            projectMap.remove(key, cachedId)
        }
        projects.findByOwnerIgnoreCaseAndNameIgnoreCase(decodedOwner, decodedName)?.let { current ->
            current.id?.let { projectMap[key] = it }
            return current
        }
        // 옛 위치로 찾은 프로젝트는 캐시에 넣지 않는다. 현재 이름이 아닌 키가 남으면 R-126이 되살아난다
        return findByPreviousPlaceOf(decodedOwner, decodedName)
    }

    /**
     * [findByOwnerAndProjectName]이 [projectName]으로 프로젝트를 찾을 수 있는 소유자이다(지금과 이전 위치, 소문자). 같은 이름을 여러 소유자로 찾기 전에 없는 것을 걸러 낼 때 쓴다.
     */
    fun ownersOf(projectName: String): Set<String> =
        (projects.findOwnersByName(projectName) + projects.findPreviousOwnersByName(projectName)).mapNotNullTo(HashSet()) { it?.lowercase() }

    /**
     * v1.6 `CacheStore.projectMap`이다. 키는 URL을 푼 소유자와 이름을 `:`로 이은 소문자이다. v1.6은 대소문자를 구별하고 한도가 없어, 대소문자를 바꾼 주소를 계속 부르면 항목이
     * 끝없이 늘었다. 가장 오래 쓰지 않은 항목부터 뺀다.
     */
    private val projectMap: MutableMap<String, Long> = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, Long>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean = size > MAX_CACHED
    })

    private fun cacheKey(owner: String, name: String) = "$owner:$name".lowercase()

    /** 지금 캐시에 든 항목 수이다(시험용). */
    internal fun cachedCount(): Int = projectMap.size

    companion object {
        /** 캐시에 두는 항목의 최대 개수이다. 넘으면 가장 오래 쓰지 않은 것부터 뺀다. */
        internal const val MAX_CACHED = 10_000
        private const val MILLIS_PER_SECOND = 1_000L

        /** 이름을 다시 바꿔도 옛 위치를 새로 기록하지 않는 시간이다. */
        private const val RENAME_WINDOW_SECONDS = 25 * 3_600L
    }

    /** 새 프로젝트를 만든 뒤 캐시에 넣는다. 같은 이름의 예전 항목이 있으면 덮어쓴다(v1.6 `ProjectApp.newProject`). */
    fun remember(project: Project) {
        project.id?.let { projectMap[cacheKey(project.owner.orEmpty(), project.name.orEmpty())] = it }
    }

    /**
     * 프로젝트를 지울 때 이 프로젝트를 가리키는 항목을 뺀다(v1.6 `Project.delete`의 `refreshProjectMap`). 다른 프로젝트의 항목은 조회할 때 현재 이름과 맞는지 확인하므로
     * 데이터베이스에서 다시 찾아 보지 않는다.
     */
    fun forget(project: Project) {
        val id = project.id
        synchronized(projectMap) { projectMap.values.removeIf { it == id } }
        projectMap.remove(cacheKey(project.owner.orEmpty(), project.name.orEmpty()))
    }

    /**
     * 프로젝트가 이름을 바꾸거나 다른 소유자에게 옮겨졌을 때, 바뀌기 전의 위치로 프로젝트를 찾는다.
     * 같은 이전 위치를 가진 프로젝트가 여럿이면 가장 최근에 바뀐 것을 고른다.
     */
    fun findByPreviousPlaceOf(previousOwnerLoginId: String, previousName: String): Project? =
        projects.findByPreviousOwnerLoginIdIgnoreCaseAndPreviousNameIgnoreCaseOrderByPreviousNameChangedTimeDesc(
            previousOwnerLoginId, previousName
        ).firstOrNull()

    /**
     * [at]에 `[owner]/[name]`이던 프로젝트이다. 이름은 다시 쓰일 수 있으므로 지금 그 이름인 프로젝트가 그때도 그 이름이었는지 확인한다: [at] 뒤에 그 이름에서 옮겨 간 프로젝트가 있으면 그것이고, 없으면
     * 지금 그 이름인 프로젝트 가운데 [at]보다 먼저 만들고 그 뒤로 이름이나 소유자를 바꾸지 않은 것이다. 옛 위치는 프로젝트마다 하나만 남고
     * 이름을 바꾼 지 25시간 안에 다시 바꾼 것은 남지 않으므로([Project.recordPreviousPlaceIfLastChangePassed24Hours]), 기록된 변경에서 25시간이 지나지 않은 때이면 알 수 없는 것으로 보고 `null`이다. 조직의 이름을 바꾼 것은
     * 기록되지 않고, 이름을 여러 번 바꾼 프로젝트는 마지막 옛 이름을 언제 얻었는지 남지 않아, 그런 프로젝트가 그 이름을 나중에 얻었으면 가려내지 못한다. 시각은 저장된 정밀도에 맞춰 초 단위로 견준다.
     */
    fun findByPlaceAt(owner: String, name: String, at: java.util.Date): Project? {
        val moment = at.time / MILLIS_PER_SECOND
        fun existed(project: Project) = (project.createdDate?.time ?: 0L) / MILLIS_PER_SECOND <= moment
        fun changed(project: Project) = project.previousNameChangedTime?.div(MILLIS_PER_SECOND)
        return projects.findByPreviousOwnerLoginIdIgnoreCaseAndPreviousNameIgnoreCaseOrderByPreviousNameChangedTimeDesc(owner, name)
            .filter { existed(it) && (changed(it) ?: Long.MIN_VALUE) >= moment }.minByOrNull { requireNotNull(changed(it)) }
            ?: projects.findByOwnerIgnoreCaseAndNameIgnoreCase(owner, name)?.takeIf { project -> existed(project) && changed(project).let { it == null || it + RENAME_WINDOW_SECONDS <= moment } }
    }

    /**
     * [loginId]가 소유한 프로젝트 중 [projectName]과 겹치지 않는 이름을 정한다. 겹치지 않으면 그대로, 겹치면 `이름-1`, `이름-2`처럼
     * 번호를 붙인다 (v1.6 `Project.newProjectName`).
     *
     * 이름을 바꾸거나 이전한 프로젝트의 옛 위치는 비어 있는 이름으로 본다. v1.6은 옛 위치도 겹치는 이름으로 보아, 이전했다가 돌려받은 프로젝트에 번호가 붙었다. 새 프로젝트가 이름을
     * 차지하면 그 주소는 새 프로젝트를 연다([findByOwnerAndProjectName]은 현재 이름을 먼저 본다).
     */
    fun newProjectName(loginId: String, projectName: String): String {
        if (!projects.existsByOwnerIgnoreCaseAndNameIgnoreCase(loginId, projectName)) return projectName
        var i = 1
        while (true) {
            val candidate = "$projectName-$i"
            if (!projects.existsByOwnerIgnoreCaseAndNameIgnoreCase(loginId, candidate)) return candidate
            i++
        }
    }

    /**
     * 프로젝트에 역할이 없는 로그인 사용자(게스트)이면 `true`이다. 사이트 관리자와 익명은 해당하지 않는다
     * (v1.6 `ProjectUser.isGuest`, `roleOf`).
     */
    fun isGuest(project: Project, user: User?): Boolean {
        val userId = user?.id ?: return false
        return !permissions.siteManager(userId) && projectUsers.findFirstByUserIdAndProjectId(userId, requireNotNull(project.id)) == null
    }

    /**
     * 사용자가 프로젝트의 구성원이면 `true`이다. 역할과 상관없이 `project_user`에 행이 있거나 매니저이거나
     * 사이트 관리자이면 구성원이다 (v1.6 `Project.hasMember`).
     */
    fun hasMember(project: Project, user: User?): Boolean {
        val userId = user?.id ?: return false
        val projectId = requireNotNull(project.id)
        return projectUsers.existsByUserIdAndProjectId(userId, projectId) ||
            permissions.projectManager(userId, projectId) ||
            permissions.siteManager(userId)
    }

    /**
     * 프로젝트의 최상위 이슈 개수이다. [State.ALL]이면 초안을 뺀 전체를 센다 (v1.6 `Issue.countIssues`).
     */
    fun countIssues(project: Project, state: State): Long {
        val projectId = requireNotNull(project.id)
        return if (state == State.ALL) {
            issues.countByProjectIdAndParentIsNullAndStateNot(projectId, State.DRAFT)
        } else {
            issues.countByProjectIdAndParentIsNullAndState(projectId, state)
        }
    }

    /** 프로젝트의 게시글 개수이다 (v1.6 `Posting.countPostings`). */
    fun countPostings(project: Project): Long = postings.countByProjectId(requireNotNull(project.id))

    /** 이 프로젝트가 받는 열린 풀 리퀘스트 개수이다 (v1.6 `PullRequest.countOpenedPullRequests`). */
    fun countOpenPullRequests(project: Project): Long =
        pullRequests.countByToProjectIdAndState(requireNotNull(project.id), State.OPEN)

    /** 프로젝트의 열린 리뷰 스레드 개수이다 (v1.6 `CommentThread.countReviewsBy(projectId, null)`). */
    fun countOpenReviewThreads(project: Project): Long =
        threads.countByProjectIdAndState(requireNotNull(project.id), ThreadState.OPEN)

    private fun decodeUrlString(value: String): String = try {
        URLDecoder.decode(value, Charsets.UTF_8)
    } catch (e: IllegalArgumentException) {
        value // v1.6 `HttpUtil.decodeUrlString`은 해석하지 못하면 원래 값을 쓴다.
    }
}
