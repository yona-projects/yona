package dev.yona.repository

import dev.yona.config.YonaProperties
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.support.GitTestSupport
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.TreeWalk
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * 온라인 커밋을 검증한다.
 *
 * 원본: `app/playRepository/BareCommit.java`, `app/utils/GitUtil.java`.
 */
class OnlineCommitTest {

    @TempDir
    lateinit var dataDir: File

    private lateinit var repositories: RepositoryService
    private lateinit var online: OnlineCommit
    private val project = Project(owner = "alice", name = "demo", vcs = "GIT")
    private val author = User(loginId = "bob", name = "Bob", email = "bob@example.com")

    @BeforeEach
    fun setUp() {
        repositories = DataDirectory(YonaProperties(dataDir = dataDir.path)).let { RepositoryService(GitRepositories(it), dev.yona.repository.svn.SvnRepositories(it), WikiRepositories(it), dev.yona.domain.lfs.LfsStorage(it)) }
        online = OnlineCommit(repositories)
        repositories.createRepository(project)
    }

    private fun files(ref: String = Constants.HEAD): Map<String, String> = repositories.openGitRepository(project).use { repository ->
        val id = repository.resolve("$ref^{commit}") ?: return emptyMap()
        RevWalk(repository).use { walk ->
            TreeWalk(repository).use { tree ->
                tree.addTree(walk.parseCommit(id).tree); tree.isRecursive = true
                val result = linkedMapOf<String, String>()
                while (tree.next()) result[tree.pathString] = String(repository.open(tree.getObjectId(0)).bytes)
                result
            }
        }
    }

    private fun head() = repositories.openGitRepository(project).use { it.resolve(Constants.HEAD) }

    // --- 최상위 파일 한 개를 HEAD에 커밋 (BareCommit.commitTextFile 3인자) ---

    @Test
    fun `빈 저장소에 첫 커밋을 만든다`() {
        val id = online.commitRootFile(project, author, "README.md", "# 안녕", "Update README.md")
        assertNotNull(id); assertEquals(id, head())
        assertEquals(mapOf("README.md" to "# 안녕\n"), files())
        repositories.openGitRepository(project).use { repository ->
            val commit = RevWalk(repository).use { it.parseCommit(id) }
            assertEquals("Update README.md", commit.fullMessage)
            assertEquals("Bob", commit.authorIdent.name); assertEquals("bob@example.com", commit.committerIdent.emailAddress)
            assertEquals(0, commit.parentCount)
        }
    }

    @Test
    fun `기존 파일을 대체하고 다른 파일은 유지하며 이전 커밋을 부모로 한다`() {
        GitTestSupport.commitFiles(repositories, project, mapOf("README.md" to "old".toByteArray(), "a.txt" to "a".toByteArray(), "z.txt" to "z".toByteArray()))
        val before = head()
        val id = online.commitRootFile(project, author, "README.md", "new", "msg")
        assertEquals(mapOf("README.md" to "new\n", "a.txt" to "a", "z.txt" to "z"), files())
        repositories.openGitRepository(project).use { repository ->
            val commit = RevWalk(repository).use { it.parseCommit(id) }
            assertEquals(before, commit.getParent(0))
        }
    }

