package dev.yona.web.shell

import dev.yona.config.YonaProperties
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.site.SiteSettingService
import dev.yona.domain.vcs.VcsSupport
import dev.yona.security.CurrentUserProvider
import dev.yona.web.project.ProjectViewContext
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import kotlin.test.assertEquals

/** 사이드바를 그릴 때 화면에 나오지 않는 개수를 세지 않는지 검증한다. */
class ShellNavsCountTest {

    private val navs = ShellNavs(mock(SiteSettingService::class.java), mock(CurrentUserProvider::class.java), YonaProperties())

    private fun view(codeAccessible: Boolean): ProjectViewContext = mock(ProjectViewContext::class.java).also {
        `when`(it.project).thenReturn(Project(owner = "o", name = "p", vcs = "GIT"))
        `when`(it.menuSetting).thenReturn(ProjectMenuSetting(code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true, wiki = false))
        `when`(it.codeAccessible).thenReturn(codeAccessible); `when`(it.canUpdate).thenReturn(true)
        `when`(it.vcs).thenReturn(VcsSupport("GIT")); `when`(it.pullRequestPath).thenReturn("/o/p/pullRequests")
        `when`(it.openIssueCount).thenReturn(3); `when`(it.enrolledUserCount).thenReturn(2); `when`(it.postingCount).thenReturn(4)
    }

    @Test
    fun `설정 사이드바는 가입 신청 수만 센다`() {
        val view = view(codeAccessible = true)
        assertEquals("2", navs.projectSettings(view).items.single { it.key == "members" }.badge?.toString())
        verify(view, never()).openIssueCount; verify(view, never()).openPullRequestCount; verify(view, never()).openReviewCount; verify(view, never()).postingCount
    }

    @Test
    fun `코드를 볼 수 없는 사람에게 숨기는 항목은 세지 않는다`() {
        val view = view(codeAccessible = false)
        val items = navs.project(view).items
        assertEquals("3", items.single { it.key == "issues" }.badge?.toString()); assertEquals("4", items.single { it.key == "board" }.badge?.toString())
        verify(view, never()).openPullRequestCount; verify(view, never()).openReviewCount
    }
}
