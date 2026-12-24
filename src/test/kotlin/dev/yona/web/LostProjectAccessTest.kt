package dev.yona.web

import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.misc.FavoriteIssue
import dev.yona.domain.misc.FavoriteIssueRepository
import dev.yona.domain.misc.FavoriteProject
import dev.yona.domain.misc.FavoriteProjectRepository
import dev.yona.domain.misc.RecentIssue
import dev.yona.domain.misc.RecentIssueRepository
import dev.yona.domain.misc.Watch
import dev.yona.domain.misc.WatchRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.RecentProject
import dev.yona.domain.project.RecentProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 사용자별로 저장한 기록(즐겨찾기, 최근 방문, 구독, 최근 본 글)을 다시 보여 주는 모든 화면이 **지금의** 읽기 권한을 따르는지 한곳에서 검증한다(A-672).
 *
 * 기록을 남긴 뒤 프로젝트가 비공개로 바뀐 사용자가 화면을 차례로 열어 프로젝트 이름, 설명, 이슈와 글 제목이 어디에도 없는지 본다. 이런 화면을 새로 만들면
 * [screens]에 주소를 더한다.
 */
@AutoConfigureMockMvc
@Transactional
class LostProjectAccessTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var postings: PostingRepository
    @Autowired private lateinit var favoriteProjects: FavoriteProjectRepository
    @Autowired private lateinit var favoriteIssues: FavoriteIssueRepository
    @Autowired private lateinit var recentProjects: RecentProjectRepository
    @Autowired private lateinit var recentIssues: RecentIssueRepository
    @Autowired private lateinit var watches: WatchRepository

    private val screens = listOf(
        "/user/usermenuTabContentList", "/user/favoriteProjects", "/user/favoriteIssues", "/user/issues", "/user/issues?favoriteId=1",
        "/user/editform/notifications", "/user/issues/new", "/lostopen/openproject/issueform"
    )

    private fun newUser(login: String): User {
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = login, name = login, email = "$login@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User) = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    private fun project(owner: String, name: String, scope: ProjectScope): Project {
        val project = projects.save(Project(owner = owner, name = name, vcs = "GIT", projectScope = scope, overview = "$name overview", createdDate = Date()))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(project)
        return project
    }

    /** [user]가 [project]와 그 안의 이슈, 글에 남길 수 있는 기록을 모두 남긴다. */
    private fun leaveRecords(user: User, project: Project): Issue {
        val issue = issues.save(Issue(project = project, number = 1, title = "${project.name}-issue-title", body = "b", state = State.OPEN, createdDate = Date(), updatedDate = Date()))
        val posting = postings.save(Posting(project = project, number = 1, title = "${project.name}-post-title", body = "b", createdDate = Date(), updatedDate = Date()))
        favoriteProjects.save(FavoriteProject(user = user, project = project, owner = project.owner, projectName = project.name))
        favoriteIssues.save(FavoriteIssue(user = user, issue = issue))
        recentProjects.save(RecentProject(userId = user.id, owner = project.owner, project = project, projectName = project.name))
        recentIssues.save(RecentIssue(user = user, issue = issue, title = issue.title, url = "/${project.owner}/${project.name}/issue/1", createdDate = Date()))
        recentIssues.save(RecentIssue(user = user, postingId = posting.id, title = posting.title, url = "/${project.owner}/${project.name}/post/1", createdDate = Date()))
        watches.save(Watch(user = user, resourceType = ResourceType.PROJECT, resourceId = project.id.toString()))
        return issue
    }

    private fun body(url: String, session: MockHttpSession): String = mockMvc.perform(get(url).session(session)).andReturn().response.contentAsString

    @Test
    fun `읽기 권한을 잃은 프로젝트의 이름과 제목은 기록을 보여 주는 어느 화면에도 없다`() {
        val me = newUser("lostviewer")
        leaveRecords(me, project("lostopen", "openproject", ProjectScope.PUBLIC))
        leaveRecords(me, project("lostowner", "secretproject", ProjectScope.PRIVATE))
        val session = login(me)
        val leaked = screens.filter { url -> body(url, session).let { "secretproject" in it || "lostowner" in it } }
        assertEquals(emptyList(), leaked)
    }

    @Test
    fun `읽을 수 있는 프로젝트의 기록은 그대로 보인다`() {
        val me = newUser("lostviewer")
        leaveRecords(me, project("lostopen", "openproject", ProjectScope.PUBLIC))
        val session = login(me)
        val menu = body("/user/usermenuTabContentList", session)
        assertTrue("openproject-issue-title" in menu && "openproject-post-title" in menu)
        listOf("/user/favoriteProjects", "/user/editform/notifications", "/user/issues/new").forEach { assertTrue("openproject" in body(it, session), it) }
    }

    @Test
    fun `이슈 폼에 읽을 수 없는 부모 이슈 번호를 넣어도 제목이 나오지 않는다`() {
        val me = newUser("lostviewer")
        project("lostopen", "openproject", ProjectScope.PUBLIC)
        val hidden = leaveRecords(newUser("someoneelse"), project("lostowner", "secretproject", ProjectScope.PRIVATE))
        assertTrue("secretproject-issue-title" !in body("/lostopen/openproject/issueform?parentIssueId=${hidden.id}", login(me)))
    }
}
