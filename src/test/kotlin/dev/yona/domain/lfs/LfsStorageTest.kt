package dev.yona.domain.lfs

import dev.yona.domain.project.Project
import dev.yona.repository.DataDirectory
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * LFS 객체 저장소(X-8 단계 1, `decisions.md` D-79)를 검증한다: 프로젝트별 디렉터리 `repo/lfs/<소유자>/<이름>/objects/ab/cd/<oid>`에 두고,
 * 올릴 때 SHA-256과 크기를 확인하며, 이미 있는 객체는 다시 쓰지 않고, 잘못된 값은 임시 파일을 남기지 않는다.
 */
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-lfs-storage"])
class LfsStorageTest : AbstractIntegrationTest() {

    @Autowired private lateinit var storage: LfsStorage
    @Autowired private lateinit var dataDirectory: DataDirectory

    private val project = Project(id = 1, owner = "acme", name = "assets", vcs = "GIT")

    @AfterEach
    fun clean() { File("build/tmp/it-lfs-storage").deleteRecursively() }

    private fun oidOf(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `객체는 프로젝트별 디렉터리에 해시 앞 두 자리씩 나눠 둔다`() {
        val data = "hello lfs".toByteArray(); val oid = oidOf(data)
        assertIs<LfsStorage.StoreResult.Stored>(storage.store(project, oid, ByteArrayInputStream(data), Long.MAX_VALUE))
        val expected = File(File(dataDirectory.root(), "repo/lfs"), "acme/assets/objects/${oid.substring(0, 2)}/${oid.substring(2, 4)}/$oid")
        assertTrue(expected.isFile); assertEquals(data.size.toLong(), expected.length()); assertEquals(data.size.toLong(), storage.sizeOf(project, oid))
        assertTrue(storage.exists(project, oid)); assertEquals(expected.canonicalPath, storage.objectFile(project, oid).canonicalPath)
    }

    @Test
    fun `내용의 해시가 이름과 다르면 거절하고 아무것도 남기지 않는다`() {
        val oid = oidOf("원래 내용".toByteArray())
        assertIs<LfsStorage.StoreResult.HashMismatch>(storage.store(project, oid, ByteArrayInputStream("다른 내용".toByteArray()), Long.MAX_VALUE))
        assertFalse(storage.exists(project, oid))
        assertEquals(emptyList(), File(dataDirectory.root(), "repo/lfs/acme/assets").walkTopDown().filter { it.isFile }.toList())
    }

    @Test
    fun `한도를 넘는 내용은 읽다가 멈추고 거절한다`() {
        val data = ByteArray(2048) { 7 }
        assertIs<LfsStorage.StoreResult.TooLarge>(storage.store(project, oidOf(data), ByteArrayInputStream(data), 1024))
        assertFalse(storage.exists(project, oidOf(data)))
        assertEquals(emptyList(), File(dataDirectory.root(), "repo/lfs/acme/assets").walkTopDown().filter { it.isFile }.toList())
    }

    @Test
    fun `이미 있는 객체는 다시 쓰지 않고 성공으로 본다`() {
        val data = "same".toByteArray(); val oid = oidOf(data)
        assertTrue(assertIs<LfsStorage.StoreResult.Stored>(storage.store(project, oid, ByteArrayInputStream(data), Long.MAX_VALUE)).created)
        val file = storage.objectFile(project, oid); val modified = file.lastModified().also { Thread.sleep(20) }
        assertFalse(assertIs<LfsStorage.StoreResult.Stored>(storage.store(project, oid, ByteArrayInputStream(data), Long.MAX_VALUE)).created)
        assertEquals(modified, file.lastModified())
    }

    @Test
    fun `oid는 소문자 16진수 64자여야 하고 아니면 경로를 만들지 않는다`() {
        for (bad in listOf("", "abc", "../../etc/passwd", "A".repeat(64), "g".repeat(64), "a".repeat(63), "a".repeat(65))) {
            assertFalse(LfsStorage.validOid(bad), bad)
            assertFailsWith<IllegalArgumentException> { storage.objectFile(project, bad) }
        }
        assertTrue(LfsStorage.validOid("a".repeat(64)))
    }

    @Test
    fun `없는 객체의 크기는 null이고 사용량은 객체 수와 바이트이다`() {
        assertNull(storage.sizeOf(project, "a".repeat(64))); assertEquals(LfsStorage.Usage(0, 0), storage.usage(project))
        val a = "aaa".toByteArray(); val b = "bbbbb".toByteArray()
        storage.store(project, oidOf(a), ByteArrayInputStream(a), Long.MAX_VALUE); storage.store(project, oidOf(b), ByteArrayInputStream(b), Long.MAX_VALUE)
        assertEquals(LfsStorage.Usage(2, 8), storage.usage(project))
    }

    @Test
    fun `프로젝트마다 저장 위치가 달라 서로의 객체를 보지 못한다`() {
        val data = "x".toByteArray(); val oid = oidOf(data); val other = Project(id = 2, owner = "acme", name = "other", vcs = "GIT")
        storage.store(project, oid, ByteArrayInputStream(data), Long.MAX_VALUE)
        assertTrue(storage.exists(project, oid)); assertFalse(storage.exists(other, oid))
    }

    @Test
    fun `GIT 프로젝트만 LFS를 지원한다`() {
        assertTrue(LfsSupport.supports(Project(vcs = "GIT"))); assertFalse(LfsSupport.supports(Project(vcs = "Subversion"))); assertFalse(LfsSupport.supports(Project(vcs = null)))
    }

    @Test
    fun `오래 이어지지 않은 tus 조각과 임시 파일만 지운다`() {
        val now = System.currentTimeMillis(); val old = now - java.time.Duration.ofHours(25).toMillis()
        storage.tusCreate(project, "a".repeat(64), 10); storage.tusCreate(project, "b".repeat(64), 10)
        val root = storage.directoryOf(project); val tmp = File(root, "tmp").also { it.mkdirs() }
        val stale = listOf(File(root, "tus/${"a".repeat(64)}.part"), File(root, "tus/${"a".repeat(64)}.length"), File(root, "tus/${"c".repeat(64)}.length"), File(tmp, "old"))
        File(root, "tus/${"c".repeat(64)}.length").writeText("3"); File(tmp, "old").writeText("x"); File(tmp, "new").writeText("x")
        stale.forEach { assertTrue(it.setLastModified(old), it.path) }
        // 조각을 이어 받는 동안에는 길이 파일의 시각이 오래돼도 지우지 않는다
        assertTrue(File(root, "tus/${"b".repeat(64)}.length").setLastModified(old))
        val data = "keep".toByteArray(); storage.store(project, oidOf(data), ByteArrayInputStream(data), Long.MAX_VALUE)
        storage.objectFile(project, oidOf(data)).setLastModified(old)

        assertEquals(3, storage.purgeUnfinished(now))

        assertEquals(emptyList(), stale.filter { it.exists() })
        assertNull(storage.tusState(project, "a".repeat(64))); assertEquals(LfsStorage.TusState(10, 0), storage.tusState(project, "b".repeat(64)))
        assertTrue(File(tmp, "new").exists() && storage.exists(project, oidOf(data)))
    }

    @Test
    fun `물어본 적 있는 객체마다 잠금을 쌓아 두지 않는다`() {
        repeat(300) { assertNull(storage.tusState(project, oidOf("$it".toByteArray()))) }
        val locks = LfsStorage::class.java.declaredFields.filter { it.type.simpleName == "KeyedLocks" }.map { it.isAccessible = true; it.get(storage) }
        assertTrue(locks.isNotEmpty(), "잠금을 찾지 못하면 아무것도 확인하지 못한다")
        for (lock in locks) {
            val entries = lock.javaClass.getDeclaredField("entries").also { it.isAccessible = true }.get(lock) as Map<*, *>
            assertEquals(0, entries.size, "쓰지 않는 잠금은 남지 않는다")
        }
    }

    @Autowired private lateinit var lfs: LfsService
    @Autowired private lateinit var settings: dev.yona.domain.site.SiteSettingService

    @Test
    fun `올릴 때마다 저장한 객체를 모두 훑지 않고도 한도를 지킨다`() {
        val project = Project(id = 2, owner = "acme", name = "counted", vcs = "GIT"); val quota = settings.lfsProjectQuota(); val objects = (1..5).map { ByteArray(100) { i -> (it * 31 + i).toByte() } }
        fun put(data: ByteArray) = storage.store(project, oidOf(data), ByteArrayInputStream(data), lfs.maxUploadBytes(project, oidOf(data))) { lfs.accepts(project, it) }
        settings.setLfsProjectQuota(450)
        try {
            assertIs<LfsStorage.StoreResult.Stored>(put(objects[0]))
            // 세어 둔 뒤에는 폴더를 읽지 못해도(훑지 않으므로) 사용량을 안다
            val folder = File(storage.directoryOf(project), "objects"); val hidden = File(folder.parentFile, "hidden")
            assertTrue(folder.renameTo(hidden))
            assertEquals(350, lfs.maxUploadBytes(project, oidOf(objects[1])))
            assertTrue(hidden.renameTo(folder))
            for (data in objects.subList(1, 4)) assertIs<LfsStorage.StoreResult.Stored>(put(data))
            assertIs<LfsStorage.StoreResult.TooLarge>(put(objects[4]))
            assertEquals(LfsStorage.Usage(4, 400), storage.usage(project))
            storage.delete(project)
            assertEquals(450, lfs.maxUploadBytes(project, oidOf(objects[4])))
        } finally {
            settings.setLfsProjectQuota(quota)
        }
    }

    @Test
    fun `느리게 올리는 객체가 있어도 같은 객체와 다른 객체의 업로드를 만드는 요청이 기다리지 않는다`() {
        val project = Project(id = 3, owner = "acme", name = "slow", vcs = "GIT"); val data = "느린 내용".toByteArray(); val slow = oidOf(data); val other = oidOf("다른 객체".toByteArray())
        storage.tusCreate(project, slow, data.size.toLong())
        val reading = java.util.concurrent.CountDownLatch(1); val release = java.util.concurrent.CountDownLatch(1)
        // 본문이 다 오지 않은 채로 멈춘 PATCH이다
        val body = object : java.io.InputStream() {
            private val source = ByteArrayInputStream(data)
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int { reading.countDown(); release.await(); return source.read(buffer, offset, length) }
        }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val patch = pool.submit<LfsStorage.TusAppend> { storage.tusAppend(project, slow, 0, body) }
            assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS))
            fun planned(oid: String, size: Long) = pool.submit<LfsPlan> { lfs.planResumable(project, listOf(LfsObjectRequest(oid, size))).single() }.get(10, java.util.concurrent.TimeUnit.SECONDS)
            assertIs<LfsPlan.Upload>(planned(slow, data.size.toLong()))
            assertIs<LfsPlan.Upload>(planned(slow, data.size + 1L), "길이를 다르게 알려도 받는 중인 업로드를 기다리지 않는다")
            assertIs<LfsPlan.Upload>(planned(other, 5)); assertEquals(LfsStorage.TusState(5, 0), storage.tusState(project, other))
            assertTrue(pool.submit<Boolean> { lfs.reserve(project, slow, data.size.toLong()) }.get(10, java.util.concurrent.TimeUnit.SECONDS))
            release.countDown()
            // 받는 중인 업로드는 다른 요청이 건드리지 않아 그대로 끝난다
            assertIs<LfsStorage.TusAppend.Completed>(patch.get(10, java.util.concurrent.TimeUnit.SECONDS)); assertTrue(storage.exists(project, slow))
        } finally {
            release.countDown(); pool.shutdownNow()
        }
    }
}
