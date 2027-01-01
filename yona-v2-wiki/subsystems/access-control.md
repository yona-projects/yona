---
title: 접근 제어 (익명 검사, AccessControl)
type: subsystem
sources: [app/actions/AnonymousCheckAction.java:42-62, app/controllers/annotation/AnonymousCheck.java, app/utils/AccessControl.java]
updated: 2027-01-01
---

# 접근 제어

v1.6의 접근 제어는 두 겹이다. (1) 컨트롤러 액션에 붙은 애너테이션이 익명 사용자 여부를 검사하고, (2) `AccessControl.isAllowed(user, resource, operation)`가 리소스별 권한을 판단한다. 분석은 `~/yona-convert/yona-v1.6-wiki/web/security-and-access-control.md`를 본다.

## 구현된 부분: `@AnonymousCheck`

| 클래스 | 역할 |
|---|---|
| `dev.yona.web.access.AnonymousCheck` | 애너테이션. `requiresLogin`(기본 `false`), `displaysFlashMessage`(기본 `false`) |
| `dev.yona.web.access.AnonymousCheckStage` | 애너테이션 하나를 실행해 익명 사용자를 로그인 폼으로 보낸다. 실행 순서는 `AccessChainInterceptor`가 정하며(메서드에 붙은 것, 그다음 클래스에 붙은 것), 둘 다 붙었으면 둘 다 실행한다 |

규칙(v1.6 `AnonymousCheckAction`과 같다):

1. 사이트가 익명 접근을 막고 있거나(`yona.allows-anonymous-access=false`, v1.6 `application.allowsAnonymousAccess`) 애너테이션이 `requiresLogin=true`이고,
2. 현재 사용자가 익명이면,
3. `303`으로 `/users/loginform?redirectUrl=<요청 주소>`에 보낸다. `displaysFlashMessage=true`이면 flash 경고 `user.login.alert`를 함께 남긴다.

`redirectUrl`에는 요청 경로를 담고 GET이면 쿼리 문자열도 담아 전체를 인코딩한다(oauth-F7). v1.6은 `context.request().path()`를 써서 쿼리 문자열이 사라졌다.

검증: `AnonymousCheckTest`, `AnonymousCheckClosedSiteTest`. 테스트 전용 엔드포인트는 `src/test/kotlin/dev/yona/support/AnonymousCheckTestControllers.kt`에 있다.

## 구현된 부분: `AccessControl` (리소스별 권한)

`dev.yona.access` 패키지: `AccessControl`(서비스), `Resource`/`GlobalResource`/`ProjectResource`(검사 대상). 사용자 매개변수가 `null`이면 익명 사용자다(v1.6의 `User.anonymous`).

### 리소스 모델

`Resource(id, type, container, authorId)`와 `project`. 프로젝트에 속하지 않는 리소스(`GlobalResource`: 사용자, 조직, 프로젝트 자체, 라벨, 임시 첨부)는 프로젝트를 물으면 `UnsupportedOperationException`이다. 권한 검사는 엔티티를 직접 받지 않고 `(종류, 번호)`로 필요한 엔티티를 다시 조회한다(v1.6과 같다). 엔티티는 각자의 `asResource()`로 `Resource`가 된다.

### `isAllowed(user, resource, operation)` 평가 순서

1. 조직의 OAuth 앱 정책이 승인하지 않은 앱의 요청이면 그 조직의 리소스에서는 익명으로 본다(X-39, D-78).
2. 익명 접근을 막는 사이트(`yona.allows-anonymous-access=false`)에서 익명이면 거부.
3. 남이 쓴 이슈 초안과 거기 딸린 리소스는 사이트 관리자에게도 거부(A-688). 삭제(DELETE)는 이 규칙을 보지 않는다.
4. 사이트 관리자(`site_admin`에 있는 사용자)이면 허용.
5. 코드를 구성원에게만 연 프로젝트의 풀 리퀘스트, 리뷰 댓글과 스레드, 커밋, 커밋 댓글과 그 첨부는 프로젝트 구성원이나 직접 추가한 팀의 사람이 아니면 거부한다(A-764, `isCodeHidden`). 조직의 관리자와 구성원, "조직의 모든 프로젝트"로만 들어온 팀도 거부한다. **Git, Mercurial, Subversion, SSH, LFS로 받고 올리는 것도 같다**(D-168, `ResourceType.CODE`). 배포 키와 위키 저장소는 이 설정과 관계없다.
6. `GlobalResource`이면 전역 규칙, 아니면 프로젝트 규칙. 프로젝트가 없으면 `IllegalStateException`.

