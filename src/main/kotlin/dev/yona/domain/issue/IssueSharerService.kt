package dev.yona.domain.issue

import dev.yona.domain.enumeration.EventType
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

/**
 * 이슈 공유자의 추가와 삭제이다. v1.6 `IssueApi.updateSharer`, `changeSharer*`, `addSharer`, `removeSharer`
 * (`app/controllers/api/IssueApi.java:1151-1260`)에 해당한다. 권한 확인은 호출하는 쪽이 한다.
 */
@Service
class IssueSharerService(
    private val sharers: IssueSharerRepository,
    private val users: UserRepository,
    private val projects: ProjectRepository,
    private val projectUsers: ProjectUserRepository,
    private val events: IssueEventService,
    private val publisher: ApplicationEventPublisher,
    private val membership: dev.yona.access.MembershipReader,
    private val teams: dev.yona.domain.team.TeamDirectory
) {

    /** 공유자 변경 결과이다. [name]은 사용자의 이름이나 프로젝트의 이름이다. */
    data class Change(val action: String, val name: String?)

    /**
     * 사용자 한 명을 공유자로 추가하거나 삭제한다. 사용자가 없으면 `null`이다.
     *
     * @param add `true`이면 추가, `false`이면 삭제
     */
    @Transactional
    fun changeByUser(issue: Issue, actor: User, loginId: String, add: Boolean, viewerLang: String?): Change? {
        val user = users.findByLoginIdIgnoreCase(loginId) ?: return null
        apply(issue, actor, user, add)
        return Change(if (add) "added" else "deleted", dev.yona.domain.user.UserDisplay.of(user, viewerLang))
    }

    /**
     * 프로젝트의 구성원과 쓰기 이상의 팀으로 들어온 사람을 모두 공유자로 추가하거나 삭제한다(D-173). 사이트 관리자 역할 행은 뺀다. [actor]가 그 프로젝트의 팀을 볼 수 없으면(조직 밖의 프로젝트 관리자는 설정에서 보므로 볼 수 있다) 등록된 구성원만 추가한다. 공유자 목록으로
     * 팀의 구성원이 드러나기 때문이다. 프로젝트가 없으면 `null`이다.
     */
    @Transactional
    fun changeByProject(issue: Issue, actor: User, projectId: Long, add: Boolean): Change? {
        val project = projects.findById(projectId).orElse(null) ?: return null
        // v1.6 ProjectUser.findMemberListByProject: 사이트 관리자 역할 행을 빼고 사용자 이름 오름차순이다
        val registered = projectUsers.findMembers(projectId, dev.yona.domain.enumeration.RoleType.SITEMANAGER.id).mapNotNull { it.user }
        val throughTeams = if (add) { if (teams.visibleIn(project, actor)) teamPeople(projectId) else emptyList() } else {
            // 거둘 때는 이미 공유자 목록에 보이는 사람이므로 팀을 볼 수 없어도 함께 거둔다. 공유자가 아니던 사람은 이력에 남기지 않는다(I-274)
            val shared = sharers.findByIssueId(requireNotNull(issue.id)).mapTo(HashSet()) { it.loginId }
            teamPeople(projectId).filter { it.loginId in shared }
        }
        (registered + throughTeams).distinctBy { it.id }.forEach { apply(issue, actor, it, add) }
        return Change(if (add) "added" else "deleted", project.name)
    }

    private fun teamPeople(projectId: Long): List<User> = membership.projectTeamUsers(projectId, dev.yona.domain.team.TeamPermission.WRITE)

    private fun apply(issue: Issue, actor: User, user: User, add: Boolean) {
        val issueId = requireNotNull(issue.id)
        val loginId = user.loginId.orEmpty()
        val existing = sharers.findFirstByIssueIdAndLoginId(issueId, loginId)
        if (add) {
            if (existing == null) sharers.save(IssueSharer(created = LocalDate.now(), loginId = loginId, user = user, issue = issue))
        } else if (existing != null) {
            sharers.delete(existing)
        }
        // v1.6은 이미 공유자이거나 아닌 경우에도 이벤트를 남기며, 중간 값을 합치지 않는다.
        val old = if (add) "" else loginId
        val new = if (add) loginId else ""
        events.record(issue, EventType.ISSUE_SHARER_CHANGED, old, new, actor.loginId, skipWaypoints = false)
        publisher.publishEvent(IssueChangedActivity(issue, EventType.ISSUE_SHARER_CHANGED, old, new, actor))
    }
}
