package dev.yona.domain.pullrequest

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.State
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.repository.hg.HgRepositories
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.HgTestSupport
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.annotation.Transactional
import java.io.File
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Mercurial 풀 리퀘스트 병합(X-7 8b, 8c, `decisions.md` D-87)을 실제 `hg` 저장소로 검증한다: 비교(가져올 커밋, 충돌 판정), 숨은 참조(secret
 * 체인지셋과 예약 이름표), 병합 커밋, 병합한 뒤 공개. [PullRequestMergerTest]의 Git 시나리오와 같은 모양이다.
 */
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-hg-pull-request"])
class HgPullRequestMergerTest : AbstractIntegrationTest() {

    @Autowired private lateinit var merger: PullRequestMerger
    @Autowired private lateinit var forks: ForkService
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var hgRepositories: HgRepositories
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var pullRequests: PullRequestRepository

    private var sequence = 0
    private val stamp = System.nanoTime()

    private fun user(): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "hm$n-$stamp", name = "병합자$n", email = "hm$n-$stamp@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun dir(p: Project) = hgRepositories.directoryOf(p.owner!!, p.name!!)
    private fun hg(p: Project, vararg args: String) = HgTestSupport.hg(dir(p), *args)
    private fun node(p: Project, rev: String) = hg(p, "log", "-r", rev, "--template", "{node}")
    private fun hgRevisionDefault(p: Project): String? {
        val handle = hgRepositories.open(p.owner!!, p.name!!)
        return try { dev.yona.repository.hg.HgRevisions.resolve(handle, "default") } finally { handle.close() }
    }

    private fun phase(p: Project, node: String) = hg(p, "log", "-r", node, "--template", "{phase}").trim()