    @Test
    fun `새 파일은 이름 순서에 맞게 끼워 넣는다`() {
        GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "a".toByteArray(), "z.txt" to "z".toByteArray()))
        online.commitRootFile(project, author, "m.md", "m", "add")
        assertEquals(listOf("a.txt", "m.md", "z.txt"), files().keys.toList())
        online.commitRootFile(project, author, "zz.md", "zz", "add")
        assertEquals(listOf("a.txt", "m.md", "z.txt", "zz.md"), files().keys.toList())
    }

    @Test
    fun `내용 끝에 줄바꿈을 붙이고 CRLF 파일이면 CRLF로 쓴다 (R-27, v1_6은 LF로 썼다)`() {
        GitTestSupport.commitFiles(repositories, project, mapOf("README.md" to "a\r\nb\r\n".toByteArray()))
        online.commitRootFile(project, author, "README.md", "x\ny", "msg")
        assertEquals("x\r\ny\r\n", files()["README.md"])
    }

    @Test
    fun `줄바꿈은 요청한 파일의 기존 내용으로 판정한다 (R-91, v1_6은 최상위 트리의 첫 엔트리로 판정했다)`() {
        GitTestSupport.commitFiles(repositories, project, mapOf("ISSUE_TEMPLATE.md" to "a\r\nb\r\n".toByteArray(), "README.md" to "a\nb\n".toByteArray()))
        online.commitRootFile(project, author, "README.md", "x\r\ny", "msg")
        // README.md가 LF라 UNIX로 판정한다. 첫 엔트리 ISSUE_TEMPLATE.md가 CRLF여도 따르지 않는다.
        assertEquals("x\ny\n", files()["README.md"])
        online.commitRootFile(project, author, "ISSUE_TEMPLATE.md", "p\nq", "msg")
        assertEquals("p\r\nq\r\n", files()["ISSUE_TEMPLATE.md"])
    }

    @Test
    fun `없는 파일을 새로 만들 때는 내용을 그대로 두고 끝에 줄바꿈만 붙인다 (R-91)`() {
        GitTestSupport.commitFiles(repositories, project, mapOf("README.md" to "a\nb\n".toByteArray(), "a.txt" to "x".toByteArray()))
        online.commitRootFile(project, author, "ISSUE_TEMPLATE.md", "t\r\nu", "msg")
        assertEquals("t\r\nu\r\n", files()["ISSUE_TEMPLATE.md"])
    }

    // --- 지정한 브랜치에 경로로 커밋 (BareCommit.commitTextFile 4인자, GitUtil.commitTextFile) ---

    @Test
    fun `빈 저장소의 브랜치에 중첩 경로 파일을 커밋한다`() {
        val id = online.commitTextFile(project, author, "master", "docs/guide/a.md", "내용", "Add a.md")
        assertEquals(id, repositories.openGitRepository(project).use { it.resolve("refs/heads/master") })
        assertEquals(mapOf("docs/guide/a.md" to "내용"), files("refs/heads/master"))
    }

    @Test
    fun `기존 브랜치의 다른 파일을 유지하고 경로의 파일만 바꾼다`() {
        GitTestSupport.commitFiles(repositories, project, mapOf("a.txt" to "a".toByteArray(), "b.txt" to "b".toByteArray()))
        val branch = repositories.openGitRepository(project).use { it.exactRef(Constants.HEAD).target.name.removePrefix("refs/heads/") }
        online.commitTextFile(project, author, branch, "b.txt", "B2", "edit b")
        online.commitTextFile(project, author, branch, "dir/c.txt", "c", "add c")
        assertEquals(mapOf("a.txt" to "a", "b.txt" to "B2", "dir/c.txt" to "c"), files("refs/heads/$branch"))
    }

    @Test
    fun `내용을 가공하지 않는다`() {
        online.commitTextFile(project, author, "master", "a.txt", "no newline", "m")
        assertEquals("no newline", files("refs/heads/master")["a.txt"])
    }

    // --- 읽기 (GitUtil.getReadTextFile) ---

    @Test
    fun `브랜치의 파일을 읽고 없으면 null이다`() {
        online.commitTextFile(project, author, "master", "docs/a.md", "읽기", "m")
        assertEquals("읽기", online.readTextFile(project, "master", "docs/a.md"))
        assertNull(online.readTextFile(project, "master", "none.md"))
        assertNull(online.readTextFile(project, "nobranch", "docs/a.md"))
    }

    // --- 갱신 실패와 파일 모드 ---

    @Test
    fun `브랜치를 갱신하지 못하면 최상위 파일 커밋도 오류이다`() {
        GitTestSupport.commitFiles(repositories, project, mapOf("README.md" to "old".toByteArray()))
        val before = head()
        val lock = repositories.openGitRepository(project).use { File(it.directory, it.exactRef(Constants.HEAD).target.name + ".lock") }
        lock.parentFile.mkdirs(); lock.createNewFile()
        assertFailsWith<ConcurrentEditException> { online.commitRootFile(project, author, "README.md", "new", "msg") }
        assertFailsWith<ConcurrentEditException> { online.commitTextFile(project, author, lock.name.removeSuffix(".lock"), "README.md", "new", "msg") }
        lock.delete()
        assertEquals(before, head())
    }

    @Test
    fun `실행 권한이 있는 파일을 고쳐도 실행 권한이 남는다`() {
        val branch = repositories.openGitRepository(project).use { it.exactRef(Constants.HEAD).target.name.removePrefix("refs/heads/") }
        online.commitTextFile(project, author, branch, "gradlew", "old", "m")
        repositories.openGitRepository(project).use { repository ->
            repository.newObjectInserter().use { inserter ->
                val blob = inserter.insert(Constants.OBJ_BLOB, "#!/bin/sh".toByteArray())
                val tree = inserter.insert(org.eclipse.jgit.lib.TreeFormatter().apply { append("README.md", org.eclipse.jgit.lib.FileMode.EXECUTABLE_FILE, blob); append("gradlew", org.eclipse.jgit.lib.FileMode.EXECUTABLE_FILE, blob) })
                val commit = inserter.insert(org.eclipse.jgit.lib.CommitBuilder().apply { setTreeId(tree); author = org.eclipse.jgit.lib.PersonIdent("a", "a@example.com"); committer = author; message = "x" })
                inserter.flush()
                repository.updateRef("refs/heads/$branch").apply { setNewObjectId(commit); isForceUpdate = true }.update()
            }
        }
        online.commitTextFile(project, author, branch, "gradlew", "#!/bin/bash", "m")
        online.commitTextFile(project, author, branch, "new.txt", "새 파일", "m")
        online.commitRootFile(project, author, "README.md", "x", "m")
        repositories.openGitRepository(project).use { repository ->
            val tree = RevWalk(repository).use { it.parseCommit(repository.resolve(Constants.HEAD)).tree }
            fun mode(path: String) = TreeWalk.forPath(repository, path, tree).getFileMode(0)
            assertEquals(org.eclipse.jgit.lib.FileMode.EXECUTABLE_FILE, mode("gradlew"))
            assertEquals(org.eclipse.jgit.lib.FileMode.EXECUTABLE_FILE, mode("README.md"))
            assertEquals(org.eclipse.jgit.lib.FileMode.REGULAR_FILE, mode("new.txt"))
        }
    }

    // --- 브랜치 이름 (A-709) ---

    @Test
    fun `올바르지 않은 브랜치 이름으로 보호된 브랜치나 다른 프로젝트의 저장소에 쓰지 못한다`() {
        val victim = Project(owner = "victim", name = "secret", vcs = "GIT"); repositories.createRepository(victim)
        for (p in listOf(project, victim)) GitTestSupport.commitFiles(repositories, p, mapOf("a.txt" to "a".toByteArray()))
        val branch = repositories.defaultBranch(project).removePrefix("refs/heads/")
        // 가져오거나 포크한 저장소처럼 브랜치를 packed-refs에만 둔다. 파일이 없으면 JGit이 다른 이름의 갱신을 막지 못한다
        fun state(p: Project) = repositories.openGitRepository(p).use { r -> r.exactRef("refs/heads/$branch").objectId.name to File(r.directory, "refs").walkTopDown().filter { it.isFile }.map { it.name }.toList() }
        for (p in listOf(project, victim)) repositories.openGitRepository(p).use { org.eclipse.jgit.api.Git(it).packRefs().setAll(true).call() }
        val before = state(project); val victimBefore = state(victim)
        for (bad in listOf("./$branch", "/$branch", "../heads/$branch", "x/../$branch", "../../../../victim/secret.git/refs/heads/$branch", "../../../../victim/secret.git/refs/heads/new", "", "a.lock")) {
            assertFailsWith<IllegalArgumentException>(bad) { online.commitTextFile(project, author, bad, "evil.txt", "evil", "m") }
            assertFailsWith<IllegalArgumentException>(bad) { online.branchExists(project, "refs/heads/$bad") }
        }
        assertFailsWith<IllegalStateException> { online.commitTextFile(project, author, "nobranch", "evil.txt", "evil", "m") }
        assertEquals(before, state(project)); assertEquals(victimBefore, state(victim))
        online.commitTextFile(project, author, branch, "b.txt", "b", "m")
        assertEquals(setOf("a.txt", "b.txt"), files("refs/heads/$branch").keys)
    }

    // --- 편집하는 동안 들어온 변경 ---

    @Test
    fun `편집을 시작한 뒤 같은 파일이 바뀌었으면 거절하고 다른 파일만 바뀌었으면 받는다`() {
        GitTestSupport.commitFiles(repositories, project, mapOf("README.md" to "처음\n".toByteArray(), "a.txt" to "a".toByteArray()))
        val branch = repositories.defaultBranch(project).removePrefix("refs/heads/")
        val base = online.baseOf(project, branch); val rootBase = online.baseOf(project)
        assertEquals(head()!!.name, base); assertEquals(base, rootBase)
        // 다른 사람이 README.md를 고친다
        online.commitTextFile(project, author, branch, "README.md", "을의 변경\n", "을")
        val before = head()
        assertFailsWith<ConcurrentEditException> { online.commitTextFile(project, author, branch, "README.md", "갑의 옛 본문", "갑", base) }
        assertFailsWith<ConcurrentEditException> { online.commitRootFile(project, author, "README.md", "갑의 옛 본문", "갑", rootBase) }
        assertFailsWith<ConcurrentEditException> { online.commitTextFile(project, author, branch, "README.md", "x", "갑", "1".repeat(40)) }
        assertEquals(before, head())
        online.commitTextFile(project, author, branch, "a.txt", "A", "갑", base)
        assertEquals(mapOf("README.md" to "을의 변경\n", "a.txt" to "A"), files())
        // 지금 내용을 보고 고친 것은 받고, 기준을 보내지 않는 요청은 전과 같이 받는다
        online.commitRootFile(project, author, "README.md", "갑", "갑", online.baseOf(project))
        online.commitRootFile(project, author, "README.md", "기준 없음", "갑")
        assertEquals("기준 없음\n", files()["README.md"])
    }

    @Test
    fun `없던 파일을 만드는 동안 같은 파일이 생기거나 고치던 파일이 지워졌으면 거절한다`() {
        val empty = online.baseOf(project)
        online.commitRootFile(project, author, "README.md", "먼저", "을")
        assertFailsWith<ConcurrentEditException> { online.commitRootFile(project, author, "README.md", "나중", "갑", empty) }
        val base = online.baseOf(project)
        GitTestSupport.commitFiles(repositories, project, mapOf("other.txt" to "o".toByteArray()))
        assertFailsWith<ConcurrentEditException> { online.commitRootFile(project, author, "README.md", "나중", "갑", base) }
        assertEquals(mapOf("other.txt" to "o"), files())
    }

    @Test
    fun `파일의 하위 경로나 폴더와 같은 이름에는 커밋하지 않는다`() {
        val branch = "main"
        online.commitTextFile(project, author, branch, "a", "파일", "init")
        online.commitTextFile(project, author, branch, "dir/b.txt", "파일", "init")
        val before = head()
        for (path in listOf("a/b", "a/b/c", "dir")) assertFailsWith<IllegalStateException>(path) { online.commitTextFile(project, author, branch, path, "새 파일", "conflict") }
        // 이름의 앞부분만 같은 것은 겹치지 않는다
        assertEquals(before, head())
        online.commitTextFile(project, author, branch, "a.txt", "새 파일", "ok"); online.commitTextFile(project, author, branch, "dir.txt", "새 파일", "ok")
        assertEquals(setOf("a", "a.txt", "dir.txt", "dir/b.txt"), files().keys)
    }

    @Test
    fun `최상위 파일과 같은 이름의 폴더가 있으면 커밋하지 않는다`() {
        online.commitTextFile(project, author, "main", "README.md/inner.txt", "파일", "init")
        val before = head()
        assertFailsWith<IllegalStateException> { online.commitRootFile(project, author, "README.md", "# 안녕", "conflict") }
        assertEquals(before, head())
    }
}
