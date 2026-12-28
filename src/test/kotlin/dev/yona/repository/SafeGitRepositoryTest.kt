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

    @Test
    fun `가져올 때 내부 주소로는 연결하지 않고 Java가 스스로 넘겨받은 주소를 따라가지 않는다 (A-716)`() {
        for (url in listOf("http://127.0.0.1/x", "http://169.254.169.254/latest", "http://10.0.0.1/", "http://[::1]/")) {
            assertFailsWith<java.io.IOException>(url) { GuardedHttpConnections().create(java.net.URI(url).toURL()) }
        }
        GuardedHttpConnections().create(java.net.URI("http://8.8.8.8/").toURL()) // 만들기만 하고 연결하지 않는다
        // 실제 복제 명령에 걸려 있는지는 이 서버의 주소로 확인한다. 연결을 한 번도 받지 않아야 한다
        var requests = 0
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { requests++; it.sendResponseHeaders(404, -1); it.close() }; server.start()
        try { assertFailsWith<Exception> { git.cloneRemote("mallory", "ssrf", "http://127.0.0.1:${server.address.port}/x.git", null, null) } } finally { server.stop(0) }
        assertEquals(0, requests)
    }

    @Test
    fun `주소에 적은 비밀번호는 저장소 설정에 남기지 않는다 (A-716)`() {
        val clean = GitRepositories::class.java.getDeclaredMethod("withoutCredentials", String::class.java).apply { isAccessible = true }
        fun of(url: String) = clean.invoke(git, url)
        assertEquals("https://host.example/a/b.git", of("https://user:s3cret@host.example/a/b.git")); assertEquals("https://host.example/a.git", of("https://token@host.example/a.git"))
        assertEquals("https://host.example/a.git", of("https://host.example/a.git")); assertEquals("git@host.example:a/b.git", of("git@host.example:a/b.git"))
        setUp(); git.cloneRemote("mallory", "copy", git.directoryOf("victim", "secret").toURI().toString(), null, null)
        assertFalse(File(git.directoryOf("mallory", "copy"), "FETCH_HEAD").exists())
    }

    @Test
    fun `이 서버가 풀지 못하는 이름은 프록시가 내부 주소로 풀 수 있으므로 가져오지 않는다 (A-716)`() {
        val proxy = java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress.createUnresolved("proxy.invalid", 3128))
        assertFailsWith<java.io.IOException> { GuardedHttpConnections().create(java.net.URI("http://git.corp.invalid/a.git").toURL(), proxy) }
        // 프록시로만 나가는 망은 설정으로 허용한다. 풀 수 있는 내부 주소는 그래도 막는다
        val trusting = GuardedHttpConnections(trustProxyDns = true)
        trusting.create(java.net.URI("http://unknown-host.invalid/a.git").toURL(), proxy) // 만들기만 하고 연결하지 않는다
        assertFailsWith<java.io.IOException> { trusting.create(java.net.URI("http://169.254.169.254/").toURL(), proxy) }
        assertFailsWith<java.io.IOException> { trusting.create(java.net.URI("http://unknown-host.invalid/a.git").toURL(), java.net.Proxy.NO_PROXY) }
    }

    @Test
    fun `예전에 가져온 저장소에 남은 비밀번호를 지운다 (A-716)`() {
        setUp()
        val directory = git.directoryOf("victim", "secret"); val config = File(directory, "config"); val fetchHead = File(directory, "FETCH_HEAD")
        git.open("victim", "secret").use { it.config.setString("remote", "origin", "url", "https://user:s3cret@host.example/a.git"); it.config.setString("remote", "origin", "fetch", "+refs/heads/*:refs/heads/*"); it.config.save() }
        fetchHead.writeText("0000 branch 'master' of https://user:s3cret@host.example/a\n")
        assertEquals(1, git.removeStoredCredentials())
        assertFalse("s3cret" in config.readText()); assertTrue("https://host.example/a.git" in config.readText()); assertTrue("refs/heads/*" in config.readText()); assertFalse(fetchHead.exists())
        assertEquals(0, git.removeStoredCredentials())
    }

    @Test
    fun `FETCH_HEAD를 읽거나 지우지 못해도 설정의 비밀번호는 지운다 (A-716)`() {
        setUp(); val directory = git.directoryOf("victim", "secret")
        git.open("victim", "secret").use { it.config.setString("remote", "origin", "url", "https://user:s3cret@host.example/a.git"); it.config.save() }
        val fetchHead = File(directory, "FETCH_HEAD").also { it.writeText("https://user:s3cret@host.example/a"); it.setReadable(false) }
        org.junit.jupiter.api.Assumptions.assumeFalse(fetchHead.canRead(), "root로 돌면 읽기 금지가 듣지 않는다")
        git.removeStoredCredentials(); assertFalse("s3cret" in File(directory, "config").readText())
    }
}
