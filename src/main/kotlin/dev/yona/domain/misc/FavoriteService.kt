package dev.yona.domain.misc

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.RecentProjectRepository
import dev.yona.domain.user.User
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * 이슈, 프로젝트, 조직의 즐겨찾기를 켜고 끈다. v1.6 `User.toggleFavoriteIssue`, `toggleFavoriteProject`, `toggleFavoriteOrganization`
 * (`app/models/User.java:951-1100`)에 해당한다.
 *
 * 같은 사람이 별을 빠르게 두 번 누르면 두 요청이 모두 행을 만들거나 모두 지우려 한다. 다른 요청이 먼저 끝냈으면 그 결과와 같게 답한다.
 */
@Service
class FavoriteService(
    private val favoriteIssues: FavoriteIssueRepository,
    private val favoriteProjects: FavoriteProjectRepository,
    private val favoriteOrganizations: FavoriteOrganizationRepository,
    private val recentProjects: RecentProjectRepository,
    private val issues: IssueRepository,
    private val projects: ProjectRepository,
    private val organizations: OrganizationRepository,
    private val accessControl: AccessControl,
    transactionManager: PlatformTransactionManager
) {

    private val transaction = TransactionTemplate(transactionManager)

    /** [block]을 트랜잭션에서 실행한다. 다른 요청이 같은 행을 먼저 만들었으면 켜진 것(`true`)으로, 먼저 지웠으면 꺼진 것(`false`)으로 답한다. */
    private fun toggle(block: () -> Boolean): Boolean = try {
        transaction.execute { block() } == true
    } catch (e: DataIntegrityViolationException) {
        true
    } catch (e: OptimisticLockingFailureException) {
        false
    }

    /**
     * 이슈 즐겨찾기를 뒤집는다.
     *
     * @return 켜졌으면 `true`, 꺼졌으면 `false`
     * @throws NoSuchElementException 없는 이슈를 켜려 할 때
     */
    fun toggleIssue(user: User, issueId: Long): Boolean = toggle {
        val existing = favoriteIssues.findByUserIdAndIssueId(requireNotNull(user.id), issueId)
        if (existing.isNotEmpty()) { favoriteIssues.deleteAll(existing); return@toggle false }
        val issue = issues.findById(issueId).orElseThrow()
        // 읽을 수 없는 이슈는 없는 번호와 같게 거절한다. v1.6은 읽기 권한을 보지 않아 비공개 이슈의 제목이 목록으로 샜다(보안 점검 H-3)
        if (!accessControl.isAllowed(user, issue.asResource(), Operation.READ)) throw NoSuchElementException("issue")
        favoriteIssues.saveAndFlush(FavoriteIssue(user = user, issue = issue))
        true
    }

    /**
     * 프로젝트 즐겨찾기를 뒤집는다. 켜면 그때의 소유자와 이름을 함께 적고, 끄면 그 프로젝트의 최근 방문 기록도 지운다.
     *
     * @throws NoSuchElementException 없는 프로젝트를 켜려 할 때
     */
    fun toggleProject(user: User, projectId: Long): Boolean = toggle {
        val userId = requireNotNull(user.id)
        val existing = favoriteProjects.findByUserIdAndProjectId(userId, projectId)
        if (existing.isNotEmpty()) {
            favoriteProjects.deleteAll(existing)
            // 프로젝트를 여는 다른 요청이 방문 기록을 먼저 지웠을 수 있다. 지운 행 수를 확인하지 않아야 그때에도 즐겨찾기가 꺼진다
            recentProjects.deleteAllInBatch(recentProjects.findByUserIdAndProjectId(userId, projectId))
            return@toggle false
        }
        val project = projects.findById(projectId).orElseThrow()
        // 읽을 수 없는 프로젝트의 소유자와 이름이 목록으로 새지 않도록 없는 번호와 같게 거절한다(보안 점검 H-3, v1.6 결함)
        if (!accessControl.isAllowed(user, project.asResource(), Operation.READ)) throw NoSuchElementException("project")
        favoriteProjects.saveAndFlush(FavoriteProject(user = user, project = project, owner = project.owner, projectName = project.name))
        true
    }

    /**
     * 조직 즐겨찾기를 뒤집는다. 켜면 그때의 조직 이름을 함께 적는다.
     *
     * @throws NoSuchElementException 없는 조직을 켜려 할 때
     */
    fun toggleOrganization(user: User, organizationId: Long): Boolean = toggle {
        val existing = favoriteOrganizations.findByUserIdAndOrganizationId(requireNotNull(user.id), organizationId)
        if (existing.isNotEmpty()) { favoriteOrganizations.deleteAll(existing); return@toggle false }
        val organization = organizations.findById(organizationId).orElseThrow()
        favoriteOrganizations.saveAndFlush(FavoriteOrganization(user = user, organization = organization, organizationName = organization.name))
        true
    }
}
