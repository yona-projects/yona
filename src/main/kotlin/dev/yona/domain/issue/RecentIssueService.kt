package dev.yona.domain.issue

import dev.yona.domain.misc.AfterRequestRecorder
import dev.yona.domain.misc.RecentIssue
import dev.yona.domain.misc.RecentIssueRepository
import dev.yona.domain.user.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * 사용자가 최근 본 이슈를 기록한다. v1.6 `User.visits(Issue)`와 `RecentIssue.addVisitIssueHistory`
 * (`app/models/RecentIssue.java:47-140`)에 해당한다. 같은 이슈의 이전 기록은 지우고 새로 남기며 사용자당 100개를 넘으면
 * 가장 오래된 것부터 지운다.
 *
 * v1.6은 이 작업을 비동기로 실행했다. v2는 최근 방문한 프로젝트처럼 요청의 처리가 끝난 뒤에 기록한다([AfterRequestRecorder]). 같은 사용자가 같은 글을 동시에 열면 기록이 유일 제약에
 * 걸릴 수 있는데, 요청의 트랜잭션에서 쓰면 보기 화면 전체가 500이 된다. 웹 요청이 아니면 부르는 쪽의 트랜잭션에서 기록한다.
 */
@Service
class RecentIssueService(private val recentIssues: RecentIssueRepository, private val siteUrls: dev.yona.util.SiteUrls, private val afterRequest: AfterRequestRecorder) {

    /**
     * 이슈나 게시글의 주소이다. v1.6은 리버스 라우트(`routes.IssueApp.issue`)로 주소를 만들어 컨텍스트 경로를 앞에 붙이고 경로 조각을 퍼센트 인코딩한다.
     */
    private fun routeUrl(project: dev.yona.domain.project.Project, kind: String, number: Long?): String =
        siteUrls.path("/" + listOf(project.owner.orEmpty(), project.name.orEmpty()).joinToString("/") { dev.yona.util.UrlPaths.encode(it) } + "/$kind/$number")

    /** [user]가 [issue]를 봤음을 기록한다. 익명이면 아무것도 하지 않는다. */
    @Transactional
    fun visits(user: User?, issue: Issue) {
        val userId = user?.id ?: return
        val issueId = requireNotNull(issue.id)
        val recent = RecentIssue(user = user, issue = issue, title = issue.title, url = routeUrl(requireNotNull(issue.project), "issue", issue.number), createdDate = Date())
        record("issue.$userId.$issueId", userId, recent) { recentIssues.findByUserIdAndIssueId(userId, issueId) }
    }

    /**
     * [user]가 [posting]을 봤음을 기록한다 (v1.6 `User.visits(Posting)`, `RecentIssue.addVisitPostingHistory`). 이슈와 같은 목록에 남고
     * 게시글 번호(`postingId`)와 주소로 구분한다.
     */
    @Transactional
    fun visits(user: User?, posting: dev.yona.domain.board.Posting) {
        val userId = user?.id ?: return
        val postingId = requireNotNull(posting.id)
        val recent = RecentIssue(user = user, postingId = postingId, title = posting.title, url = routeUrl(requireNotNull(posting.project), "post", posting.number), createdDate = Date())
        record("posting.$userId.$postingId", userId, recent) { recentIssues.findByUserIdAndPostingId(userId, postingId) }
    }

    /** [previous]를 지우고 [recent]를 남긴다. 다른 요청이 먼저 지웠어도 실패하지 않게 행 수를 확인하지 않는 삭제문을 쓴다. */
    private fun record(name: String, userId: Long, recent: RecentIssue, previous: () -> List<RecentIssue>) {
        fun write() {
            recentIssues.deleteAllInBatch(previous())
            recentIssues.save(recent)
            val overflow = recentIssues.findIdsByUserId(userId).drop(MAX_RECENT_ISSUES)
            if (overflow.isNotEmpty()) recentIssues.deleteAllByIdInBatch(overflow)
        }
        if (!afterRequest.afterRequest("${javaClass.name}.$name", ::write)) write()
    }

    companion object {
        /** 사용자당 보관하는 최근 본 이슈의 최대 개수이다 (v1.6 `RecentIssue.MAX_RECENT_LIST_PER_USER`). */
        const val MAX_RECENT_ISSUES = 100
    }
}
