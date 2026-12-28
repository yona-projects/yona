package dev.yona.web.project

import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.enumeration.State
import dev.yona.domain.issue.Assignee
import dev.yona.domain.issue.AssigneeRepository
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueLabel
import dev.yona.domain.issue.IssueLabelCategory
import dev.yona.domain.issue.IssueLabelCategoryRepository
import dev.yona.domain.issue.IssueLabelRepository
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.support.CommittedRows
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Label
import dev.yona.domain.issue.LabelRepository
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import jakarta.persistence.EntityManagerFactory
import javax.sql.DataSource
import kotlin.test.assertTrue
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * 트랜잭션 없이 이미 저장된 데이터를 화면으로 그리는 경로를 검증한다.
 *
 * 다른 화면 테스트는 테스트 메서드 전체가 하나의 트랜잭션이라 지연 로딩이 항상 성공한다. 운영에서는
 * `open-in-view=false`라서 템플릿이 트랜잭션 밖에서 지연 로딩 연관(라벨, 구성원 등)을 건드리면
 * `LazyInitializationException`이 난다. 이 테스트는 그런 실수를 잡는다. 데이터는 커밋한 뒤 직접 지운다.
 */
@AutoConfigureMockMvc
class CommittedDataRenderTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var transactionManager: PlatformTransactionManager
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var labels: LabelRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var assignees: AssigneeRepository
    @Autowired private lateinit var labelCategories: IssueLabelCategoryRepository
    @Autowired private lateinit var issueLabels: IssueLabelRepository
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var postings: PostingRepository
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var entityManagerFactory: EntityManagerFactory

    @Test
    fun `커밋된 데이터로 목록과 프로젝트 화면을 그린다`() {
        val tx = TransactionTemplate(transactionManager)
        lateinit var created: Triple<Long, Long, Long>
        tx.executeWithoutResult {
            val label = labels.save(Label(category = "OS", name = "CommittedLabel"))
            val original = projects.save(Project(owner = "cdo", name = "cd-original", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date()))
            val fork = projects.save(
                Project(
                    owner = "cdo", name = "cd-fork", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date(),
                    originalProject = original
                ).apply { labels.add(label) }
            )
            menuSettings.save(ProjectMenuSetting(project = fork, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
            val member = users.save(User(loginId = "cdmember", name = "Member", email = "cdmember@example.com", state = UserState.ACTIVE))
            projectUsers.save(ProjectUser(user = member, project = fork, role = roles.findById(RoleType.MEMBER.id).get()))
            created = Triple(original.id!!, fork.id!!, label.id!!)
        }
        try {
            val list = Jsoup.parse(
                mockMvc.perform(get("/projects?filter=cd-")).andExpect(status().isOk).andReturn().response.contentAsString
            )
            val fork = list.select("ul.all-projects > li.project").first { it.selectFirst(".header a.black")?.text() == "cd-fork" }
            assertEquals("CommittedLabel", fork.selectFirst("a.project-label")?.text())
            assertEquals("cdo / cd-original", fork.selectFirst(".origin-title")?.text())
            assertEquals(1, fork.select(".members li").size)

            val page = Jsoup.parse(
                mockMvc.perform(get("/__test/project-page/${created.second}")).andExpect(status().isOk).andReturn().response.contentAsString
            )
            assertEquals("cdo / cd-original", page.selectFirst(".project-origin-name")?.text()?.trim())
            assertNotNull(page.selectFirst("nav.shell-sidebar"))
        } finally {
            tx.executeWithoutResult {
                projectUsers.deleteAll(projectUsers.findAll().filter { it.project?.id == created.second })
                menuSettings.deleteAll(menuSettings.findAll().filter { it.project?.id == created.second })
                projects.deleteById(created.second)
                projects.deleteById(created.first)
                labels.deleteById(created.third)
                users.deleteAll(users.findAll().filter { it.loginId == "cdmember" })
            }
        }
    }

    @Test
    fun `커밋된 데이터로 조직 홈과 조직의 이슈, 풀 리퀘스트, 글 목록을 그린다`() {
        val tx = TransactionTemplate(transactionManager)
        val rows = CommittedRows(dataSource, entityManagerFactory)
        tx.executeWithoutResult {
            val label = labels.save(Label(category = "OS", name = "OrgCommittedLabel"))
            val org = organizations.save(Organization(name = "cdorg", descr = "d", created = Date()))
            val original = projects.save(Project(owner = "cdorg", name = "cdo-original", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date(), organization = org))
            val fork = projects.save(
                Project(
                    owner = "cdorg", name = "cdo-fork", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date(), organization = org, originalProject = original
                ).apply { labels.add(label) }
            )
            menuSettings.save(ProjectMenuSetting(project = fork, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
            val author = users.save(User(loginId = "cdauthor", name = "글쓴이", email = "cdauthor@example.com", state = UserState.ACTIVE))
            val assignee = users.save(User(loginId = "cdassignee", name = "담당자", email = "cdassignee@example.com", state = UserState.ACTIVE))
            projectUsers.save(ProjectUser(user = assignee, project = fork, role = roles.findById(RoleType.MEMBER.id).get()))
            val category = labelCategories.save(IssueLabelCategory(project = fork, name = "종류", isExclusive = false))
            val issueLabel = issueLabels.save(IssueLabel(project = fork, category = category, name = "커밋된 라벨", color = "#f00"))
            issues.save(
                Issue(
                    project = fork, number = 1, title = "커밋된 이슈", body = "본문", state = State.OPEN, authorId = author.id, authorLoginId = author.loginId, authorName = author.name,
                    assignee = assignees.save(Assignee(user = assignee, project = fork)), numOfComments = 0, weight = 0, createdDate = Date(), updatedDate = Date()
                ).apply { labels.add(issueLabel) }
            )
            pullRequests.save(
                PullRequest(
                    title = "커밋된 요청", body = "본문", toProject = fork, fromProject = fork, toBranch = "refs/heads/master", fromBranch = "refs/heads/feature", contributor = author,
                    created = Date(), updated = Date(), state = State.OPEN, isConflict = false, number = 1, assignees = mutableSetOf(assignee), labels = mutableSetOf(issueLabel)
                )
            )
            postings.save(
                Posting(
                    project = fork, number = 1, title = "커밋된 글", body = "본문", authorId = author.id, authorLoginId = author.loginId, authorName = author.name, notice = false, readme = false,
                    numOfComments = 0, createdDate = Date(), updatedDate = Date()
                ).apply { labels.add(issueLabel) }
            )
        }
        try {
            val home = Jsoup.parse(mockMvc.perform(get("/organizations/cdorg")).andExpect(status().isOk).andReturn().response.contentAsString)
            val row = home.select("li.project").first { it.selectFirst(".header a.black")?.text() == "cdo-fork" }
            assertEquals("OrgCommittedLabel", row.selectFirst("a.project-label")?.text())
            assertEquals("cdorg / cdo-original", row.selectFirst(".origin-title")?.text()?.trim())
            for ((path, title) in listOf("issues" to "커밋된 이슈", "pullrequests" to "커밋된 요청", "boards" to "커밋된 글")) {
                val list = Jsoup.parse(mockMvc.perform(get("/organizations/cdorg/$path")).andExpect(status().isOk).andReturn().response.contentAsString)
                val item = list.select("ul.post-list-wrap li.post-item").single()
                assertEquals(title, item.selectFirst("div.title-wrap a.title")?.text(), path)
                assertTrue(item.select("a[href=/cdauthor]").isNotEmpty(), "$path 의 작성자")
                // 글 목록은 v1.6처럼 라벨과 담당자를 보이지 않는다
                if (path != "boards") {
                    assertTrue(item.text().contains("커밋된 라벨"), "$path 의 라벨: ${item.text()}")
                    assertTrue(item.select("a[href=/cdassignee]").isNotEmpty(), "$path 의 담당자")
                }
            }
        } finally { rows.deleteNew() }
    }
}