### 전역 리소스 규칙

| 대상 | 연산 | 조건 |
|---|---|---|
| ATTACHMENT(컨테이너가 USER) | 모두 | 컨테이너 사용자 본인 |
| PROJECT | READ | (공개 ∧ 게스트 아님) ∨ 멤버 ∨ 읽기 팀 ∨ 조직 관리자 ∨ 조직 구성원(공개/보호) |
| 프로젝트가 아닌 전역 리소스 | READ | 누구나 |
| PROJECT | WATCH | (공개 ∧ 비익명) ∨ 멤버 ∨ 읽기 팀 ∨ 조직 관리자 ∨ 조직 구성원(공개/보호) |
| PROJECT | LEAVE | 소유자가 아닌, 구성원으로 등록된 사람. 팀으로만 들어온 사람은 아니다 |
| USER, USER_AVATAR | UPDATE, DELETE | 본인 |
| PROJECT | UPDATE, DELETE | 프로젝트 매니저 또는 조직 관리자 |
| ORGANIZATION | UPDATE, DELETE | 조직 관리자 |
| 그 밖 | | 거부 |

### 프로젝트 리소스 규칙 (위에서부터 먼저 맞는 것이 이긴다)

1. PROJECT_TRANSFER는 ACCEPT만 허용한다. 받는 곳이 사용자면 그 본인, 조직이면 그 조직 관리자.
2. 코드를 구성원에게만 연 프로젝트에서 읽기 팀으로만 코드를 보는 사람은, 저장소, 풀 리퀘스트, 리뷰, 커밋과 그 첨부에 읽기와 구독과 자기 의견을 고치고 지우는 것만 허용(D-178). 그 밖에는 프로젝트 조직의 관리자는 허용. 브랜치와 태그의 삭제, 기본 브랜치의 변경, LFS 잠금의 강제 해제는 프로젝트의 권한과 함께 `AccessControl.canManageRefs`로 확인한다. 코드를 볼 수 없거나 읽기 팀으로만 보는 사람은 할 수 없다(I-564, I-570, I-571). 코드를 구성원에게만 연 프로젝트의 관리 권한은 등록된 매니저, 직접 추가한 관리 팀, 조직 관리자, 사이트 관리자의 것만 쓴다. 규칙 묶음의 우회, 이슈 템플릿, 남이 쓴 리뷰와 커밋 댓글의 삭제도 같다(I-632, I-657). 풀 리퀘스트가 보내는 브랜치를 바꾸려면 `canPush`가 있어야 한다(I-633). 저장소를 고치는 기능을 더할 때는 프로젝트의 `UPDATE`나 `DELETE`만 보지 말고 이것을 쓴다. 병합된 풀 리퀘스트의 보내는 브랜치는 `canManageFromBranch`가 판정하고 화면과 REST가 함께 쓴다(I-602, I-603). 위험 구역의 저장소 종류 변경과 다시 만들기는 예외이다(A-785).
3. CODE의 DELETE는 거부(R-09).
4. 프로젝트 매니저와 작성자(ISSUE_POST, ISSUE_COMMENT, NONISSUE_COMMENT, BOARD_POST, COMMIT_COMMENT, COMMENT_THREAD, REVIEW_COMMENT)는 허용. 작성자는 그 프로젝트에 접근할 수 있거나 그 이슈를 공유받은 동안만이다(A-724, v1.6에는 이 조건이 없다).
5. 작성자를 두는 위 일곱 종류의 DELETE는 여기서 끝난다. 매니저와 작성자가 아니면 거부한다(X-36, D-48).
6. 이슈 담당자(ISSUE_POST)는 그 프로젝트에 접근할 수 있으면 허용(A-724).
7. ISSUE_STATE, ISSUE_ASSIGNEE, ISSUE_MILESTONE, ATTACHMENT는 컨테이너를 따른다: READ는 컨테이너 READ 또는 공유자, UPDATE/DELETE는 컨테이너 UPDATE.
8. 연산별 기본 규칙:

| 연산 | 조건 |
|---|---|
| READ | (공개 ∧ 게스트 아님) ∨ 멤버 ∨ 읽기 팀 ∨ 이슈 공유자 ∨ 조직 구성원(공개/보호) |
| UPDATE | 멤버 ∨ 조직 구성원(공개/보호) |
| DELETE | 멤버, 단 CODE는 거부 |
| ACCEPT, CLOSE, REOPEN | 멤버 ∨ 조직 구성원(공개/보호) |
| WATCH | (공개 ∧ 비익명) ∨ 멤버 ∨ 읽기 팀 ∨ 조직 구성원(공개/보호) |
| 그 밖 | 거부 |

