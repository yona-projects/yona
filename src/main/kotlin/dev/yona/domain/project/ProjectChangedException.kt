package dev.yona.domain.project

/**
 * 프로젝트의 저장소를 두거나 옮기거나 지우는 작업을 아무것도 바꾸지 않고 거절한다([ProjectNameLocks]). 읽은 뒤에 다른 요청이 프로젝트의 이름, 주인, 저장소 종류나 주인인 조직의 이름을 바꾸거나
 * 지웠거나, 같은 이름을 쓰는 다른 작업이 끝나지 않아 정한 시간 안에 시작하지 못했거나 기다리다 중단됐다. 읽어 둔 값으로 계속하면 엉뚱한 저장소를 다루게 된다.
 *
 * @property name 프로젝트의 이름. 조직 이름을 바꾸는 작업이면 `null`이다
 * @property busy 바뀐 것이 아니라 다른 작업을 기다리다 시간이 지났거나 중단됐으면 `true`이다
 */
class ProjectChangedException(val owner: String?, val name: String?, val busy: Boolean = false) :
    RuntimeException((if (busy) "다른 작업이 끝나지 않아 시작하지 못했습니다: " else "다른 요청이 먼저 바꾼 프로젝트나 조직입니다: ") + "$owner/${name.orEmpty()}")
