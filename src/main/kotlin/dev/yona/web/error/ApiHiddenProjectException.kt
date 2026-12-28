package dev.yona.web.error

/**
 * 외부 REST(`/-_-api/v1`)가 가리킨 프로젝트가 없거나 읽을 수 없음을 알린다. 둘을 구분하면 이름을 추측해 비공개 프로젝트의 존재를 알아낼 수 있으므로 이유를 담지 않는다.
 * [GlobalErrorHandler]가 `{"message": "forbidden or not found"}`와 403으로 바꾸고, 진행하던 트랜잭션은 되돌린다. 흐름 제어용이라 스택을 채우지 않는다.
 */
class ApiHiddenProjectException : RuntimeException(null, null, false, false)
