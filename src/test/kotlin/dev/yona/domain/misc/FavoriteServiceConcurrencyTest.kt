package dev.yona.domain.misc

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals

/** 즐겨찾기를 동시에 두 번 켤 때를 바깥 트랜잭션 없이 검증한다. 만든 데이터는 시험이 끝나면 지운다. */
class FavoriteServiceConcurrencyTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: FavoriteService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var favoriteIssues: FavoriteIssueRepository
    @Autowired private lateinit var favoriteProjects: FavoriteProjectRepository
    @Autowired private lateinit var favoriteOrganizations: FavoriteOrganizationRepository
    @Autowired private lateinit var recentProjects: dev.yona.domain.project.RecentProjectRepository
    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    private val cleanups = mutableListOf<() -> Unit>()

    @AfterEach
    fun cleanUp() = cleanups.asReversed().forEach { it() }

    /** [first]가 만든 행을 커밋하지 않은 동안 [second]를 시작하고, 잠시 뒤 커밋한 다음 [second]의 결과를 돌려준다. */
    private fun overlap(first: () -> Unit, second: () -> Boolean): Boolean {
        lateinit var other: CompletableFuture<Boolean>
        TransactionTemplate(transactionManager).executeWithoutResult {
            first()
            other = CompletableFuture.supplyAsync { second() }
            Thread.sleep(500)
        }
        return other.get(30, TimeUnit.SECONDS)
    }

    @Test
    fun `즐겨찾기를 동시에 두 번 켜면 둘 다 켜진 것으로 답하고 행은 하나이다`() {
        val stamp = System.nanoTime()
        val user = users.save(User(loginId = "fvc$stamp", name = "fvc", email = "fvc$stamp@example.com", state = UserState.ACTIVE)).also { u -> cleanups += { users.deleteById(u.id!!) } }
        val project = projects.save(Project(owner = "fvo$stamp", name = "p", vcs = "GIT", projectScope = ProjectScope.PUBLIC)).also { p -> cleanups += { projects.deleteById(p.id!!) } }
        val issue = issues.save(Issue(project = project, number = 1, title = "제목", state = State.OPEN)).also { i -> cleanups += { issues.deleteById(i.id!!) } }
        val organization = organizations.save(Organization(name = "fvg$stamp")).also { o -> cleanups += { organizations.deleteById(o.id!!) } }
        cleanups += {
            favoriteIssues.deleteAll(favoriteIssues.findByUserIdAndIssueId(user.id!!, issue.id!!))
            favoriteProjects.deleteAll(favoriteProjects.findByUserIdAndProjectId(user.id!!, project.id!!))
            favoriteOrganizations.deleteAll(favoriteOrganizations.findByUserIdAndOrganizationId(user.id!!, organization.id!!))
        }

        assertEquals(true, overlap({ favoriteIssues.saveAndFlush(FavoriteIssue(user = user, issue = issue)) }) { service.toggleIssue(user, issue.id!!) })
        assertEquals(1, favoriteIssues.findByUserIdAndIssueId(user.id!!, issue.id!!).size)
        assertEquals(true, overlap({ favoriteProjects.saveAndFlush(FavoriteProject(user = user, project = project, owner = project.owner, projectName = project.name)) }) { service.toggleProject(user, project.id!!) })
        assertEquals(1, favoriteProjects.findByUserIdAndProjectId(user.id!!, project.id!!).size)
        assertEquals(true, overlap({ favoriteOrganizations.saveAndFlush(FavoriteOrganization(user = user, organization = organization, organizationName = organization.name)) }) { service.toggleOrganization(user, organization.id!!) })
        assertEquals(1, favoriteOrganizations.findByUserIdAndOrganizationId(user.id!!, organization.id!!).size)
    }

    @Test
    fun `최근 방문 기록만 먼저 지워졌을 때에도 프로젝트 즐겨찾기를 끈다`() {
        val stamp = System.nanoTime()
        val user = users.save(User(loginId = "fvr$stamp", name = "fvr", email = "fvr$stamp@example.com", state = UserState.ACTIVE)).also { u -> cleanups += { users.deleteById(u.id!!) } }
        val project = projects.save(Project(owner = "fvro$stamp", name = "p", vcs = "GIT", projectScope = ProjectScope.PUBLIC)).also { p -> cleanups += { projects.deleteById(p.id!!) } }
        favoriteProjects.save(FavoriteProject(user = user, project = project, owner = project.owner, projectName = project.name))
        recentProjects.save(dev.yona.domain.project.RecentProject(userId = user.id, owner = project.owner, project = project, projectName = project.name))
        cleanups += {
            favoriteProjects.deleteAll(favoriteProjects.findByUserIdAndProjectId(user.id!!, project.id!!))
            recentProjects.deleteAll(recentProjects.findByUserIdAndProjectId(user.id!!, project.id!!))
        }
        assertEquals(false, overlap({ recentProjects.deleteAllInBatch(recentProjects.findByUserIdAndProjectId(user.id!!, project.id!!)) }) { service.toggleProject(user, project.id!!) })
        assertEquals(0, favoriteProjects.findByUserIdAndProjectId(user.id!!, project.id!!).size, "꺼졌다고 답했으면 즐겨찾기가 남지 않아야 한다")
    }
}
