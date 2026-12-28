package dev.yona.web.api

import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.web.error.ApiBadRequestException
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * 이 값의 글이다. 항목이 없거나 JSON `null`이면 `null`이고, 숫자와 불리언은 글로 바꾼다(v1.6 `asText`).
 *
 * @param name 오류 문장에 쓸 항목 이름이다
 * @throws ApiBadRequestException 객체나 배열이다
 */
internal fun JsonNode?.text(name: String): String? = when {
    this == null || isNull || isMissingNode -> null
    isContainer -> throw ApiBadRequestException("$name must be a string")
    else -> asString("")
}

/** 이 값이 나타내는 64비트 정수이다. 정수가 아니거나 범위를 넘으면 `null`이다. 소수를 버림하면 다른 번호를 가리키므로 받지 않는다. */
internal fun JsonNode.integer(): Long? = if (isIntegralNumber && canConvertToLong()) longValue() else null

/**
 * 가져오기가 지정한 글의 번호이다. 없거나 0 이하이거나 숫자로 읽을 수 없는 글이면 `null`이고 다음 번호로 만든다(v1.6).
 *
 * @throws ApiBadRequestException 소수이거나 64비트를 넘는 수이다
 */
internal fun JsonNode?.givenNumber(): Long? = when {
    this == null -> null
    isNumber -> integer() ?: throw ApiBadRequestException("number must be a 64-bit integer")
    else -> asLong(0)
}?.takeIf { it > 0 }

/** 배열 항목의 번호들이다. 배열이 아니거나 64비트 정수가 아닌 값이 있으면 `null`이다. */
internal fun JsonNode?.integers(): Set<Long>? {
    if (this == null || !isArray) return null
    return toList().map { it.integer() ?: return null }.toSet()
}

/**
 * 외부용 REST API가 함께 쓰는 요청 처리 도우미이다. v1.6 Play의 `request().body().asJson()`, `UserApi.isAuthored`, `getAuthorizedUser`에 해당한다.
 */
@Component
class ApiRequests(private val users: UserRepository) {
    private val mapper = JsonMapper.builder().build()

    /** JSON 본문이다. 내용 형식이 JSON이 아니거나 읽을 수 없으면 `null`이다 (Play는 이때 `asJson()`이 `null`이다). */
    fun json(request: HttpServletRequest): JsonNode? {
        if (request.contentType?.contains("json", ignoreCase = true) != true) return null
        return try { mapper.readTree(request.inputStream) } catch (e: Exception) { null }
    }

    /** 본문을 생략할 수 있는 요청의 JSON 본문이다. 본문이 비어 있으면 빈 객체이고, 본문이 있는데 JSON이 아니면 `null`이다. */
    fun optionalJson(request: HttpServletRequest): JsonNode? {
        val body = request.inputStream.readBytes()
        if (body.isEmpty()) return mapper.createObjectNode()
        if (request.contentType?.contains("json", ignoreCase = true) != true) return null
        return try { mapper.readTree(body) } catch (e: Exception) { null }
    }

    /**
     * 주소의 [name] 매개변수에 쉼표로 나누거나 되풀이해 적은 번호들이다. 비어 있으면 빈 집합이다.
     *
     * @throws ApiBadRequestException 번호로 읽을 수 없는 값이 있다. 버리면 조건이 사라져 엉뚱한 목록을 돌려주게 된다
     */
    fun ids(request: HttpServletRequest, name: String): Set<Long> =
        request.getParameterValues(name).orEmpty().flatMap { it.split(",") }.map { it.trim() }.filter { it.isNotEmpty() }
            .map { it.toLongOrNull() ?: throw ApiBadRequestException("$name must be numbers") }.toSet()

    /** 없는 대상의 404 응답이다. */
    fun notFound(): ResponseEntity<Map<String, String>> = message(HttpStatus.NOT_FOUND, "not found")

    /**
     * 이 요청을 **토큰으로 인증한** 사용자이다. 세션 로그인은 보지 않는다(v1.6 `isAuthored`가 헤더만 본다). 외부 API(`/-_-api/v1`)는 인증 필터가 토큰만 인정하고
     * 범위를 검사하므로 여기서는 필터가 채운 인증 정보에서 사용자를 읽는다(추가 개발 항목 X-5, `decisions.md` D-36). 토큰 인증이 아니면 `null`이다.
     */
    fun tokenUser(request: HttpServletRequest): User? {
        val authentication = org.springframework.security.core.context.SecurityContextHolder.getContext().authentication as? dev.yona.security.YonaAuthentication ?: return null
        if (authentication.scopes == null) return null
        return users.findById(authentication.principal.userId).orElse(null)
    }

    /** `{"message": 문장}` 본문의 응답이다. */
    fun message(status: HttpStatus, text: String): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(mapOf("message" to text))
}
