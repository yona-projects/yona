package dev.yona.web.project

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.notification.ProjectTransferRequestedEvent
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.OrganizationUser
import dev.yona.domain.project.OrganizationUserRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectTransfer
import dev.yona.domain.project.ProjectTransferRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.io.File
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 프로젝트 이전을 검증한다. 화면(`GET transfer`), 요청(`PUT transfer`), 수락(`GET /project/transfer/:id/:key`).
 *
 * 원본: `app/controllers/ProjectApp.java:596-690`, `app/views/project/transfer.scala.html`, `app/models/ProjectTransfer.java`,
 * `app/models/Project.java:786-799`.
 */
@AutoConfigureMockMvc
@Transactional
@RecordApplicationEvents
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-project-transfer"])
class ProjectTransferTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectService: dev.yona.domain.project.ProjectService
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var transfers: ProjectTransferRepository
    @Autowired private lateinit var favorites: dev.yona.domain.misc.FavoriteProjectRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var organizationUsers: OrganizationUserRepository
    @Autowired private lateinit var events: ApplicationEvents

    private var sequence = 0

    @AfterEach
    fun clean() {
        File("build/tmp/it-project-transfer").deleteRecursively()
    }

    private fun newUser(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(
            User(
                loginId = "tr$n", name = "tr$n", email = "tr$n@example.com", state = UserState.ACTIVE,
                passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)
            )
        )
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    private fun newProject(owner: String? = null, name: String? = null): Project {
        val n = ++sequence
        val project = projects.save(Project(owner = owner ?: "tro$n", name = name ?: "tp$n", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(project)
        return project
    }

    private fun manager(project: Project): User = newUser().also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MANAGER.id).get())) }

    private fun newOrganization(admin: User? = null): Organization {
        val org = organizations.save(Organization(name = "trorg${++sequence}"))
        admin?.let { organizationUsers.save(OrganizationUser(user = it, organization = org, role = roles.findById(RoleType.ORG_ADMIN.id).get())) }
        return org
    }

    private fun page(project: Project, session: MockHttpSession): Document =
        Jsoup.parse(mockMvc.perform(get("/${project.owner}/${project.name}/setting/danger").session(session)).andExpect(status().isOk).andReturn().response.contentAsString)

    private fun request(project: Project, session: MockHttpSession?, owner: String?, xhr: Boolean = false) =
        mockMvc.perform(
            put("/${project.owner}/${project.name}/transfer").apply { session?.let { session(it) } }
                .apply { owner?.let { param("owner", it) } }
                .apply { if (xhr) header("X-Requested-With", "XMLHttpRequest") }
        )

    // --- 화면 ---

    @Test
    fun `이전 화면은 관리자만 볼 수 있다`() {
        val project = newProject()
        val member = newUser().also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MEMBER.id).get())) }
        mockMvc.perform(get("/${project.owner}/${project.name}/setting/danger").session(login(member))).andExpect(status().isForbidden)
        mockMvc.perform(get("/${project.owner}/${project.name}/setting/danger")).andExpect(status().isForbidden)
    }

    @Test
    fun `이전 화면의 구성`() {
        val project = newProject()
        val page = page(project, login(manager(project)))
        assertEquals("Danger Zone - ${project.owner}/${project.name}", page.title())
        assertNotNull(page.selectFirst("input#owner[name=owner]"))
        assertEquals(5, page.select("#danger-transfer li.notice").size)
        assertNull(page.selectFirst("#acceptTransfer"), "동의 체크박스는 없다(A-537)")
        assertEquals("Transfer this project", page.selectFirst("a#btnTransfer")?.text()?.trim())
        assertEquals("Transfer this project", page.selectFirst("#alertTransfer #btnTransferExec")?.text())
        assertTrue(page.selectFirst("nav.shell-sidebar a.nav-link[href\$=/setting/danger]")!!.hasClass("active"))
        val script = page.select("script").map { it.data().replace("\\/", "/") }.first { "project.Transfer" in it }
        assertTrue("/${project.owner}/${project.name}/transfer" in script, script)
    }

    // --- 요청 ---

    @Test
    fun `사용자에게 이전을 요청하면 요청을 저장하고 이벤트를 알린다`() {
        val project = newProject()
        val sender = manager(project)
        val dest = newUser()
        request(project, login(sender), dest.loginId)
            .andExpect(status().isSeeOther)
            .andExpect(header().string("Location", "/${project.owner}/${project.name}"))
            .andExpect(flash().attribute("info", "project.transfer.is.requested"))
        val saved = transfers.findAll().single()
        assertEquals(project.id, saved.project?.id)
        assertEquals(sender.id, saved.sender?.id)
        assertEquals(dest.loginId, saved.destination)
        assertEquals(project.name, saved.newProjectName)
        assertEquals(50, saved.confirmKey!!.length)
        assertTrue(saved.confirmKey!!.all { it.isLetterOrDigit() })
        assertEquals(false, saved.accepted)
        assertEquals(1, events.stream(ProjectTransferRequestedEvent::class.java).count())
    }

    @Test
    fun `조직에게 요청하면 조직 이름이 대상이 된다`() {
        val project = newProject()
        val org = newOrganization()
        request(project, login(manager(project)), org.name).andExpect(status().isSeeOther)
        assertEquals(org.name, transfers.findAll().single().destination)
    }

    @Test
    fun `받는 곳에 같은 이름의 프로젝트가 있으면 새 이름에 번호를 붙인다`() {
        val project = newProject()
        val dest = newUser()
        newProject(owner = dest.loginId, name = project.name)
        newProject(owner = dest.loginId, name = "${project.name}-1")
        request(project, login(manager(project)), dest.loginId)
        assertEquals("${project.name}-2", transfers.findAll().single().newProjectName)
    }

    @Test
    fun `같은 요청을 다시 보내면 새로 만들지 않고 열쇠와 시각을 갱신한다`() {
        val project = newProject()
        val sender = manager(project)
        val dest = newUser()
        val session = login(sender)
        request(project, session, dest.loginId)
        val first = transfers.findAll().single()
        val firstKey = first.confirmKey
        request(project, session, dest.loginId)
        val again = transfers.findAll().single()
        assertEquals(first.id, again.id)
        assertTrue(again.confirmKey != firstKey)
    }

    @Test
    fun `Ajax 요청이면 204와 프로젝트 주소를 돌려준다`() {
        val project = newProject()
        val dest = newUser()
        request(project, login(manager(project)), dest.loginId, xhr = true)
            .andExpect(status().isNoContent)
            .andExpect(header().string("Location", "/${project.owner}/${project.name}"))
    }

    @Test
    fun `대상이 사용자도 조직도 아니면 400이다`() {
        val project = newProject()
        request(project, login(manager(project)), "nobody-here").andExpect(status().isBadRequest)
        request(project, login(manager(project)), null).andExpect(status().isBadRequest)
        assertTrue(transfers.findAll().isEmpty())
    }

    @Test
    fun `이미 그 사용자의 프로젝트이면 안내와 함께 화면을 다시 보여 준다`() {
        val owner = newUser()
        val project = newProject(owner = owner.loginId)
        projectUsers.save(ProjectUser(user = owner, project = project, role = roles.findById(RoleType.MANAGER.id).get()))
        val body = request(project, login(owner), owner.loginId).andExpect(status().isOk).andReturn().response.contentAsString
        assertTrue(body.contains("This project is already owned by the user or group."))
        assertTrue(transfers.findAll().isEmpty())
    }

    @Test
    fun `이미 그 조직의 프로젝트이면 거부한다`() {
        val org = newOrganization()
        val project = projects.save(Project(owner = org.name, name = "orgp${++sequence}", vcs = "GIT", projectScope = ProjectScope.PUBLIC, organization = org))
        menuSettings.save(ProjectMenuSetting(project = project, code = true))
        val admin = newUser().also { organizationUsers.save(OrganizationUser(user = it, organization = org, role = roles.findById(RoleType.ORG_ADMIN.id).get())) }
        request(project, login(admin), org.name).andExpect(status().isOk)
        assertTrue(transfers.findAll().isEmpty())
    }

    @Test
    fun `이전 요청은 관리자만 할 수 있다`() {
        val project = newProject()
        val member = newUser().also { projectUsers.save(ProjectUser(user = it, project = project, role = roles.findById(RoleType.MEMBER.id).get())) }
        request(project, login(member), newUser().loginId).andExpect(status().isForbidden)
        assertTrue(transfers.findAll().isEmpty())
    }

    // --- 수락 ---

    private fun requested(project: Project, sender: User, destination: String, requested: Date = Date(), accepted: Boolean = false): ProjectTransfer =
        transfers.save(
            ProjectTransfer(sender = sender, destination = destination, project = project, requested = requested, confirmKey = "key123", accepted = accepted, newProjectName = project.name)
        )

    private fun accept(transfer: ProjectTransfer, session: MockHttpSession?, key: String = "key123") =
        mockMvc.perform(get("/project/transfer/${transfer.id}/$key").apply { session?.let { session(it) } })

    private fun reload(project: Project): Project {
        projects.flush()
        return projects.findById(project.id!!).get()
    }

    @Test
    fun `받는 사용자가 수락하면 소유자와 이름이 바뀌고 저장소가 옮겨진다`() {
        val project = newProject()
        val oldName = project.name!!
        val oldOwner = project.owner!!
        val sender = manager(project)
        val dest = newUser()
        val transfer = requested(project, sender, dest.loginId!!)
        accept(transfer, login(dest))
            .andExpect(status().isSeeOther)
            .andExpect(header().string("Location", "/${dest.loginId}/$oldName"))
        val saved = reload(project)
        assertEquals(dest.loginId, saved.owner)
        assertEquals(oldName, saved.name)
        assertNull(saved.organization)
        assertEquals(oldOwner, saved.previousOwnerLoginId)
        assertEquals(oldName, saved.previousName)
        assertTrue(File("build/tmp/it-project-transfer/repo/git/${dest.loginId}/$oldName.git").isDirectory)
        assertFalse(File("build/tmp/it-project-transfer/repo/git/$oldOwner/$oldName.git").exists())
    }

    @Test
    fun `수락하면 받는 사용자는 관리자가 되고 보낸 관리자는 멤버가 된다`() {
        val project = newProject()
        val sender = manager(project)
        val dest = newUser()
        accept(requested(project, sender, dest.loginId!!), login(dest))
        assertEquals(RoleType.MANAGER.id, projectUsers.findFirstByUserIdAndProjectIdAndRoleIdNot(dest.id!!, project.id!!, RoleType.SITEMANAGER.id)?.role?.id)
        assertEquals(RoleType.MEMBER.id, projectUsers.findFirstByUserIdAndProjectIdAndRoleIdNot(sender.id!!, project.id!!, RoleType.SITEMANAGER.id)?.role?.id)
    }

    @Test
    fun `이전한 프로젝트를 돌려받으면 옛 위치의 기록이 있어도 이름에 번호가 붙지 않는다`() {
        val owner = newUser(); val other = newUser()
        val project = newProject(owner = owner.loginId)
        val name = project.name!!
        projectUsers.save(ProjectUser(user = owner, project = project, role = roles.findById(RoleType.MANAGER.id).get()))
        accept(requested(project, owner, other.loginId!!), login(other)).andExpect(header().string("Location", "/${other.loginId}/$name"))
        request(reload(project), login(other), owner.loginId).andExpect(status().isSeeOther)
        val back = transfers.findAll().single()
        assertEquals(name, back.newProjectName, "요청 메일에 적는 이름")
        accept(back, login(owner), back.confirmKey!!).andExpect(header().string("Location", "/${owner.loginId}/$name"))
        assertEquals(owner.loginId to name, reload(project).let { it.owner to it.name })
    }

    @Test
    fun `이름을 바꾼 프로젝트의 옛 이름은 비어 있으므로 받은 프로젝트가 쓰고 그 주소는 받은 프로젝트를 연다`() {
        val dest = newUser()
        val project = newProject()
        val name = project.name!!
        val renamed = newProject(owner = dest.loginId).also { it.previousOwnerLoginId = dest.loginId; it.previousName = name; it.previousNameChangedTime = 100; projects.save(it) }
        assertEquals(renamed.id, projectService.findByOwnerAndProjectName(dest.loginId!!, name)?.id, "비어 있을 때는 옛 주소가 이름을 바꾼 프로젝트를 연다")
        accept(requested(project, manager(project), dest.loginId!!), login(dest)).andExpect(header().string("Location", "/${dest.loginId}/$name"))
        assertEquals(project.id, projectService.findByOwnerAndProjectName(dest.loginId!!, name)?.id, "현재 이름이 옛 위치보다 먼저이다")
    }

    @Test
    fun `받는 곳에 같은 이름이 있으면 번호가 붙은 이름이 된다`() {
        val project = newProject()
        val oldName = project.name!!
        val dest = newUser()
        newProject(owner = dest.loginId, name = oldName)
        accept(requested(project, manager(project), dest.loginId!!), login(dest))
        assertEquals("$oldName-1", reload(project).name)
    }

    @Test
    fun `조직 관리자가 수락하면 프로젝트가 조직에 속하고 아무도 관리자가 되지 않는다`() {
        val project = newProject()
        val sender = manager(project)
        val admin = newUser()
        val org = newOrganization(admin)
        accept(requested(project, sender, org.name!!), login(admin)).andExpect(status().isSeeOther)
        val saved = reload(project)
        assertEquals(org.name, saved.owner)
        assertEquals(org.id, saved.organization?.id)
        assertEquals(RoleType.MEMBER.id, projectUsers.findFirstByUserIdAndProjectIdAndRoleIdNot(sender.id!!, project.id!!, RoleType.SITEMANAGER.id)?.role?.id)
        assertNull(projectUsers.findFirstByUserIdAndProjectIdAndRoleIdNot(admin.id!!, project.id!!, RoleType.SITEMANAGER.id))
    }

    @Test
    fun `수락한 요청은 다시 쓸 수 없다`() {
        val project = newProject()
        val dest = newUser()
        val transfer = requested(project, manager(project), dest.loginId!!)
        accept(transfer, login(dest))
        accept(transfer, login(dest)).andExpect(status().isNotFound)
    }

    @Test
    fun `하루가 지난 요청은 수락할 수 없다`() {
        val project = newProject()
        val dest = newUser()
        val old = requested(project, manager(project), dest.loginId!!, requested = Date(System.currentTimeMillis() - 25L * 3_600_000))
        accept(old, login(dest)).andExpect(status().isNotFound)
    }

    @Test
    fun `열쇠가 다르면 400이다`() {
        val project = newProject()
        val dest = newUser()
        accept(requested(project, manager(project), dest.loginId!!), login(dest), key = "wrong").andExpect(status().isBadRequest)
    }

    @Test
    fun `받는 사람이 아니면 수락할 수 없다`() {
        val project = newProject()
        val dest = newUser()
        val transfer = requested(project, manager(project), dest.loginId!!)
        accept(transfer, login(newUser())).andExpect(status().isForbidden)
        assertEquals(project.owner, reload(project).owner)
    }

    @Test
    fun `수락은 로그인해야 한다`() {
        val project = newProject()
        val dest = newUser()
        accept(requested(project, manager(project), dest.loginId!!), null).andExpect(status().isSeeOther)
    }

    @Test
    fun `수락하면 같은 프로젝트의 나머지 이전 요청이 모두 무효가 된다 (07-6, v1_6은 같은 받는 곳의 요청만 지웠다)`() {
        val project = newProject()
        val oldName = project.name
        val sender = manager(project)
        val first = newUser()
        val second = newUser()
        val stale = requested(project, sender, first.loginId!!)
        val fromOther = requested(project, manager(project), first.loginId!!)
        val unrelated = requested(newProject(), sender, first.loginId!!)
        accept(requested(project, sender, second.loginId!!), login(second)).andExpect(status().isSeeOther)
        accept(stale, login(first)).andExpect(status().isNotFound)
        accept(fromOther, login(first)).andExpect(status().isNotFound)
        assertEquals(second.loginId, reload(project).owner)
        assertEquals(oldName, reload(project).name)
        assertEquals(listOf(unrelated.id), transfers.findAll().map { it.id }, "다른 프로젝트의 요청은 남는다")
    }

    @Test
    fun `보낸 사람이 더는 이전할 권한이 없으면 수락할 수 없다 (07-6)`() {
        val project = newProject()
        val oldOwner = project.owner
        val dest = newUser()
        val demoted = manager(project)
        val removed = manager(project)
        val locked = manager(project)
        val requests = listOf(demoted, removed, locked).map { requested(project, it, dest.loginId!!) }
        projectUsers.save(projectUsers.findFirstByUserIdAndProjectIdAndRoleIdNot(demoted.id!!, project.id!!, RoleType.SITEMANAGER.id)!!.also { it.role = roles.findById(RoleType.MEMBER.id).get() })
        projectUsers.delete(projectUsers.findFirstByUserIdAndProjectIdAndRoleIdNot(removed.id!!, project.id!!, RoleType.SITEMANAGER.id)!!)
        users.save(locked.also { it.state = UserState.LOCKED })
        val session = login(dest)
        requests.forEach { accept(it, session).andExpect(status().isNotFound) }
        assertEquals(oldOwner, reload(project).owner)
    }

    @Test
    fun `프로젝트를 가진 조직의 관리자가 보낸 요청도 수락할 수 있다`() {
        val sender = newUser()
        val org = newOrganization(sender)
        val project = newProject(owner = org.name).also { it.organization = org; projects.save(it) }
        val dest = newUser()
        accept(requested(project, sender, dest.loginId!!), login(dest)).andExpect(status().isSeeOther)
        assertEquals(dest.loginId, reload(project).owner)
    }

    @Test
    fun `수락하면 즐겨찾기에 적힌 소유자와 이름도 새 위치로 바뀐다 (07-12)`() {
        val project = newProject(); val dest = newUser(); val fan = newUser()
        newProject(owner = dest.loginId, name = project.name)
        val favorite = favorites.save(dev.yona.domain.misc.FavoriteProject(user = fan, project = project, owner = project.owner, projectName = project.name))
        accept(requested(project, manager(project), dest.loginId!!), login(dest)).andExpect(status().isSeeOther)
        val saved = favorites.findById(favorite.id!!).get()
        assertEquals(dest.loginId to reload(project).name, saved.owner to saved.projectName)
    }

    @Test
    fun `구성원 행이 겹친 사람도 이전한 뒤에는 역할이 하나이고 관리자가 아니다`() {
        val project = newProject(); val sender = manager(project); val dest = newUser()
        // 유일 제약이 없는 옛 데이터처럼 보낸 사람과 받는 사람의 행을 겹쳐 둔다
        projectUsers.save(ProjectUser(user = sender, project = project, role = roles.findById(RoleType.MANAGER.id).get()))
        repeat(2) { projectUsers.save(ProjectUser(user = dest, project = project, role = roles.findById(RoleType.MEMBER.id).get())) }
        accept(requested(project, sender, dest.loginId!!), login(dest)).andExpect(status().isSeeOther)
        fun rolesOf(user: User) = projectUsers.findAll().filter { it.project?.id == project.id && it.user?.id == user.id }.map { it.role?.id }
        assertEquals(listOf<Long?>(RoleType.MEMBER.id), rolesOf(sender))
        assertEquals(listOf<Long?>(RoleType.MANAGER.id), rolesOf(dest))
    }
}
