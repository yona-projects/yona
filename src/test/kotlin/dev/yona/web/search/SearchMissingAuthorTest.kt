package dev.yona.web.search

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.State
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.QueryCounter
import jakarta.persistence.EntityManagerFactory
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals

/** 탈퇴한 사용자가 쓴 결과가 여러 건이어도 작성자를 한 번만 찾는지 검증한다. */
@AutoConfigureMockMvc
@Transactional
class SearchMissingAuthorTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var issues: IssueRepository
    @Autowired private lateinit var entityManagerFactory: EntityManagerFactory

    @Test
    fun `찾을 수 없는 작성자의 결과가 늘어도 조회 수가 늘지 않는다`() {
        val project = projects.save(Project(owner = "sma", name = "sma", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date()))
        for (n in 1L..12L) issues.save(Issue(project = project, number = n, title = if (n <= 2) "smafew smamany" else "smamany", body = "b", state = State.OPEN, authorId = 987654L, authorLoginId = "gone-user", authorName = "떠난 이", createdDate = Date(), updatedDate = Date()))
        issues.flush()
        fun queries(keyword: String) = QueryCounter.count(entityManagerFactory) { mockMvc.perform(get("/search").param("searchType", "issue").param("keyword", keyword)).andExpect(status().isOk) }
        queries("smafew")
        assertEquals(queries("smafew"), queries("smamany"))
    }
}
