package dev.yona.domain.project

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.State
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.pullrequest.PullRequestService
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.QueryCounter
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals

/** 앞의 몇 건만 쓰는 조회가 쓰지 않을 전체 개수를 세지 않는지 검증한다. */
@Transactional
class UncountedPageTest : AbstractIntegrationTest() {

    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var lists: ProjectListService
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var service: PullRequestService

    private fun project(n: Int) = projects.save(Project(owner = "upo", name = "uncounted$n", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date(1_700_000_000_000L + n)))

    @Test
    fun `다음 풀 리퀘스트 번호는 질의 하나로 가장 큰 번호 다음을 구한다`() {
        val project = project(1); assertEquals(1L, service.nextNumber(project))
        for (n in listOf(3L, 7L, 5L)) pullRequests.save(PullRequest(title = "요청", number = n, state = State.OPEN, toProject = project, fromProject = project))
        pullRequests.flush(); var next = 0L
        val sent = QueryCounter.record { next = service.nextNumber(project) }
        assertEquals(8L, next); assertEquals(1, sent.size, "$sent")
    }

    @Test
    fun `프로젝트 이름 목록은 개수를 한 번만 센다`() {
        repeat(ProjectListService.MAX_FETCH_PROJECTS + 1) { project(it) }
        projects.flush(); lateinit var found: Pair<List<String>, Long>
        val sent = QueryCounter.record { found = lists.names("uncounted", canSeeAll = true) }
        assertEquals(ProjectListService.MAX_FETCH_PROJECTS, found.first.size); assertEquals("upo/uncounted${ProjectListService.MAX_FETCH_PROJECTS}", found.first.first()); assertEquals(ProjectListService.MAX_FETCH_PROJECTS + 1L, found.second)
        assertEquals(1, sent.count { Regex("count(_big)?\\(").containsMatchIn(it.lowercase()) }, "$sent")
    }
}
