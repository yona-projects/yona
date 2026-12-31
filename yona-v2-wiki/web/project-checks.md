---
title: 프로젝트 검사 애너테이션 (IsAllowed, IsCreatable 등)
type: web
sources: [app/actions/AbstractProjectCheckAction.java, app/actions/IsAllowedAction.java, app/actions/IsCreatableAction.java, app/actions/IsOnlyGitAvailableAction.java, app/actions/CodeAccessCheckAction.java, app/actions/DefaultProjectCheckAction.java, app/actions/NullProjectCheckAction.java, app/actions/GuestProhibitAction.java, app/models/resource/Resource.java:226-247, app/utils/PathVariable.java, ../yona-v1.6-wiki/web/actions-and-annotations.md]
updated: 2027-01-01
---

# 프로젝트 검사 애너테이션

v1.6은 Play의 action composition(`@With(...Action.class)`)으로 컨트롤러 앞에서 권한을 검사했다. v2는 애너테이션과 하나의 `HandlerInterceptor`(`AccessChainInterceptor`)로 옮겼다. 인터셉터는 실행 순서를 정하고, 검사 하나하나는 `ProjectCheckStage`(프로젝트 검사)와 `AnonymousCheckStage`(`@AnonymousCheck`)가 한다. `@AnonymousCheck`는 [../subsystems/access-control.md](../subsystems/access-control.md)에 있다.

## 애너테이션

| 애너테이션 | 속성 | 하는 일 | v1.6 |
|---|---|---|---|
| `@IsAllowed(연산, resourceType=PROJECT)` | | 프로젝트를 찾고 읽기 권한을 확인한 뒤, URL에서 대상 리소스를 찾아 연산이 허용되는지 검사 | `IsAllowedAction` |
| `@IsCreatable(리소스종류)` | | 프로젝트 안에 그 종류를 만들 권한 검사. 리소스를 식별하지 않아 API 경로에서도 쓴다 | `IsCreatableAction` |
| `@RequiresVcs(기능)` | | 프로젝트의 저장소 종류가 그 기능(`VcsCapability`)을 지원하지 않으면 400 `error.badrequest.only.available.for.git` | `IsOnlyGitAvailableAction`(Git만 허용) |
| `@DefaultProjectCheck` | | 프로젝트 존재와 읽기 권한만 검사 | `DefaultProjectCheckAction` |
| `@NullProjectCheck` | | 프로젝트가 있는지 검사한다. 프로젝트와, 주소가 가리키는 이슈나 게시글을 모두 읽을 수 없으면 없는 프로젝트와 같게 답한다. 그 밖의 권한은 컨트롤러가 본다. v1.6은 존재만 검사했다 | `NullProjectCheckAction` |
| `@CodeAccessCheck` | | 코드 열람이 구성원 전용인 프로젝트에서 코드를 볼 수 있는 사람(구성원, 직접 추가한 팀의 사람, 사이트 관리자)이 아니면 막는다 | `CodeAccessCheckAction` |
| `@GuestProhibit(displaysFlashMessage=true)` | | 게스트 계정을 홈으로 보내고 `error.forbidden.or.not.allowed` 안내를 남긴다 | `GuestProhibitAction` |

모두 메서드 또는 클래스에 붙일 수 있고, 둘 다 붙어 있으면 메서드의 것을 먼저 실행하고 클래스의 것도 실행한다.

## 처리 흐름

1. 메서드에 붙은 애너테이션을 소스에 적힌 순서대로, 그다음 클래스에 붙은 것을 같은 순서로 하나씩 실행한다(Play 2.3의 실행 순서). 하나가 실패하면 거기서 끝난다.
2. `@GuestProhibit`: 게스트이면 `303`으로 `/`.
3. `@NullProjectCheck`: 프로젝트가 있고 프로젝트나 대상 글을 읽을 수 있는지 확인한다.
4. 그 밖의 프로젝트 검사는 저마다 프로젝트를 찾고 읽기 권한을 확인한 뒤 자기 검사를 한다. 같은 요청에서 읽기 권한 확인은 한 번만 계산한다.
5. 3번과 4번은 프로젝트 설정에서 이슈나 마일스톤 메뉴를 껐으면 그 주소를 404로 막는다. 라벨 관리(`issue/label...`)와 외부 REST는 여기서 막지 않는다. v1.6은 메뉴만 숨겼다(issue-F24).

### 프로젝트를 찾는 규칙

