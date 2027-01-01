package dev.yona.repository

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.State
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.pullrequest.PullRequest
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.vcs.RefUpdate
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.GitTestSupport
import dev.yona.support.GitTestSupport.TestCommit
import dev.yona.support.QueryCounter
import jakarta.persistence.EntityManager
import org.eclipse.jgit.lib.Repository
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Git 저장소를 읽는 구현이 커밋이 아닌 대상, 모호한 번호, 겹치는 이름, 큰 쪽 번호에서도 예외를 내지 않고, 목록의 줄 수만큼 질의하지 않는 것을 확인한다. */
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-code-browser"])
class GitReadersTest : AbstractIntegrationTest() {

    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var pullRequests: PullRequestRepository
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var commits: CommitHistoryService
    @Autowired private lateinit var diffs: GitDiffReader
    @Autowired private lateinit var tags: TagService
    @Autowired private lateinit var branches: BranchService
    @Autowired private lateinit var browser: CodeBrowserService
    @Autowired private lateinit var gitCode: GitCodeReader
    @Autowired private lateinit var texts: GitTextReader
    @Autowired private lateinit var entityManager: EntityManager

    private var sequence = 0

    private fun project(vararg files: Pair<String, String>): Project {
        val n = ++sequence
        val project = projects.save(Project(owner = "gro$n", name = "grp$n", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        repositories.createRepository(project)
        GitTestSupport.pushCommits(repositories, project, TestCommit("처음", files.associate { it.first to it.second.toByteArray() }, authorEmail = "stranger@example.com"))
        return project
    }

    private fun <T> git(project: Project, action: (Repository) -> T): T = repositories.openGitRepository(project).use(action)

    private val tagger = TagAuthor("태거", "tagger@example.com")

    @Test
    fun `커밋이 아닌 객체와 풀 수 없는 식은 없는 커밋이다`() {
        val project = project("a.txt" to "a")
        val tree = git(project) { it.resolve("HEAD^{tree}").name }
        GitTestSupport.createRef(repositories, project, "refs/tags/tree-tag", toTree = true)
        for (revision in listOf(tree, "tree-tag", "HEAD^{", "HEAD^{tree}")) {
            assertNull(commits.commit(project, revision), revision)
            assertNull(commits.parentOf(project, revision), revision)
            assertNull(diffs.commitDiff(project, revision), revision)
            assertNull(commits.history(project, 0, 10, revision, null), revision)
            assertTrue(commits.commits(project, listOf(revision)).isEmpty(), revision)
        }
    }

    @Test
    fun `여러 객체와 겹치는 짧은 번호는 없는 커밋이다`() {
        val project = project("a.txt" to "a")
        val short = git(project) { repository ->
            // 앞 네 글자가 같은 커밋이 둘 생길 때까지 만든다
            val seen = HashSet<String>()
            repository.newObjectInserter().use { inserter ->
                val tree = repository.resolve("HEAD^{tree}")
                generateSequence(0) { it + 1 }.firstNotNullOf { i ->
                    val id = inserter.insert(org.eclipse.jgit.lib.CommitBuilder().apply {
                        setTreeId(tree); author = org.eclipse.jgit.lib.PersonIdent("t", "t@example.com", Date(0), java.util.TimeZone.getTimeZone("UTC")); committer = author; message = "$i"
                    }).name.take(4)
                    id.takeIf { !seen.add(it) }
                }.also { inserter.flush() }
            }
        }
        assertNull(commits.commit(project, short)); assertNull(commits.parentOf(project, short)); assertNull(diffs.commitDiff(project, short))
        assertNull(commits.history(project, 0, 10, short, null))
        assertTrue(commits.commits(project, listOf(short)).isEmpty())
        assertNull(browser.metaData(project, short, "")); assertNull(browser.rawFile(project, short, "a.txt")); assertNull(browser.largeRawFile(project, short, "a.txt")); assertNull(gitCode.fileId(project, short, "a.txt"))
    }

    @Test
    fun `커밋이 아닌 참조가 가져온 커밋은 없다`() {
        val project = project("a.txt" to "a")
        val (tree, blob, head) = git(project) { listOf(it.resolve("HEAD^{tree}").name, it.resolve("HEAD:a.txt").name, it.resolve("HEAD").name) }
        assertTrue(commitsOf(project, RefUpdate.NULL_ID, tree).isEmpty())
        assertTrue(commitsOf(project, RefUpdate.NULL_ID, blob).isEmpty())
        assertTrue(commitsOf(project, head, tree).isEmpty())
        // 옛 대상이 커밋이 아니었으면 비교할 곳이 없으므로 새로 만든 참조처럼 끝의 커밋 하나이다
        assertEquals(listOf(head), commitsOf(project, tree, head))
    }

    @Autowired private lateinit var reader: GitCommitReader

    private fun commitsOf(project: Project, old: String, new: String) = reader.pushedCommits(project, old, new).map { it.id }

    @Test
    fun `이력의 쪽 번호가 아주 크면 첫 쪽이 아니라 빈 쪽이다`() {
        val project = project("a.txt" to "a")
        assertEquals(1, commits.history(project, 0, 25, null, null)!!.size)
        assertEquals(emptyList(), commits.history(project, Int.MAX_VALUE, 25, null, null))
        assertEquals(emptyList(), commits.history(project, Int.MAX_VALUE / 2, 100, null, null))
    }

    @Test
    fun `다른 태그의 상위나 하위 경로와 겹치는 태그는 이미 있는 것으로 답한다`() {
        val project = project("a.txt" to "a")
        assertNotNull(tags.create(project, "v1", null, null, tagger).tag)
        assertEquals(TagCreateError.ALREADY_EXISTS, tags.create(project, "v1/rc1", null, null, tagger).error)
        assertNotNull(tags.create(project, "rel/1", null, "주석", tagger).tag)
        assertEquals(TagCreateError.ALREADY_EXISTS, tags.create(project, "rel", null, "주석", tagger).error)
    }

    @Test
    fun `같은 태그를 동시에 만들면 하나만 성공하고 나머지는 이미 있는 것으로 답한다`() {
        val project = project("a.txt" to "a")
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            repeat(10) { round ->
                val start = java.util.concurrent.CountDownLatch(1)
                val results = (1..8).map { i -> pool.submit<TagCreation> { start.await(); tags.create(project, "same$round", null, "주석 $i", tagger) } }
                start.countDown()
                val done = results.map { it.get() }
                assertEquals(1, done.count { it.error == null }); assertEquals(7, done.count { it.error == TagCreateError.ALREADY_EXISTS })
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `README 이름의 폴더는 README가 아니다`() {
        val folder = project("README.md/inner.txt" to "안", "readme.md" to "진짜")
        assertEquals("readme.md", texts.readmeFileName(folder)); assertEquals("진짜", texts.readme(folder)); assertEquals("진짜", texts.readmeForPosting(folder))
        val only = project("README.md/inner.txt" to "안")
        assertNull(texts.readmeFileName(only)); assertNull(texts.readme(only)); assertNull(texts.readmeForPosting(only))
    }

    @Test
    fun `브랜치 목록은 브랜치 수와 관계없이 풀 리퀘스트를 한 번에 읽고 번호가 가장 큰 것을 고른다`() {
        val project = project("a.txt" to "a")
        (1..6).forEach { GitTestSupport.createRef(repositories, project, "refs/heads/b$it") }
        fun request(number: Long, branch: String) = pullRequests.save(PullRequest(title = "요청 $number", body = "", toProject = project, fromProject = project, toBranch = "refs/heads/master", fromBranch = "refs/heads/$branch", number = number, state = State.OPEN, created = Date(), updated = Date()))
        request(1, "b1"); request(3, "b1"); request(2, "b2")
        entityManager.flush(); entityManager.clear()
        lateinit var list: List<BranchInfo>
        val queries = QueryCounter.count { list = branches.branches(project) }
        assertEquals(mapOf("b1" to 3L, "b2" to 2L, "b3" to null, "master" to null), list.associate { it.shortName to it.pullRequest?.number }.filterKeys { it in setOf("b1", "b2", "b3", "master") })
        (7..20).forEach { GitTestSupport.createRef(repositories, project, "refs/heads/b$it") }
        entityManager.clear()
        assertEquals(queries, QueryCounter.count { assertEquals(21, branches.branches(project).size) })
    }

    @Test
    fun `폴더 목록과 상위 폴더 목록은 같은 작성자를 한 번만 찾는다`() {
        val project = project(*(1..5).map { "f$it.txt" to "$it" }.toTypedArray(), *(1..5).map { "d/f$it.txt" to "$it" }.toTypedArray(), "d/e/g.txt" to "g", "d/e/h.txt" to "h")
        // 등록하지 않은 이메일 하나를 찾는 데 질의 세 번이다
        assertEquals(3L, QueryCounter.count { assertEquals(6, (browser.metaData(project, null, "")!!["data"] as Map<*, *>).size) })
        assertEquals(3L, QueryCounter.count { assertEquals(4, browser.ancestors(project, null, "d/e/g.txt")!!.size) })
    }

    @Test
    fun `README 글의 본문도 홈과 같이 파일의 인코딩을 알아보고 읽는다 (I-736)`() {
        for (charset in listOf("UTF-16LE", "EUC-KR", "UTF-8", "UTF-8 BOM")) {
            val text = "이 저장소를 설명하는 한글 글입니다. 프로젝트의 소개와 설치 방법을 적습니다.\n"; val mark = when (charset) { "UTF-16LE" -> byteArrayOf(-1, -2); "UTF-8 BOM" -> byteArrayOf(-17, -69, -65); else -> ByteArray(0) }
            val made = project("a.txt" to "a"); dev.yona.support.GitTestSupport.commitFiles(repositories, made, mapOf("README.md" to mark + text.toByteArray(java.nio.charset.Charset.forName(charset.substringBefore(" ")))))
            assertEquals(texts.readme(made), texts.readmeForPosting(made), charset); assertEquals(text, texts.readmeForPosting(made), charset)
        }
    }

    @Test
    fun `README 글은 화면이 커밋하는 README md를 다른 이름보다 먼저 읽는다 (I-747)`() {
        assertEquals("글", texts.readmeForPosting(project("README.markdown" to "옛 글", "README.md" to "글"))); assertEquals("글", texts.readmeForPosting(project("README.markdown" to "옛 글", "readme.md" to "글")))
        assertEquals("옛 글", texts.readmeForPosting(project("README.markdown" to "옛 글")))
    }
}
