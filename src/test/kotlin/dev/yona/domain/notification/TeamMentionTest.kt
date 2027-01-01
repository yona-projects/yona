package dev.yona.domain.notification

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.project.Organization
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.team.TeamRepository
import dev.yona.domain.user.User
import dev.yona.markdown.AutoLinkRenderer
import dev.yona.security.YonaAuthentication
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.QueryCounter
import dev.yona.support.TeamTestSupport
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.context.request.RequestContextHolder
import kotlin.test.assertEquals

/** `@조직/팀`이 팀 구성원을 부르고 알림을 끈 팀과 볼 수 없는 사람의 링크를 다루는지 검증한다(`architecture/team-stage-5.md` 3절). */
@Transactional
class TeamMentionTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: MentionService
    @Autowired private lateinit var mentions: MentionRepository
    @Autowired private lateinit var renderer: AutoLinkRenderer
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var teams: TeamRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository

    private lateinit var organization: Organization

    @BeforeEach
    fun prepare() { organization = given.organization() }

    @AfterEach
    fun signOut() = SecurityContextHolder.clearContext()

    private fun called(body: String) = service.mentionedUsers(body).map { it.loginId }.toSet()
    private fun recorded(id: String) = mentions.findByResourceTypeAndResourceId(ResourceType.ISSUE_POST, id).map { it.user?.loginId }.toSet()

    @Test
    fun `팀을 부르면 팀 구성원 모두이고 알림을 끈 팀은 알리지도 기록하지도 않는다`() {
        val loud = given.team(organization, "loud"); val quiet = given.team(organization, "quiet").also { it.notificationsEnabled = false; teams.save(it) }
        val a = given.orgUser(organization); val b = given.orgUser(organization); val c = given.orgUser(organization); given.put(loud, a); given.put(loud, b); given.put(quiet, c)
        val body = "@${organization.name}/loud @${organization.name}/quiet 확인"
        assertEquals(setOf(a.loginId, b.loginId), called(body))
        service.update(ResourceType.ISSUE_POST, "team-1", body); assertEquals(setOf(a.loginId, b.loginId), recorded("team-1"))
        quiet.notificationsEnabled = true; teams.save(quiet); service.update(ResourceType.ISSUE_POST, "team-1", body); assertEquals(setOf(a.loginId, b.loginId, c.loginId), recorded("team-1"))
        assertEquals(emptySet(), called("@${given.organization().name}/loud"), "다른 조직에는 그런 팀이 없다")
    }

    @Test
    fun `팀의 링크는 팀을 볼 수 있는 사람에게만 있고 메일에는 없다`() {
        given.team(organization, "crew"); val member = given.orgUser(organization); val stranger = given.user(); val siteAdmin = given.siteAdmin()
        val place: Project = given.project(owner = "tmplace", scope = ProjectScope.PUBLIC); menuSettings.save(ProjectMenuSetting(project = place, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        fun html(viewer: User?, forMail: Boolean = false): String {
            RequestContextHolder.resetRequestAttributes(); if (viewer == null) SecurityContextHolder.clearContext() else SecurityContextHolder.setContext(SecurityContextImpl(YonaAuthentication.of(viewer)))
            return renderer.render("<p>@${organization.name}/crew</p>", place, null, forMail)
        }
        assertEquals(listOf(true, true, false, false), listOf(member, siteAdmin, stranger, null).map { "/organizations/${organization.name}/teams/crew" in html(it) })
        assertEquals("<p>@${organization.name}/crew</p>", html(stranger)); assertEquals("<p>@${organization.name}/crew</p>", html(null, forMail = true))
    }

    @Test
    fun `이름을 바꾼 프로젝트의 옛 이름을 팀이 쓰면 팀을 볼 수 없는 사람에게 그 프로젝트의 링크로 보이지 않는다 (I-705)`() {
        val project = given.project(organization, scope = ProjectScope.PUBLIC).also { it.previousOwnerLoginId = organization.name; it.previousName = "crew"; it.previousNameChangedTime = System.currentTimeMillis() }
        SecurityContextHolder.setContext(SecurityContextImpl(YonaAuthentication.of(given.user())))
        fun html(forMail: Boolean) = renderer.render("<p>@${organization.name}/crew</p>", project, null, forMail)
        assertEquals(true, "/${project.owner}/${project.name}" in html(false), "팀이 없으면 옛 이름으로 찾는다")
        given.team(organization, "crew")
        assertEquals(listOf("<p>@${organization.name}/crew</p>", "<p>@${organization.name}/crew</p>"), listOf(html(false), html(true)))
    }

    @Test
    fun `볼 수 없는 팀이나 프로젝트를 한글 앞까지 자른 이름의 프로젝트로 잇지 않는다 (I-705)`() {
        val project = given.project(organization, name = "QA", scope = ProjectScope.PUBLIC); given.team(organization, "QA팀"); given.project(organization, name = "QA비밀")
        SecurityContextHolder.setContext(SecurityContextImpl(YonaAuthentication.of(given.user())))
        fun linked(text: String, forMail: Boolean = false) = "project-link" in renderer.render("<p>@${organization.name}/$text</p>", project, null, forMail)
        assertEquals(listOf(false, false, false, true, true), listOf(linked("QA팀"), linked("QA팀", forMail = true), linked("QA비밀"), linked("QA에서"), linked("QA")))
    }

    @Autowired private lateinit var receivers: NotificationReceivers

    @Test
    fun `댓글에서 자기 팀을 부른 사람은 자기 댓글의 알림을 받지 않고 자신을 직접 부르면 받는다 (I-715)`() {
        val team = given.team(organization, "mine"); val writer = given.orgUser(organization); val mate = given.orgUser(organization); given.put(team, writer); given.put(team, mate)
        val issue = given.issue(given.project(organization, scope = ProjectScope.PUBLIC), author = writer)
        fun told(text: String, current: User?) = receivers.forIssueComment(issue, writer.id, text, null, dev.yona.domain.enumeration.EventType.NEW_COMMENT, current).map { it.loginId }.toSet()
        fun shown(text: String) = receivers.previewOfIssueComment(issue, text, null, writer).map { it.loginId }.toSet()
        val call = "@${organization.name}/mine 확인"
        assertEquals(listOf(setOf(mate.loginId), setOf(mate.loginId), setOf(mate.loginId)), listOf(told(call, writer), told(call, null), shown(call)))
        assertEquals(setOf(mate.loginId, writer.loginId), told("$call @${writer.loginId}", writer))
        val project = issue.project!!; given.join(writer, project); given.join(mate, project)
        assertEquals(listOf(setOf(mate.loginId), setOf(mate.loginId)), listOf("@${organization.name}", "@${project.owner}/${project.name}").map { told(it, writer) }, "조직과 프로젝트도 같다")
    }

    @Test
    fun `팀을 여럿 불러도 질의가 늘지 않는다`() {
        val names = (1..12).map { n -> given.team(organization, "q$n").also { given.put(it, given.orgUser(organization)) }.name }
        val one = QueryCounter.count { assertEquals(1, called("@${organization.name}/q1").size) }
        assertEquals(one, QueryCounter.count { assertEquals(12, called(names.joinToString(" ") { "@${organization.name}/$it" }).size) })
    }
}
