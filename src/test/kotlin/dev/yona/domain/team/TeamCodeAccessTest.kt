package dev.yona.domain.team

import dev.yona.access.AccessControl
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.sshkey.SshKeyService
import dev.yona.domain.sshkey.TestSshKey
import dev.yona.domain.team.TeamPermission.ADMIN
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamPermission.WRITE
import dev.yona.domain.user.User
import dev.yona.ssh.SshAccess
import dev.yona.ssh.SshAuthorization
import dev.yona.ssh.SshRepositoryRequest
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import dev.yona.web.access.BasicIdentity
import dev.yona.web.access.RepositoryAccess
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/**
 * 코드를 구성원에게만 여는 프로젝트의 코드를 누가 받고 올리는지 검증한다(I-06, `decisions.md` D-168). 화면, HTTP 저장소(Git, Mercurial, Subversion, LFS가 함께 쓰는 [RepositoryAccess]), SSH,
 * 온라인 커밋의 답이 사람마다 같아야 한다.
 */
@Transactional
class TeamCodeAccessTest : AbstractIntegrationTest() {

    @Autowired private lateinit var accessControl: AccessControl
    @Autowired private lateinit var http: RepositoryAccess
    @Autowired private lateinit var lfs: dev.yona.web.lfs.LfsRequestSupport
    @Autowired private lateinit var ssh: SshAccess
    @Autowired private lateinit var sshKeys: SshKeyService
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var given: TeamTestSupport

    /** 화면, HTTP, SSH로 받을 수 있는지와 HTTP, SSH, 온라인 커밋으로 올릴 수 있는지이다. */
    private fun ways(user: User, project: Project): Pair<List<Boolean>, List<Boolean>> {
        val key = TestSshKey.generate(); sshKeys.add(user, "k", key.publicLine); val principal = requireNotNull(ssh.authenticate(key.fingerprint))
        fun overHttp(write: Boolean) = http.decide(BasicIdentity(user), project, write) == RepositoryAccess.Decision.ALLOWED
        fun overSsh(write: Boolean) = ssh.authorize(principal, SshRepositoryRequest("GIT", project.owner!!, project.name!!, write)) is SshAuthorization.Allowed
        return listOf(!accessControl.isCodeHidden(user, project), overHttp(false), overSsh(false)) to listOf(overHttp(true), overSsh(true), accessControl.isProjectResourceCreatable(user, project, ResourceType.COMMIT))
    }

    private fun readingAdmin(organization: dev.yona.domain.project.Organization, project: Project): User = given.orgUser(organization, RoleType.ORG_ADMIN).also { person -> given.team(organization).also { given.put(it, person); given.grant(it, project, READ) } }

    @Test
    fun `읽기 팀으로만 코드를 보는 사람은 의견을 쓰고 자기 의견만 고치며 병합하거나 풀 리퀘스트를 고치지 못한다 (I-541)`() {
        for (scope in ProjectScope.entries) {
            val organization = given.organization(); val project = given.project(organization, scope = scope).also { it.isCodeAccessibleMemberOnly = true; projects.save(it) }; val pr = given.pullRequest(project, given.manager(project))
            fun may(user: User): List<Boolean> {
                fun on(type: ResourceType, operation: dev.yona.domain.enumeration.Operation, author: Long? = null) = accessControl.isAllowed(user, dev.yona.access.ProjectResource(pr.id.toString(), type, project, authorId = author), operation)
                return listOf(
                    on(ResourceType.PULL_REQUEST, dev.yona.domain.enumeration.Operation.READ), accessControl.isProjectResourceCreatable(user, project, ResourceType.REVIEW_COMMENT), on(ResourceType.REVIEW_COMMENT, dev.yona.domain.enumeration.Operation.UPDATE, user.id),
                    on(ResourceType.PULL_REQUEST, dev.yona.domain.enumeration.Operation.ACCEPT), on(ResourceType.PULL_REQUEST, dev.yona.domain.enumeration.Operation.UPDATE), on(ResourceType.PULL_REQUEST, dev.yona.domain.enumeration.Operation.CLOSE),
                    on(ResourceType.REVIEW_COMMENT, dev.yona.domain.enumeration.Operation.UPDATE), accessControl.isProjectResourceCreatable(user, project, ResourceType.PULL_REQUEST)
                )
            }
            val view = List(3) { true } + List(5) { false }; val all = List(8) { true }
            assertEquals(listOf(view, view, all, all), listOf(given.teammate(organization, project, READ), readingAdmin(organization, project), given.teammate(organization, project, WRITE), given.orgUser(organization).also { given.join(it, project) }).map(::may), "$scope")
        }
    }

