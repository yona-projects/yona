package dev.yona.web.access

import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType

/**
 * 컨트롤러 메서드(또는 클래스)가 프로젝트의 리소스에 대한 권한을 요구함을 나타낸다.
 * v1.6 `controllers.annotation.IsAllowed`이다.
 *
 * 프로젝트를 먼저 찾고(없거나 읽을 수 없으면 거부), URL에서 대상 리소스를 찾아 [value] 연산이 허용되는지 검사한다.
 * 리소스는 경로 구간의 위치로 식별한다(`ProjectResourceLocator`). 그래서 [resourceType]에 따라 붙일 수 있는 경로가 정해져 있다.
 *
 * @property value 요구하는 연산
 * @property resourceType 대상 리소스 종류. 기본값은 프로젝트 자체이다
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class IsAllowed(val value: Operation, val resourceType: ResourceType = ResourceType.PROJECT)

/**
 * 프로젝트 안에 [value] 종류의 리소스를 만들 권한을 요구한다. v1.6 `controllers.annotation.IsCreatable`이다.
 * 리소스를 식별할 필요가 없어 API 경로에서도 쓴다.
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class IsCreatable(val value: ResourceType)

/**
 * 프로젝트의 저장소 종류가 [value] 기능을 지원하지 않으면 400을 응답한다. v1.6 `IsOnlyGitAvailable`을 기능 단위로 나눈 것이다.
 * v1.6에서 이 어노테이션이 붙었던 기능은 모두 Git에서만 지원했으므로 지금의 응답은 같다. 종류가 늘어도 이 어노테이션은 바뀌지 않고
 * [dev.yona.domain.vcs.VcsType]의 능력 선언만 바뀐다.
 *
 * @property value 요구하는 기능
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class RequiresVcs(val value: dev.yona.domain.vcs.VcsCapability)

/**
 * 프로젝트가 있고 읽을 수 있는지만 검사한다. 나머지 권한은 컨트롤러 안에서 직접 판단하는 경우에 쓴다.
 * v1.6 `@With(DefaultProjectCheckAction.class)`이다.
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class DefaultProjectCheck

/**
 * 프로젝트가 있는지 검사한다. 프로젝트와 주소가 가리키는 이슈나 게시글을 모두 읽을 수 없으면 없는 프로젝트와 같게 답하고, 그 밖의 권한은 컨트롤러가 직접 검사하는 곳에 쓴다.
 * 공유받은 이슈처럼 프로젝트는 읽을 수 없어도 글은 읽을 수 있는 경우가 있어 [DefaultProjectCheck]를 쓰지 못한다.
 * v1.6 `@With(NullProjectCheckAction.class)`이다.
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class NullProjectCheck

/**
 * 코드 열람을 구성원으로 제한한 프로젝트(`is_code_accessible_member_only`)에서 코드를 볼 수 없는 사람(구성원, 직접 추가한 팀의 사람, 사이트 관리자가 아닌 사람)을 막는다.
 * 프로젝트 존재와 읽기 검사를 먼저 한다. v1.6 `@With(CodeAccessCheckAction.class)`이다.
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class CodeAccessCheck

/**
 * 게스트 계정의 접근을 막고 홈으로 보낸다. v1.6 `controllers.annotation.GuestProhibit`이다.
 *
 * @property displaysFlashMessage 홈에서 `error.forbidden.or.not.allowed` 안내를 보여 준다
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class GuestProhibit(val displaysFlashMessage: Boolean = true)
