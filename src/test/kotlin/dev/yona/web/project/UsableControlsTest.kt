package dev.yona.web.project

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.issue.Issue
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamPermission.WRITE
import dev.yona.domain.user.User
import dev.yona.repository.RepositoryService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamScreenClient
import dev.yona.support.TeamTestSupport
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.transaction.annotation.Transactional
import java.io.File
import kotlin.test.assertEquals

/** 할 수 없는 일의 단추와 주소는 숨기고 할 수 있는 사람에게는 방법을 알리는지 검증한다(`decisions.md` D-170). */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-usable-controls"])
class UsableControlsTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var directory: dev.yona.domain.team.TeamDirectory
    @Autowired private lateinit var categories: dev.yona.domain.issue.IssueLabelCategoryRepository
    @Autowired private lateinit var labels: dev.yona.domain.issue.IssueLabelRepository
    @Autowired private lateinit var sharers: dev.yona.domain.issue.IssueSharerRepository
    @Autowired private lateinit var access: dev.yona.access.AccessControl
    @Autowired private lateinit var sharing: dev.yona.domain.issue.IssueSharerService
    @Autowired private lateinit var teamService: dev.yona.domain.team.TeamService
    @Autowired private lateinit var memberships: dev.yona.access.MembershipReader
    @Autowired private lateinit var locks: dev.yona.domain.lfs.LfsLockRepository
    @Autowired private lateinit var transfers: dev.yona.domain.project.ProjectTransferService

    private lateinit var screen: TeamScreenClient
    private lateinit var project: Project
    private lateinit var issue: Issue
    private lateinit var manager: User
    private lateinit var member: User
    private lateinit var writer: User
    private lateinit var reader: User

    @BeforeEach
    fun prepare() {
        screen = TeamScreenClient(mockMvc); val organization = given.organization(); project = given.project(organization)
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true)); repositories.createRepository(project)
        manager = given.manager(project); member = given.user().also { given.join(it, project) }; writer = given.teammate(organization, project, WRITE); reader = given.teammate(organization, project, READ)
        issue = given.issue(project)
    }

    @AfterEach
    fun clean() { File("build/tmp/it-usable-controls").deleteRecursively() }

    private val base get() = "/${project.owner}/${project.name}"
    private fun has(users: List<User>, path: String, selector: String) = users.map { screen.page(it, base + path).select(selector).isNotEmpty() }

    @Test
    fun `빈 저장소에 처음 올리는 방법은 코드를 올릴 수 있는 사람 모두에게 보인다`() {
        for (vcs in listOf("GIT", "Mercurial", "Subversion")) {
            project.vcs = vcs; projects.save(project); repositories.createRepository(project)
            assertEquals(listOf(true, true, true, false), has(listOf(manager, member, writer, reader), "/code", ".nohead-wrap .clone-url"), vcs)
        }
    }

    @Test
    fun `복제 주소는 코드를 볼 수 있는 사람에게만 보인다`() {
        val orgPerson = given.orgUser(project.organization!!, RoleType.ORG_ADMIN)
        project.projectScope = ProjectScope.PUBLIC; projects.save(project); val people = listOf(member, reader, orgPerson, given.user())
        assertEquals(listOf(true, true, true, true), has(people, "", "#cloneURL"))
        project.isCodeAccessibleMemberOnly = true; projects.save(project)
        assertEquals(listOf(true, true, false, false), has(people, "", "#cloneURL")); assertEquals(listOf(true, true, false, false), has(people, "", "#cloneURLBtn"))
    }

    @Test
    fun `포크 단추는 코드를 볼 수 있는 사람에게만, 새 풀 리퀘스트 단추는 만들 수 있는 사람에게만 있다 (I-313)`() {
        val orgPerson = given.orgUser(project.organization!!, RoleType.ORG_ADMIN); val fork = "a[href$=/newFork]"; val create = ".shell-main a[href$=/newPullRequestForm]"
        for (path in listOf("?tabId=dashboard", "/pullRequests")) assertEquals(listOf(true, true, true, false), has(listOf(manager, member, writer, reader), path, create), path)
        project.projectScope = ProjectScope.PUBLIC; project.isCodeAccessibleMemberOnly = true; projects.save(project)
        assertEquals(listOf(true, true, false, false), has(listOf(member, reader, orgPerson, given.user()), "", fork))
    }

    @Autowired private lateinit var em: jakarta.persistence.EntityManager
    @Autowired private lateinit var assignees: dev.yona.domain.pullrequest.PullRequestAssigneeService

    @Test
    fun `최근에 올린 브랜치 옆의 풀 리퀘스트 링크는 만들 수 있는 사람에게만 있고 내 포크에 올렸으면 내게 있다 (I-445)`() {
        project.projectScope = ProjectScope.PUBLIC; projects.save(project); val me = given.user(); val link = ".alert a[href*=newPullRequestForm]"
        val fork = projects.save(Project(owner = me.loginId, name = project.name, vcs = "GIT", projectScope = ProjectScope.PUBLIC, originalProject = project)).also { given.join(me, it, RoleType.MANAGER); repositories.createRepository(it) }
        menuSettings.save(ProjectMenuSetting(project = fork, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true))
        em.persist(dev.yona.domain.project.PushedBranch(project = fork, name = "refs/heads/topic", pushedDate = java.util.Date())); em.flush()
        fun shown(user: User, at: Project) = screen.page(user, "/${at.owner}/${at.name}/pullRequests").select(link).isNotEmpty()
        assertEquals(listOf(true, false), listOf(shown(me, fork), shown(reader, fork)))
    }

    @Test
    fun `코드를 볼 수 없는 사람은 풀 리퀘스트의 담당자 후보가 아니고 정할 수도 없다 (I-444)`() {
        project.projectScope = ProjectScope.PROTECTED; project.isCodeAccessibleMemberOnly = true; projects.save(project)
        val plain = given.orgUser(project.organization!!); val everywhere = given.teammate(project.organization!!, all = READ); val pr = given.pullRequest(project, manager); em.flush()
        val people = listOf(member, writer, reader, plain, everywhere); val wanted = listOf(true, true, true, false, false)
        assertEquals(wanted, people.map { who -> who.id in assignees.candidates(pr, manager).map { it.id } }); assertEquals(wanted, people.map { who -> who.id in assignees.candidates(project, manager).map { it.id } })
        for (query in listOf("", "&query=")) assertEquals(wanted, people.map { "\"${it.loginId}\"" in screen.open(manager, "$base/assignableUsers?target=pullRequest$query${if (query == "") "" else it.loginId}").contentAsString }, query)
        assertEquals(true, "\"${plain.loginId}\"" in screen.open(manager, "$base/assignableUsers").contentAsString, "이슈의 후보는 그대로이다")
        assertEquals(wanted.map { it }, people.map { assignees.set(pr, it, manager) != dev.yona.domain.pullrequest.AssignResult.NOT_CANDIDATE })
        val address = screen.page(manager, "$base/pullRequest/${pr.number}").selectFirst("#pr-meta")!!.attr("data-candidates-url"); assertEquals("$base/assignableUsers?target=pullRequest", address)
    }

    @Test
    fun `등록되지 않은 사이트 관리자도 새 풀 리퀘스트에서 보내는 프로젝트를 고를 수 있다 (I-490)`() {
        val site = given.siteAdmin(); dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "1".toByteArray()))
        assertEquals(listOf(project.id.toString()), screen.page(site, "$base/newPullRequestForm").select("select[name=fromProjectId] option").map { it.attr("value") }.filter { it.isNotEmpty() })
    }

    @Test
    fun `탈퇴 단추는 나갈 수 있는 구성원에게만 있다 (I-491)`() {
        val site = given.siteAdmin(); val own = given.project(owner = site.loginId).also { given.join(site, it, RoleType.MANAGER) }; val hired = given.siteAdmin().also { given.join(it, project) }; given.join(site, project, RoleType.SITEMANAGER)
        menuSettings.save(ProjectMenuSetting(project = own, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = true)); repositories.createRepository(own)
        fun leaves(user: User, at: Project) = screen.page(user, "/${at.owner}/${at.name}").select("#projectLeaveBtn").isNotEmpty()
        assertEquals(listOf(true, true, false, false), listOf(leaves(member, project), leaves(hired, project), leaves(site, project), leaves(site, own)))
    }

    @Test
    fun `잠긴 계정은 풀 리퀘스트의 담당자로 찾아지지 않는다 (I-492)`() {
        member.state = dev.yona.domain.enumeration.UserState.LOCKED; em.flush()
        assertEquals(listOf(false, true), listOf(member, writer).map { "\"${it.loginId}\"" in screen.open(manager, "$base/assignableUsers?target=pullRequest&query=${it.loginId}").contentAsString })
        // 찾기 전의 목록에도 없고 정할 수도 없다(I-545)
        assertEquals(listOf(false, true), listOf(member, writer).map { "\"${it.loginId}\"" in screen.open(manager, "$base/assignableUsers?target=pullRequest").contentAsString })
        assertEquals(dev.yona.domain.pullrequest.AssignResult.NOT_CANDIDATE, assignees.set(given.pullRequest(project, manager), member, manager))
    }

    @Autowired private lateinit var emf: jakarta.persistence.EntityManagerFactory

    @Test
    fun `풀 리퀘스트의 담당자 후보를 찾을 때 사람마다 권한을 묻지 않는다 (I-507)`() {
        project.projectScope = ProjectScope.PROTECTED; projects.save(project); repeat(40) { given.orgUser(project.organization!!) }; em.flush(); em.clear()
        val statistics = emf.unwrap(org.hibernate.SessionFactory::class.java).statistics.also { it.isStatisticsEnabled = true }
        try {
            val before = statistics.prepareStatementCount; assertEquals(true, assignees.candidates(projects.findById(project.id!!).get(), manager).size > 40)
            assertEquals(true, statistics.prepareStatementCount - before < 20, "질의 ${statistics.prepareStatementCount - before}개")
        } finally { statistics.isStatisticsEnabled = false }
    }

    @Test
    fun `담당자 필터에는 풀 리퀘스트를 볼 수 있는 사람과 이미 담당한 사람만 있다 (I-510)`() {
        project.projectScope = ProjectScope.PROTECTED; project.isCodeAccessibleMemberOnly = true; projects.save(project)
        val never = given.orgUser(project.organization!!); val before = given.orgUser(project.organization!!); given.pullRequest(project, manager).assignees.add(before); em.flush()
        val offered = screen.page(manager, "$base/pullRequests").select("select[name=assigneeId] option").map { it.attr("value") }
        assertEquals(listOf(true, true, false), listOf(member, before, never).map { it.id.toString() in offered })
    }

    @Test
    fun `비공개 조직 프로젝트의 담당자를 찾으면 목록처럼 열 수 있는 사람만 나온다 (I-536)`() {
        val plain = given.orgUser(project.organization!!); val head = given.orgUser(project.organization!!, RoleType.ORG_ADMIN); em.flush()
        fun found(who: User) = "\"${who.loginId}\"" in screen.open(manager, "$base/assignableUsers?query=${who.loginId}").contentAsString
        assertEquals(listOf(true, true, true, false), listOf(member, reader, head, plain).map(::found))
        project.projectScope = ProjectScope.PROTECTED; projects.save(project); em.flush(); assertEquals(true, found(plain))
    }

    @Test
    fun `읽기 팀으로 들어온 사람도 이슈 목록에서 내게 할당된 것을 고른다 (I-538)`() {
        fun mine(who: User) = screen.page(who, "$base/issues").select("select#assigneeId option[value=${who.id}]:not([data-login-id])").isNotEmpty()
        assertEquals(listOf(true, true, true), listOf(member, writer, reader).map(::mine))
        project.projectScope = ProjectScope.PUBLIC; projects.save(project); em.flush(); assertEquals(false, mine(given.user()))
    }

    @Test
    fun `공개와 그룹 공개 프로젝트의 팀 화면은 조직 구성원의 권한이 줄지 않는 것을 알린다 (I-547)`() {
        fun noticed() = screen.page(manager, "$base/setting/teams").select("#team-scope-notice").isNotEmpty()
        assertEquals(listOf(false, true, true), listOf(ProjectScope.PRIVATE, ProjectScope.PROTECTED, ProjectScope.PUBLIC).map { project.projectScope = it; projects.save(project); em.flush(); noticed() })
    }

    @Test
    fun `읽기 팀으로만 코드를 보는 조직 관리자는 브랜치와 태그를 지우거나 기본 브랜치를 바꾸지 못하고 단추도 없다 (I-564)`() {
        project.projectScope = ProjectScope.PROTECTED; project.isCodeAccessibleMemberOnly = true; projects.save(project)
        val chief = given.orgUser(project.organization!!, RoleType.ORG_ADMIN).also { person -> given.team(project.organization!!).also { given.put(it, person); given.grant(it, project, READ) } }
        dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "1".toByteArray())); dev.yona.support.GitTestSupport.createRef(repositories, project, "refs/heads/old"); dev.yona.support.GitTestSupport.createRef(repositories, project, "refs/tags/v1"); em.flush()
        fun seen(user: User) = listOf(screen.open(user, "$base/branches").status, screen.page(user, "$base/branches").select("[data-request-method=delete], [data-request-uri$=/setAsDefault]").size.coerceAtMost(1), screen.page(user, "$base/tags").select("[data-request-method=delete]").size)
        assertEquals(listOf(listOf(200, 0, 0), listOf(200, 1, 1)), listOf(seen(chief), seen(manager)))
        assertEquals(listOf(403, 403, 403), listOf(screen.send(chief, "$base/code/refs%2Fheads%2Fold/setAsDefault").status, screen.delete(chief, "$base/tags/v1").status, screen.delete(chief, "$base/code/refs%2Fheads%2Fold/").status))
        assertEquals(listOf(303, 303), listOf(screen.delete(manager, "$base/tags/v1").status, screen.delete(manager, "$base/code/refs%2Fheads%2Fold/").status))
    }

    @Test
    fun `새 마일스톤 단추와 단축키는 마일스톤을 만들 수 있는 사람에게만 있다`() {
        val people = listOf(manager, member, writer, reader); val own = given.issue(project, author = reader)
        for (path in listOf("/issueform", "/issue/${issue.number}", "?tabId=dashboard")) assertEquals(listOf(true, true, true, false), has(people, path, ".shell-main a[href$=/newMilestoneForm]"), path)
        assertEquals(listOf(true, false), has(listOf(manager, reader), "/issue/${own.number}/editform", "a[href$=/newMilestoneForm]"))
        assertEquals(listOf(true, false), listOf(member, reader).map { "/newMilestoneForm" in screen.open(it, "$base/milestones").contentAsString })
    }

    /** 코드를 구성원에게만 연 프로젝트의 조직 관리자 둘이다. 앞 사람은 읽기 팀으로 코드를 보고 뒤 사람은 보지 못한다. */
    private fun outsiders(): List<User> {
        project.projectScope = ProjectScope.PROTECTED; project.isCodeAccessibleMemberOnly = true; projects.save(project)
        return listOf(given.orgUser(project.organization!!, RoleType.ORG_ADMIN).also { person -> given.team(project.organization!!).also { given.put(it, person); given.grant(it, project, READ) } }, given.orgUser(project.organization!!, RoleType.ORG_ADMIN))
    }

    @Test
    fun `코드를 쓸 수 없는 조직 관리자는 설정에서도 기본 브랜치를 바꾸지 못하고 나머지 설정은 저장한다 (I-570)`() {
        val chiefs = outsiders(); dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "1".toByteArray())); dev.yona.support.GitTestSupport.createRef(repositories, project, "refs/heads/dev"); em.flush()
        val before = repositories.defaultBranch(project)
        fun save(user: User, overview: String) = screen.send(user, "$base/setting", "name" to project.name!!, "overview" to overview, "defaultBranch" to "refs/heads/dev", "code" to "true").status to repositories.defaultBranch(project)
        assertEquals(listOf(0, 0, 1), (chiefs + manager).map { screen.page(it, "$base/settingform").select("#project-default-branch").size })
        assertEquals(chiefs.map { 303 to before }, chiefs.map { save(it, "말${it.id}") }); assertEquals("말${chiefs.last().id}", projects.findById(project.id!!).get().overview)
        assertEquals(303 to "refs/heads/dev", save(manager, "끝"))
    }

    @Test
    fun `코드를 볼 수 없는 조직 관리자에게는 LFS의 경로를 보이지 않고 읽기 팀으로만 보면 잠금을 풀지 못한다 (I-571)`() {
        val (viewer, hidden) = outsiders(); val lock = locks.save(dev.yona.domain.lfs.LfsLock(projectId = project.id, path = "비밀.bin", pathHash = "0".repeat(64), ownerUserId = manager.id, lockedDate = java.util.Date())); em.flush()
        fun seen(user: User) = screen.page(user, "$base/setting/lfs").let { listOf("비밀.bin" in it.text(), it.select("#lfs-locks form").isNotEmpty()) }
        assertEquals(listOf(listOf(true, false), listOf(false, false), listOf(true, true)), listOf(viewer, hidden, manager).map(::seen))
        assertEquals(listOf(403, 403, 303), listOf(viewer, hidden, manager).map { screen.send(it, "$base/setting/lfs/locks/${lock.id}/delete").status })
    }

    @Test
    fun `프로젝트를 읽을 수 없는 조직 구성원은 멘션의 후보가 아니다 (I-572)`() {
        val plain = given.orgUser(project.organization!!); val chief = given.orgUser(project.organization!!, RoleType.ORG_ADMIN); em.flush()
        fun offered(json: String) = listOf(plain, chief, member).map { "\"${it.loginId}\"" in json }
        val request = given.pullRequest(project, manager); em.flush()
        fun both() = listOf("$base/mentionList?number=${issue.number}&resourceType=issue_post&mentionType=user", "$base/mentionListAtPullRequest?pullRequestId=${request.id}&mentionType=user").map { offered(screen.json(manager, it)) }
        assertEquals(listOf(listOf(false, true, true), listOf(false, true, true)), both())
        project.projectScope = ProjectScope.PROTECTED; project.isCodeAccessibleMemberOnly = true; projects.save(project); em.flush()
        assertEquals(listOf(listOf(true, true, true), listOf(false, false, true)), both())
    }

    @Test
    fun `잠긴 계정은 이슈의 담당자 후보가 아니고 사이트 관리자의 등록도 후보로 세지 않는다 (I-573, I-575)`() {
        val gone = given.user().also { given.join(it, project); it.state = dev.yona.domain.enumeration.UserState.LOCKED }; val site = given.user().also { given.join(it, project, RoleType.SITEMANAGER) }; val boss = given.siteAdmin(); em.flush()
        fun offered(viewer: User, query: String, who: User) = "\"${who.loginId}\"" in screen.json(viewer, "/${project.owner}/${project.name}/assignableUsers?query=$query")
        assertEquals(listOf(false, false, true), listOf(gone, site, member).map { offered(manager, "", it) })
        assertEquals(listOf(false, false, true), listOf(gone, site, member).map { offered(manager, it.loginId!!, it) })
        assertEquals(listOf(true, true), listOf("", boss.loginId!!).map { offered(boss, it, boss) })
    }

    @Test
    fun `이전할 곳의 로그인 ID는 대소문자를 가리지 않는다 (I-574)`() {
        val target = given.user(); em.flush()
        assertEquals(target.loginId, (transfers.request(project, manager, target.loginId!!.uppercase()) as? dev.yona.domain.project.ProjectTransferService.RequestResult.Requested)?.transfer?.destination)
    }

    @Test
    fun `팀 설명의 줄바꿈을 그대로 보이는 규칙이 있다 (I-576)`() {
        val css = File("app/assets/stylesheets").walk().filter { it.name == "_page.scss" }.joinToString("") { it.readText() }
        assertEquals(listOf(true, true), listOf("team-title-desc", "team-row-desc").map { Regex("\\.$it \\{[^}]*white-space: pre-line").containsMatchIn(css) })
    }

    @Test
    fun `볼 수 없는 사람과 잠긴 계정은 검색해도 멘션의 후보가 아니다 (I-585, I-586)`() {
        val left = given.user(); val writing = given.issue(project, left); val gone = given.user().also { given.join(it, project); it.state = dev.yona.domain.enumeration.UserState.LOCKED }; val request = given.pullRequest(project, manager); em.flush()
        val people = listOf(left, gone, member)
        fun offered(path: String, query: (User) -> String) = people.map { "\"${it.loginId}\"" in screen.json(manager, "$base/$path&mentionType=user&query=${query(it)}") }
        val seen = listOf("mentionList?number=${writing.number}&resourceType=issue_post", "mentionListAtPullRequest?pullRequestId=${request.id}").flatMap { path -> listOf(offered(path) { "" }, offered(path) { it.loginId!! }) }
        assertEquals(List(4) { listOf(false, false, true) }, seen)
        project.projectScope = ProjectScope.PUBLIC; projects.save(project); em.flush()
        assertEquals(listOf(true, false, true), offered("mentionListAtPullRequest?pullRequestId=${request.id}") { it.loginId!! })
    }

    @Test
    fun `읽기 팀으로만 코드를 보는 사람은 자기가 보낸 풀 리퀘스트의 브랜치도 지우지 못한다 (I-602)`() {
        project.isCodeAccessibleMemberOnly = true; projects.save(project)
        val both = given.teammate(project.organization!!, all = WRITE).also { person -> given.team(project.organization!!).also { given.put(it, person); given.grant(it, project, READ) } }
        dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "1".toByteArray()))
        fun answers(sender: User): List<Int> {
            dev.yona.support.GitTestSupport.createRef(repositories, project, "refs/heads/feature"); val request = given.pullRequest(project, sender).also { it.state = dev.yona.domain.enumeration.State.MERGED }; em.flush()
            return listOf(screen.delete(sender, "$base/pullRequest/${request.number}/deletefrombranch").status, screen.send(sender, "$base/pullRequest/${request.number}/restorefrombranch").status)
        }
        assertEquals(listOf(listOf(403, 403), listOf(303, 303)), listOf(both, writer).map(::answers))
    }

    @Test
    fun `멘션은 참여한 사이트 관리자를 검색해도 찾고 볼 사람이 없는 팀은 보이지 않는다 (I-604, I-605)`() {
        val organization = project.organization!!; val ops = given.siteAdmin(); val request = given.pullRequest(project, manager)
        val seeing = given.team(organization).also { given.put(it, reader) }; val blind = given.team(organization).also { given.put(it, given.orgUser(organization)) }; em.flush()
        val pull = "$base/mentionListAtPullRequest?pullRequestId=${request.id}&mentionType=user"
        assertEquals(true, "\"${ops.loginId}\"" in screen.json(manager, "$pull&query=${ops.loginId}"))
        val member = given.orgUser(organization).also { given.join(it, project) }; em.flush()
        for (path in listOf(pull, "$base/mentionList?number=${issue.number}&resourceType=issue_post&mentionType=user")) {
            val seen = screen.json(member, path)
            assertEquals(listOf(true, false), listOf(seeing, blind).map { "\"${organization.name}/${it.name}\"" in seen }, path)
        }
    }

    @Test
    fun `잠긴 계정은 팀에 넣을 사람으로 보이지 않는다 (I-606)`() {
        val organization = project.organization!!; val left = given.orgUser(organization).also { it.state = dev.yona.domain.enumeration.UserState.LOCKED }; val here = given.orgUser(organization); em.flush()
        assertEquals(listOf(false, true), directory.candidates(given.team(organization)).map { it.id }.let { ids -> listOf(left, here).map { it.id in ids } })
    }

    @Test
    fun `풀 리퀘스트와 이슈를 쓰고 고치는 화면도 그 글을 볼 수 있는 사람만 부르게 한다 (I-610, I-611)`() {
        outsiders(); val plain = given.orgUser(project.organization!!); val bob = given.user(); sharers.save(dev.yona.domain.issue.IssueSharer(user = bob, loginId = bob.loginId, issue = issue))
        dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "1".toByteArray())); val request = given.pullRequest(project, manager); em.flush()
        fun offered(query: String) = screen.json(manager, "$base/mentionList?mentionType=user&$query").let { json -> listOf(plain, member, bob).map { "\"${it.loginId}\"" in json } }
        assertEquals(listOf(listOf(true, true, false), listOf(false, true, false), listOf(true, true, true)), listOf(offered(""), offered("code=true"), offered("number=${issue.number}&resourceType=issue_post")))
        fun asks(path: String) = Regex("mentionList[^\"]*").find(screen.open(manager, "$base/$path").contentAsString)?.value?.replace("\\/", "/")?.replace("\\u0026", "&")
        assertEquals(listOf("mentionList?code=true", "mentionList?code=true", "mentionList?number=${issue.number}&resourceType=issue_post"), listOf("newPullRequestForm", "pullRequest/${request.number}/editform", "issue/${issue.number}/editform").map(::asks))
    }

    @Test
    fun `코드를 볼 수 없는 사람에게는 라벨이 쓰인 풀 리퀘스트의 수를 알리지 않는다 (I-613)`() {
        val (_, hidden) = outsiders(); val category = categories.save(dev.yona.domain.issue.IssueLabelCategory(project = project, name = "분류", isExclusive = false)); val label = labels.save(dev.yona.domain.issue.IssueLabel(project = project, category = category, name = "라벨", color = "#112233"))
        given.pullRequest(project, manager).also { it.labels.add(label) }; em.flush()
        assertEquals(listOf("0", "1"), listOf(hidden, manager).map { screen.page(it, "$base/issue/labelsform").selectFirst("[data-used-pulls]")!!.attr("data-used-pulls") })
    }

    @Test
    fun `남의 저장소를 읽기만 하는 사람은 그 브랜치를 자기 프로젝트로 보내 병합해도 지우지 못한다 (I-618)`() {
        project.projectScope = ProjectScope.PUBLIC; projects.save(project); val thief = given.user(); val own = given.project().also { repositories.createRepository(it); menuSettings.save(ProjectMenuSetting(project = it, code = true, pullRequest = true)); given.join(thief, it, RoleType.MANAGER) }
        for (target in listOf(project, own)) dev.yona.support.GitTestSupport.commitFiles(repositories, target, mapOf("a.txt" to "1".toByteArray()))
        dev.yona.support.GitTestSupport.createRef(repositories, project, "refs/heads/feature")
        fun sent(from: Project, to: Project, sender: User) = given.pullRequest(to, sender).also { it.fromProject = from; it.state = dev.yona.domain.enumeration.State.MERGED }
        val stolen = sent(project, own, thief); val honest = sent(own, project, thief); val foreign = sent(own, project, manager); em.flush()
        fun may(user: User, request: dev.yona.domain.pullrequest.PullRequest) = access.canManageFromBranch(user, request)
        assertEquals(403, screen.delete(thief, "/${own.owner}/${own.name}/pullRequest/${stolen.number}/deletefrombranch").status)
        // 보낸 사람이 보내는 저장소에 올릴 수 있으면, 받는 쪽의 관리자도 v1.6처럼 지운다. 보낸 사람도 올릴 수 없는 저장소이면 아무도 지우지 못한다
        assertEquals(listOf(false, true, true, false), listOf(may(thief, stolen), may(thief, honest), may(manager, honest), may(manager, foreign)))
    }

    @Test
    fun `코드를 볼 수 없는 사람에게는 풀 리퀘스트의 후보를 알리지 않고 열 수 없는 작성자에게 맡기라고 하지 않는다 (I-619, I-620)`() {
        val left = given.user(); val writing = given.issue(project, left); em.flush()
        fun toAuthor(author: User, number: Long) = "\"${author.loginId}\"" in screen.json(manager, "$base/issue/$number/assignableUsers")
        val mine = given.issue(project, member); em.flush(); assertEquals(listOf(false, true), listOf(toAuthor(left, writing.number!!), toAuthor(member, mine.number!!)))
        val (viewer, hidden) = outsiders()
        assertEquals(List(2) { listOf(200, 403) }, listOf("assignableUsers?target=pullRequest", "mentionList?mentionType=user&code=true").map { path -> listOf(viewer, hidden).map { screen.jsonStatus(it, "$base/$path") } })
    }

    @Test
    fun `보내는 저장소에 올릴 수 없는 사람은 남의 풀 리퀘스트가 보내는 브랜치를 바꾸지 못하고 제목은 고친다 (I-633)`() {
        val fork = given.project(scope = ProjectScope.PUBLIC).also { repositories.createRepository(it); menuSettings.save(ProjectMenuSetting(project = it, code = true, pullRequest = true)) }; val sender = given.manager(fork)
        for (target in listOf(project, fork)) dev.yona.support.GitTestSupport.commitFiles(repositories, target, mapOf("a.txt" to "1".toByteArray()))
        for (name in listOf("feature", "release")) dev.yona.support.GitTestSupport.createRef(repositories, fork, "refs/heads/$name")
        val request = given.pullRequest(project, sender).also { it.fromProject = fork }; em.flush()
        fun edit(user: User, branch: String) = screen.send(user, "$base/pullRequest/${request.number}/edit", "title" to "고친 제목", "body" to "b", "fromBranch" to "refs/heads/$branch", "toBranch" to "refs/heads/master").status
        assertEquals(listOf(403, 303), listOf(edit(manager, "release"), edit(manager, "feature"))); given.join(manager, fork); em.flush(); assertEquals(303, edit(manager, "release"))
    }

    @Test
    fun `더 고를 수 없는 지금의 담당자도 이름과 사진으로 보이고 비슷한 아이디의 다른 사람이 앞에 오지 않는다 (I-642)`() {
        val site = given.user().also { given.join(it, project, RoleType.SITEMANAGER) }; val gone = given.user().also { given.join(it, project) }
        val similar = given.user().also { it.loginId = "${member.loginId}0"; given.join(it, project) }; val assigned = listOf(site, gone, member).map { given.issue(project, manager, it) }; gone.state = dev.yona.domain.enumeration.UserState.LOCKED; em.flush()
        fun first(path: String, who: User, type: String) = Regex("\"loginId\":\"([^\"]*)\"").find(screen.json(manager, "$path/assignableUsers?query=${who.loginId}$type"))?.groupValues?.get(1)
        val people = listOf(site, gone, member)
        assertEquals(List(2) { people.map { it.loginId } }, listOf(people.zip(assigned).map { (who, at) -> first("$base/issue/${at.number}", who, "&type=loginId") }, people.map { first(base, it, "&type=loginId") }))
        // 새로 찾아 고를 때는 나오지 않는다. 담당자가 아닌 사람은 아이디를 정확히 물어도 나오지 않는다
        assertEquals(listOf(null, null, null), listOf(first(base, site, ""), first(base, gone, ""), first(base, given.user().also { em.flush() }, "&type=loginId"))); assertEquals(false, similar.id == member.id)
    }

    @Test
    fun `풀 리퀘스트를 쓰는 화면도 구성원이 아닌 사이트 관리자를 검색하고 후보가 잘리면 알린다 (I-649, I-651)`() {
        project.projectScope = ProjectScope.PUBLIC; project.isCodeAccessibleMemberOnly = true; projects.save(project); val ops = given.siteAdmin(); val many = (1..12).map { given.user().also { given.join(it, project); it.name = "여럿 $it" } }; em.flush()
        assertEquals(listOf(true, false), listOf("query=${ops.loginId}&", "").map { "\"${ops.loginId}\"" in screen.json(manager, "$base/mentionList?mentionType=user&code=true&${it}x=1") })
        val cut = screen.jsonResponse(manager, "$base/assignableUsers?target=pullRequest&query=여럿"); assertEquals("items 10/12", cut.getHeader("Content-Range"))
    }

    @Test
    fun `조직 밖의 프로젝트 관리자가 공유해도 쓰기 팀의 사람이 공유받고 잠긴 계정은 팀에 넣지 못한다 (I-650, I-652)`() {
        assertEquals("added", sharing.changeByProject(issue, manager, project.id!!, true)?.action); em.flush()
        assertEquals(true, sharers.findByIssueId(issue.id!!).any { it.loginId == writer.loginId })
        val organization = project.organization!!; val admin = given.orgUser(organization, RoleType.ORG_ADMIN); val gone = given.orgUser(organization).also { it.state = dev.yona.domain.enumeration.UserState.LOCKED }; val team = given.team(organization); em.flush()
        assertEquals("INACTIVE_USER", teamService.addMember(team, gone.loginId, admin)?.name); assertEquals(null, given.membersOf(team)[gone.loginId])
    }

    @Test
    fun `읽기 팀으로만 코드를 보는 사람은 다른 팀의 쓰기 권한으로 풀 리퀘스트를 만들지 못하고 단추도 없다 (I-658)`() {
        project.isCodeAccessibleMemberOnly = true; projects.save(project)
        val both = given.teammate(project.organization!!, all = WRITE).also { person -> given.team(project.organization!!).also { given.put(it, person); given.grant(it, project, READ) } }
        dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "1".toByteArray())); dev.yona.support.GitTestSupport.createRef(repositories, project, "refs/heads/feature"); em.flush()
        fun answers(user: User) = listOf(
            screen.page(user, "$base/pullRequests").select("a[href$=/newPullRequestForm]").size.coerceAtMost(1), screen.open(user, "$base/newPullRequestForm").status,
            screen.send(user, "$base/pullRequests", "fromProjectId" to project.id.toString(), "toProjectId" to project.id.toString(), "fromBranch" to "refs/heads/feature", "toBranch" to "refs/heads/master", "title" to "t", "body" to "b").status
        )
        assertEquals(listOf(listOf(0, 403, 403), listOf(1, 200, 303)), listOf(both, writer).map(::answers))
    }

    @Test
    fun `자기 포크의 화면에서 시작해도 보낼 수 없는 저장소의 브랜치로는 풀 리퀘스트를 만들지 못한다 (I-664)`() {
        project.isCodeAccessibleMemberOnly = true; projects.save(project)
        val both = given.teammate(project.organization!!, all = WRITE).also { person -> given.team(project.organization!!).also { given.put(it, person); given.grant(it, project, READ) } }
        fun fork(user: User) = given.project().also { it.originalProject = project; projects.save(it); repositories.createRepository(it); menuSettings.save(ProjectMenuSetting(project = it, code = true, pullRequest = true)); given.join(user, it, RoleType.MANAGER); dev.yona.support.GitTestSupport.commitFiles(repositories, it, mapOf("a.txt" to "1".toByteArray())) }
        dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "1".toByteArray())); dev.yona.support.GitTestSupport.createRef(repositories, project, "refs/heads/feature")
        val forks = listOf(both, writer).map { it to fork(it) }; em.flush()
        val ids = "fromProjectId=${project.id}"
        val seen = forks.map { (user, own) -> val at = "/${own.owner}/${own.name}"
            listOf(
                screen.page(user, "$at/newPullRequestForm").select("select[name=fromProjectId] option[value=${project.id}]").size, screen.open(user, "$at/newPullRequestForm?$ids&toProjectId=${own.id}").status,
                screen.open(user, "$at/newPullRequest/mergeResult?$ids&toProjectId=${own.id}&fromBranch=refs/heads/feature&toBranch=refs/heads/master").status,
                screen.send(user, "$at/pullRequests", "fromProjectId" to project.id.toString(), "toProjectId" to own.id.toString(), "fromBranch" to "refs/heads/feature", "toBranch" to "refs/heads/master", "title" to "t", "body" to "b").status
            )
        }
        assertEquals(listOf(listOf(0, 403, 403, 403), listOf(1, 200, 200, 303)), seen)
    }

    @Test
    fun `남의 포크에서 온 풀 리퀘스트도 고칠 수 있는 사람이면 수정 화면의 병합 확인이 된다 (I-678, I-680)`() {
        project.projectScope = ProjectScope.PUBLIC; projects.save(project); val fork = given.project(scope = ProjectScope.PUBLIC).also { it.originalProject = project; projects.save(it); repositories.createRepository(it); menuSettings.save(ProjectMenuSetting(project = it, code = true, pullRequest = true)) }
        dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "1".toByteArray())); dev.yona.support.GitTestSupport.commitFiles(repositories, fork, mapOf("a.txt" to "1".toByteArray())); dev.yona.support.GitTestSupport.createRef(repositories, fork, "refs/heads/feature")
        val request = given.pullRequest(project, given.manager(fork)).also { it.fromProject = fork }; val colleague = given.orgUser(project.organization!!); val outsider = given.user(); em.flush()
        fun checked(user: User): List<Int> {
            val form = screen.open(user, "$base/pullRequest/${request.number}/editform"); val url = Regex("mergeResultURL\": \"([^\"]*)").find(form.contentAsString)?.groupValues?.get(1)?.replace("\\/", "/") ?: return listOf(form.status)
            return listOf(form.status, screen.open(user, "$url?fromProjectId=${fork.id}&toProjectId=${project.id}&fromBranch=refs/heads/feature&toBranch=refs/heads/master").status)
        }
        assertEquals(listOf(listOf(200, 200), listOf(200, 200), listOf(403)), listOf(manager, colleague, outsider).map(::checked))
    }

    @Test
    fun `수정 화면의 커밋은 포크를 읽을 수 없는 사람도 여는 주소로 잇는다 (I-746)`() {
        dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "1".toByteArray())); val fork = given.project().also { it.originalProject = project; projects.save(it); repositories.createRepository(it) }
        dev.yona.support.GitTestSupport.commitFiles(repositories, fork, mapOf("a.txt" to "2".toByteArray())); dev.yona.support.GitTestSupport.createRef(repositories, fork, "refs/heads/feature")
        val request = given.pullRequest(project, given.manager(fork)).also { it.fromProject = fork; it.fromBranch = "refs/heads/feature"; it.toBranch = "refs/heads/master" }; em.flush()
        val links = screen.page(manager, "$base/pullRequest/${request.number}/mergeResult").select(".commit-id a").map { it.attr("href").substringBeforeLast("/") }
        assertEquals(listOf("$base/pullRequest/${request.number}/changes"), links)
    }

    @Test
    fun `병합된 풀 리퀘스트의 수정 화면 주소로 그 뒤에 비공개 포크에 올린 커밋을 볼 수 없다 (I-686)`() {
        val fork = given.project().also { it.originalProject = project; projects.save(it); repositories.createRepository(it) }
        for (target in listOf(project, fork)) dev.yona.support.GitTestSupport.commitFiles(repositories, target, mapOf("a.txt" to "1".toByteArray())); dev.yona.support.GitTestSupport.createRef(repositories, fork, "refs/heads/feature")
        val request = given.pullRequest(project, given.manager(fork)).also { it.fromProject = fork }; em.flush(); val path = "$base/pullRequest/${request.number}/mergeResult"
        val open = screen.open(member, path).status; request.state = dev.yona.domain.enumeration.State.MERGED; em.flush(); val merged = screen.open(member, path).status; request.state = dev.yona.domain.enumeration.State.CLOSED; em.flush()
        assertEquals(listOf(200, 400, 400), listOf(open, merged, screen.open(member, path).status))
    }

    @Test
    fun `자기가 소유한 프로젝트는 사이트 관리자로만 등록되어 있어도 참여 중인 프로젝트이다 (I-687)`() {
        val boss = given.user(); val own = given.project(owner = boss.loginId!!.uppercase()).also { given.join(boss, it, RoleType.SITEMANAGER) }; val other = given.project().also { given.join(boss, it, RoleType.SITEMANAGER) }; em.flush()
        assertEquals(listOf(true, false), memberships.projectsOf(boss.id!!).map { it.id }.let { ids -> listOf(own, other).map { it.id in ids } })
    }

    @Test
    fun `보내는 브랜치를 지운 열린 풀 리퀘스트의 병합 확인은 오류가 아니라 보낼 커밋이 없는 것이다 (I-695)`() {
        dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "1".toByteArray())); val request = given.pullRequest(project, manager); em.flush()
        val answer = screen.open(member, "$base/pullRequest/${request.number}/mergeResult")
        assertEquals(200 to "0", answer.status to org.jsoup.Jsoup.parse(answer.contentAsString).selectFirst("#mergeResult")?.attr("data-commits"))
    }

    @Test
    fun `담당자 필터의 이름은 대소문자를 가리지 않고 늘어놓는다 (I-696)`() {
        val people = listOf("alice", "Bob", "carol").map { name -> given.user().also { it.name = name; given.join(it, project) } }; val left = given.user().also { it.name = "Dave" }
        given.pullRequest(project, manager).also { it.assignees.add(left) }; em.flush()
        val names = screen.page(manager, "$base/pullRequests").select("select[name=assigneeId] option").map { it.text() }
        assertEquals((people + left).map { it.name }, names.filter { name -> (people + left).any { it.name == name } })
    }

    @Autowired private lateinit var postings: dev.yona.domain.board.PostingRepository

    @Test
    fun `커밋할 수 없는 사람은 저장소의 README를 보이는 글을 고칠 수 없고 README 표시가 풀리지 않는다 (I-710)`() {
        dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("README.md" to "- [ ] 할 일".toByteArray()))
        project.projectScope = ProjectScope.PUBLIC; project.isCodeAccessibleMemberOnly = true; projects.save(project); val orgAdmin = given.orgUser(project.organization!!, RoleType.ORG_ADMIN)
        val post = postings.save(dev.yona.domain.board.Posting(project = project, number = 1, title = "README", body = "옛 글", authorId = member.id, authorLoginId = member.loginId, authorName = member.name, numOfComments = 0, readme = true, createdDate = java.util.Date(), updatedDate = java.util.Date())); em.flush()
        assertEquals(listOf(true, false), has(listOf(member, orgAdmin), "/post/1", "[data-href$=/post/1/editform]"), "고치기 단추")
        assertEquals(listOf(true, false), listOf(member, orgAdmin).map { "setKeymapLink" in screen.open(it, "$base/post/1").contentAsString && Regex("""["']?E["']?\s*:""").containsMatchIn(screen.open(it, "$base/post/1").contentAsString) }, "단축키")
        assertEquals(listOf(true, false), has(listOf(member, orgAdmin), "/post/1/editform", "button.ybtn-success"), "저장 단추")
        assertEquals(listOf(false, false), has(listOf(member, orgAdmin), "/post/1", "[data-allowed-update=true]"), "체크리스트는 커밋하지 못한다")
        assertEquals(403 to true, screen.send(orgAdmin, "$base/post/1/edit", "title" to "README", "body" to "고친 글").status to (postings.findById(post.id!!).get().readme == true))
        post.readme = false; postings.save(post); em.flush()
        assertEquals(listOf(true, true), has(listOf(member, orgAdmin), "/post/1", "[data-href$=/post/1/editform]"), "보통 글은 그대로 고친다")
    }

    @Test
    fun `가입을 신청한 뒤 사이트 관리자가 된 사람도 신청을 취소할 수 있다 (I-713)`() {
        project.projectScope = ProjectScope.PUBLIC; projects.save(project); val admin = given.siteAdmin(); admin.enrolledProjects.add(project); em.flush()
        assertEquals(200, screen.send(admin, "$base/cancel/enroll").status); em.flush()
        assertEquals(false, admin.enrolledProjects.any { it.id == project.id })
    }

    @Autowired private lateinit var issueJson: dev.yona.web.api.IssueJson
    @Autowired private lateinit var imports: dev.yona.domain.issue.ExternalIssueService

    @Autowired private lateinit var notified: dev.yona.domain.notification.NotificationEventRepository

    private fun readmePost(text: String) = postings.save(dev.yona.domain.board.Posting(project = project, number = 1, title = "README", body = text, authorId = member.id, authorLoginId = member.loginId, authorName = member.name, numOfComments = 0, readme = true, createdDate = java.util.Date(), updatedDate = java.util.Date())).also { em.flush() }

    @Test
    fun `푸시로 바뀐 README를 화면에서 고치면 바뀌기 전의 저장소 내용과 견준다 (I-719)`() {
        val called = given.user().also { given.join(it, project) }; val post = readmePost("처음")
        pushReadme("처음\n\n푸시한 줄 @${called.loginId}\n"); fun history() = postings.findById(post.id!!).get().history
        fun save(body: String) = screen.send(manager, "$base/post/1/edit", "title" to "README", "readme" to "on", "body" to body).status.also { em.flush() }
        fun calls() = notified.findAll().count { event -> event.eventType == dev.yona.domain.enumeration.EventType.POSTING_BODY_CHANGED && event.receivers.any { it.id == called.id } }
        assertEquals(303, save("처음\r\n\r\n푸시한 줄 @${called.loginId}\r\n")); assertEquals(null, history(), "본문이 그대로이면 이력이 없다")
        assertEquals(303, save("처음\r\n\r\n푸시한 줄 @${called.loginId}\r\n고친 줄\r\n")); assertEquals(0, calls(), "이미 불린 사람이다")
        assertEquals(false, "푸시한" in history().orEmpty().substringAfter("diff-added"), history())
    }

    @Test
    fun `README 글을 쓴 사람이 화면에서 새로 부른 사람에게 알림이 가고 보통 글은 알림 상자를 따른다 (I-723)`() {
        val called = given.user().also { given.join(it, project) }; val post = readmePost("처음")
        dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("README.md" to "처음\n".toByteArray()))
        fun calls() = notified.findAll().count { event -> event.eventType == dev.yona.domain.enumeration.EventType.POSTING_BODY_CHANGED && event.receivers.any { it.id == called.id } }
        assertEquals(303, screen.send(member, "$base/post/1/edit", "title" to "README", "readme" to "on", "body" to "처음\r\n@${called.loginId}\r\n").status); em.flush(); assertEquals(1, calls())
        post.readme = false; post.body = "보통"; postings.save(post); em.flush()
        assertEquals(303, screen.send(member, "$base/post/1/edit", "title" to "글", "body" to "보통 @${called.loginId}").status); em.flush(); assertEquals(1, calls())
    }

    @Autowired private lateinit var pushEvents: dev.yona.repository.PushEvents

    /** 저장소에 [text]를 README로 커밋하고, 푸시한 뒤에 도는 일을 한다. */
    private fun pushReadme(text: String) {
        dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("README.md" to text.toByteArray()))
        val zero = "0".repeat(40); val head = repositories.openGitRepository(project).use { it.resolve("HEAD").name }
        pushEvents.afterPush(project, member, "git", listOf(dev.yona.domain.vcs.RefUpdate(repositories.defaultBranch(project), zero, head, dev.yona.domain.vcs.RefUpdateType.CREATE))); em.clear()
    }
    private fun storedBody(id: Long?) = postings.findById(id!!).get().let { it.body?.trim() to (it.readme == true) }

    @Test
    fun `푸시하면 README 글의 본문이 저장소의 내용이 되어 REST와 이슈로 가져오기가 그것을 쓴다 (I-726)`() {
        val post = readmePost("옛글낱말"); pushReadme("새글낱말")
        assertEquals("새글낱말" to true, storedBody(post.id))
        assertEquals("새글낱말", issueJson.postingDetail(postings.findById(post.id!!).get())["body"])
        assertEquals("새글낱말", imports.importFromPosting(postings.findById(post.id!!).get()).body)
    }

    @Test
    fun `README 표시가 풀린 글은 풀릴 때의 내용을 그대로 보인다 (I-723)`() {
        val first = readmePost("옛 글"); pushReadme("푸시한 README")
        val second = postings.save(dev.yona.domain.board.Posting(project = projects.findById(project.id!!).get(), number = 2, title = "새 README", body = "둘째", authorId = member.id, authorLoginId = member.loginId, authorName = member.name, numOfComments = 0, readme = false, createdDate = java.util.Date(), updatedDate = java.util.Date())); em.flush()
        assertEquals(303, screen.send(member, "$base/post/2/edit", "title" to "새 README", "readme" to "on", "body" to "둘째 README").status); em.flush(); em.clear()
        assertEquals(listOf("푸시한 README" to false, "둘째 README" to true), listOf(storedBody(first.id), storedBody(second.id)))
    }

    @Autowired private lateinit var issueService: dev.yona.domain.issue.IssueService
    @Autowired private lateinit var postingService: dev.yona.domain.board.PostingService

    @Test
    fun `줄바꿈의 표기만 다르면 본문이 바뀐 것이 아니고 이력에도 바뀐 낱말만 남는다 (I-749)`() {
        // CLI와 REST는 LF로, 화면의 폼은 CRLF로 보낸다
        val lf = "첫 줄\n둘째 줄\n셋째 줄"; val crlf = lf.replace("\n", "\r\n")
        fun marks(history: String?) = Regex("diff-(?:added|deleted)").findAll(history.orEmpty()).count()
        fun changes() = notified.findAll().count { it.eventType == dev.yona.domain.enumeration.EventType.ISSUE_BODY_CHANGED }
        issue.body = lf; issue.authorLoginId = member.loginId; issue.authorId = member.id; em.flush(); val at = "$base/issue/${issue.number}/edit"
        screen.send(manager, at, "title" to "새 제목", "body" to crlf, "notificationMail" to "yes"); em.flush()
        assertEquals(Triple("새 제목", 0, 0), Triple(issue.title, marks(issue.history), changes()))
        imports.patch(issue, manager, dev.yona.domain.issue.IssuePatch(body = lf.replace("둘째", "두번째"))); em.flush(); assertEquals(true, marks(issue.history) in 1..2, issue.history)
        // 알림에 담긴 두 값으로 메일의 바뀐 곳을 표시한다. 표기가 섞이면 모든 줄이 바뀐 것으로 나온다
        given.join(member, project); issue.body = lf; em.flush(); screen.send(manager, at, "title" to "새 제목", "body" to crlf.replace("셋째", "세번째"), "notificationMail" to "yes"); em.flush()
        val told = notified.findAll().last { it.eventType == dev.yona.domain.enumeration.EventType.ISSUE_BODY_CHANGED }; assertEquals(false, "\r" in told.oldValue.orEmpty() + told.newValue.orEmpty())
        val post = postings.save(dev.yona.domain.board.Posting(project = project, number = 9, title = "글", body = crlf, authorId = member.id, authorLoginId = member.loginId, authorName = member.name, numOfComments = 0, createdDate = java.util.Date(), updatedDate = java.util.Date())); em.flush()
        postingService.update(post, member, dev.yona.domain.board.PostForm("글", lf, false, false), notifyMail = false); assertEquals(null, post.history)
    }

    @Autowired private lateinit var pushed: dev.yona.domain.project.PushedBranchRepository

    @Test
    fun `포크에 최근 푸시한 사람은 원본의 구성원이 아니어도 풀 리퀘스트 목록에서 안내를 본다 (I-729)`() {
        project.projectScope = ProjectScope.PUBLIC; projects.save(project); dev.yona.support.GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "1".toByteArray())); val outsider = given.user()
        val fork = given.project(owner = outsider.loginId, scope = ProjectScope.PUBLIC).also { it.originalProject = project; projects.save(it); repositories.createRepository(it); given.join(outsider, it, RoleType.MANAGER) }
        pushed.save(dev.yona.domain.project.PushedBranch(pushedDate = java.util.Date(), name = "refs/heads/feature", project = fork)); em.flush()
        assertEquals(listOf(true, false), listOf(outsider, given.user()).map { screen.page(it, "$base/pullRequests").select("a[href*=newPullRequestForm?fromBranch=]").isNotEmpty() })
    }
}
