package dev.yona.ssh.svn

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Subversion `ra_svn` 프로토콜의 항목이다. 프로토콜은 네 가지 항목을 공백으로 나누어 주고받는다: 숫자(`123`), 단어(`success`), 문자열(`5:hello`, 길이는 바이트 수),
 * 목록(`( ... )`). 모든 항목 뒤에는 공백이나 줄바꿈이 하나 온다. 형식은 Subversion의 `notes/ra-svn` 문서와 실제 `svnserve -t`가 주고받은 바이트로 확인했다.
 */
sealed interface RaItem

/** 숫자이다. 부호 없는 64비트 정수이며 최댓값(`18446744073709551615`)이 "알 수 없음"(`SVN_INVALID_FILESIZE`)을 뜻하는 자리가 있어 [Long]에 비트 그대로 담는다(−1). */
data class RaNumber(val value: Long) : RaItem

/** 단어이다(`success`, `edit-pipeline`, `true`). 글자와 숫자와 `-`로 이루어진다. */
data class RaWord(val value: String) : RaItem

/** 문자열이다. 바이트열이며 글자가 아닐 수 있다(파일 내용, svndiff 조각). 글자로 읽을 때는 [text]이다(UTF-8). */
class RaString(val bytes: ByteArray) : RaItem {
    constructor(text: String) : this(text.toByteArray(Charsets.UTF_8))

    val text: String get() = String(bytes, Charsets.UTF_8)

    override fun equals(other: Any?): Boolean = other is RaString && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = "RaString($text)"
}

/** 목록이다. 중첩할 수 있다. 명령은 `( 이름 ( 인자... ) )`, 응답은 `( success ( 값... ) )` 모양의 목록이다. */
data class RaList(val items: List<RaItem>) : RaItem

/** 목록을 만드는 도우미이다. */
fun raList(vararg items: RaItem): RaList = RaList(items.toList())

/**
 * SVNKit 속성 값의 바이트이다. 값이 문자열로 저장된 속성은 [org.tmatesoft.svn.core.SVNPropertyValue.getBytes]가 비어 있으므로 문자열을 UTF-8로 바꾸고,
 * 바이트로 저장된 속성(이진 값)은 그대로 쓴다. 값이 없으면 빈 바이트이다.
 */
fun org.tmatesoft.svn.core.SVNPropertyValue?.toRaBytes(): ByteArray = when {
    this == null -> ByteArray(0)
    isString -> string.toByteArray(Charsets.UTF_8)
    else -> bytes ?: ByteArray(0)
}

/** 프로토콜 규칙을 어긴 입력이다(끊김, 모르는 모양). 연결을 닫아야 한다. */
class RaSvnProtocolException(message: String) : IOException(message)

/**
 * 입력에서 `ra_svn` 항목을 하나씩 읽는다. 항목 하나를 읽고 그 뒤의 공백 한 글자까지 먹으며 그 이상은 읽지 않으므로, 상대가 다음 항목을 보내기 전에 기다려도 멈추지 않는다.
 * 스레드마다 하나씩 쓴다.
 */
class RaSvnReader(private val input: InputStream) {

    private var pushed = NONE

    /** 지금 읽는 메시지의 목록 중첩 깊이, 지금까지 만든 항목 수, 남은 문자열 바이트이다. 메시지(최상위 항목) 하나를 시작할 때마다 되돌린다. */
    private var depth = 0
    private var nodes = 0
    private var bytesLeft = MAX_MESSAGE_BYTES

    /**
     * 다음 항목이다. 항목이 시작하기 전에 입력이 끊겼으면 `null`이다. 항목 도중에 끊기거나 한도(중첩 [MAX_DEPTH], 항목 [MAX_NODES]개, 문자열 합계 64MB, 단어 [MAX_WORD]자)를
     * 넘으면 [RaSvnProtocolException]이다. 인증한 사용자도 서버의 스택과 힙을 쓰지 못하게 하려는 한도이다.
     */
    fun read(): RaItem? {
        val first = skipWhitespace()
        if (first < 0) return null
        depth = 0; nodes = 0; bytesLeft = MAX_MESSAGE_BYTES
        return item(first)
    }

    private fun item(first: Int): RaItem {
        if (++nodes > MAX_NODES) throw RaSvnProtocolException("메시지의 항목이 너무 많다")
        return parse(first)
    }

    private fun parse(first: Int): RaItem = when {
        first == '('.code -> list()
        first == ')'.code -> throw RaSvnProtocolException("짝이 없는 닫는 괄호")
        first in '0'.code..'9'.code -> numberOrString(first)
        isWordStart(first) -> word(first)
        else -> throw RaSvnProtocolException("알 수 없는 글자: $first")
    }

    private fun list(): RaList {
        if (++depth > MAX_DEPTH) throw RaSvnProtocolException("목록의 중첩이 너무 깊다")
        // 여는 괄호 뒤에는 공백이 하나 온다
        val items = mutableListOf<RaItem>()
        while (true) {
            val next = skipWhitespace()
            if (next < 0) throw RaSvnProtocolException("목록이 끝나기 전에 입력이 끊겼다")
            if (next == ')'.code) { depth--; consumeTrailingWhitespace(); return RaList(items) }
            items += item(next)
        }
    }

