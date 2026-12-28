package dev.yona.access

import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Assignee
import dev.yona.domain.issue.AssigneeRepository
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.IssueSharer
import dev.yona.domain.issue.IssueSharerRepository
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.OrganizationUser
import dev.yona.domain.project.OrganizationUserRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 읽기 규칙을 질의로 옮긴 [ReadConditions]가 [AccessControl]의 판정과 같은지 검증한다. 두 곳의 규칙이 어긋나면 목록과 검색에는 보이는데 열면 403이거나 그 반대가 된다.
 */
@Transactional
class ReadConditionsTest : AbstractIntegrationTest() {

    @Autowired private lateinit var accessControl: AccessControl
    @Autowired private lateinit var conditions: ReadConditions
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var organizationUsers: OrganizationUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var assignees: AssigneeRepository
    @Autowired private lateinit var sharers: IssueSharerRepository
    @Autowired private lateinit var entityManager: EntityManager

    private fun user(name: String, guest: Boolean = false) =
        users.save(User(loginId = "rc-$name", name = name, email = "rc-$name@example.com", state = UserState.ACTIVE, isGuest = guest))

    private fun role(type: RoleType) = roles.findById(type.id).get()

    private fun readableIssues(viewer: User): Set<Long> {
        val condition = conditions.issue(viewer, "i")
        return entityManager.createQuery("select i.id from Issue i where ${condition.clause}", java.lang.Long::class.java).also { condition.bind(it) }.resultList.map { it.toLong() }.toSet()
    }

    private fun readableProjects(viewer: User): Set<Long> {
        val condition = conditions.project(viewer, "p")
        return entityManager.createQuery("select p.id from Project p where ${condition.clause}", java.lang.Long::class.java).also { condition.bind(it) }.resultList.map { it.toLong() }.toSet()
    }

    @Test
    fun `질의의 읽기 조건은 공개 범위와 사용자의 관계가 어떤 조합이어도 판정과 같다`() {
        val organization = organizations.save(Organization(name = "rcorg"))
        val siteAdmin = user("site").also { siteAdmins.save(SiteAdmin(admin = it)) }
        val orgAdmin = user("orgadmin").also { organizationUsers.save(OrganizationUser(user = it, organization = organization, role = role(RoleType.ORG_ADMIN))) }
        val orgMember = user("orgmember").also { organizationUsers.save(OrganizationUser(user = it, organization = organization, role = role(RoleType.ORG_MEMBER))) }
        val member = user("member"); val related = user("related"); val guest = user("guest", guest = true); val stranger = user("stranger")
        val viewers = listOf(siteAdmin, orgAdmin, orgMember, member, related, guest, stranger)

        val allProjects = mutableListOf<Project>(); val allIssues = mutableListOf<Issue>()
        for (scope in ProjectScope.entries) for (owner in listOf(null, organization)) {
            val project = projects.save(Project(name = "rc${allProjects.size}", owner = owner?.name ?: "rcowner", projectScope = scope, organization = owner))
            allProjects += project
            projectUsers.save(ProjectUser(user = member, project = project, role = role(RoleType.MEMBER)))
            var number = 0L
            fun issue(author: User? = null, assignee: User? = null, sharer: User? = null, parent: Issue? = null): Issue {
                val saved = issues.save(Issue(
                    project = project, number = ++number, title = "이슈", state = State.OPEN, authorId = author?.id, authorLoginId = author?.loginId, parent = parent,
                    assignee = assignee?.let { assignees.findFirstByUserIdAndProjectId(it.id!!, project.id!!) ?: assignees.save(Assignee(user = it, project = project)) }
                ))
                sharer?.let { sharers.save(IssueSharer(issue = saved, user = it, loginId = it.loginId)) }
                allIssues += saved
                return saved
            }
            issue()
            for (person in listOf(related, orgMember, member, guest)) {
                issue(author = person); issue(assignee = person)
                issue(parent = issue(sharer = person))
            }
        }
        entityManager.flush()

        for (viewer in viewers) {
            val mine = readableIssues(viewer)
            for (issue in allIssues) {
                assertEquals(
                    accessControl.isAllowed(viewer, issue.asResource(), Operation.READ), issue.id in mine,
                    "${viewer.name} ${issue.project?.projectScope} 조직=${issue.project?.organization?.name} 작성자=${issue.authorLoginId} 담당자=${issue.assignee?.user?.loginId} 번호=${issue.number}"
                )
            }
            val visible = readableProjects(viewer)
            for (project in allProjects) assertEquals(accessControl.isAllowed(viewer, project.asResource(), Operation.READ), project.id in visible, "${viewer.name} ${project.projectScope} ${project.organization?.name}")
        }
    }

    @Test
    fun `비공개 프로젝트에서 구성원이 아니게 된 담당자의 목록에는 그 이슈가 나오지 않는다 (07-4)`() {
        val former = user("former"); val sharer = user("sharer")
        fun assigned(scope: ProjectScope): Issue {
            val project = projects.save(Project(name = "rcf-$scope", owner = "rcowner", projectScope = scope))
            return issues.save(Issue(project = project, number = 1, title = "담당", state = State.OPEN, assignee = assignees.save(Assignee(user = former, project = project))))
        }
        val hidden = assigned(ProjectScope.PRIVATE); val open = assigned(ProjectScope.PUBLIC)
        sharers.save(IssueSharer(issue = hidden, user = sharer, loginId = sharer.loginId))
        entityManager.flush()
        assertFalse(hidden.id in readableIssues(former)); assertTrue(open.id in readableIssues(former))
        assertTrue(hidden.id in readableIssues(sharer), "공유받은 사람의 읽기는 그대로이다")
    }
}
