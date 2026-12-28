package dev.yona.web.error

/**
 * 외부 REST(`/-_-api/v1`)의 요청 값이 틀렸음을 알린다. [GlobalErrorHandler]가 `{"message": 문장}`과 400으로 바꾸고, 진행하던 트랜잭션은 되돌린다.
 * [message]는 부르는 쪽에 그대로 보낸다. 흐름 제어용이라 스택을 채우지 않는다.
 */
class ApiBadRequestException(message: String) : RuntimeException(message, null, false, false)
