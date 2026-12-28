package dev.yona.web.board

import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.net.URI
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 조직 게시판의 정렬 링크가 고른 프로젝트를 올바른 주소로 이어 받는지 확인한다(organization-F17). 브라우저는 질의의 대괄호를 그대로 보내고 Tomcat은 그런 주소를 400으로 거절하므로
 * 링크에는 대괄호가 없어야 한다.
 */
@AutoConfigureMockMvc
@Transactional
class OrganizationBoardSortLinkTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var organizations: OrganizationRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var postings: PostingRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository

    @Test
    fun `정렬 링크는 고른 프로젝트를 이어 받고 대괄호를 인코딩한다`() {
        val organization = organizations.save(Organization(name = "sortorg", descr = "d", created = Date()))
        val project = projects.save(Project(owner = "sortorg", name = "alpha", vcs = "GIT", projectScope = ProjectScope.PUBLIC, organization = organization, createdDate = Date()))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        // 정렬 링크는 글이 둘 이상일 때만 나온다
        for (n in 1L..2L) postings.save(Posting(project = project, number = n, title = "글 $n", body = "b", createdDate = Date(), updatedDate = Date()))
        fun open(uri: URI) = Jsoup.parse(mockMvc.perform(get(uri)).andExpect(status().isOk).andReturn().response.contentAsString)
        val links = open(URI.create("/organizations/sortorg/boards?projectNames=alpha")).select("a[href*=orderBy=]").map { it.attr("href") }
        assertTrue(links.isNotEmpty())
        links.forEach { link ->
            assertTrue('[' !in link && ']' !in link, link)
            assertTrue("alpha" in link, link)
            assertEquals(listOf("alpha"), open(URI.create(link)).select("select option[selected]").map { it.attr("value") }.filter { it == "alpha" }, link)
        }
    }

    @Test
    fun `정렬 링크는 검색어의 더하기를 지키고 대소문자가 다른 이름으로 골라도 선택을 표시한다`() {
        val organization = organizations.save(Organization(name = "sortplus", descr = "d", created = Date()))
        val project = projects.save(Project(owner = "sortplus", name = "repo", vcs = "GIT", projectScope = ProjectScope.PUBLIC, organization = organization, createdDate = Date()))
        menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        for (n in 1L..2L) postings.save(Posting(project = project, number = n, title = "c++ $n", body = "b", createdDate = Date(), updatedDate = Date()))
        fun open(uri: URI) = Jsoup.parse(mockMvc.perform(get(uri)).andExpect(status().isOk).andReturn().response.contentAsString)
        val doc = open(URI.create("/organizations/sortplus/boards?filter=c%2B%2B&projectNames=REPO"))
        assertEquals(listOf("repo"), doc.select("select option[selected]").map { it.attr("value") }.filter { it == "repo" })
        val links = doc.select("a[href*=orderBy=]").map { it.attr("href") }
        assertTrue(links.isNotEmpty())
        links.forEach { assertTrue("filter=c%2B%2B&" in it, it) }
    }
}
