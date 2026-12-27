package dev.yona.repository

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.Repository
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** `HEAD`가 없는 브랜치를 가리킬 때 기본 브랜치를 고르는 규칙([DefaultBranchAdoption])을 검증한다(A-683). */
class DefaultBranchAdoptionTest {

    @TempDir lateinit var dir: File

    /** [branches]를 가진 저장소를 만들고 `HEAD`를 [head]로 둔다. */
    private fun repository(vararg branches: String, head: String = "main"): Repository {
        val repository = Git.init().setDirectory(dir).setInitialBranch("seed").call().repository
        val git = Git(repository)
        val commit = git.commit().setMessage("c").setAllowEmpty(true).setSign(false).setAuthor("t", "t@example.com").setCommitter("t", "t@example.com").call()
        branches.forEach { repository.updateRef(Constants.R_HEADS + it).apply { setNewObjectId(commit) }.update() }
        repository.updateRef(Constants.HEAD).link(Constants.R_HEADS + head)
        repository.updateRef(Constants.R_HEADS + "seed").apply { isForceUpdate = true }.delete()
        return repository
    }

    private fun Repository.head() = exactRef(Constants.HEAD).target.name
    private fun pushed(vararg names: String) = names.map { Constants.R_HEADS + it }

    @Test
    fun `가리키는 브랜치가 있으면 바꾸지 않는다`() = repository("main", "master").use {
        assertNull(DefaultBranchAdoption.adopt(it, pushed("master")))
        assertEquals("refs/heads/main", it.head())
    }

    @Test
    fun `브랜치가 하나이면 그 브랜치를 고른다`() = repository("cefweaver146").use {
        assertEquals("refs/heads/cefweaver146", DefaultBranchAdoption.adopt(it, pushed("cefweaver146")))
        assertEquals("refs/heads/cefweaver146", it.head())
    }

    @Test
    fun `여러 브랜치를 함께 올리면 main과 master를 먼저 고른다`() = repository("develop", "gh-pages", "master").use {
        DefaultBranchAdoption.adopt(it, pushed("develop", "gh-pages", "master"))
        assertEquals("refs/heads/master", it.head())
    }

    @Test
    fun `이미 master가 있던 저장소는 다른 브랜치를 올려도 master를 고른다`() = repository("feature", "master").use {
        DefaultBranchAdoption.adopt(it, pushed("feature"))
        assertEquals("refs/heads/master", it.head())
    }

    @Test
    fun `main도 master도 없으면 이번에 올린 첫 브랜치를 고른다`() = repository("a", "b", "c", head = "trunk").use {
        DefaultBranchAdoption.adopt(it, pushed("b", "c"))
        assertEquals("refs/heads/b", it.head())
    }

    @Test
    fun `브랜치가 없으면 바꾸지 않는다`() = repository().use {
        assertNull(DefaultBranchAdoption.adopt(it, emptyList()))
        assertEquals("refs/heads/main", it.head())
    }
}
