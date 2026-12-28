package dev.yona.io

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals

/** 비밀 값을 담는 파일을 소유자만 읽고 쓰게 만드는 도우미를 검증한다(보안 점검 M-11). */
class PrivateFilesTest {

    @TempDir
    lateinit var dir: Path

    private fun perms(path: Path) = PosixFilePermissions.toString(Files.getPosixFilePermissions(path))

    @Test
    fun `새 파일은 소유자만 읽고 쓰는 권한으로 만들고 내용을 쓴다`() {
        val file = dir.resolve("config/secret.properties")
        PrivateFiles.write(file, "yona.secret=abc\n")
        assertEquals("yona.secret=abc\n", Files.readString(file))
        assertEquals("rw-------", perms(file))
    }

    @Test
    fun `권한이 느슨한 기존 파일을 덮어쓰면 권한도 좁힌다`() {
        val file = dir.resolve("secret")
        Files.writeString(file, "old")
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-rw-r--"))
        PrivateFiles.write(file, "new")
        assertEquals("new", Files.readString(file))
        assertEquals("rw-------", perms(file))
    }
}
