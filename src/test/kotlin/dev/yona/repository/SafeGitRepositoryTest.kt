package dev.yona.repository

import dev.yona.config.YonaProperties
import dev.yona.domain.project.Project
import dev.yona.support.GitTestSupport
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 참조 이름으로 다른 저장소의 파일을 건드리지 못하는지 검증한다(A-709). JGit은 참조 이름을 검사 없이 파일 경로로 쓴다. */
class SafeGitRepositoryTest {

    @TempDir
    lateinit var dataDir: File

    private val data by lazy { DataDirectory(YonaProperties(dataDir = dataDir.path)) }
    private val git by lazy { GitRepositories(data) }
    private val service by lazy { RepositoryService(git, dev.yona.repository.svn.SvnRepositories(data), WikiRepositories(data), dev.yona.domain.lfs.LfsStorage(data)) }
    private val refs by lazy { GitRefReader(git) }
    private val mine = Project(owner = "mallory", name = "mine", vcs = "GIT")
    private val victim = Project(owner = "victim", name = "secret", vcs = "GIT")
    private val victimMain by lazy { File(git.directoryOf("victim", "secret"), "refs/heads/main") }
    private val toVictim = "../../../../victim/secret.git/refs/heads/main"

    private fun setUp() {
        for (p in listOf(mine, victim)) { service.createRepository(p); GitTestSupport.commitFiles(service, p, mapOf("a.txt" to p.name!!.toByteArray())) }
        assertTrue(victimMain.isFile)
    }

    @Test
    fun `태그와 브랜치를 지우는 요청으로 다른 프로젝트의 브랜치를 지우지 못한다`() {
        setUp(); val before = victimMain.readText()
        assertFalse(refs.deleteTag(mine, toVictim, null)); assertNull(refs.findTag(mine, toVictim))
        for (bad in listOf("refs/heads/$toVictim", "refs/heads/./main", "heads/main", "main", "HEAD")) assertFailsWith<IllegalArgumentException>(bad) { refs.deleteBranch(mine, bad) }
        assertEquals(before, victimMain.readText()); assertEquals(listOf("refs/heads/main"), refs.branches(mine).map { it.name })
    }

    @Test
    fun `참조를 쓰는 모든 길이 이름을 검사한다`() {
        setUp()
        git.open("mallory", "mine").use { repository ->
            for (bad in listOf("refs/heads/$toVictim", "refs/tags/$toVictim", "refs/heads/./main", "refs/heads//main", "main", "../config", "refs/heads/a.lock", "")) {
                assertFailsWith<IllegalArgumentException>(bad) { repository.updateRef(bad) }
            }
            assertFailsWith<IllegalArgumentException> { repository.renameRef("refs/heads/main", "refs/heads/$toVictim") }
            repository.updateRef("HEAD"); repository.updateRef("refs/heads/main"); repository.updateRef("refs/yona/pull/1/head")
        }
        assertFailsWith<IllegalArgumentException> { service.setDefaultBranch(mine, "refs/heads/$toVictim") }
    }

    @Test
    fun `가져올 저장소가 알린 이름으로 이 서버의 다른 저장소를 고치지 못한다`() {
        setUp(); val before = victimMain.readText()
        // 악의적인 서버 대신, 잘못된 이름의 참조와 `HEAD`를 가진 저장소를 가져온다
        val evil = File(dataDir, "evil.git")
        org.eclipse.jgit.api.Git.init().setBare(true).setDirectory(evil).call().close()
        val id = org.eclipse.jgit.internal.storage.file.FileRepository(evil).use { r ->
            r.newObjectInserter().use { inserter ->
                val tree = inserter.insert(org.eclipse.jgit.lib.TreeFormatter())
                inserter.insert(org.eclipse.jgit.lib.CommitBuilder().apply { setTreeId(tree); author = org.eclipse.jgit.lib.PersonIdent("m", "m@example.com"); committer = author; message = "evil" }).also { inserter.flush() }
            }
        }
        File(evil, "packed-refs").writeText("# pack-refs with: peeled fully-peeled sorted \n${id.name} refs/heads/$toVictim\n${id.name} refs/heads/good\n${id.name} refs/tags/$toVictim\n")
        File(evil, "HEAD").writeText("ref: refs/heads/$toVictim\n")
        git.cloneRemote("mallory", "imported", evil.toURI().toString(), null, null)
        assertEquals(before, victimMain.readText())
        assertEquals(listOf("refs/heads/good"), refs.branches(Project(owner = "mallory", name = "imported", vcs = "GIT")).map { it.name })
        git.open("mallory", "imported").use { r ->
            assertEquals("refs/heads/good", r.exactRef("HEAD").target.name)
            assertEquals("origin", r.config.getString("branch", "good", "remote")); assertEquals(evil.toURI().toString(), r.config.getString("remote", "origin", "url"))
        }
    }
}
