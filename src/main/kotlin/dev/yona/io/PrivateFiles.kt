package dev.yona.io

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * 비밀 값(사이트 비밀 키, 내부 공유 비밀 값)을 담는 파일을 소유자만 읽고 쓰게 만든다.
 *
 * 파일을 먼저 만들고 나중에 권한을 줄이면 그 사이에 같은 호스트의 다른 계정이 읽을 수 있다. 그래서 임시 파일을 처음부터 `rw-------`로 만들어 내용을 쓴 뒤
 * 대상 위치로 옮긴다. 이미 있던 느슨한 권한의 파일도 이 방식으로 교체되어 권한이 좁아진다(보안 점검 M-11).
 * POSIX 권한을 지원하지 않는 파일 시스템(Windows 등)에서는 권한 지정 없이 같은 순서로 쓴다.
 */
object PrivateFiles {
    private val OWNER_ONLY = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))

    /** [target]의 상위 디렉터리를 만들고 [content]를 소유자 전용 파일로 쓴다. */
    fun write(target: Path, content: String) {
        val absolute = target.toAbsolutePath()
        val parent = requireNotNull(absolute.parent)
        Files.createDirectories(parent)
        val temp = try {
            Files.createTempFile(parent, ".private-", ".tmp", OWNER_ONLY)
        } catch (e: UnsupportedOperationException) {
            Files.createTempFile(parent, ".private-", ".tmp")
        }
        try {
            Files.writeString(temp, content)
            try {
                Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
