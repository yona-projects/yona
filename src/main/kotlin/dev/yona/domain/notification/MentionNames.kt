package dev.yona.domain.notification

import java.util.regex.Pattern

/**
 * 본문에서 `@이름`을 읽는 규칙이다(`decisions.md` D-171). 알림([MentionService])과 본문의 링크([dev.yona.markdown.AutoLinkRenderer])가 함께 써서, 알림이 가는 이름과 링크가 되는 이름이 같다.
 *
 * 이름은 이름에 쓸 수 없는 글자(공백, 쉼표, 괄호 등)에서 끝난다. 뒤에 붙은 조사는 따지지 않으므로 한글 이름 뒤에는 띄어 써야 한다. `@` 바로 앞에 이름 글자가 있으면 메일 주소처럼 멘션이 아니다. `/`는 이름을 잇기도 해서(`@alice/@bob`) 앞에 있어도 된다.
 *
 * v1.6은 알림에서 영문만 읽고 링크에서는 한글과 끝의 마침표까지 읽어, `@design.`은 알림만 가고 한글 이름은 링크만 되었다.
 */
object MentionNames {

    /** 사용자, 조직, 프로젝트, 팀의 이름에 쓰는 글자이다. */
    private const val NAME = "a-zA-Z0-9가-힣_.-"

    /** 이름에 쓰는 글자와 조직과 이름을 나누는 `/`이다. */
    private const val LETTERS = "/$NAME"

    /**
     * 멘션 하나이다. 첫째 묶음이 `@` 뒤의 글자이다. 바로 뒤에 `#번호`나 `@커밋`이 오면 이슈나 커밋을 가리키는 글이므로 멘션이 아니다(`@조직/프로젝트#12`, I-275).
     */
    val PATTERN: Pattern = Pattern.compile("(?<![$NAME])@([$LETTERS]++)(?!#\\d|@[a-f0-9]{7,40}(?![$LETTERS]))")

    /** 한글이 나오기 전까지의 글자이다. v1.6의 알림이 읽던 부분이다. */
    private val LATIN = Regex("^[a-zA-Z0-9_./-]+")

    /** [body]에서 `@` 뒤의 글자를 나온 순서대로 읽는다. 이름이 실제로 있는지는 [candidates]의 순서로 찾아본다. */
    fun read(body: String): Sequence<String> {
        val matcher = PATTERN.matcher(body)
        return generateSequence { if (matcher.find()) matcher.group(1) else null }
    }

    /**
     * 읽은 글자가 가리킬 수 있는 이름을 찾아볼 순서대로 돌려준다. 처음으로 있는 것이 그 멘션의 이름이다.
     *
     * 1. 읽은 그대로
     * 2. 끝의 마침표와 `/`를 뺀 것. 문장 끝의 마침표도 이름에 쓸 수 있는 글자라 함께 읽히고, 이어 부르면 `/`가 붙는다(I-287)
     * 3. 영문으로 시작하면 한글이 나오기 전까지. `@design님`에 지금까지 가던 알림을 지킨다. 조직까지만 남으면(`조직/`) 쓰지 않는다
     */
    fun candidates(text: String): List<String> {
        val whole = text.trimEnd('.', '/')
        val latin = LATIN.find(whole)?.value?.trimEnd('.', '_')?.takeUnless { it.endsWith('/') }
        return listOfNotNull(text, whole, latin.takeIf { latin != null && latin.length < whole.length }).filter { name -> name.any { it.isLetterOrDigit() } }.distinct()
    }
}
