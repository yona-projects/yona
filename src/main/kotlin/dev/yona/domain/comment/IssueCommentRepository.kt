package dev.yona.domain.comment

import org.springframework.data.jpa.repository.JpaRepository

/** 이슈 댓글 저장소이다. */
interface IssueCommentRepository : JpaRepository<IssueComment, Long> {

    /** 이슈의 댓글을 작성 시각 순으로 조회한다 (v1.6 `Issue.getComments`, `Comment.comparator`). */
    fun findByIssueIdOrderByCreatedDateAscIdAsc(issueId: Long): List<IssueComment>

    /** 여러 이슈의 댓글을 오래된 순서로 한 번에 조회한다. */
    fun findByIssueIdInOrderByCreatedDateAscIdAsc(issueIds: Collection<Long>): List<IssueComment>

    /** 이슈의 댓글 수이다. */
    fun countByIssueId(issueId: Long): Long

    /** 이슈에 마지막으로 단 댓글이다. 없으면 `null`이다. */
    fun findFirstByIssueIdOrderByCreatedDateDescIdDesc(issueId: Long): IssueComment?

    /** 댓글에 달린 한 줄 댓글을 조회한다 (v1.6 `IssueComment.getChildComments`). */
    fun findByParentCommentIdOrderByIdAsc(parentCommentId: Long): List<IssueComment>
}

/** 커밋 코멘트 저장소이다. */
interface CommitCommentRepository : JpaRepository<CommitComment, Long> {

    /** 프로젝트의 커밋에 달린 커밋 코멘트 수이다 (v1.6 `CommitComment.count(project, commitId, null)`). */
    fun countByProjectIdAndCommitId(projectId: Long, commitId: String): Int

    /** 프로젝트의 커밋 한 건에 달린 코멘트를 작성 시각 순으로 조회한다. */
    fun findByProjectIdAndCommitIdOrderByCreatedDateAscIdAsc(projectId: Long, commitId: String): List<CommitComment>

    /** 프로젝트의 커밋 한 건에서 [path] 파일에 달린 커밋 코멘트 수이다 (v1.6 `CommitComment.count(project, commitId, path)`). 데이터베이스의 정렬 규칙이 대소문자를 무시해도 경로가 그대로 같은 것만 센다. */
    fun countByProjectIdAndCommitIdAndPath(projectId: Long, commitId: String, path: String): Int = findPaths(projectId, commitId, path).count { it == path }

    /** [countByProjectIdAndCommitIdAndPath]의 질의이다. 경로의 대소문자까지 같은지는 확인하지 않는다. */
    @org.springframework.data.jpa.repository.Query("select c.path from CommitComment c where c.project.id = :projectId and c.commitId = :commitId and c.path = :path")
    fun findPaths(projectId: Long, commitId: String, path: String): List<String>
}
