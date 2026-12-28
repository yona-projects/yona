package dev.yona.repository.svn

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.CodeBrowserService
import dev.yona.repository.RepositoryService
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.annotation.Transactional
import java.io.ByteArrayOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Subversion 프로젝트의 코드 브라우저 데이터(폴더와 파일 메타데이터, 원본 파일, 내려받기)를 검증한다.
 * 원본: `SVNRepository.getMetaDataFromPath`, `fileAsJson`, `getRawFile`, `getArchive`, `RepositoryService.getMetaDataFromAncestorDirectories`.
 */
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-svn-code-browser", "yona.code-browser-max-file-size=100"])
class SvnCodeBrowserTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: CodeBrowserService
    @Autowired private lateinit var repositories: RepositoryService
    @Autowired private lateinit var svn: SvnRepositories
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var users: UserRepository

    private var sequence = 0

    private fun project(): Project {
        val p = projects.save(Project(owner = "svo${++sequence}", name = "svp$sequence", vcs = "Subversion", projectScope = ProjectScope.PUBLIC))
        repositories.createRepository(p)
        return p
    }

    private fun user(loginId: String): User {
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = loginId, name = "이름$loginId", email = "$loginId@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun commit(p: Project, author: String, message: String, files: Map<String, String> = emptyMap(), deletes: List<String> = emptyList()) =
        SvnFixtures.commit(svn.directoryOf(p.owner!!, p.name!!), author, message, files.mapValues { it.value.toByteArray() }, deletes)

    @Suppress("UNCHECKED_CAST")
    private fun entries(info: Map<String, Any?>) = info["data"] as Map<String, Map<String, Any?>>

    @Test
    fun `비어 있는 저장소는 비었다고 알린다`() {
        val p = project()
        assertTrue(service.isEmpty(p))
        commit(p, "dev", "처음", mapOf("a.txt" to "1"))
        assertFalse(service.isEmpty(p))
    }

    @Test
    fun `리비전을 알려 주면 그 시점의 폴더 목록과 파일 내용을 보인다 (R-62-2, v1_6은 항상 최신이었다)`() {
        val p = project()
        user("svrev")
        commit(p, "svrev", "처음", mapOf("a.txt" to "old", "keep.txt" to "k"))
        commit(p, "svrev", "둘째", mapOf("a.txt" to "newer", "added.txt" to "x"))
        val past = assertNotNull(service.metaData(p, "1", ""))
        assertEquals(setOf("a.txt", "keep.txt"), entries(past).keys, "리비전 1에는 added.txt가 없다")
        assertEquals(1L, entries(past).getValue("a.txt")["commitId"])
        val latest = assertNotNull(service.metaData(p, null, ""))
        assertEquals(setOf("a.txt", "keep.txt", "added.txt"), entries(latest).keys)
        assertEquals("old", assertNotNull(service.metaData(p, "1", "a.txt"))["data"])
        assertEquals("newer", assertNotNull(service.metaData(p, null, "a.txt"))["data"])
        assertNull(service.metaData(p, "1", "added.txt"), "리비전 1에는 없는 파일이다")
    }

    @Test
    fun `폴더는 항목마다 마지막 커밋 정보를 담는다`() {
        val p = project()
        val dev = user("svdev")
        commit(p, "svdev", "처음\n둘째 줄", mapOf("a.txt" to "hello", "dir/b.txt" to "x"))
        val root = assertNotNull(service.metaData(p, null, ""))
        assertEquals("folder", root["type"])
        val data = entries(root)
        assertEquals(setOf("a.txt", "dir"), data.keys)
        val a = data.getValue("a.txt")
        assertEquals("file", a["type"]); assertEquals("folder", data.getValue("dir")["type"])
        assertEquals("svdev", a["author"]); assertEquals("svdev", a["commiter"])
        assertEquals("이름svdev", a["userName"]); assertEquals("svdev", a["userLoginId"])
        assertEquals(1L, a["commitId"])
        assertEquals("/${p.owner}/${p.name}/commit/1", a["commitUrl"])
        assertEquals(5L, a["size"])
        assertEquals("처음\n둘째 줄", a["commitMessage"]); assertEquals("처음\n둘째 줄", a["msg"])
        assertEquals(a["createdDate"], a["commitDate"])
        assertTrue((a["createdDate"] as Long) > 0)
        assertNotNull(dev.id)
    }

    @Test
    fun `사용자가 아닌 작성자는 이름 없는 사용자로 보인다`() {
        val p = project()
        commit(p, "stranger", "msg", mapOf("a.txt" to "1"))
        val a = entries(service.metaData(p, null, "")!!).getValue("a.txt")
        assertEquals("", a["userLoginId"])
        assertEquals("stranger", a["author"])
        assertTrue((a["userName"] as String).isNotEmpty())
    }

    @Test
    fun `하위 폴더 목록과 빈 폴더를 읽는다`() {
        val p = project()
        commit(p, "dev", "처음", mapOf("dir/sub/c.txt" to "c", "dir/d.txt" to "d"))
        assertEquals(setOf("sub", "d.txt"), entries(service.metaData(p, null, "dir")!!).keys)
        assertEquals(setOf("c.txt"), entries(service.metaData(p, "HEAD", "dir/sub")!!).keys)
        assertNull(service.metaData(p, null, "dir/none"))
    }

    @Test
    fun `파일은 내용과 판정을 담는다`() {
        val p = project()
        commit(p, "dev", "처음", mapOf("a.txt" to "안녕\n", "b.bin" to String(ByteArray(10) { 0 })))
        val text = assertNotNull(service.metaData(p, null, "a.txt"))
        assertEquals("file", text["type"])
        assertEquals("1", text["revisionNo"])
        // v1.6의 파일 정보에는 `commitId`가 없어 파일 보기의 코멘트 수가 항상 0이었다(R-62-7). 폴더 항목처럼 커밋 번호를 담는다
        assertEquals(text["revisionNo"], text["commitId"])
        assertEquals("안녕\n", text["data"])
        assertEquals(false, text["isBinary"])
        assertEquals(7L, text["size"])
        assertEquals("dev", text["author"])
        assertTrue((text["mimeType"] as String).startsWith("text/"))
        val binary = service.metaData(p, null, "b.bin")!!
        assertEquals(true, binary["isBinary"])
        assertNull(binary["data"])
    }

    @Test
    fun `보여 줄 수 있는 크기를 넘는 텍스트 파일은 바이너리가 아니라 내용 없이 너무 크다고 안내한다 (R-62-8)`() {
        val p = project()
        commit(p, "dev", "처음", mapOf("big.txt" to "x".repeat(200)))
        val big = service.metaData(p, null, "big.txt")!!
        // v1.6은 크기 초과를 바이너리로 표시했다. Git처럼 내용만 비우고 텍스트로 둔다
        assertEquals(false, big["isBinary"])
        assertTrue((big["mimeType"] as String).startsWith("text/"), big["mimeType"].toString())
        assertNull(big["data"])
        assertEquals(200L, big["size"])
    }

    @Test
    fun `폴더 정보는 알려 준 리비전에서 읽는다 (R-62-2, v1_6은 항상 최신에서 읽었다)`() {
        val p = project()
        commit(p, "dev", "하나", mapOf("a.txt" to "1"))
        commit(p, "dev", "둘", mapOf("b.txt" to "2"))
        assertEquals(setOf("a.txt"), entries(service.metaData(p, "1", "")!!).keys)
        assertEquals(setOf("a.txt", "b.txt"), entries(service.metaData(p, "HEAD", "")!!).keys)
    }

    @Test
    fun `상위 폴더를 차례로 모으되 중간 폴더를 건너뛰지 않는다`() {
        val p = project()
        commit(p, "dev", "처음", mapOf("one/two/c.txt" to "c"))
        val chain = assertNotNull(service.ancestors(p, "HEAD", "one/two"))
        assertEquals(listOf("", "one", "one/two"), chain.map { it["path"] })
        assertNull(service.ancestors(p, "HEAD", "one/nope"))
    }

    @Test
    fun `지난 리비전에만 있는 파일은 그 리비전에서는 읽히고 최신에서는 오류 없이 없다고 답한다 (v1_6은 500, R-62-2)`() {
        val p = project()
        commit(p, "dev", "하나", mapOf("old.txt" to "v1"))
        commit(p, "dev", "둘", mapOf("new.txt" to "v2"), deletes = listOf("old.txt"))
        assertEquals("v1", assertNotNull(service.metaData(p, "1", "old.txt"))["data"])
        assertNull(service.metaData(p, null, "old.txt"))
    }

    @Test
    fun `원본 파일을 리비전으로 읽는다`() {
        val p = project()
        commit(p, "dev", "하나", mapOf("a.txt" to "v1"))
        commit(p, "dev", "둘", mapOf("a.txt" to "v2"))
        assertEquals("v2", String(service.rawFile(p, "HEAD", "a.txt")!!))
        assertEquals("v1", String(service.rawFile(p, "1", "a.txt")!!))
        assertNull(service.rawFile(p, "HEAD", "none.txt"))
        assertNull(service.rawFile(p, "abc", "a.txt"))
    }

    @Test
    fun `내려받기는 최신 리비전의 폴더와 파일을 zip으로 쓴다 (R-62-3, v1_6은 아무것도 쓰지 않았다)`() {
        val p = project()
        commit(p, "dev", "처음", mapOf("a.txt" to "1", "dir/b.txt" to "2"))
        val out = ByteArrayOutputStream()
        service.archive(p, "HEAD", out)
        val entries = linkedMapOf<String, String>()
        java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(out.toByteArray())).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entries[it.name] = if (it.isDirectory) "" else String(zip.readBytes()) }
        }
        assertEquals(mapOf("a.txt" to "1", "dir/" to "", "dir/b.txt" to "2"), entries.toMap())
    }

    @Autowired private lateinit var history: dev.yona.repository.CommitHistoryService
    @Autowired private lateinit var emf: jakarta.persistence.EntityManagerFactory

    @Test
    fun `없는 리비전의 파일과 폴더는 null이고 1보다 작은 리비전은 커밋이 아니다`() {
        val p = project(); commit(p, "dev", "처음", mapOf("trunk/a.txt" to "1"))
        assertNull(service.rawFile(p, "999", "trunk/a.txt")); assertNull(service.largeRawFile(p, "999", "trunk/a.txt")); assertNull(service.metaData(p, "999", "trunk/a.txt")); assertNull(service.metaData(p, "999", ""))
        val owner = p.owner!!; val name = p.name!!
        assertNull(svn.rawFile(owner, name, "999", "trunk/a.txt")); assertNull(svn.file(owner, name, "trunk/a.txt", 999)); assertNull(svn.entries(owner, name, "", 999)); assertFalse(svn.isFile(owner, name, "trunk/a.txt", "999"))
        for (revision in listOf("0", "-1", "999")) assertNull(history.commit(p, revision), revision)
        assertNotNull(history.commit(p, "1"))
    }

    @Test
    fun `커밋 날짜가 없는 리비전의 파일도 열린다`() {
        val p = project(); commit(p, "dev", "처음", mapOf("a.txt" to "1"))
        val directory = svn.directoryOf(p.owner!!, p.name!!)
        java.io.File(directory, "hooks/pre-revprop-change").also { it.writeText("#!/bin/sh\nexit 0\n") }.setExecutable(true)
        val repository = org.tmatesoft.svn.core.io.SVNRepositoryFactory.create(org.tmatesoft.svn.core.SVNURL.fromFile(directory))
        try { repository.setRevisionPropertyValue(1, "svn:date", null) } finally { repository.closeSession() }
        val file = assertNotNull(service.metaData(p, null, "a.txt"))
        assertEquals("1", file["data"]); assertNull(file["createdDate"])
        assertNull(entries(assertNotNull(service.metaData(p, null, ""))).getValue("a.txt")["createdDate"])
    }

    @Test
    fun `내려받는 동안 저장소가 바뀌어도 시작할 때의 리비전만 담는다`() {
        val p = project(); commit(p, "dev", "처음", mapOf("a.txt" to "a", "d/b.txt" to "b", "z.txt" to "z"))
        var changed = false
        val out = object : java.io.ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                super.write(bytes, offset, length)
                if (!changed) { changed = true; commit(p, "dev", "그사이", mapOf("a.txt" to "바뀜", "z.txt" to "바뀜", "new.txt" to "n"), listOf("d/b.txt")) }
            }
        }
        service.archive(p, "HEAD", out)
        val content = java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { zip -> generateSequence { zip.nextEntry }.associate { it.name to String(zip.readBytes()) } }
        assertTrue(changed); assertEquals(mapOf("a.txt" to "a", "d/" to "", "d/b.txt" to "b", "z.txt" to "z"), content)
    }

    @Test
    fun `아주 큰 파일은 메모리에 올리지 않고 흘려보낸다`() {
        val p = project(); val size = 50 * 1024 * 1024 + 1
        SvnFixtures.commit(svn.directoryOf(p.owner!!, p.name!!), "dev", "큰 파일", mapOf("huge.bin" to ByteArray(size), "small.txt" to "s".toByteArray()))
        assertNull(service.largeRawFile(p, "HEAD", "small.txt")); assertNull(service.largeRawFile(p, "HEAD", "none")); assertNull(service.largeRawFile(p, "HEAD", ""))
        service.largeRawFile(p, "HEAD", "huge.bin")!!.use { large ->
            assertEquals(size.toLong(), large.size); assertEquals(65536, large.prefix.size)
            assertEquals(size.toLong(), large.open().use { it.transferTo(java.io.OutputStream.nullOutputStream()) })
        }
        val view = assertNotNull(service.metaData(p, null, "huge.bin"))
        assertEquals(size.toLong(), view["size"]); assertEquals(true, view["isBinary"]); assertNull(view["data"])
    }

    @Test
    fun `폴더 목록과 상위 폴더 목록은 같은 작성자를 한 번만 찾는다`() {
        val p = project(); user("svonce")
        commit(p, "svonce", "처음", mapOf("a.txt" to "1", "b.txt" to "1", "c.txt" to "1", "d/e.txt" to "1", "d/f.txt" to "1"))
        // 사용자와 업로드한 아바타를 한 번씩 찾는다
        assertEquals(2L, dev.yona.support.QueryCounter.count(emf) { assertEquals(4, entries(service.metaData(p, null, "")!!).size) })
        assertEquals(2L, dev.yona.support.QueryCounter.count(emf) { assertEquals(3, service.ancestors(p, null, "d/e.txt")!!.size) })
    }
}
