package dev.yona.markdown

import java.util.regex.Pattern

/**
 * [AutoLinkRenderer]가 본문에서 참조를 찾는 정규식이다. v1.6 `AutoLinkRenderer`의 정규식과 같은 위치와 그룹을 돌려주면서 입력 길이에 비례하는 시간에 끝난다.
 *
 * v1.6의 `@?(경로)#(번호)`와 `(경로)@?(해시)`는 경로 문자가 길게 이어지고 뒤에 `#`이나 해시가 없으면 시작 위치마다 끝까지 읽고 되돌아가서
 * 길이의 제곱 시간이 걸렸다(10만 자에 46초, 보안 점검 M-16). 경로의 길이에 [MAX_PATH]자 상한을 두어 시작 위치마다 읽는 양을 상수로 묶었다.
 * 경로 문자에는 `#`이 없어 `경로#번호`는 되돌아갈 필요가 없으므로 소유 수량자(`+`)로 읽는다.
 * 그래도 시작 위치마다 최대 [MAX_PATH]자를 읽으므로, 참조에 꼭 들어가는 부분([ISSUE_MARK], [SHA_MARK])이 글에 없으면 [AutoLinkRenderer]가 검색을 건너뛴다.
 * 경로가 [MAX_PATH]자 이하이면 이전 정규식과 완전히 같은 결과이다. 더 긴 경로는 사용자와 프로젝트 이름의 한도를 넘어 실제 참조가 될 수 없다.
 */
internal object AutoLinkPatterns {
    /** 참조 앞의 경로(`소유자/프로젝트`)로 인정하는 최대 길이이다. */
    const val MAX_PATH = 255

    const val PATH = "[a-zA-Z0-9-_.가-힣/]+"
    const val ISSUE = "\\d+"
    const val SHA = "[a-f0-9]{7,40}"

    /** 길이를 [MAX_PATH]자로 묶은 경로이다. */
    private const val BOUNDED_PATH = "[a-zA-Z0-9-_.가-힣/]{1,$MAX_PATH}"

    /** 이슈 참조라면 반드시 들어 있는 부분이다. */
    val ISSUE_MARK: Pattern = Pattern.compile("#\\d")

    /** 커밋 참조라면 반드시 들어 있는 부분이다. */
    val SHA_MARK: Pattern = Pattern.compile("[a-f0-9]{7}")

    val PATH_WITH_ISSUE: Pattern = Pattern.compile("@?($BOUNDED_PATH+)#($ISSUE)")
    val ISSUE_ONLY: Pattern = Pattern.compile("#($ISSUE)")
    val PATH_WITH_SHA: Pattern = Pattern.compile("($BOUNDED_PATH)@?($SHA)")
    val SHA_ONLY: Pattern = Pattern.compile("@?($SHA)")
    val LOGIN_ID: Pattern = Pattern.compile("@($PATH)")
}
