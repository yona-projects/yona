package dev.yona.web

import dev.yona.domain.comment.IssueComment
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Assignee
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueLabel
import dev.yona.domain.issue.IssueLabelCategory
import dev.yona.domain.issue.Milestone
import dev.yona.domain.misc.Watch
import dev.yona.domain.project.Organization
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectDeletionService
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import org.hibernate.SessionFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.support.TransactionTemplate
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 프로젝트, 조직, 사용자 화면의 질의 수가 담긴 것의 수에 따라 늘지 않는지 검증한다(`decisions.md` A-628과 같은 이유). 같은 화면을 작은 자료와 큰 자료로 열어 질의 수를 견준다.
 * 요청이 서로 다른 세션을 쓰는 운영과 같게 하려고 트랜잭션으로 감싸지 않고, 만든 것은 끝나면 지운다.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = ["spring.jpa.properties.hibernate.generate_statistics=true", "spring.jpa.properties.hibernate.session_factory.statement_inspector=dev.yona.web.QueryCountTest\$Recorder"])
class ProjectAndUserQueryCountTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var emf: EntityManagerFactory
    @Autowired private lateinit var em: EntityManager
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var deletion: ProjectDeletionService
    @Autowired private lateinit var transactions: TransactionTemplate

    private var sequence = 0
    private val createdProjects = mutableListOf<Project>()
    private val createdOrganizations = mutableListOf<Organization>()
    private val createdUsers = mutableListOf<User>()

    @AfterEach
    fun cleanUp() {
        createdProjects.forEach { p -> projects.findById(p.id!!).ifPresent { deletion.delete(it) } }
        transactions.executeWithoutResult {
            for (org in createdOrganizations) for (sql in listOf("delete from favorite_organization where organization_id = :id", "delete from organization where id = :id")) em.createNativeQuery(sql).setParameter("id", org.id).executeUpdate()
            for (user in createdUsers) for (sql in listOf("delete from recent_project where user_id = :id", "delete from watch where user_id = :id", "delete from n4user where id = :id")) em.createNativeQuery(sql).setParameter("id", user.id).executeUpdate()
            em.createNativeQuery("delete from audit_log").executeUpdate(); em.createNativeQuery("delete from audit_chain_head").executeUpdate()
        }
    }

    private fun <T : Any> persist(entity: T): T = entity.also { em.persist(it) }

    private fun user(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "pq$n", name = "pq$n", email = "pq$n@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt))).also { createdUsers += it }
    }

    private fun login(user: User) = MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234")) }

    /** 트랜잭션 안에서 부른다. */
    private fun project(owner: String = "pqo${++sequence}", scope: ProjectScope = ProjectScope.PUBLIC, organization: Organization? = null): Project {
        val p = persist(Project(owner = owner, name = "pqp${++sequence}", vcs = "GIT", projectScope = scope, organization = organization, createdDate = Date()))
        persist(ProjectMenuSetting(project = p, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = false))
        createdProjects += p
        return p
    }

    private fun join(user: User, project: Project, role: RoleType = RoleType.MEMBER) = persist(ProjectUser(user = user, project = project, role = roles.findById(role.id).get()))

    private fun <T : Any> prepare(action: () -> T): T = requireNotNull(transactions.execute { action() })

    private fun statements(): Long = emf.unwrap(SessionFactory::class.java).statistics.prepareStatementCount

    private fun counted(action: () -> Unit): Long { val before = statements(); action(); return statements() - before }

    /** 한 번 열어 예열한 뒤 다시 열 때의 질의 수이다. */
    private fun queries(path: String, session: MockHttpSession? = null): Long {
        val open = { mockMvc.perform(get(path).apply { session?.let { session(it) } }).andExpect(status().isOk); Unit }
        open()
        return counted(open)
    }

    private fun assertSame(few: Long, many: Long, what: String) {
        println("QUERYCOUNT $what 적을 때=$few 많을 때=$many")
        assertEquals(few, many, "$what 마다 따로 읽는 질의가 있다")
    }

    @Test
    fun `프로젝트를 지울 때 이슈와 댓글과 풀 리퀘스트마다 질의하지 않는다 (07-23)`() {
        fun deleting(count: Int): Long {
            val author = user()
            val p = prepare {
                val p = project(); val other = project()
                for (i in 1..count) {
                    val issue = persist(Issue(project = p, number = i.toLong(), title = "t$i", state = State.OPEN, authorId = author.id, authorLoginId = author.loginId))
                    persist(IssueComment(contents = "c", createdDate = Date(), issue = issue, projectId = p.id!!))
                    persist(PullRequest(title = "p$i", fromProject = other, toProject = p, contributor = author, created = Date(), state = State.OPEN, number = i.toLong()))
                }
                p
            }
            return counted { transactions.executeWithoutResult { deletion.delete(projects.findById(p.id!!).get()) } }
        }
        deleting(1)
        assertSame(deleting(3), deleting(12), "지울 것")
    }

    @Test
    fun `멘션 후보는 글쓴이와 구독자마다 질의하지 않는다 (07-25)`() {
        fun mentioning(count: Int): Long {
            val member = user(); val watchers = (1..count).map { user() }
            val p = prepare {
                val p = project(scope = ProjectScope.PRIVATE)
                join(member, p)
                watchers.forEach { persist(Watch(user = it, resourceType = ResourceType.PROJECT, resourceId = p.id.toString())) }
                p
            }
            return queries("/${p.owner}/${p.name}/mentionList?mentionType=user&query=x", login(member))
        }
        assertSame(mentioning(3), mentioning(12), "후보")
    }

    @Test
    fun `대시보드는 담당자와 마일스톤과 라벨마다 질의하지 않는다 (07-26)`() {
        fun dashboard(count: Int): Long {
            val people = (1..count).map { user() }
            val p = prepare {
                val p = project()
                val category = persist(IssueLabelCategory(project = p, name = "분류"))
                people.forEachIndexed { i, person ->
                    val label = persist(IssueLabel(category = category, color = "#fff", name = "l$i", project = p))
                    val assignee = persist(Assignee(user = person, project = p))
                    val milestone = persist(Milestone(title = "m$i", state = State.OPEN, project = p))
                    persist(Issue(project = p, number = i + 1L, title = "t", state = State.OPEN, assignee = assignee, milestone = milestone, labels = mutableSetOf(label)))
                }
                p
            }
            return queries("/${p.owner}/${p.name}?tabId=dashboard")
        }
        assertSame(dashboard(3), dashboard(12), "대시보드 항목")
    }

    @Test
    fun `사용자 페이지는 이슈와 풀 리퀘스트마다 질의하지 않는다 (08-22)`() {
        fun page(count: Int): Long {
            val me = user(); val authors = (1..count).map { user() }
            prepare {
                val p = project()
                val mine = persist(Assignee(user = me, project = p))
                authors.forEachIndexed { i, author ->
                    persist(Issue(project = p, number = i + 1L, title = "t", state = State.OPEN, assignee = mine, authorId = author.id, authorLoginId = author.loginId, authorName = author.name, createdDate = Date(), updatedDate = Date()))
                    persist(PullRequest(title = "p", fromProject = p, toProject = p, contributor = me, created = Date(), updated = Date(), state = State.OPEN, number = i + 1L))
                }
            }
            return queries("/${me.loginId}")
        }
        assertSame(page(3), page(12), "활동")
    }

    @Test
    fun `사용자 메뉴는 프로젝트마다 로고와 권한을 되풀이해 묻지 않는다 (08-23)`() {
        fun menu(count: Int): Long {
            val me = user()
            prepare {
                val org = persist(Organization(name = "pqorg${++sequence}", created = Date())).also { createdOrganizations += it }
                persist(dev.yona.domain.misc.FavoriteOrganization(user = me, organization = org, organizationName = org.name))
                repeat(count) {
                    val p = project(owner = org.name!!, scope = ProjectScope.PRIVATE, organization = org)
                    join(me, p)
                    persist(dev.yona.domain.project.RecentProject(userId = me.id, owner = p.owner, project = p, projectName = p.name))
                    persist(Watch(user = me, resourceType = ResourceType.PROJECT, resourceId = p.id.toString()))
                }
            }
            return queries("/user/usermenuTabContentList", login(me))
        }
        val few = menu(3); val many = menu(12)
        println("QUERYCOUNT 사용자 메뉴 3개=$few 12개=$many")
        assertTrue(many - few <= 9 * 2, "같은 프로젝트가 여러 목록에 나와도 권한은 한 번만 본다: 3개 $few, 12개 $many")
    }

    @Test
    fun `조직 홈은 프로젝트의 구성원마다 질의하지 않는다 (08-24)`() {
        fun home(members: Int): Long {
            val people = (1..members).map { user() }
            val org = prepare {
                val org = persist(Organization(name = "pqorg${++sequence}", created = Date())).also { createdOrganizations += it }
                repeat(2) { val p = project(owner = org.name!!, organization = org); people.forEach { join(it, p) } }
                org
            }
            return queries("/organizations/${org.name}")
        }
        assertSame(home(3), home(12), "구성원")
    }
}
