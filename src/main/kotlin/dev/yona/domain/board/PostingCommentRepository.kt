package dev.yona.domain.board

import org.springframework.data.jpa.repository.JpaRepository

/** 게시글 댓글 저장소이다. */
interface PostingCommentRepository : JpaRepository<PostingComment, Long> {

    /** 게시글의 댓글을 작성 시각 순으로 조회한다 (v1.6 `Posting.getComments`, `Comment.comparator`). */
    fun findByPostingIdOrderByCreatedDateAscIdAsc(postingId: Long): List<PostingComment>

    /** 여러 게시글의 댓글을 오래된 순서로 한 번에 조회한다. */
    fun findByPostingIdInOrderByCreatedDateAscIdAsc(postingIds: Collection<Long>): List<PostingComment>

    /** 게시글의 가장 최근 댓글이다. 없으면 `null`이다. */
    fun findFirstByPostingIdOrderByCreatedDateDescIdDesc(postingId: Long): PostingComment?

    /** 게시글의 댓글 수이다. */
    fun countByPostingId(postingId: Long): Long

    /** 댓글에 달린 한 줄 댓글을 조회한다 (v1.6 `PostingComment.getChildComments`). */
    fun findByParentCommentIdOrderByIdAsc(parentCommentId: Long): List<PostingComment>

    /** 댓글에 달린 마지막 한 줄 댓글이다. 없으면 `null`이다. */
    fun findFirstByParentCommentIdOrderByIdDesc(parentCommentId: Long): PostingComment?
}
