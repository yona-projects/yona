package dev.yona.domain

import dev.yona.domain.comment.CommitComment
import dev.yona.domain.comment.CommitCommentRepository
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.State
import dev.yona.domain.misc.AttachmentService
import dev.yona.domain.project.Project
import dev.yona.domain.project.PushedBranch
import dev.yona.domain.project.PushedBranchRepository
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.support.AbstractIntegrationTest
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.annotation.Transactional
import java.io.File
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 브랜치, 파일 경로, 첨부 이름처럼 대소문자를 구별하는 이름을 데이터베이스의 정렬 규칙과 관계없이 구별해 찾는지 검증한다.
 *
 * SQL Server의 기본 정렬 규칙과 `utf8mb4_bin`으로 만들지 않은 MariaDB, MySQL은 `=` 비교에서 대소문자를 무시한다. 그런 데이터베이스에서만 결함이 드러나므로 `-Dyona.it.db=mssql`로도 돌린다.
 */
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-case-lookup"])
class CaseSensitiveLookupTest : AbstractIntegrationTest() {

    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var pushedBranches: PushedBranchRepository
    @Autowired private lateinit var commitComments: CommitCommentRepository
    @Autowired private lateinit var attachments: AttachmentService
    @PersistenceContext private lateinit var em: EntityManager

    private val upper = "refs/heads/Feature"
    private val lower = "refs/heads/feature"
    private var sequence = 0

    @AfterEach
    fun removeData() { File("build/tmp/it-case-lookup").deleteRecursively() }

    private fun project() = Project(owner = "cs${++sequence}", name = "cs$sequence", vcs = "GIT", projectScope = ProjectScope.PUBLIC).also { em.persist(it) }

    private fun pull(project: Project, from: String, to: String, state: State = State.OPEN) =
        PullRequest(title = "요청", number = (++sequence).toLong(), state = state, fromProject = project, toProject = project, fromBranch = from, toBranch = to).also { em.persist(it); em.flush() }

    @Test
    fun `브랜치와 관련된 풀 리퀘스트는 이름이 그대로 같은 것만이다`() {
        val p = project(); val id = p.id!!
        val sent = pull(p, upper, "refs/heads/master"); val received = pull(p, "refs/heads/topic", upper)
        assertEquals(listOf(sent.id, received.id), pullRequests.findRelated(id, upper).map { it.id })
        assertEquals(emptyList<Long?>(), pullRequests.findRelated(id, lower).map { it.id }, "브랜치를 지우면 관련 요청도 지우므로 다른 브랜치의 요청이 섞이면 안 된다")
    }

    @Test
    fun `같은 브랜치의 열린 요청이 있는지도 이름 그대로 본다`() {
        val p = project(); val id = p.id!!
        val first = pull(p, upper, lower)
        fun duplicate(from: String, to: String) = pullRequests.findFirstByFromProjectIdAndFromBranchAndToProjectIdAndToBranchAndState(id, from, id, to, State.OPEN)?.id
        assertEquals(first.id, duplicate(upper, lower))
        assertNull(duplicate(lower, upper)); assertNull(duplicate(lower, lower)); assertNull(duplicate(upper, upper))
        assertEquals(listOf(first.id), pullRequests.findByFromProjectIdAndFromBranchAndStateIn(id, upper, setOf(State.OPEN)).map { it.id })
        assertEquals(emptyList<Long?>(), pullRequests.findByFromProjectIdAndFromBranchAndStateIn(id, lower, setOf(State.OPEN)).map { it.id })
    }

    @Test
    fun `브랜치마다 가장 최근 요청을 이름 그대로 고른다`() {
        val p = project(); val id = p.id!!
        pull(p, upper, "refs/heads/master", State.CLOSED); val second = pull(p, upper, "refs/heads/master"); val third = pull(p, lower, "refs/heads/master")
        assertEquals(mapOf<String?, Long?>(upper to second.id, lower to third.id), pullRequests.findLatestFromBranches(id, listOf(upper, lower), listOf(id)).associate { it.fromBranch to it.id })
        assertEquals(listOf(second.id), pullRequests.findLatestFromBranches(id, listOf(upper), listOf(id)).map { it.id })
        assertEquals(emptyList<Long?>(), pullRequests.findLatestFromBranches(id, listOf("refs/heads/none"), listOf(id)).map { it.id })
    }

    @Test
    fun `최근 푸시한 브랜치의 기록을 이름 그대로 찾는다`() {
        val p = project(); val id = p.id!!
        val saved = pushedBranches.saveAndFlush(PushedBranch(pushedDate = Date(), name = upper, project = p))
        assertEquals(saved.id, pushedBranches.findFirstByProjectIdAndName(id, upper)?.id)
        assertNull(pushedBranches.findFirstByProjectIdAndName(id, lower))
    }

    @Test
    fun `커밋의 파일별 댓글 수는 경로가 그대로 같은 것만 센다`() {
        val p = project(); val id = p.id!!
        listOf("src/A.txt", "src/A.txt", "src/a.txt", null).forEach { em.persist(CommitComment(project = p, commitId = "7", path = it, contents = "댓글", createdDate = Date())) }
        em.flush()
        assertEquals(2, commitComments.countByProjectIdAndCommitIdAndPath(id, "7", "src/A.txt"))
        assertEquals(1, commitComments.countByProjectIdAndCommitIdAndPath(id, "7", "src/a.txt"))
    }

    @Test
    fun `내용이 같아도 이름의 대소문자가 다르면 다른 첨부이다`() {
        fun attach(name: String) = attachments.store("내용".toByteArray().inputStream(), name, ResourceType.ISSUE_POST, 987_654_321L, null)
        val first = attach("Report.txt")
        assertEquals(first.attachment.id, attach("Report.txt").attachment.id, "같은 이름과 내용은 하나이다")
        assertEquals("report.txt", attach("report.txt").attachment.name)
    }
}
