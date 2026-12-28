package dev.yona.web.wiki

import dev.yona.domain.wiki.WikiService
import dev.yona.io.MediaTypes

/** 위키 첨부 파일을 페이지 본문에 끼워 넣는 마크다운과 파일의 종류를 만든다. 화면과 REST가 같은 규칙을 쓴다. */
object WikiFileLinks {

    /** [file]을 가리키는 마크다운이다. 이미지는 그림으로, 나머지는 링크로 넣는다. */
    fun markdown(file: WikiService.WikiAttachment): String {
        val text = Regex("[\\\\\\[\\]]").replace(file.name) { "\\" + it.value }
        return (if (mediaType(file.name).startsWith("image/")) "!" else "") + "[$text](${destination(file.path)})"
    }

    /** 이름으로 정한 파일의 종류이다. 이름으로 종류를 가리는 라이브러리는 `#` 뒤를 주소의 조각으로 보고 버리므로 다른 글자로 바꿔 넘긴다. */
    fun mediaType(name: String): String = MediaTypes.detectName(name.replace('#', '_'))

    /** 마크다운 링크의 대상으로 쓰는 경로이다. 링크가 깨지거나 다른 곳을 가리키게 하는 글자만 인코딩하고 한글은 그대로 둔다. */
    private fun destination(path: String): String =
        path.replace("%", "%25").replace(" ", "%20").replace("(", "%28").replace(")", "%29").replace("#", "%23").replace("[", "%5B").replace("]", "%5D")
}