    @Test
    fun `코드를 구성원에게만 열면 화면과 Git과 SSH가 사람마다 같은 답을 낸다`() {
        for (scope in ProjectScope.entries) {
            val organization = given.organization(); val project = given.project(organization, scope = scope).also { it.isCodeAccessibleMemberOnly = true; projects.save(it) }
            val seen = linkedMapOf(
                "구성원" to given.orgUser(organization).also { given.join(it, project) }, "사이트 관리자" to given.siteAdmin(),
                "조직 관리자" to given.orgUser(organization, RoleType.ORG_ADMIN), "조직 구성원" to given.orgUser(organization), "외부인" to given.user(),
                "직접 쓰기" to given.teammate(organization, project, WRITE), "직접 관리" to given.teammate(organization, project, ADMIN), "모두 관리" to given.teammate(organization, all = ADMIN),
                "모두 쓰기와 직접 읽기" to given.teammate(organization, project, READ, WRITE),
                "모두 쓰기인 팀과 직접 읽기인 다른 팀" to given.teammate(organization, all = WRITE).also { person -> given.team(organization).also { given.put(it, person); given.grant(it, project, READ) } },
                "직접 읽기" to given.teammate(organization, project, READ), "직접 읽기인 조직 관리자" to readingAdmin(organization, project)
            ).mapValues { ways(it.value, project) }
            val yes = List(3) { true }; val no = List(3) { false }
            assertEquals(
                mapOf(
                    "구성원" to (yes to yes), "사이트 관리자" to (yes to yes), "조직 관리자" to (no to no), "조직 구성원" to (no to no), "외부인" to (no to no),
                    "직접 쓰기" to (yes to yes), "직접 관리" to (yes to yes), "모두 관리" to (no to no), "모두 쓰기와 직접 읽기" to (yes to yes), "모두 쓰기인 팀과 직접 읽기인 다른 팀" to (yes to no),
                    "직접 읽기" to (yes to no), "직접 읽기인 조직 관리자" to (yes to no)
                ),
                seen, "$scope"
            )
        }
    }

    @Test
    fun `설정을 켜지 않으면 조직 사람과 모든 프로젝트의 팀도 받고 올린다`() {
        val organization = given.organization(); val project = given.project(organization, scope = ProjectScope.PRIVATE)
        val people = listOf(given.orgUser(organization, RoleType.ORG_ADMIN), given.teammate(organization, all = WRITE), given.orgUser(organization))
        // 화면의 값은 이 설정이 숨기는지이므로 켜지 않으면 언제나 참이다
        val yes = List(3) { true }; val no = List(3) { false }
        assertEquals(listOf(yes to yes, yes to yes, listOf(true, false, false) to no), people.map { ways(it, project) })
    }

    @Test
    fun `이슈 템플릿은 코드를 볼 수 있는 관리자만 고친다 (I-122)`() {
        val organization = given.organization(); val closed = given.project(organization).also { it.isCodeAccessibleMemberOnly = true; projects.save(it) }; val open = given.project(organization)
        fun may(user: User) = listOf(closed, open).map { accessControl.canChangeIssueTemplate(user, it) }
        val manager = given.manager(closed).also { given.join(it, open, dev.yona.domain.enumeration.RoleType.MANAGER) }; val direct = given.teammate(organization, closed, ADMIN); val everywhere = given.teammate(organization, all = ADMIN)
        assertEquals(listOf(listOf(true, true), listOf(true, true), listOf(true, false), listOf(false, true), listOf(false, true), listOf(false, false)), listOf(manager, given.siteAdmin(), direct, given.orgUser(organization, RoleType.ORG_ADMIN), everywhere, given.orgUser(organization)).map { may(it) })
    }

    @Test
    fun `모든 프로젝트를 관리하는 다른 팀의 권한은 코드를 구성원에게만 연 프로젝트의 저장소를 관리하는 데 쓰이지 않는다 (I-632)`() {
        val organization = given.organization(); val closed = given.project(organization, scope = ProjectScope.PRIVATE).also { it.isCodeAccessibleMemberOnly = true; projects.save(it) }; val open = given.project(organization, scope = ProjectScope.PRIVATE)
        fun everywhere(user: User) = user.also { given.put(given.team(organization, all = ADMIN), it) }
        fun may(user: User) = listOf(closed, open).map { project ->
            listOf(accessControl.canManageRefs(user, project, dev.yona.domain.enumeration.Operation.DELETE), accessControl.canManageRefs(user, project, dev.yona.domain.enumeration.Operation.UPDATE), accessControl.canBypass(user, project), accessControl.canChangeIssueTemplate(user, project), lfs.isManager(user, project), accessControl.isAllowed(user, dev.yona.access.ProjectResource("0", ResourceType.REVIEW_COMMENT, project), dev.yona.domain.enumeration.Operation.DELETE))
        }
        val yes = List(6) { true }; val no = List(6) { false }
        val writer = given.orgUser(organization).also { person -> given.team(organization).also { given.put(it, person); given.grant(it, closed, WRITE) } }; val registered = given.orgUser(organization).also { given.join(it, closed) }; val admin = given.orgUser(organization, RoleType.ORG_ADMIN).also { given.join(it, closed) }
        assertEquals(listOf(listOf(no, yes), listOf(no, yes), listOf(yes, no)), listOf(everywhere(writer), everywhere(registered), given.teammate(organization, closed, ADMIN)).map(::may))
        assertEquals(listOf(listOf(true, true, false, true, true, true), yes), listOf(may(admin)[0], may(given.siteAdmin())[0]))
    }
}
