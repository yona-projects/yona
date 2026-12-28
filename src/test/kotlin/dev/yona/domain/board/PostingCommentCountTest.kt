package dev.yona.domain.board

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals

/** 글에 댓글을 달 때 저장하는 댓글 수를 검증한다(R-116). v1.6은 두 번째 댓글부터 실제보다 하나 적게 저장했다. */
@Transactional
class PostingCommentCountTest : AbstractIntegrationTest() {

    @Autowired private lateinit var commentService: PostingCommentService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var postings: PostingRepository

    @Test
    fun `댓글을 달 때마다 글의 댓글 수가 실제 개수로 늘어난다 (R-116)`() {
        val author = users.save(User(loginId = "pccount", name = "pccount", email = "pccount@example.com", state = UserState.ACTIVE))
        val project = projects.save(Project(owner = author.loginId, name = "pccountp", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date()))
        val posting = postings.save(Posting(project = project, number = 1, title = "t", body = "b", authorId = author.id, authorLoginId = author.loginId, authorName = author.name, createdDate = Date(), updatedDate = Date()))
        for (expected in 1..4) {
            commentService.add(posting, author, "댓글 $expected", null)
            assertEquals(expected, postings.findById(posting.id!!).get().numOfComments, "$expected 번째 댓글 뒤")
        }
    }

    @Test
    fun `댓글 수가 실제보다 크게 적혀 있어도 댓글을 달 수 있다`() {
        val author = users.save(User(loginId = "pcwrong", name = "pcwrong", email = "pcwrong@example.com", state = UserState.ACTIVE))
        val project = projects.save(Project(owner = author.loginId, name = "pcwrongp", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date()))
        val posting = postings.save(Posting(project = project, number = 1, title = "t", body = "b", authorId = author.id, authorLoginId = author.loginId, authorName = author.name, createdDate = Date(), updatedDate = Date(), numOfComments = 3))
        commentService.add(posting, author, "첫 댓글", null)
        assertEquals(1, postings.findById(posting.id!!).get().numOfComments)
    }

    @Autowired private lateinit var search: PostingSearchService
    @Autowired private lateinit var postingService: PostingService
    @Autowired private lateinit var heads: dev.yona.domain.project.TitleHeadRepository

    @Test
    fun `아주 큰 쪽 번호는 빈 쪽이다`() {
        val project = projects.save(Project(owner = "pcpage", name = "pcpagep", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date()))
        postings.save(Posting(project = project, number = 1, title = "t", body = "b", notice = false, createdDate = Date(), updatedDate = Date()))
        for (page in listOf(199_999_999, 143_165_577, Int.MAX_VALUE)) {
            val one = search.search(project, PostingSearchCondition(pageNum = page), 15)
            assertEquals(emptyList(), one.items); assertEquals(1, one.totalRows)
            assertEquals(emptyList(), search.searchInProjects(listOf(project.id!!), PostingSearchCondition(pageNum = page), 15).items)
        }
    }

    @Test
    fun `저장소 종류를 바꾸며 README 표시를 풀어도 제목 머리말 개수는 그대로이다 (R-29)`() {
        val author = users.save(User(loginId = "pchead", name = "pchead", email = "pchead@example.com", state = UserState.ACTIVE))
        val project = projects.save(Project(owner = author.loginId, name = "pcheadp", vcs = "GIT", projectScope = ProjectScope.PUBLIC, createdDate = Date()))
        val posting = postingService.create(project, author, PostForm("[공지] 안내", "본문", false, true))
        fun counts() = heads.findAll().filter { it.project?.id == project.id }.associate { it.headKeyword to it.frequency }
        val before = counts(); assertEquals(1, before.size)
        postingService.unmarkReadmeOnVcsChange(posting)
        assertEquals(before, counts()); assertEquals(false, posting.readme)
    }
}
