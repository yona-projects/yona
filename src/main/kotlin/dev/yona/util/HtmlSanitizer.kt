package dev.yona.util

import org.owasp.html.Sanitizers

/** 사용자가 입력한 짧은 글의 HTML을 정화한다. v1.6 `utils.HtmlUtil.defaultSanitize`에 해당한다. */
object HtmlSanitizer {

    /** 굵게, 기울임 같은 서식 태그만 남기고 나머지(스크립트 등)는 제거한다. */
    fun defaultSanitize(source: String?): String = Sanitizers.FORMATTING.sanitize(source)

    /**
     * 저장할 사용자 이름을 정화한다. 태그가 있을 수 있는 이름(`<`가 든 이름)만 [defaultSanitize]를 거치고 나머지는 적은 그대로 둔다. 정화기는 태그가 없는 글자까지 문자 참조로
     * 바꾸는데(`O'Brien`은 `O&#39;Brien`), 이름은 화면과 메일이 쓸 때 이스케이프하므로 그 문자 참조가 글자로 보인다. 이름을 저장하는 모든 경로가 이 규칙을 쓴다.
     */
    fun sanitizeName(name: String?): String = if (name != null && '<' in name) defaultSanitize(name) else name.orEmpty()
}
