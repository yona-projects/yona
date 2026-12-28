package dev.yona.domain.project

/**
 * 읽은 뒤에 다른 요청이 프로젝트의 이름, 주인, 저장소 종류나 주인인 조직의 이름을 바꾸거나 지웠다. 읽어 둔 값으로 저장소를 옮기거나 지우면 엉뚱한 저장소를 다루게 되므로 아무것도 바꾸지 않고 거절한다
 * ([ProjectNameLocks]). [name]은 정해지지 않았으면 `null`이다.
 */
class ProjectChangedException(val owner: String?, val name: String?) : RuntimeException("다른 요청이 먼저 바꾼 프로젝트나 조직입니다: $owner/${name.orEmpty()}")
