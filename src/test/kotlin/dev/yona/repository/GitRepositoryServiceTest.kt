package dev.yona.repository

import dev.yona.config.YonaProperties
import dev.yona.domain.project.Project
import org.eclipse.jgit.lib.RepositoryBuilder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Git 저장소의 위치와 생성, 삭제를 검증한다.
 *
 * 원본: `app/playRepository/GitRepository.java:92-96, 186-189, 647-653, 959-965`,
 * `app/playRepository/RepositoryService.java:62-74`.
 */
class GitRepositoryServiceTest {

    @TempDir
    lateinit var dataDir: File

    /** 단언이 실패해도 트랜잭션 동기화가 시험 스레드에 남아 다음 시험을 막지 않게 한다. */
    @AfterEach
    fun clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization()
    }

    private fun wikis() = WikiRepositories(DataDirectory(YonaProperties(dataDir = dataDir.path)))
    private fun service() = DataDirectory(YonaProperties(dataDir = dataDir.path)).let { RepositoryService(GitRepositories(it), dev.yona.repository.svn.SvnRepositories(it), WikiRepositories(it), dev.yona.domain.lfs.LfsStorage(it)) }

    private fun project(owner: String = "alice", name: String = "demo", vcs: String = "GIT") =
        Project(owner = owner, name = name, vcs = vcs)

    @Test
    fun `저장소 위치는 repo git 소유자 이름 git 이다`() {
        val git = GitRepositories(DataDirectory(YonaProperties(dataDir = dataDir.path)))
        assertEquals(File(dataDir, "repo/git/alice/demo.git"), git.directoryOf("alice", "demo"))
    }

    @Test
    fun `저장소를 만들면 bare 저장소가 생긴다`() {
        service().createRepository(project())
        val directory = File(dataDir, "repo/git/alice/demo.git")
        assertTrue(directory.isDirectory)
        RepositoryBuilder().setGitDir(directory).setMustExist(true).build().use {
            assertTrue(it.isBare, "작업 트리가 없는 bare 저장소여야 한다")
            assertTrue(File(directory, "HEAD").isFile)
        }
    }

    @Test
    fun `새 저장소의 기본 브랜치는 main이다 (X-22)`() {
        service().createRepository(project())
        RepositoryBuilder().setGitDir(File(dataDir, "repo/git/alice/demo.git")).setMustExist(true).build().use {
            assertEquals("refs/heads/main", it.exactRef("HEAD").target.name)
        }
    }

    @Test
    fun `설정한 이름이 새 저장소의 기본 브랜치가 된다 (X-22)`() {
        val properties = YonaProperties(dataDir = dataDir.path, gitDefaultBranch = "trunk")
        val directory = DataDirectory(properties)
        RepositoryService(GitRepositories(directory, properties), dev.yona.repository.svn.SvnRepositories(directory), WikiRepositories(directory), dev.yona.domain.lfs.LfsStorage(directory)).createRepository(project())
        RepositoryBuilder().setGitDir(File(dataDir, "repo/git/alice/demo.git")).setMustExist(true).build().use {
            assertEquals("refs/heads/trunk", it.exactRef("HEAD").target.name)
        }
    }

    @Test
    fun `이미 있는 저장소를 다시 만들면 지우고 새로 만든다`() {
        val service = service()
        service.createRepository(project())
        val marker = File(dataDir, "repo/git/alice/demo.git/marker.txt").apply { writeText("old") }
        service.createRepository(project())
        assertFalse(marker.exists(), "이전 내용이 남아 있으면 안 된다")
        assertTrue(File(dataDir, "repo/git/alice/demo.git/HEAD").isFile)
    }

    @Test
    fun `저장소를 지우면 디렉터리 전체가 사라진다`() {
        val service = service()
        service.createRepository(project())
        service.deleteRepository(project())
        assertFalse(File(dataDir, "repo/git/alice/demo.git").exists())
    }

    @Test
    fun `없는 저장소를 지워도 오류가 아니다`() {
        service().deleteRepository(project("nobody", "nothing"))
    }

    @Test
    fun `저장소를 연 상태에서도 지울 수 있다`() {
        val service = service()
        service.createRepository(project())
        service.openGitRepository(project()).use { opened ->
            assertTrue(opened.directory.isDirectory)
            service.deleteRepository(project())
            assertFalse(File(dataDir, "repo/git/alice/demo.git").exists())
        }
    }

    @Test
    fun `한글 이름도 저장소를 만든다`() {
        service().createRepository(project("앨리스", "프로젝트"))
        assertTrue(File(dataDir, "repo/git/앨리스/프로젝트.git/HEAD").isFile)
    }

    @Test
    fun `알 수 없는 VCS는 지원하지 않는다`() {
        assertFailsWith<UnsupportedOperationException> { service().createRepository(project(vcs = "Mercurial")) }
    }

    @Test
    fun `Subversion 저장소는 repo svn 아래에 만든다`() {
        service().createRepository(project(vcs = "Subversion"))
        assertTrue(File(dataDir, "repo/svn/alice/demo/format").isFile)
    }

    // --- 옮기기 (A-698) ---

    @Test
    fun `위키나 LFS를 옮기지 못하면 먼저 옮긴 코드 저장소를 되돌린다`() {
        val service = service(); val project = project()
        service.createRepository(project); wikis().create("alice", "demo")
        val lfs = dev.yona.domain.lfs.LfsStorage(DataDirectory(YonaProperties(dataDir = dataDir.path)))
        lfs.directoryOf("alice", "demo").mkdirs(); lfs.directoryOf("alice", "renamed").mkdirs()
        assertEquals(false, service.renameRepository(project, "renamed"))
        assertTrue(File(dataDir, "repo/git/alice/demo.git/HEAD").isFile); assertEquals(false, File(dataDir, "repo/git/alice/renamed.git").exists())
        assertTrue(lfs.directoryOf("alice", "demo").isDirectory)
        service.openWikiHead(project)
    }

    private fun RepositoryService.openWikiHead(project: Project) =
        WikiRepositories(DataDirectory(YonaProperties(dataDir = dataDir.path))).open(project.owner!!, project.name!!).close()

    @Test
    fun `트랜잭션이 되돌려지면 옮긴 저장소도 되돌리고 커밋되면 그대로 둔다`() {
        val service = service(); val project = project(); service.createRepository(project)
        fun finish(status: Int) {
            val registered = TransactionSynchronizationManager.getSynchronizations()
            TransactionSynchronizationManager.clearSynchronization()
            registered.forEach { it.afterCompletion(status) }
        }
        TransactionSynchronizationManager.initSynchronization()
        assertTrue(service.moveRepository(project, "bob", "demo")); project.owner = "bob"
        finish(TransactionSynchronization.STATUS_ROLLED_BACK); project.owner = "alice"
        assertTrue(File(dataDir, "repo/git/alice/demo.git").isDirectory); assertEquals(false, File(dataDir, "repo/git/bob/demo.git").exists())
        TransactionSynchronizationManager.initSynchronization()
        assertTrue(service.moveRepository(project, "bob", "demo"))
        finish(TransactionSynchronization.STATUS_COMMITTED)
        assertTrue(File(dataDir, "repo/git/bob/demo.git").isDirectory)
    }

    @Test
    fun `되돌릴 때 옮긴 적이 없는 위키는 건드리지 않는다`() {
        val service = service(); val imported = project("tmp", "x"); val live = project("bob", "x")
        service.createRepository(imported); wikis().create("bob", "x")
        TransactionSynchronizationManager.initSynchronization()
        assertTrue(service.moveRepository(imported, "bob", "x"))
        val registered = TransactionSynchronizationManager.getSynchronizations()
        TransactionSynchronizationManager.clearSynchronization()
        registered.forEach { it.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK) }
        service.openWikiHead(live)
        assertTrue(File(dataDir, "repo/git/tmp/x.git").isDirectory)
    }
}
