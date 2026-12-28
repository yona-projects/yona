package dev.yona.domain.project

/**
 * 만들거나 옮기려는 자리에 같은 이름(대소문자 무시)의 프로젝트가 이미 있다. 부르는 쪽이 먼저 확인해도 그 뒤에 다른 요청이 같은 이름을 차지할 수 있어, 이름을 잠근 뒤 다시 본 결과를
 * 알린다([ProjectNameLocks]).
 *
 * @property owner 프로젝트의 소유자
 * @property name 프로젝트의 이름
 */
class ProjectNameTakenException(val owner: String, val name: String) : IllegalStateException("같은 이름의 프로젝트가 있습니다: $owner/$name")
