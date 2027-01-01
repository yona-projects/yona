package dev.yona.domain.board

import org.springframework.data.jpa.repository.JpaRepository

/** 게시글 저장소이다. */
interface PostingRepository : JpaRepository<Posting, Long> {

    /** 프로젝트 안의 번호로 게시글을 조회한다 (v1.6 `Posting.findByNumber`). */
    fun findByProjectIdAndNumber(projectId: Long, number: Long): Posting?

    /** 프로젝트에서 가장 최근에 만든 게시글이다 (v1.6 `Posting.findRecentlyCreated`). */
    fun findByProjectId(projectId: Long, pageable: org.springframework.data.domain.Pageable): List<Posting>

    /** 프로젝트의 게시글 개수이다 (v1.6 `Posting.countPostings`). */
    fun countByProjectId(projectId: Long): Long

    /** 프로젝트의 글을 번호 순서로 조회한다 (프로젝트 내보내기). */
    fun findByProjectIdOrderByIdAsc(projectId: Long): List<Posting>

    /** 프로젝트의 README 게시글이다. 코드 메뉴를 끈 프로젝트가 홈에 보여 준다 (v1.6 `Posting.findREADMEPosting`). */
    fun findFirstByProjectIdAndReadmeTrue(projectId: Long): Posting?

    /** README 글이 있는 프로젝트의 번호이다. */
    @org.springframework.data.jpa.repository.Query("select distinct p.project.id from Posting p where p.readme = true")
    fun findReadmeProjectIds(): List<Long>

    /** 글의 본문만 바꾼다. 수정 시각과 이력은 그대로이다. */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Query("update Posting p set p.body = :body where p.id = :id")
    fun updateBody(id: Long, body: String)
}