"멤버"는 역할과 무관하게 `project_user`에 행이 있거나 쓰기 이상의 팀에 있는 경우다(X-44). 코드를 구성원에게만 연 프로젝트의 코드는 `isCodeHidden`과 `canManageRefs`가 따로 판정한다. 이슈 공유자는 부모 이슈의 공유자도 포함하며, 이슈 댓글은 그 댓글의 이슈로 판단한다.

### 생성 권한

- `isGlobalResourceCreatable`: 로그인한 사용자.
- `isProjectResourceCreatable`: 익명 불가. 코드를 구성원에게만 연 프로젝트의 풀 리퀘스트, 리뷰 댓글, 커밋 댓글, 온라인 커밋은 코드를 볼 수 있는 사람만(D-168). 읽기 팀으로만 코드를 보는 사람은 댓글만(D-178). 그 밖은 사이트 관리자, 조직 관리자, 멤버, 조직 구성원(공개/보호)은 무엇이든. 비공개 프로젝트의 비멤버는 읽기 팀의 사람만 가능하다. 공개 프로젝트의 로그인 사용자와 읽기 팀의 사람은 ISSUE_POST, BOARD_POST, ISSUE_COMMENT, NONISSUE_COMMENT, FORK, COMMIT_COMMENT, REVIEW_COMMENT만.
- `isResourceCreatable(user, container, type)`: 남이 쓴 이슈 초안이거나 숨긴 코드에서 나온 것이면 거부하고, 컨테이너의 작성자, 담당자, 공유자는 허용. 작성자와 담당자는 프로젝트에 접근할 수 있을 때만이다(A-724). 아니면 컨테이너가 PROJECT이면 그 프로젝트, 프로젝트에 속한 리소스이면 `container.project`로 판단한다. 그 밖의 전역 리소스이면 로그인한 사용자에게 허용한다(R-08).

### v1.6 결함과 고친 부분

[refactoring-backlog.md](../refactoring-backlog.md)에 올렸던 결함이고 v2에서는 모두 고쳤다.

- R-08: 컨테이너가 프로젝트가 아닌 전역 리소스(예: USER)이면 v1.6은 `container.getProject()`가 예외를 던진다. v2는 프로젝트가 없는 것으로 보고 로그인 여부로 판단한다.
- R-09: v1.6은 프로젝트 매니저 판정이 "코드는 삭제할 수 없다" 규칙보다 먼저 평가되어 매니저가 코드도 삭제할 수 있다. v2는 코드 삭제를 먼저 거부한다.
- R-10: 존재하지 않는 이슈를 ISSUE_POST로 검사하면 v1.6은 담당자 조회에서 NullPointerException이다. v2는 담당자가 없는 것으로 본다.

검증: `AccessControlTest`, `AccessControlClosedSiteTest`.

## 코드를 구성원에게만 연 프로젝트의 관리

코드를 볼 수 없는 조직 관리자도 배포 키, 규칙 묶음, 웹훅을 다룬다(I-670, D-180). 배포 키를 더하면 코드를 받을 수 있지만, 이 사람은 자신을 프로젝트의 구성원으로 넣거나 이 설정을 끌 수도 있으므로 막아도 지켜지는 것이 없다. 코드를 조직 관리자에게도 숨겨야 하면 그 프로젝트를 다른 조직이나 개인에게 둔다.

## 이후 구현된 부분

컨트롤러 쪽 애너테이션(`@IsAllowed`, `@IsCreatable`, `@GuestProhibit`, `@SiteManagerOnly`)은 `AccessChainInterceptor`가 v1.6과 같은 순서로 실행한다([../web/project-checks.md](../web/project-checks.md)).

## 팀 권한 (X-44, 2026-12-31)

팀으로 얻은 권한은 `TeamAccess`가 구하고 `SessionPermissions`(한 사람), `MembershipConditions`(질의), `MembershipReader`(번호)가 등록된 구성원과 합친다. 쓰기는 구성원, 관리는 프로젝트 관리자와 같다. 팀은 권한을 올리기만 한다. 탈퇴, 구성원 목록, 새 커밋 알림은 등록된 구성원만 본다. 읽기 팀(`projectReader`)은 비공개 프로젝트에서 공개 프로젝트의 로그인 사용자와 같은 일을 하고 이슈의 담당자가 될 수 있다. 자세한 것은 [팀 단계 2 명세](../architecture/team-stage-2.md)와 [단계 3 명세](../architecture/team-stage-3.md)에 있다.
