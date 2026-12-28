package dev.yona.markdown

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.misc.Attachment
import dev.yona.domain.misc.AttachmentRepository
import dev.yona.domain.notification.MailHtml
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.GitTestSupport
import jakarta.persistence.EntityManager
import org.jsoup.Jsoup
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.transaction.annotation.Transactional
import java.io.File
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 서버를 하위 경로(`/yona`)에 올렸을 때 자동 링크의 주소와, 자동 링크가 저장소를 여는 횟수를 검증한다. */
@Transactional
@TestPropertySource(properties = ["yona.application-context=yona", "yona.hostname=yona.test", "yona.scheme=https", "yona.data-dir=build/tmp/it-autolink-context"])
class AutoLinkContextPathTest : AbstractIntegrationTest() {

    @Autowired private lateinit var markdown: ProjectMarkdownRenderer
    @Autowired private lateinit var mailHtml: MailHtml
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var attachments: AttachmentRepository
    @Autowired private lateinit var entityManager: EntityManager
    @MockitoSpyBean private lateinit var repositories: RepositoryService

    @AfterEach
    fun clean() { File("build/tmp/it-autolink-context").deleteRecursively() }

    private fun project(): Project {
        val project = projects.save(Project(owner = "alc", name = "p${System.nanoTime()}", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(project)
        return project
    }

    private fun commit(project: Project): String {
        GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "내용".toByteArray()))
        return repositories.openGitRepository(project).use { it.resolve("HEAD").name }
    }

    @Test
    fun `자동 링크와 팝오버의 아바타 주소에 하위 경로가 한 번 붙고 메일에서도 겹치지 않는다`() {
        val project = project(); val sha = commit(project)
        issues.save(Issue(project = project, number = 3, title = "제목", state = State.OPEN))
        val user = users.save(User(loginId = "alcuser", name = "이름", email = "alcuser@example.com", state = UserState.ACTIVE))
        val avatar = attachments.save(Attachment(name = "a.png", hash = "alc", containerType = ResourceType.USER_AVATAR, containerId = user.id!!, mimeType = "image/png", size = 1, createdDate = Date()))
        organizations.save(Organization(name = "alcorg"))
        val base = "/yona/alc/${project.name}"
        val expected = listOf("$base/issue/3", "$base/commit/$sha", "/yona/alcuser", "/yona/organizations/alcorg", base)
        val source = "#3 $sha @alcuser @alcorg @alc/${project.name}"
        val html = Jsoup.parse(markdown.render(source, project))
        assertEquals(expected, html.select("a").map { it.attr("href") })
        assertEquals("/yona/files/${avatar.id}", Jsoup.parse(html.selectFirst("[data-bs-content]")!!.attr("data-bs-content")).selectFirst("img")!!.attr("src"))
        val mail = Jsoup.parse(mailHtml.finish(markdown.renderForMail(source, project, "ko-KR")))
        assertEquals(expected.map { "https://yona.test$it" }, mail.select("a").map { it.attr("href") })
    }

    @Test
    fun `해시처럼 보이는 글자가 많아도 저장소를 한 번만 열고 조회가 늘지 않는다`() {
        val project = project(); val sha = commit(project)
        entityManager.flush()
        fun hashes(n: Int) = (1..n).joinToString(" ") { "%040x".format(0xabcdef0000L + it) } + " $sha"
        fun queries(n: Int) = dev.yona.support.QueryCounter.count { assertTrue("/commit/$sha" in markdown.render(hashes(n), project)) }
        queries(1)
        clearInvocations(repositories)
        val few = queries(2)
        verify(repositories, times(1)).openGitRepository(project)
        clearInvocations(repositories)
        assertEquals(few, queries(60))
        verify(repositories, times(1)).openGitRepository(project)
    }

    @Test
    fun `없는 해시가 되풀이되어도 저장소를 한 번만 찾는다`() {
        val project = project(); commit(project)
        val missing = "abcdef0123456789abcdef0123456789abcdef01"
        val opened = mutableListOf<org.eclipse.jgit.lib.Repository>()
        org.mockito.Mockito.doAnswer { call -> org.mockito.Mockito.spy(call.callRealMethod() as org.eclipse.jgit.lib.Repository).also { opened += it } }.`when`(repositories).openGitRepository(project)
        markdown.render((1..20).joinToString(" ") { missing }, project)
        verify(opened.single(), times(1)).resolve(missing)
    }

    @Test
    fun `같은 사용자와 이슈와 프로젝트가 되풀이되어도 질의가 늘지 않는다`() {
        val project = project()
        issues.save(Issue(project = project, number = 3, title = "제목", state = State.OPEN))
        users.save(User(loginId = "alcmany", name = "이름", email = "alcmany@example.com", state = UserState.ACTIVE))
        entityManager.flush()
        fun queries(n: Int) = dev.yona.support.QueryCounter.count {
            val html = Jsoup.parse(markdown.render((1..n).joinToString(" ") { "@alcmany @alcnobody #3 #99 @alc/${project.name} @alc/none" }, project))
            assertEquals(3 * n, html.select("a").size)
        }
        queries(1)
        assertEquals(queries(1), queries(30))
    }
}
