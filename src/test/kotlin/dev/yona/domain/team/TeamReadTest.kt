package dev.yona.domain.team

import dev.yona.access.AccessControl
import dev.yona.access.ProjectResource
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.project.Project
import dev.yona.domain.sshkey.SshKeyService
import dev.yona.domain.sshkey.TestSshKey
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamPermission.WRITE
import dev.yona.domain.user.User
import dev.yona.ssh.SshAccess
import dev.yona.ssh.SshAuthorization
import dev.yona.ssh.SshRepositoryRequest
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.TeamTestSupport
import dev.yona.support.abilities
import dev.yona.web.access.BasicIdentity
import dev.yona.web.access.RepositoryAccess
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/** 읽기 팀이 비공개 프로젝트에서 공개 프로젝트의 로그인 사용자와 같은 일을 하는지 검증한다(`architecture/team-stage-3.md` 2절). */
@Transactional
class TeamReadTest : AbstractIntegrationTest() {

    @Autowired private lateinit var accessControl: AccessControl
    @Autowired private lateinit var http: RepositoryAccess
    @Autowired private lateinit var ssh: SshAccess
    @Autowired private lateinit var sshKeys: SshKeyService
    @Autowired private lateinit var given: TeamTestSupport

    @Test
    fun `읽기 팀이 비공개 프로젝트에서 하는 일은 공개 프로젝트의 로그인 사용자와 같고 담당자가 될 수 있다`() {
        val organization = given.organization(); val secret = given.project(organization)
        val visitor = accessControl.abilities(given.user(), given.project(organization, scope = ProjectScope.PUBLIC)) + "ASSIGN_ISSUE PROJECT"
        assertEquals(listOf(visitor, visitor), listOf(given.teammate(organization, secret, READ), given.teammate(organization, all = READ)).map { accessControl.abilities(it, secret) })
        assertEquals(emptySet(), accessControl.abilities(given.orgUser(organization), secret))
    }

    @Test
    fun `읽기 팀은 자기가 쓴 글만 고치고 지운다`() {
        val organization = given.organization(); val project = given.project(organization); val reader = given.teammate(organization, project, READ); val other = given.user()
        val types = listOf(ResourceType.ISSUE_POST, ResourceType.BOARD_POST, ResourceType.ISSUE_COMMENT, ResourceType.REVIEW_COMMENT)
        fun changes(author: User) = types.map { type -> listOf(Operation.UPDATE, Operation.DELETE).map { accessControl.isAllowed(reader, ProjectResource("0", type, project, authorId = author.id), it) } }
        assertEquals(List(4) { listOf(true, true) } to List(4) { listOf(false, false) }, changes(reader) to changes(other))
    }

    /** HTTP와 SSH로 받을 수 있는지, 올릴 수 있는지이다. */
    private fun ways(user: User, project: Project): List<Boolean> {
        val key = TestSshKey.generate(); sshKeys.add(user, "k", key.publicLine); val principal = requireNotNull(ssh.authenticate(key.fingerprint))
        return listOf(false, true).flatMap { write ->
            listOf(http.decide(BasicIdentity(user), project, write) == RepositoryAccess.Decision.ALLOWED, ssh.authorize(principal, SshRepositoryRequest("GIT", project.owner!!, project.name!!, write)) is SshAuthorization.Allowed)
        }
    }

    @Test
    fun `읽기 팀은 저장소를 받지만 올리지 못한다`() {
        val organization = given.organization(); val project = given.project(organization)
        assertEquals(
            listOf(listOf(true, true, false, false), listOf(true, true, true, true), listOf(false, false, false, false)),
            listOf(given.teammate(organization, project, READ), given.teammate(organization, project, READ, WRITE), given.orgUser(organization)).map { ways(it, project) }
        )
    }

    @Test
    fun `담당자가 된 읽기 팀은 그 이슈를 고치고 팀에서 빠지면 읽지도 못한다`() {
        val organization = given.organization(); val project = given.project(organization); val reader = given.orgUser(organization); val team = given.team(organization)
        given.put(team, reader); given.grant(team, project, READ)
        val issue = given.issue(project, assignee = reader); val another = given.issue(project)
        fun on(target: dev.yona.domain.issue.Issue) = listOf(Operation.READ, Operation.UPDATE).map { accessControl.isAllowed(reader, target.asResource(), it) }
        val before = on(issue) to on(another)
        given.leave(team, reader)
        assertEquals(listOf(listOf(true, true) to listOf(true, false), listOf(false, false) to listOf(false, false)), listOf(before, on(issue) to on(another)))
    }
}
