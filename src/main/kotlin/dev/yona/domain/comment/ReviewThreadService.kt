package dev.yona.domain.comment

import dev.yona.domain.project.Project
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 커밋에 달린 코드 리뷰 스레드를 조회하고 센다. v1.6 `CommentThread.findByCommitId`, `count`, `countOnCommit`
 * (`app/models/CommentThread.java:75-215`)에 해당한다.
 */
@Service
class ReviewThreadService(private val threads: CommentThreadRepository) {

    /** 프로젝트의 커밋에 달린 스레드 전부이다(코드 범위, 파일 단위, 풀 리퀘스트 것 포함). 최근 만든 것이 앞이다. */
    @Transactional(readOnly = true)
    fun onCommit(project: Project, commitId: String): List<CommentThread> {
        val projectId = requireNotNull(project.id)
        return (threads.findCodeThreads(projectId, commitId) + threads.findNonRangedThreads(projectId, commitId)).sortedByDescending { it.createdDate }
    }

    /**
     * 프로젝트의 커밋마다 달린 스레드 수이다(풀 리퀘스트의 것 포함, [onCommit]과 같은 범위). 스레드가 없는 커밋은 담지 않는다. [path]가 있으면 코드 범위 스레드는 그 경로의 것만 센다
     * (파일 단위 스레드는 경로와 상관없이 센다). 커밋 이력의 댓글 수에 쓴다. v1.6
     * `CommentThread.count(null, commitId, path)`는 프로젝트를 가리지 않아 같은 커밋을 가진 비공개 포크의 댓글 수가 원본의 이력에 섞였다.
     */
    @Transactional(readOnly = true)
    fun counts(project: Project, commitIds: Collection<String>, path: String?): Map<String, Int> = commitIds.chunked(1000).flatMap { ids ->
        threads.findCodeThreadPlaces(requireNotNull(project.id), ids).filter { path == null || it[1] == path }.map { it[0] as String } + threads.findNonRangedThreadCommits(requireNotNull(project.id), ids)
    }.groupingBy { it }.eachCount()

    /**
     * 풀 리퀘스트 없이 프로젝트의 커밋에 달린 스레드 수이다. 파일 보기의 댓글 수에 쓴다.
     * v1.6은 경로로 `"/" + 경로`를 넘겨 코드 범위 스레드는 항상 경로가 달라 세지 않고 파일 단위 스레드만 셌다. 호출하는 쪽이 앞 슬래시 없는 경로를 넘겨
     * 코드 범위 스레드도 센다(R-41).
     */
    @Transactional(readOnly = true)
    fun countOnCommit(project: Project, commitId: String, path: String?): Int {
        val projectId = requireNotNull(project.id)
        return threads.findCodeThreadPathsNotOnPullRequest(projectId, commitId).count { path == null || it == path } + threads.countNonRangedThreadsNotOnPullRequest(projectId, commitId).toInt()
    }
}