    private fun numberOrString(first: Int): RaItem {
        var value = (first - '0'.code).toULong()
        var digits = 1
        while (true) {
            val c = input.read()
            when {
                c in '0'.code..'9'.code -> {
                    if (++digits > MAX_DIGITS) throw RaSvnProtocolException("숫자가 너무 길다")
                    value = value * 10u + (c - '0'.code).toUInt()
                }
                c == ':'.code -> return string(value)
                c < 0 -> throw RaSvnProtocolException("숫자가 끝나기 전에 입력이 끊겼다")
                isWhitespace(c) -> return RaNumber(value.toLong())
                else -> throw RaSvnProtocolException("숫자 뒤에 올 수 없는 글자: $c")
            }
        }
    }

    private fun string(length: ULong): RaString {
        if (length > MAX_STRING) throw RaSvnProtocolException("문자열이 너무 길다: $length")
        val total = length.toInt()
        // 한 메시지에 여러 문자열을 담아 한도를 우회하지 못하도록 합계도 센다
        bytesLeft -= total
        if (bytesLeft < 0) throw RaSvnProtocolException("메시지가 너무 크다")
        // 선언한 길이만큼 미리 잡지 않는다. 실제로 받은 만큼만 늘려 가므로, 길이만 크게 보내고 멈추는 입력이 메모리를 차지하지 못한다
        val out = ByteArrayOutputStream(minOf(total, FIRST_BLOCK))
        val buffer = ByteArray(minOf(total, BLOCK).coerceAtLeast(1))
        var remaining = total
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (n < 0) throw RaSvnProtocolException("문자열이 끝나기 전에 입력이 끊겼다")
            out.write(buffer, 0, n); remaining -= n
        }
        consumeTrailingWhitespace()
        return RaString(out.toByteArray())
    }

    private fun word(first: Int): RaWord {
        val builder = StringBuilder().append(first.toChar())
        while (true) {
            val c = input.read()
            when {
                c < 0 -> return RaWord(builder.toString())
                isWhitespace(c) -> return RaWord(builder.toString())
                c == ')'.code -> { pushed = c; return RaWord(builder.toString()) }
                builder.length >= MAX_WORD -> throw RaSvnProtocolException("단어가 너무 길다")
                else -> builder.append(c.toChar())
            }
        }
    }

    /** 항목 뒤의 공백 한 글자를 먹는다. 없거나 입력이 끝났으면 아무것도 하지 않는다(항목은 이미 다 읽었다). */
    private fun consumeTrailingWhitespace() {
        // 모든 항목은 공백으로 끝난다. 여기서 더 읽으면 상대의 다음 메시지를 기다리며 멈출 수 있으므로 공백 하나만 읽는다.
        val c = input.read()
        if (c >= 0 && !isWhitespace(c)) pushed = c
    }

    private fun skipWhitespace(): Int {
        if (pushed != NONE) { val c = pushed; pushed = NONE; if (!isWhitespace(c)) return c }
        while (true) {
            val c = input.read()
            if (c < 0) return -1
            if (!isWhitespace(c)) return c
        }
    }

    private fun isWhitespace(c: Int) = c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code

    private fun isWordStart(c: Int) = (c in 'a'.code..'z'.code) || (c in 'A'.code..'Z'.code)

    private companion object {
        const val NONE = -2

        /**
         * 문자열 하나의 상한이다(64MB). 클라이언트가 보내는 문자열은 경로, 로그 메시지, 속성, svndiff 조각(보통 100KB 안팎)이라 이보다 훨씬 작다. 상한이 없으면 인증된
         * 사용자 한 명이 큰 길이를 선언해 서버의 메모리를 쓸 수 있다.
         */
        val MAX_STRING = 64UL * 1024UL * 1024UL

        /** 한 메시지에 담긴 문자열 바이트의 합계 상한이다(64MB). 문자열 하나의 상한과 같게 두어, 여러 문자열로 서버의 힙을 쓰는 것을 막는다. */
        const val MAX_MESSAGE_BYTES = 64 * 1024 * 1024

        /** 목록 중첩의 상한이다. 실제 프로토콜의 중첩은 대여섯 겹이다. 재귀로 읽으므로 스택을 지키려는 한도이다. */
        const val MAX_DEPTH = 64

        /** 한 메시지의 항목(숫자, 단어, 문자열, 목록) 수 상한이다. 한 번에 잠글 수 있는 경로 수 같은 정상 사용을 넉넉히 넘는다. */
        const val MAX_NODES = 1_000_000

        /** 단어의 최대 글자 수이다. 명령과 기능 이름은 수십 자를 넘지 않는다. */
        const val MAX_WORD = 1024

        /** 숫자의 최대 자릿수이다. 부호 없는 64비트 정수의 자릿수이다. */
        const val MAX_DIGITS = 20

        /** 처음 잡는 버퍼와 한 번에 읽는 크기이다. */
        const val FIRST_BLOCK = 8 * 1024

        const val BLOCK = 64 * 1024
    }
}

/** 출력에 `ra_svn` 항목을 쓴다. 모든 항목 뒤에 공백을 하나 붙인다(`svnserve`와 같다). 스레드마다 하나씩 쓴다. */
class RaSvnWriter(private val output: OutputStream) {

    fun write(item: RaItem) {
        when (item) {
            is RaNumber -> output.write("${java.lang.Long.toUnsignedString(item.value)} ".toByteArray())
            is RaWord -> output.write("${item.value} ".toByteArray())
            is RaString -> { output.write("${item.bytes.size}:".toByteArray()); output.write(item.bytes); output.write(' '.code) }
            is RaList -> { output.write("( ".toByteArray()); item.items.forEach { write(it) }; output.write(") ".toByteArray()) }
        }
    }

    fun flush() = output.flush()
}