- 경로의 첫 두 구간이 소유자와 프로젝트 이름이다.
- API 경로(`/-_-api/v1/owners/<소유자>/projects/<이름>/...`)는 `owners`와 `projects` 다음 구간을 읽는다(`이름/값` 쌍으로 짝지음, v1.6 `PathVariable`).
- 이전 이름으로도 찾지만 **리다이렉트하지 않는다.** v1.6 위키(`actions-and-annotations.md`)는 "이전 위치면 `RedirectUtil.redirect`"라고 적었지만, 실제 코드에서는 `Project.findByOwnerAndProjectName`이 이미 이전 위치까지 찾으므로 검사 액션의 리다이렉트 분기에 도달하지 않는다(`Project.java:161-177`). v2는 코드의 실제 동작을 따른다.

### 실패했을 때의 응답

| 상황 | 익명 | 로그인한 사용자 |
|---|---|---|
| 프로젝트가 없음 | 로그인 화면을 `403`으로, 문서 제목은 `error.fobidden`(v1.6 오타 그대로), 로그인 뒤 돌아올 주소는 요청 경로, 안내 `failed`(`error.auth.unauthorized.waringMessage`) | 일반 404 화면을 `403`으로, 문구 `error.forbidden.or.notfound` |
| 읽기 권한 없음 | 위와 같음 | 일반 403 화면, 문구 `error.forbidden.or.notfound` |
| `@CodeAccessCheck` 실패 | 로그인 화면 `403`(안내 없음) | 일반 403 화면 |
| `@IsAllowed` 대상 없음 | 프로젝트 안의 404 화면(`error.notfound.<종류>`) | 같음 |
| `@IsAllowed`, `@IsCreatable` 거부 | 프로젝트 안의 403 화면 | 같음 |
| `@RequiresVcs` 실패 | 일반 400 화면 | 같음 |

존재하지 않는 프로젝트와 접근할 수 없는 프로젝트를 구별하지 못하게 하려고 둘 다 403을 쓴다. 외부 REST(`/-_-api/v1`)는 화면 대신 JSON으로 답하고 `failed` 안내를 심지 않는다.

## URL로 리소스 찾기 (`ProjectResourceLocator`)

`@IsAllowed(resourceType=X)`가 대상을 찾는 위치다(0부터 센 경로 구간, 0=소유자, 1=프로젝트).

| 종류 | 위치 | 조회 |
|---|---|---|
| `PROJECT` | | 이미 찾은 프로젝트 |
| `MILESTONE` | 3 | 번호(`id`)로, 프로젝트와 무관하게 |
| `BOARD_POST` | 3 | 프로젝트 안의 번호 |
| `ISSUE_POST` | 3 | 프로젝트 안의 번호 |
| `PULL_REQUEST` | 3 | 받는 프로젝트와 번호 |
| `ISSUE_LABEL` | 4 | 번호(`id`)로, 프로젝트와 무관하게 |
| `COMMIT_COMMENT` | 5 | 번호(`id`)로, 프로젝트와 무관하게 |
| `ISSUE_LABEL_CATEGORY` | 5 | 번호(`id`)로, 프로젝트와 무관하게 |
| 그 밖 | | 지원하지 않음(오류, 500) |

따라서 종류에 따라 붙일 수 있는 URL 모양이 정해져 있다. 엔티티를 `Resource`로 바꾸는 함수는 `dev.yona.access.EntityResources.kt`에 있다.

## 식별자 처리에서 v1.6과 다른 부분

- R-12: 마일스톤, 이슈 라벨, 라벨 분류, 커밋 코멘트는 번호만으로 찾기 때문에 다른 프로젝트의 것도 이 프로젝트의 경로에서 찾아진다. 권한 검사는 찾은 리소스가 속한 프로젝트 기준으로 이루어지므로 권한을 우회하지는 못하지만, 경로의 프로젝트와 리소스의 프로젝트가 달라도 이 검사는 통과한다. v2는 마일스톤, 라벨, 라벨 분류의 컨트롤러가 경로의 프로젝트와 다르면 404로 막는다.
- 숫자가 아닌 식별자 구간은 v1.6에서 `NumberFormatException`으로 500이었다. v2는 대상이 없는 것으로 보아 404이다(R-12).

## 구현 방식의 차이

v1.6 액션은 컨트롤러를 부르지 않고 `Result`를 곧바로 돌려줬다. v2 인터셉터는 화면을 `ViewResultException`에 담아 던지고, `GlobalErrorHandler`가 공통 모델을 채워 그린다. 화면이 직접 채운 값(같은 응답에서 바로 보이는 `failed` 안내 등)은 덮어쓰지 않는다.

## 검증

`ProjectChecksTest`. 테스트 전용 엔드포인트는 `src/test/kotlin/dev/yona/support/ProjectCheckTestControllers.kt`에 있다.
