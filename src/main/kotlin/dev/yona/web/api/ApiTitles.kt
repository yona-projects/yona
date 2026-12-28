package dev.yona.web.api

import dev.yona.web.error.ApiBadRequestException
import tools.jackson.databind.JsonNode

/** 외부 REST가 이슈와 게시글의 제목을 읽는 규칙이다. 만들기와 고치기가 함께 쓴다. */
object ApiTitles {

    /** 제목 열의 길이이다. */
    const val MAX_LENGTH = 255

    /**
     * [node]의 제목이다.
     *
     * @throws ApiBadRequestException 없거나 비었거나 문자열이 아니거나 [MAX_LENGTH]자를 넘는다
     */
    fun of(node: JsonNode?): String {
        val title = node.text("title")
        if (title.isNullOrBlank()) throw ApiBadRequestException("title is required")
        if (title.length > MAX_LENGTH) throw ApiBadRequestException("title must be at most $MAX_LENGTH characters")
        return title
    }
}
