package dev.yona.io

import org.mozilla.universalchardet.UniversalDetector
import java.nio.charset.Charset

/**
 * 바이트 내용을 보고 문자 인코딩을 추정한다. v1.6 `utils.FileUtil.detectCharset`에 해당한다.
 * 추정하지 못하거나 자바가 지원하지 않는 인코딩(`HZ-GB-2312` 등)으로 추정되면 UTF-8로 본다. 부르는 쪽은 결과를 바로 [Charset]으로 바꾼다.
 *
 * 감지기는 v1.6과 같은 juniversalchardet 1.0.3이다(A-112). 순수 ASCII는 `null`이라 UTF-8이 된다. 2.x로 올리면 `US-ASCII`가 나오므로 그 경우도 UTF-8로 되돌린다.
 */
object CharsetDetection {

    private const val BLOCK_SIZE = 4096

    /** [bytes]의 인코딩 이름이다. 예: `UTF-8`, `EUC-KR`. */
    fun detect(bytes: ByteArray): String {
        val detector = UniversalDetector(null)
        var offset = 0
        do {
            val size = minOf(BLOCK_SIZE, bytes.size - offset)
            detector.handleData(bytes, offset, size)
            offset += size
        } while (offset < bytes.size)
        detector.dataEnd()
        return detector.detectedCharset?.takeUnless { it == "US-ASCII" || !Charset.isSupported(it) } ?: "UTF-8"
    }

    /** [bytes]를 인코딩을 알아보고 글로 바꾼다. 맨 앞의 표시(BOM)는 글이 아니므로 뗀다. 남겨 두면 마크다운이 첫 줄의 제목을 알아보지 못한다(I-753). */
    fun text(bytes: ByteArray): String = String(bytes, Charset.forName(detect(bytes))).removePrefix("\uFEFF")
}
