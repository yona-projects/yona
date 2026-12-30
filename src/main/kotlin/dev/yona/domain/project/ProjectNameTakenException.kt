package dev.yona.domain.project

/**
 * 만들거나 옮기려는 자리의 이름(대소문자 무시)을 다른 프로젝트나 같은 조직의 팀이 이미 쓰고 있다. 부르는 쪽이 먼저 확인해도 그 뒤에 다른 요청이 같은 이름을 차지할 수 있어, 이름을 잠근 뒤 다시 본 결과를
 * 알린다([ProjectNameLocks]).
 *
 * @property owner 프로젝트의 소유자
 * @property name 프로젝트의 이름
 * @property holder 그 이름을 쓰고 있는 것
 */
class ProjectNameTakenException(val owner: String, val name: String, val holder: NameHolder = NameHolder.PROJECT) : IllegalStateException("이미 쓰이는 이름입니다($holder): $owner/$name")