    /** 첫 커밋 하나와 이름표 `main`이 있는 원본과 그 포크를 만든다. */
    private fun originAndFork(): Pair<Project, Project> {
        assumeTrue(HgTestSupport.available, "hg가 설치되어 있어야 한다")
        val n = ++sequence
        val origin = projects.save(Project(owner = "hmo$n-$stamp", name = "hmp$n", vcs = "Mercurial", projectScope = ProjectScope.PUBLIC))
        menuSettings.save(ProjectMenuSetting(project = origin, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        repositories.createRepository(origin)
        HgTestSupport.commit(dir(origin), "기반", mapOf("a.txt" to "line1\nline2\nline3\n"))
        HgTestSupport.bookmark(dir(origin), "main")
        val forker = user()
        return origin to forks.fork(origin, requireNotNull(forker.loginId), "hmp$n", ProjectScope.PUBLIC, forker)
    }

    /** [project]에서 이름표 [bookmark]를 활성으로 두고 커밋을 더한다(이름표가 따라 움직인다). */
    private fun commit(project: Project, message: String, files: Map<String, String?>, bookmark: String = "main", date: String = "2026-11-02 10:00 +0900"): String {
        HgTestSupport.hg(dir(project), "update", "-C", bookmark)
        return HgTestSupport.commit(dir(project), message, files, date)
    }

    private fun pullRequest(origin: Project, fork: Project, fromBranch: String = "refs/heads/main"): PullRequest = pullRequests.save(
        PullRequest(
            title = "요청", body = "본문", toProject = origin, fromProject = fork, toBranch = "refs/heads/main", fromBranch = fromBranch, contributor = user(),
            created = Date(), updated = Date(), state = State.OPEN, number = 1
        )
    )

    @Test
    fun `보내는 브랜치에만 있는 커밋을 모으고 충돌하지 않으며 받는 저장소의 브랜치는 그대로이다`() {
        val (origin, fork) = originAndFork()
        commit(fork, "새 파일", mapOf("b.txt" to "b\n")); commit(fork, "또 하나", mapOf("c.txt" to "c\n"), date = "2026-11-03 10:00 +0900")
        val mainBefore = node(origin, "main")
        val attempt = merger.attempt(pullRequest(origin, fork))
        assertFalse(attempt.conflict)
        assertEquals(listOf("또 하나", "새 파일"), attempt.commits.map { it.shortMessage })
        assertEquals(mainBefore, attempt.leftParent); assertEquals(node(fork, "main"), attempt.rightParent)
        assertEquals(mainBefore, node(origin, "main"))
        assertEquals(listOf("refs/heads/default", "refs/heads/main"), repositories.refNames(origin))
        assertTrue(HgTestSupport.verifies(dir(origin)))
    }

    @Test
    fun `같은 줄을 서로 다르게 고쳤으면 충돌이다`() {
        val (origin, fork) = originAndFork()
        commit(origin, "원본 수정", mapOf("a.txt" to "line1\nORIGIN\nline3\n"))
        commit(fork, "포크 수정", mapOf("a.txt" to "line1\nFORK\nline3\n"))
        val attempt = merger.attempt(pullRequest(origin, fork))
        assertTrue(attempt.conflict)
        assertEquals(listOf("포크 수정"), attempt.commits.map { it.shortMessage })
    }

    @Test
    fun `서로 다른 파일을 고쳤으면 충돌이 아니고 같은 파일의 다른 줄도 합쳐진다`() {
        val (origin, fork) = originAndFork()
        commit(origin, "원본 수정", mapOf("a.txt" to "ORIGIN\nline2\nline3\n"))
        commit(fork, "포크 수정", mapOf("a.txt" to "line1\nline2\nFORK\n", "b.txt" to "b\n"))
        assertFalse(merger.attempt(pullRequest(origin, fork)).conflict)
    }

    @Test
    fun `새 커밋이 없으면 가져올 커밋이 비어 있다`() {
        val (origin, fork) = originAndFork()
        assertEquals(emptyList(), merger.attempt(pullRequest(origin, fork)).commits)
    }

    @Test
    fun `업데이트는 머리와 병합 이름표를 만들고 병합 커밋은 부모가 둘이며 숨어 있다`() {
        val (origin, fork) = originAndFork()
        commit(fork, "새 파일", mapOf("b.txt" to "b\n"))
        commit(origin, "원본 파일", mapOf("o.txt" to "o\n"))
        val pr = pullRequest(origin, fork)
        val update = merger.update(pr)
        val merged = assertNotNull(update.mergeCommitId)

        assertEquals("yona/pull/${pr.id}/head", merger.headRef(pr)); assertEquals("yona/pull/${pr.id}/merged", merger.mergedRef(pr))
        val bookmarks = hg(origin, "bookmarks", "--template", "{bookmark}={node}\\n")
        assertTrue("${merger.headRef(pr)}=${update.attempt.rightParent}" in bookmarks, bookmarks)
        assertTrue("${merger.mergedRef(pr)}=$merged" in bookmarks, bookmarks)
        assertEquals(listOf(update.attempt.leftParent, update.attempt.rightParent), hg(origin, "log", "-r", merged, "--template", "{p1node} {p2node}").split(" "))
        assertTrue(hg(origin, "log", "-r", merged, "--template", "{desc}").startsWith("Merge branch 'main' of ${fork.owner}/${fork.name} into 'main'\n\nfrom pull-request 1\n\n* main:\n  새 파일"), "Mercurial은 커밋 메시지 끝의 줄바꿈을 지운다")
        assertEquals("secret", phase(origin, merged))
        // 받는 브랜치는 병합 전까지 그대로이고, 숨은 것은 목록에 나오지 않는다
        assertEquals(update.attempt.leftParent, node(origin, "main"))
        assertEquals(listOf("refs/heads/default", "refs/heads/main"), repositories.refNames(origin))
        assertTrue(HgTestSupport.verifies(dir(origin)))
    }

    @Test
    fun `같은 부모로 다시 업데이트하면 같은 병합 커밋을 다시 쓴다`() {
        val (origin, fork) = originAndFork()
        commit(fork, "새 파일", mapOf("b.txt" to "b\n"))
        val pr = pullRequest(origin, fork)
        val first = merger.update(pr).mergeCommitId
        assertEquals(first, merger.update(pr).mergeCommitId)
    }

    @Test
    fun `충돌하면 업데이트는 병합 커밋을 만들지 않는다`() {
        val (origin, fork) = originAndFork()
        commit(origin, "원본 수정", mapOf("a.txt" to "line1\nORIGIN\nline3\n"))
        commit(fork, "포크 수정", mapOf("a.txt" to "line1\nFORK\nline3\n"))
        val update = merger.update(pullRequest(origin, fork))
        assertTrue(update.attempt.conflict); assertNull(update.mergeCommitId)
        assertEquals("", hg(origin, "bookmarks", "--template", "{bookmark}\\n").lines().filter { it.contains("merged") }.joinToString())
    }

    @Test
    fun `default끼리의 풀 리퀘스트는 병합, 스쿼시, 리베이스 모두 default의 끝을 옮기고 이름표를 만들지 않는다`() {
        for (method in MergeMethod.entries) {
            val (origin, fork) = originAndFork()
            commit(fork, "새 파일 $method", mapOf("b.txt" to "b\n"), bookmark = "default")
            commit(origin, "원본 파일 $method", mapOf("o.txt" to "o\n"), bookmark = "default")
            val before = node(origin, "default")
            val pr = pullRequest(origin, fork, fromBranch = "refs/heads/default").apply { toBranch = "refs/heads/default" }

            val result = merger.merge(pr, MergePerson("받는 사람", "receiver@example.com"), method)!!
            val merged = assertNotNull(result.mergeCommitId)

            assertEquals(merged, node(origin, "default"), method.name)
            assertEquals("default", hg(origin, "log", "-r", merged, "--template", "{branch}"), method.name)
            assertEquals(before, hg(origin, "log", "-r", merged, "--template", "{p1node}"), method.name)
            assertEquals("public", phase(origin, merged), method.name)
            assertEquals("b\n", hg(origin, "cat", "-r", "default", "b.txt"), method.name)
            assertFalse(hg(origin, "bookmarks", "--template", "{bookmark}\\n").lines().contains("default"), method.name)
            assertTrue(HgTestSupport.verifies(dir(origin)), method.name)
        }
    }

    @Test
    fun `같은 프로젝트의 다른 이름 붙은 브랜치에 단 이름표에서 default로 병합할 수 있다`() {
        val (origin, _) = originAndFork()
        hg(origin, "update", "-C", "default")
        hg(origin, "branch", "work")
        HgTestSupport.commit(dir(origin), "작업", mapOf("w.txt" to "w\n"), "2026-11-02 10:00 +0900")
        HgTestSupport.bookmark(dir(origin), "work-mark")
        val pr = pullRequest(origin, origin, fromBranch = "refs/heads/work-mark").apply { toBranch = "refs/heads/default" }

        val merged = assertNotNull(merger.merge(pr, MergePerson("받는 사람", "receiver@example.com"))!!.mergeCommitId)

        assertEquals(merged, node(origin, "default"))
        assertEquals("default", hg(origin, "log", "-r", merged, "--template", "{branch}"))
        assertEquals("w\n", hg(origin, "cat", "-r", "default", "w.txt"))
        assertTrue(HgTestSupport.verifies(dir(origin)))
    }

    @Test
    fun `topic에서 default로 병합하면 topic 커밋이 public이 되고 topic은 브랜치 목록에서 빠진다`() {
        val (origin, _) = originAndFork()
        hg(origin, "update", "-C", "default")
        val topic = HgTestSupport.commitTopic(dir(origin), "feature", "topic 작업", mapOf("w.txt" to "w\n"))
        assertTrue("refs/heads/topic/default/feature" in repositories.refNames(origin))
        val pr = pullRequest(origin, origin, fromBranch = "refs/heads/topic/default/feature").apply { toBranch = "refs/heads/default" }

        val merged = assertNotNull(merger.merge(pr, MergePerson("받는 사람", "receiver@example.com"))!!.mergeCommitId)

        assertEquals("public", phase(origin, topic)); assertEquals("public", phase(origin, merged))
        assertEquals(merged, node(origin, "default"))
        assertEquals("w\n", hg(origin, "cat", "-r", "default", "w.txt"))
        assertFalse("refs/heads/topic/default/feature" in repositories.refNames(origin))
        assertTrue(HgTestSupport.verifies(dir(origin)))
    }

    @Test
    fun `미리보기 병합 커밋은 secret이라 default의 끝이 바뀌지 않는다`() {
        val (origin, _) = originAndFork()
        hg(origin, "update", "-C", "default")
        HgTestSupport.commitTopic(dir(origin), "feature", "topic 작업", mapOf("w.txt" to "w\n"))
        val head = hgRevisionDefault(origin)
        val pr = pullRequest(origin, origin, fromBranch = "refs/heads/topic/default/feature").apply { toBranch = "refs/heads/default" }

        val preview = assertNotNull(merger.update(pr).mergeCommitId)

        assertEquals("secret", phase(origin, preview))
        assertEquals(head, hgRevisionDefault(origin))
    }

    @Test
    fun `확인한 커밋이 아니면 병합하지 않고 받는 이름표를 그대로 둔다 (A-714)`() {
        val (origin, fork) = originAndFork()
        commit(fork, "확인한 커밋", mapOf("b.txt" to "b\n")); val pr = pullRequest(origin, fork)
        val checked = merger.sourceTip(pr); val before = node(origin, "main")
        commit(fork, "끼어든 커밋", mapOf("c.txt" to "c\n"))
        kotlin.test.assertFailsWith<SourceMovedException> { merger.merge(pr, MergePerson("n", "e@example.com"), expectedSource = checked) }
        assertEquals(before, node(origin, "main"))
        assertNotNull(merger.merge(pr, MergePerson("n", "e@example.com"), expectedSource = merger.sourceTip(pr)))
    }

    @Test
    fun `병합하면 받는 이름표가 병합 커밋으로 옮겨지고 공개로 올라 pull로 복제하는 사용자에게 보인다`() {
        val (origin, fork) = originAndFork()
        commit(fork, "새 파일", mapOf("b.txt" to "b\n"))
        val pr = pullRequest(origin, fork)
        val sender = MergePerson("받는 사람", "receiver@example.com")
        val result = merger.merge(pr, sender)!!
        val merged = assertNotNull(result.mergeCommitId)

        assertEquals(merged, node(origin, "main"))
        assertEquals(listOf(result.attempt.leftParent, result.attempt.rightParent), hg(origin, "log", "-r", merged, "--template", "{p1node} {p2node}").split(" "))
        assertEquals("받는 사람 <receiver@example.com>", hg(origin, "log", "-r", merged, "--template", "{author}"))
        assertEquals("public", phase(origin, merged)); assertEquals("public", phase(origin, result.attempt.rightParent))
        val cloned = File(dir(origin).parentFile, "clone-${System.nanoTime()}")
        HgTestSupport.hg(dir(origin).absoluteFile.parentFile, "clone", "--pull", dir(origin).absolutePath, cloned.absolutePath)
        assertTrue(merged in HgTestSupport.hg(cloned, "log", "--template", "{node}\\n"))
        assertTrue(HgTestSupport.verifies(dir(origin)))
    }

    @Test
    fun `충돌하면 병합하지 않고 null이며 받는 이름표는 그대로이다`() {
        val (origin, fork) = originAndFork()
        commit(origin, "원본 수정", mapOf("a.txt" to "line1\nORIGIN\nline3\n"))
        commit(fork, "포크 수정", mapOf("a.txt" to "line1\nFORK\nline3\n"))
        val before = node(origin, "main")
        assertNull(merger.merge(pullRequest(origin, fork), MergePerson("n", "e@example.com")))
        assertEquals(before, node(origin, "main"))
    }

    @Test
    fun `받는 브랜치가 이미 보내는 브랜치를 포함해도 Git처럼 병합 커밋을 만든다`() {
        val (origin, fork) = originAndFork()
        commit(origin, "원본이 앞선다", mapOf("o.txt" to "o\n"))
        // 포크는 원본의 옛 지점에서 멈춰 있다: 보내는 브랜치(포크의 main)는 받는 브랜치의 조상이다
        val pr = pullRequest(origin, fork)
        val attempt = merger.attempt(pr)
        assertFalse(attempt.conflict); assertEquals(emptyList(), attempt.commits)
    }

    @Test
    fun `병합 메시지의 기본 제목과 본문은 Git과 같은 글이다`() {
        val (origin, fork) = originAndFork()
        val pr = pullRequest(origin, fork)
        // Git과 같은 규칙: 받는 브랜치가 master가 아니면 "into"가 붙는다(Mercurial의 기본 이름표는 main이다)
        assertEquals("Merge branch 'main' of ${fork.owner}/${fork.name} into 'main'" to "from pull-request 1\n\n* main:\n  a\n  b\n", merger.defaults(pr, MergeMethod.MERGE, listOf("a", "b")))
    }

    // --- 스쿼시와 리베이스(8e, hg4j 1.1.2) ---

    private fun commitBy(project: Project, message: String, files: Map<String, String?>, user: String, date: String = "2026-11-02 10:00 +0900"): String {
        HgTestSupport.hg(dir(project), "update", "-C", "main")
        return HgTestSupport.commit(dir(project), message, files, date, user)
    }

    private fun parents(p: Project, rev: String) = hg(p, "log", "-r", rev, "--template", "{p1node} {p2node}").split(" ").filter { it.isNotBlank() && !it.all { c -> c == '0' } }

    @Test
    fun `스쿼시는 병합 결과 트리를 받는 머리 하나만 부모로 갖는 커밋 하나로 만들고 작성자는 요청자이다`() {
        val (origin, fork) = originAndFork()
        commit(origin, "원본 파일", mapOf("o.txt" to "o\n"))
        commit(fork, "새 파일", mapOf("b.txt" to "b\n")); commit(fork, "또 하나", mapOf("c.txt" to "c\n"), date = "2026-11-03 10:00 +0900")
        val pr = pullRequest(origin, fork)
        val result = merger.merge(pr, MergePerson("받는 사람", "receiver@example.com"), MergeMethod.SQUASH)!!
        val squash = assertNotNull(result.mergeCommitId)

        assertEquals(squash, node(origin, "main"))
        assertEquals(listOf(result.attempt.leftParent), parents(origin, squash))
        assertEquals("public", phase(origin, squash))
        // 병합 결과 트리: 원본과 포크의 파일이 모두 있다
        assertEquals(setOf("a.txt", "o.txt", "b.txt", "c.txt"), hg(origin, "files", "-r", squash, "-T", "{path}\\n").lines().filter { it.isNotBlank() }.toSet())
        assertEquals("${pr.contributor!!.name} <${pr.contributor!!.email}>", hg(origin, "log", "-r", squash, "--template", "{author}"))
        assertTrue(hg(origin, "log", "-r", squash, "--template", "{desc}").startsWith("요청 (#1)\n\n* 새 파일\n* 또 하나"), hg(origin, "log", "-r", squash, "--template", "{desc}"))
        assertTrue(HgTestSupport.verifies(dir(origin)))
    }

    @Test
    fun `스쿼시는 제목과 본문을 직접 정할 수 있다`() {
        val (origin, fork) = originAndFork()
        commit(fork, "새 파일", mapOf("b.txt" to "b\n"))
        val result = merger.merge(pullRequest(origin, fork), MergePerson("n", "e@example.com"), MergeMethod.SQUASH, "내 제목", "내 본문")!!
        assertTrue(hg(origin, "log", "-r", result.mergeCommitId!!, "--template", "{desc}").startsWith("내 제목\n\n내 본문"))
    }

    @Test
    fun `리베이스는 원래 커밋을 받는 머리 위에 순서대로 다시 적용하고 작성자와 메시지는 그대로이다`() {
        val (origin, fork) = originAndFork()
        val tip = commit(origin, "원본 파일", mapOf("o.txt" to "o\n"))
        val first = commitBy(fork, "새 파일", mapOf("b.txt" to "b\n"), "포크 작성자 <fork@example.com>")
        val second = commitBy(fork, "또 하나", mapOf("c.txt" to "c\n"), "포크 작성자 <fork@example.com>", "2026-11-03 10:00 +0900")
        val result = merger.merge(pullRequest(origin, fork), MergePerson("받는 사람", "receiver@example.com"), MergeMethod.REBASE)!!
        val newTip = assertNotNull(result.mergeCommitId)

        assertEquals(newTip, node(origin, "main"))
        // 선형 이력: 새 머리 ← 다시 적용한 첫 커밋 ← 받는 쪽의 옛 머리. 원래 체인지셋과는 다른 노드이다
        val newFirst = parents(origin, newTip).single()
        assertEquals(listOf(tip), parents(origin, newFirst))
        assertNotEquals(first, newFirst); assertNotEquals(second, newTip)
        assertEquals(listOf("또 하나", "새 파일"), listOf(newTip, newFirst).map { hg(origin, "log", "-r", it, "--template", "{desc|firstline}") })
        assertEquals(listOf("포크 작성자 <fork@example.com>", "포크 작성자 <fork@example.com>"), listOf(newTip, newFirst).map { hg(origin, "log", "-r", it, "--template", "{author}") })
        assertEquals("public", phase(origin, newTip))
        assertTrue(HgTestSupport.verifies(dir(origin)))
    }

    @Test
    fun `리베이스를 할 수 있으면 막는 이유가 없고 충돌하면 conflict이며 병합 커밋이 섞였으면 merge-commits이다`() {
        val (origin, fork) = originAndFork()
        commit(fork, "새 파일", mapOf("b.txt" to "b\n"))
        assertNull(merger.rebaseBlocked(pullRequest(origin, fork)))

        val (origin2, fork2) = originAndFork()
        commit(origin2, "원본 수정", mapOf("a.txt" to "line1\nORIGIN\nline3\n"))
        commit(fork2, "포크 수정", mapOf("a.txt" to "line1\nFORK\nline3\n"))
        assertEquals("conflict", merger.rebaseBlocked(pullRequest(origin2, fork2)))

        val (origin3, fork3) = originAndFork()
        // 포크에서 갈라진 두 줄기를 합친 병합 커밋을 만든다
        val base = node(fork3, "main")
        commit(fork3, "줄기 하나", mapOf("x.txt" to "x\n"))
        HgTestSupport.hg(dir(fork3), "update", "-C", base)
        HgTestSupport.commit(dir(fork3), "줄기 둘", mapOf("y.txt" to "y\n"), "2026-11-03 10:00 +0900")
        HgTestSupport.hg(dir(fork3), "merge", "-r", "main"); HgTestSupport.hg(dir(fork3), "commit", "-m", "병합", "-d", "2026-11-04 10:00 +0900")
        HgTestSupport.hg(dir(fork3), "bookmark", "-f", "-r", ".", "main")
        assertEquals("merge-commits", merger.rebaseBlocked(pullRequest(origin3, fork3)))
        assertNull(merger.merge(pullRequest(origin3, fork3), MergePerson("n", "e@example.com"), MergeMethod.REBASE))
    }

    @Test
    fun `스쿼시와 리베이스도 충돌하면 null이고 받는 이름표는 그대로이다`() {
        for (method in listOf(MergeMethod.SQUASH, MergeMethod.REBASE)) {
            val (origin, fork) = originAndFork()
            commit(origin, "원본 수정", mapOf("a.txt" to "line1\nORIGIN\nline3\n"))
            commit(fork, "포크 수정", mapOf("a.txt" to "line1\nFORK\nline3\n"))
            val before = node(origin, "main")
            assertNull(merger.merge(pullRequest(origin, fork), MergePerson("n", "e@example.com"), method), method.name)
            assertEquals(before, node(origin, "main"))
        }
    }

    /** 첫 커밋을 public으로 둔 원본과 포크이다. 서버 폴더에서 직접 만든 커밋은 draft이므로 push로 받은 것처럼 맞춘다. */
    private fun publishedOriginAndFork(): Pair<Project, Project> = originAndFork().also { (origin, fork) ->
        for (p in listOf(origin, fork)) hg(p, "phase", "--public", "-r", "tip")
    }

    /** `default` 끝에서 [topic] 커밋 하나를 만든다. */
    private fun topicCommit(project: Project, topic: String, file: String): String {
        hg(project, "update", "-C", "default")
        hg(project, "bookmark", "--inactive")
        return HgTestSupport.commitTopic(dir(project), topic, "$topic 작업", mapOf(file to "$topic\n"))
    }

    private fun topicPullRequest(origin: Project, from: Project, fromBranch: String): PullRequest =
        pullRequest(origin, from, fromBranch).apply { toBranch = "refs/heads/topic/default/base" }

    private fun log(p: Project, rev: String, template: String) = hg(p, "log", "-r", rev, "--template", template)

    private fun branchHead(p: Project, branch: String): String? {
        val handle = hgRepositories.open(p.owner!!, p.name!!)
        return try { dev.yona.repository.hg.HgRevisions.resolve(handle, "refs/heads/$branch") } finally { handle.close() }
    }

    @Test
    fun `topic으로 병합하면 병합과 스쿼시 모두 받는 topic의 draft로 남고 default는 그대로이다`() {
        for (method in listOf(MergeMethod.MERGE, MergeMethod.SQUASH)) {
            val (origin, _) = publishedOriginAndFork()
            topicCommit(origin, "base", "base.txt")
            topicCommit(origin, "feature", "feature.txt")
            val defaultBefore = hgRevisionDefault(origin)
            val pr = topicPullRequest(origin, origin, "refs/heads/topic/default/feature")

            val result = assertNotNull(merger.merge(pr, MergePerson("받는 사람", "receiver@example.com"), method), method.name)
            val merged = assertNotNull(result.mergeCommitId)

            assertEquals("base", log(origin, merged, "{extras.topic}"), method.name)
            assertEquals("draft", phase(origin, merged), method.name)
            assertEquals(merged, branchHead(origin, "topic/default/base"), method.name)
            assertEquals(defaultBefore, hgRevisionDefault(origin), method.name)
            assertEquals("feature\n", hg(origin, "cat", "-r", merged, "feature.txt"), method.name)
            assertFalse(hg(origin, "bookmarks", "--template", "{bookmark}\\n").contains("topic/"), method.name)
            assertTrue(HgTestSupport.verifies(dir(origin)), method.name)
        }
    }

    @Test
    fun `포크의 topic 커밋은 topic으로 병합 커밋을 만들 수 있고 draft로 남는다`() {
        val (origin, fork) = publishedOriginAndFork()
        topicCommit(origin, "base", "base.txt")
        val source = topicCommit(fork, "feature", "feature.txt")
        val pr = topicPullRequest(origin, fork, "refs/heads/topic/default/feature")

        assertFalse(merger.mergeCommitBlocked(pr))
        val merged = assertNotNull(merger.merge(pr, MergePerson("받는 사람", "receiver@example.com"), MergeMethod.MERGE)!!.mergeCommitId)

        assertEquals("draft", phase(origin, source))
        assertEquals("draft", phase(origin, merged))
    }

    @Test
    fun `포크의 topic 없는 커밋은 topic으로 병합 커밋 방식을 막고 스쿼시는 된다`() {
        val (origin, fork) = publishedOriginAndFork()
        topicCommit(origin, "base", "base.txt")
        commit(fork, "topic 없는 커밋", mapOf("b.txt" to "b\n"), bookmark = "default")
        hg(fork, "phase", "--public", "-r", "tip")
        val defaultBefore = hgRevisionDefault(origin)
        val pr = topicPullRequest(origin, fork, "refs/heads/default")

        assertTrue(merger.mergeCommitBlocked(pr))
        assertNull(merger.merge(pr, MergePerson("받는 사람", "receiver@example.com"), MergeMethod.MERGE))
        assertEquals(defaultBefore, hgRevisionDefault(origin))

        val merged = assertNotNull(merger.merge(pr, MergePerson("받는 사람", "receiver@example.com"), MergeMethod.SQUASH)!!.mergeCommitId)
        assertEquals("draft", phase(origin, merged))
        assertEquals(defaultBefore, hgRevisionDefault(origin))
    }

    @Test
    fun `topic으로 리베이스하면 받는 topic을 적은 draft 커밋이 쌓이고 원래 topic과 default는 그대로이다`() {
        val (origin, _) = publishedOriginAndFork()
        topicCommit(origin, "base", "base.txt")
        val source = topicCommit(origin, "feature", "feature.txt")
        val before = branchHead(origin, "topic/default/base")
        val defaultBefore = hgRevisionDefault(origin)
        val pr = topicPullRequest(origin, origin, "refs/heads/topic/default/feature")

        assertNull(merger.rebaseBlocked(pr))
        val rebased = assertNotNull(merger.merge(pr, MergePerson("받는 사람", "receiver@example.com"), MergeMethod.REBASE)!!.mergeCommitId)

        assertEquals("base", log(origin, rebased, "{extras.topic}"))
        assertEquals("draft", phase(origin, rebased))
        assertEquals(before, log(origin, rebased, "{p1node}"))
        assertEquals(rebased, branchHead(origin, "topic/default/base"))
        assertEquals("feature", log(origin, source, "{extras.topic}"))
        assertEquals(defaultBefore, hgRevisionDefault(origin))
        assertTrue(HgTestSupport.verifies(dir(origin)))
    }

    @Test
    fun `포크의 topic 없는 커밋도 topic으로 리베이스할 수 있고 draft로 남는다`() {
        val (origin, fork) = publishedOriginAndFork()
        topicCommit(origin, "base", "base.txt")
        commit(fork, "topic 없는 커밋", mapOf("b.txt" to "b\n"), bookmark = "default")
        hg(fork, "phase", "--public", "-r", "tip")
        val defaultBefore = hgRevisionDefault(origin)
        val pr = topicPullRequest(origin, fork, "refs/heads/default")

        val rebased = assertNotNull(merger.merge(pr, MergePerson("받는 사람", "receiver@example.com"), MergeMethod.REBASE)!!.mergeCommitId)

        assertEquals("base", log(origin, rebased, "{extras.topic}"))
        assertEquals("draft", phase(origin, rebased))
        assertEquals(defaultBefore, hgRevisionDefault(origin))
    }

    @Test
    fun `병합하는 사이에 받는 이름표에 푸시한 커밋은 사라지지 않는다`() {
        val (origin, fork) = originAndFork()
        commit(fork, "새 파일", mapOf("b.txt" to "b\n"))
        var pushed: String? = null
        val pr = org.mockito.Mockito.spy(pullRequest(origin, fork))
        org.mockito.Mockito.doAnswer { if (pushed == null) pushed = commit(origin, "그사이 푸시", mapOf("c.txt" to "c\n"), date = "2026-11-04 10:00 +0900"); it.callRealMethod() }.`when`(pr).contributor
        val result = merger.merge(pr, MergePerson("받는 사람", "r@example.com"), MergeMethod.SQUASH)!!
        assertEquals(result.mergeCommitId, node(origin, "main"))
        assertTrue("그사이 푸시" in hg(origin, "log", "-r", "::main", "--template", "{desc}\n"))
        assertEquals("", hg(origin, "log", "-r", "not secret() and not ::main", "--template", "{node}\n").trim(), "쓰지 않은 병합 커밋은 드러나지 않는다")
        assertTrue(HgTestSupport.verifies(dir(origin)))
    }

    @Test
    fun `이름표로 병합해도 default의 끝이 움직이면 그 규칙을 따지고 옛 커밋에서 갈라지면 강제 갱신이다`() {
        val (origin, fork) = originAndFork()
        commit(fork, "새 파일", mapOf("b.txt" to "b\n"))
        val old = node(origin, "main")
        assertEquals(listOf("refs/heads/default" to dev.yona.domain.vcs.RefUpdateType.UPDATE), merger.alsoMoves(pullRequest(origin, fork), MergeMethod.MERGE).map { it.ref to it.type })
        commit(origin, "앞으로", mapOf("c.txt" to "c\n"))
        hg(origin, "bookmark", "-r", old, "side")
        val side = pullRequest(origin, fork).also { it.toBranch = "refs/heads/side" }
        assertEquals(listOf(dev.yona.domain.vcs.RefUpdateType.FORCE_UPDATE), merger.alsoMoves(side, MergeMethod.SQUASH).map { it.type })
        assertEquals(emptyList(), merger.alsoMoves(pullRequest(origin, fork).also { it.toBranch = "refs/heads/default" }, MergeMethod.MERGE))
    }

    @Test
    fun `다른 이름 붙은 브랜치로 병합할 때는 병합 커밋 방식만 보내는 쪽의 default 커밋을 공개한다`() {
        val (origin, fork) = originAndFork()
        hg(origin, "branch", "stable"); HgTestSupport.commit(dir(origin), "안정 줄기", mapOf("s.txt" to "s\n")); hg(origin, "bookmark", "-f", "-r", "tip", "-i", "rel")
        commit(fork, "default의 새 커밋", mapOf("b.txt" to "b\n"))
        val pr = pullRequest(origin, fork).also { it.toBranch = "refs/heads/rel" }
        merger.update(pr) // 병합 검사가 보내는 쪽의 커밋을 secret으로 가져다 둔다
        assertEquals(listOf("refs/heads/default"), merger.alsoMoves(pr, MergeMethod.MERGE).map { it.ref })
        assertEquals(emptyList(), merger.alsoMoves(pr, MergeMethod.SQUASH)); assertEquals(emptyList(), merger.alsoMoves(pr, MergeMethod.REBASE))
    }

    @Autowired private lateinit var pullRefs: dev.yona.repository.hg.HgPullRefs
    @Autowired private lateinit var commitReader: dev.yona.repository.hg.HgCommitReader
    @Autowired private lateinit var identity: PullRequestIdentity

    @Test
    fun `공개하지 못한 병합은 검사가 본 커밋을 바꾸지 않고 그 기록에 실패해도 병합은 끝난다 (A-714)`() {
        val (origin, fork) = originAndFork()
        commit(fork, "검사한 커밋", mapOf("b.txt" to "b\n")); val pr = pullRequest(origin, fork)
        merger.update(pr); val checked = merger.fetchedSource(pr); val before = node(origin, "main")
        commit(fork, "검사하지 않은 커밋", mapOf("c.txt" to "c\n"))
        @Suppress("UNCHECKED_CAST") fun <T> anything(): T { org.mockito.ArgumentMatchers.any<Any>(); return null as T }
        fun backend(stub: (dev.yona.repository.hg.HgPullRefs) -> Unit) = HgPullRequestBackend(hgRepositories, org.mockito.Mockito.spy(pullRefs).also(stub), commitReader, identity)
        val sender = MergePerson("n", "e@example.com")
        val unpublished = backend { org.mockito.Mockito.doThrow(IllegalStateException("공개하지 못했다")).`when`(it).publish(anything(), anything(), anything(), anything()) }
        kotlin.test.assertFails { unpublished.merge(pr, sender, MergeMethod.MERGE, null, null, null) }
        assertEquals(checked, merger.fetchedSource(pr)); assertEquals(before, node(origin, "main"))
        val unrecorded = backend { org.mockito.Mockito.doThrow(IllegalStateException("이름표를 쓰지 못했다")).`when`(it).point(anything(), anything(), anything(), anything()) }
        val merged = assertNotNull(unrecorded.merge(pr, sender, MergeMethod.MERGE, null, null, null)?.mergeCommitId)
        assertEquals(merged, node(origin, "main")); assertEquals("public", phase(origin, merged))
    }

    /** `clone`하는 사람에게 보이는 `default`의 머리들이다. 숨긴(secret) 커밋은 뺀다. */
    private fun defaultHeads(p: Project) = hg(p, "log", "-r", "heads(branch(default) and not secret())", "--template", "{node}\\n").lines().filter { it.isNotBlank() }

    @Test
    fun `default로 병합해 공개하는 사이에 다른 푸시가 끝나도 머리가 갈라지지 않고 새 끝에서 다시 병합한다 (A-720)`() {
        for (method in MergeMethod.entries) {
            val (origin, fork) = originAndFork(); hg(origin, "bookmark", "-d", "main"); hg(fork, "bookmark", "-d", "main")
            commit(fork, "보내는 커밋", mapOf("sent-$method.txt" to "s\n"), bookmark = "default"); val pr = pullRequest(origin, fork, fromBranch = "refs/heads/default").apply { toBranch = "refs/heads/default" }
            var pushed: String? = null
            // 병합 커밋을 만든 뒤 공개하기 직전에 다른 푸시가 끝난 것과 같다
            val racing = org.mockito.Mockito.spy(pullRefs); val backend = HgPullRequestBackend(hgRepositories, racing, commitReader, identity)
            org.mockito.Mockito.doAnswer { call ->
                if (pushed == null) { commit(origin, "끼어든 푸시", mapOf("pushed-$method.txt" to "p\n"), bookmark = "0"); pushed = node(origin, "desc('끼어든 푸시')"); hg(origin, "phase", "-p", "-r", pushed!!) }
                call.callRealMethod()
            }.`when`(racing).publish(anyArgument(), anyArgument(), anyArgument(), anyArgument())
            val sender = MergePerson("n", "e@example.com")
            kotlin.test.assertFailsWith<TargetMovedException>(method.name) { backend.merge(pr, sender, method, null, null, null) }
            assertEquals(listOf(pushed), defaultHeads(origin), "$method: 만들다 만 병합 커밋이 보이지 않아야 한다")
            val merged = assertNotNull(backend.merge(pr, sender, method, null, null, null)?.mergeCommitId)
            assertEquals(listOf(merged), defaultHeads(origin), method.name); assertEquals("public", phase(origin, merged))
            assertEquals(setOf("sent-$method.txt", "pushed-$method.txt"), hg(origin, "files", "-r", merged).lines().filter { it.startsWith("sent-") || it.startsWith("pushed-") }.toSet())
        }
    }

    @Suppress("UNCHECKED_CAST") private fun <T> anyArgument(): T { org.mockito.ArgumentMatchers.any<Any>(); return null as T }

    @Test
    fun `전부터 갈라져 있던 default에도 병합할 수 있다 (A-720)`() {
        val (origin, fork) = originAndFork(); hg(origin, "bookmark", "-d", "main"); hg(fork, "bookmark", "-d", "main")
        // 강제 푸시로 이미 머리가 둘인 저장소이다
        for (n in 1..2) { commit(origin, "머리 $n", mapOf("h$n.txt" to "h\n"), bookmark = "0"); hg(origin, "phase", "-p", "-r", "desc('머리 $n')") }
        commit(fork, "보내는 커밋", mapOf("sent.txt" to "s\n"), bookmark = "default")
        val pr = pullRequest(origin, fork, fromBranch = "refs/heads/default").apply { toBranch = "refs/heads/default" }
        assertNotNull(merger.merge(pr, MergePerson("n", "e@example.com"))); assertEquals(2, defaultHeads(origin).size)
    }

    /** `clone`하는 사람에게 보이는 커밋 전부이다. */
    private fun visible(p: Project) = hg(p, "log", "-r", "not secret()", "--template", "{node}\\n").lines().filter { it.isNotBlank() }.toSet()

    @Test
    fun `같은 프로젝트의 브랜치끼리 병합해도 새 커밋은 공개하기 전까지 보이지 않는다`() {
        for (method in MergeMethod.entries) {
            val (origin, _) = originAndFork()
            hg(origin, "bookmark", "-r", "main", "feature"); commit(origin, "기능", mapOf("f.txt" to "f\n"), bookmark = "feature")
            commit(origin, "앞으로", mapOf("m.txt" to "m\n"), date = "2026-11-03 10:00 +0900")
            val before = visible(origin); var during: Set<String>? = null
            val watching = org.mockito.Mockito.spy(pullRefs)
            org.mockito.Mockito.doAnswer { call -> during = visible(origin); call.callRealMethod() }.`when`(watching).publish(anyArgument(), anyArgument(), anyArgument(), anyArgument())
            val merged = assertNotNull(HgPullRequestBackend(hgRepositories, watching, commitReader, identity).merge(pullRequest(origin, origin, "refs/heads/feature"), MergePerson("n", "e@example.com"), method, null, null, null)?.mergeCommitId)
            assertEquals(before, during, "$method: 공개하기 전에 드러난 커밋이 있다"); assertEquals("public", phase(origin, merged), method.name)
        }
    }

    @Test
    fun `topic으로 병합한 커밋을 드러내지 못하면 새 커밋이 남아 보이지 않는다`() {
        for (method in MergeMethod.entries) {
            val (origin, _) = publishedOriginAndFork()
            topicCommit(origin, "base", "base.txt"); topicCommit(origin, "feature", "feature.txt")
            val before = visible(origin); val failing = org.mockito.Mockito.spy(pullRefs)
            org.mockito.Mockito.doThrow(IllegalStateException("드러내지 못했다")).`when`(failing).expose(anyArgument(), anyArgument(), anyArgument())
            val backend = HgPullRequestBackend(hgRepositories, failing, commitReader, identity); val pr = topicPullRequest(origin, origin, "refs/heads/topic/default/feature")
            kotlin.test.assertFailsWith<IllegalStateException>(method.name) { backend.merge(pr, MergePerson("n", "e@example.com"), method, null, null, null) }
            assertEquals(before, visible(origin), method.name)
            assertEquals("draft", phase(origin, assertNotNull(merger.merge(pr, MergePerson("n", "e@example.com"), method)?.mergeCommitId)), "$method: 다시 병합할 수 있다")
        }
    }
}
