package dev.yona.web

import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity

/** 글자 그대로의 응답 형식이다. `MediaType.TEXT_PLAIN`에는 글자 집합이 없어 한글이 깨질 수 있다. */
private val PLAIN_TEXT = MediaType("text", "plain", Charsets.UTF_8)

/**
 * [body]를 `text/plain; charset=UTF-8`로 답한다. 형식을 정하지 않고 글을 돌려주면 요청의 `Accept`에 따라 `application/json`이나 `text/html`로 나가, 클라이언트가 JSON으로 읽지 못하거나 글이 HTML로
 * 해석된다. 컨트롤러가 짧은 글로 답할 때는 이 함수를 쓴다.
 */
fun plainText(status: HttpStatus, body: String): ResponseEntity<Any> = ResponseEntity.status(status).contentType(PLAIN_TEXT).body(body)
