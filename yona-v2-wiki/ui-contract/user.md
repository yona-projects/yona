---
title: 사용자 영역 화면 계약 1 - 사용자 페이지, 프로필 설정, 이메일, 알림, 내 파일
type: ui-contract
sources:
  - src/main/resources/templates/user/view.html
  - src/main/resources/templates/user/partial-issues.html
  - src/main/resources/templates/user/partial-projectlist.html
  - src/main/resources/templates/user/partial-pull-requests.html
  - src/main/resources/templates/user/files.html
  - src/main/resources/templates/user/edit.html
  - src/main/resources/templates/user/edit-password.html
  - src/main/resources/templates/user/edit-emails.html
  - src/main/resources/templates/user/confirm-email.html
  - src/main/resources/templates/user/edit-notifications.html
  - src/main/resources/templates/user/edit-audit.html
  - src/main/resources/templates/user/partial-edit-tabmenu.html
  - src/main/kotlin/dev/yona/web/user/UserPageController.kt
  - src/main/kotlin/dev/yona/web/user/UserPageAssembler.kt
  - src/main/kotlin/dev/yona/domain/user/RecentActivityQueries.kt
  - src/main/kotlin/dev/yona/web/user/UserFilesController.kt
  - src/main/kotlin/dev/yona/web/user/UserLeaveController.kt
  - src/main/kotlin/dev/yona/web/user/AccountController.kt
  - src/main/kotlin/dev/yona/web/user/PasswordConfirmation.kt
  - src/main/kotlin/dev/yona/domain/user/PasswordPolicy.kt
  - src/main/kotlin/dev/yona/web/user/UserMenuController.kt
  - src/main/kotlin/dev/yona/web/audit/AuditControllers.kt
  - src/main/kotlin/dev/yona/domain/user/AccountService.kt
  - src/main/resources/static/assets/javascripts/esm/service/user.View.js
  - src/main/resources/static/assets/javascripts/esm/service/user.Setting.js
  - src/main/resources/static/assets/javascripts/esm/service/user.NotificationProjects.js
  - src/main/resources/static/assets/javascripts/esm/Request.js
updated: 2026-12-29
---

# 사용자 영역 화면 계약 1: 사용자 페이지, 프로필 설정, 이메일, 알림, 내 파일

> 실패 문구의 표는 요청이 서버의 처리기에 닿은 경우이다. 화면을 연 뒤 세션이 끝났거나 2단계 인증이 의무가 되어 요청이 로그인 화면이나 2단계 인증 설정 화면으로 넘어갔으면, 표의 상태별 문구 대신 그 까닭(`user.login.alert`, `twoFactor.enforced`)을 보인다. `error.failedTo`처럼 상태를 함께 적는 문구에는 상태 자리에 401이나 403과 그 까닭이 들어가고, `data-request-method` 단추는 새로 고친 화면에 서버의 안내가 보인다. 후보 검색과 주기 갱신은 알리지 않는다. 규칙은 [shell-scripts.md](shell-scripts.md) 3.1절과 3.2절에 있다(A-768).

로그인, 가입, 2단계 인증, 키, 토큰은 [user-security.md](user-security.md), OAuth와 기기 승인은 [oauth.md](oauth.md). 이미 있는 글 `web/user-page.md`, `web/account.md`, `web/user-menu.md`, `web/my-issues.md`는 다시 쓰지 않는다. 줄임말 `T/`, `K/`, `J/`, `M/`, `TT/`는 user-security.md와 같다(`T/`=`src/main/resources/templates/`, `K/`=`src/main/kotlin/dev/yona/`, `J/`=`src/main/resources/static/assets/javascripts/`, `M/`=`src/main/resources/`, `TT/`=`src/test/kotlin/dev/yona/`).

## 1. 영역 요약

| 템플릿 | URL | 컨트롤러 | 용도 |
|---|---|---|---|
| `user/view.html` | `GET /{user}?daysAgo=&selected=` | `K/web/user/UserPageController.kt` | 사용자 페이지(프로필 + 최근 이슈, 풀 리퀘스트, 프로젝트) |
| `user/partial-issues.html` | (조각 `issueRow(row)`) | `K/web/user/UserPageAssembler.kt` | 이슈 한 줄 |
| `user/partial-pull-requests.html` | (조각 `pullRequestRow(pull)`) | `UserPageAssembler.kt` | 풀 리퀘스트 한 줄 |
| `user/partial-projectlist.html` | (조각 `projectRow(project)`) | `UserPageAssembler.kt` | 프로젝트 한 줄 |
| `user/files.html` | `GET /user/files?filter=&pageNum=` | `K/web/user/UserFilesController.kt` | 내 첨부 파일 |
| `user/edit.html` | `GET /user/editform`, `GET,POST /user/editform/profile`, 오류 시 `POST /user/edit` 400과 `POST /user/resetPassword` 400, 429 | `K/web/user/AccountController.kt` | 프로필 설정(이름, 이메일, 아바타) |
| `user/edit-password.html` | `GET,POST /user/editform/password` | `AccountController.kt` | 비밀번호 변경 |
| `user/edit-emails.html` | `GET,POST /user/editform/emails` | `AccountController.kt` | 보조 이메일 |
| `user/confirm-email.html` | `GET /user/email/confirm/{emailId}/{token}` | `AccountController.kt` | 이메일 확인 메일의 링크를 열었을 때의 확인 화면(v1.6에 없음, D-166) |
| `user/edit-notifications.html` | `GET,POST /user/editform/notifications` | `AccountController.kt` | 프로젝트별 알림 종류 켜고 끄기 |
| `user/edit-audit.html` | `GET /user/editform/audit` | `K/web/audit/AuditControllers.kt` | 내 보안 기록 |
| `user/partial-edit-tabmenu.html` | (조각 `tabmenu(tabId)`) | 설정 화면 전부가 포함 | 내 설정 사이드바(v1.6의 탭 줄을 대신한다, D-141) |

사용자 메뉴(`/user/usermenuTabContentList`, `/user/sidebar`)와 내 이슈(`/user/issues`)는 이 영역 템플릿이 아니라 `index/usermenu-tab-content-list.html`, `layout/layout-framed.html`, 이슈 영역 템플릿이 그리므로 6절에서 컨트롤러 규칙만 요약한다.

## 2. 사용자 페이지 `user/view.html`

### 2.1 개요

`GET /{user}`(`UserPageController.kt`, 클래스에 `@AnonymousCheck`, 곧 사이트가 익명 접근을 막았을 때만 로그인 요구). 처리 순서:

1. `{user}`가 조직 이름(대소문자 무시)이면 `303`으로 조직 페이지로 이동.
2. 사용자를 로그인 ID(대소문자 무시)로 찾고 없으면 `404`(`user.notExists.name`).
3. `daysAgo`를 정한다: 파라미터가 `0`(기본값)이면 쿠키 `daysAgo`(정수), 쿠키가 없거나 정수가 아니면 14이다. 음수는 1이고 365(`MAX_DAYS_AGO`)를 넘으면 365로 자르며 화면에 알린다. 쿼리로 받은 값과 고친 쿠키 값은 쿠키에 저장한다(`Path=/`, HttpOnly, 세션 쿠키). 사용자를 먼저 찾으므로 404 응답에는 쿠키가 없다(R-48-4).
4. 모델: `profile`(`UserProfileView`), `activity`(`UserActivity`), `daysAgo`, `maxDaysAgo`(365), `daysAgoLimited`(잘렸는지), `maxItems`(200), `selected`(기본 `issues`), `showStream`(`viewer?.isGuest != true`), `openIssueCount`, `closedIssueCount`.

`properties.hideProjectListing`이고 비로그인이면 `activity`가 빈 목록 세 개이다(`UserPageAssembler.kt`).

### 2.2 데이터 규칙(서버)

- 프로젝트: 이 사용자가 멤버인 프로젝트 중 보는 사람이 `READ` 가능한 것만, 최근 푸시 내림차순(푸시가 없으면 뒤, 이름순)(`UserPageAssembler.kt`). 소유자가 이 사용자인 것(`personalProjects`)과 나머지(`joinedProjects`)로 나눈다(A-684).
- 이슈: 최근 `daysAgo`일(오늘 0시 기준 달력 N일 전 0시부터) 안에 갱신된 이슈 가운데 이 사용자가 작성했거나 담당한 것 중 읽을 수 있는 것. 최근 갱신 순으로 200개(`MAX_ITEMS`)까지이고 더 있으면 `issuesTruncated`이다(`RecentActivityQueries.kt`). 초안(`isDraft` 또는 상태 `DRAFT`)은 작성자 본인의 것이어도 모두 뺀다(R-48-1, `user-F10`). 건수 배지와 목록의 합이 맞게 하기 위함이며 초안은 프로젝트의 초안 목록에서 본다.
- 풀 리퀘스트: 같은 기간에 갱신된 열린 것 가운데 이 사용자가 기여자인 것 중 읽을 수 있는 것. 닫힌 것과 병합된 것은 빠진다(R-48-3). 코드를 구성원에게만 연 프로젝트의 것은 구성원에게만 보인다. 200개까지이고 더 있으면 `pullRequestsTruncated`이다.
- 프로필: 이메일은 `properties.showUserEmail`일 때만, 아바타 256px, `since`는 `MMM dd, yyyy`(US 로캘), `ownPage`는 보는 사람의 로그인 ID와 같을 때, `locked`는 상태 `LOCKED`만(삭제된 사용자에는 붙지 않음), `siteManager`는 사이트 관리자 여부.

### 2.3 레이아웃 계약

- 머리(`site-breadcrumb-inner h3`)에 사용자 이름(`T/user/view.html`). `layout/site-layout`의 제목은 로그인 ID, 메뉴 `'USER'`.
- 본문 `section.user-box`는 왼쪽 `user-info-box`(아바타 배경 이미지 `.whoami-wrap`(인라인 `background-image:url('...')`의 주소는 `@{...}`로 컨텍스트 경로가 붙는다, `T/user/view.html`), 게스트면 `OUR GUEST` 표시, 영문 이름, `@로그인ID`, 이메일, 본인 페이지면 프로필 수정 단추, `SITE ADMIN` 배지, `BLOCKED` 배지, 가입일)와 오른쪽 `user-stream-box`로 구성된다. 폭 고정 값은 템플릿에 없고 CSS 담당이다.
- `showStream`이 거짓(게스트 사용자가 보는 경우)이면 `user-stream-box` 안이 비어 탭과 목록이 모두 사라진다. 여기서 "게스트"는 **보는 사람**이다. 페이지 주인의 게스트 표시는 `profile.guest`로 따로 나온다.
- 기간이 365일로 잘리면 탭 위에 안내 `#daysAgoLimited`(`userinfo.daysAgo.limited`)가 있다.
- 탭 3개: 이슈(`#issues`), 풀 리퀘스트(`#pullRequests`), 프로젝트(`#projects`). `selected` 값이 일치하는 탭이 `active`이고, 각 탭 제목 옆에 건수 배지(비어 있지 않을 때만). 이슈나 풀 리퀘스트가 200개를 넘으면 배지가 `200+`이고 탭 안에 안내(`.activity-truncated`, `userinfo.activity.truncated`)가 있다. 이슈 탭 안에는 하위 탭 열림(`#openIssues`, 기본 활성), 닫힘(`#closedIssues`)과 각 건수 배지(`openIssueCount`, `closedIssueCount`, 0이어도 보임)가 있다. 프로젝트 탭 안에는 하위 탭 개인 프로젝트(`#personalProjects`)와 참여 중인 프로젝트(`#joinedProjects`)와 각 건수 배지가 있다. 개인 프로젝트가 있으면 그것을, 없고 참여 중인 것만 있으면 참여 중을 먼저 연다(A-684).
- 빈 상태: 이슈 열림/닫힘 0건이면 `userinfo.daysAgo.prefix` + `issue.is.empty`, 풀 리퀘스트 0건이면 `...prefix` + `pullRequest.is.empty`, 프로젝트는 하위 탭마다 0건이면 `project.is.empty`. 이슈는 `row.open`/`row.closed`로 나뉘고 초안(`DRAFT`)은 어느 쪽에도 들어가지 않는다(상태 `OPEN`과 `CLOSED`만 구분, `UserPageAssembler.kt`). 초안은 `activity.issues`에서 이미 빠지므로(2.2절) 이슈 탭의 건수 배지와 두 목록의 합이 같다.
- 반응형: 이슈 행의 작성자와 담당자 칸은 `hide-in-mobile`(`@media (max-width: 720px)`에서 `display:none`, `app/assets/stylesheets/scss/_responsive.scss`), 대신 meta 칸에 `show-in-mobile` 담당자가 보인다(`T/user/partial-issues.html`). 두 칼럼 모드 체크박스도 `hide-in-mobile`.

### 2.4 동작 요소

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 프로필 수정 단추 | 링크 | `profile.ownPage` | 이동 | `GET /user/editform` | 프로필 설정 | 로그인 | `T/user/view.html` |
| 며칠 전 입력(`#daysAgoBtn`) | number(1~365) | `showStream` | Enter(`keypress`)에서만 동작: 주소를 `?daysAgo=값&selected=탭&groups=...`로 바꿔 이동 | `GET /{user}?daysAgo=&selected=` | 쿠키 `daysAgo` 갱신 | `/{user}`와 같음 | `view.html`, `user.View.js` |
| 탭 링크 3개와 하위 탭 4개 | 링크 | `showStream` | Bootstrap 탭 전환(`data-bs-toggle=tab`), 서버 요청 없음 | 없음 | | | `view.html` |
| 두 칼럼 모드 체크박스(`#two-column-mode`) | 체크박스 | `showStream`, PC 폭 | 켜면 목록의 제목 링크가 오른쪽 오프캔버스(`#pageslide`)로 열림 | 없음(`localStorage.useTwoColumnMode`) | | | `T/common/two-column-mode-checkbox-area.html`, `J/esm/service/twoColumnMode.js` |
| 하위 이슈 보기 체크박스(`#toggle-show-subtasks`) | 체크박스 | 이슈 탭 | 하위 이슈 보임 토글 | 없음(`localStorage.showSubtasksAlways`) | | | `T/common/show-subtasks-checkbox.html`, `J/esm/service/showSubtask.js` |
| 이슈 행(`li.post-item`) | 행 | | 클릭하면 그 행의 `.child-issue-list`가 보인다(제목 링크 클릭은 전파를 막아 영향 없음) | 없음 | | | `user.View.js` |
| 이슈 제목 링크, 프로젝트 링크, 작성자, 담당자, 라벨, 마일스톤, 댓글 수, 추천 수, 상위 이슈 링크 | 링크 | 데이터에 따라 | 이동 | `GET /{owner}/{project}/issue/{n}`, `/{owner}/{project}`, `/{loginId}`, `/{owner}/{project}/issues?state=&labelIds=`, `/{owner}/{project}/milestone/{id}` 등 | 각 화면 | 각 화면의 권한 | `partial-issues.html` |
| 풀 리퀘스트 행 링크 | 링크 | 데이터에 따라 | 이동 | `GET /{owner}/{project}/pullRequest/{n}`, `...#comments` 등 | | | `partial-pull-requests.html` |
| 프로젝트 행의 `watch`/`unwatch` 단추(`.watchBtn`) | 링크(`a`) | `project.showWatchButton`(= 보는 사람이 프로젝트 소유자가 아님, **비로그인 포함**)이고, 구독 중이면 `unwatch`, 구독 중이 아니고 `publicScope`이면 `watch` | 클릭하면 기본 이동을 막고 Ajax `POST`, 성공하면 페이지 새로고침, 실패하면 `$yona.notify(error.failedTo(...))` | `POST /{owner}/{project}/watch` 또는 `/unwatch` | 성공 `200`(본문 없음), 읽기 권한 없음과 프로젝트 없음 `403`. 비로그인이면 단추에 `data-login="required"`가 있어 요청하지 않고 로그인 창을 연다. 화면을 연 뒤 세션이 끝났으면 `303` 로그인 화면이고 스크립트가 401 실패로 알린다(A-768) | 클래스에 `@AnonymousCheck(requiresLogin=true)`, 메서드에 `@IsAllowed(READ)`(`K/web/project/WatchProjectController.kt`) | `partial-projectlist.html`, `user.View.js` |
| 프로젝트 "탈퇴"(`a.leaveProject`) | 링크 | `project.canLeave`(= 페이지 주인이 프로젝트 소유자가 아니고, 페이지 주인과 보는 사람이 같음) | `confirm(userinfo.leaveProject.confirm, 프로젝트명)` 뒤, 숨은 `<form method=post>`을 만들어 `data-leave-url`로 제출 | `POST /info/leave/{owner}/{project}` | 성공 `303 /{loginId}?daysAgo=14&selected=projects`, 프로젝트 없음 `404`, 권한 없음 `403` | `Operation.LEAVE`: 프로젝트 멤버이고 소유자가 아닐 때(사이트 관리자는 `isAllowed`가 항상 참이라 통과하지만 `removeMember`가 의미 있는지는 별개) | `partial-projectlist.html`, `user.View.js`, `K/web/user/UserLeaveController.kt`, `K/access/AccessControl.kt` |
| 프로젝트 이름(참여 중인 프로젝트는 `소유자 / 이름`), 로고, 원본 프로젝트, 소유자 링크 | 링크 | 데이터에 따라 | 이동 | `GET /{owner}/{project}`, `/{owner}` | | | `partial-projectlist.html` |

### 2.5 스크립트와 저장소

모듈 `twoColumnMode.js`, `showSubtask.js`, `user.View.js`(`$yona.loadModule("user.View", {sTabSelected: selected})`, `view.html`). 읽고 쓰는 값: `localStorage.useTwoColumnMode`, `localStorage.showSubtasksAlways`, 쿠키 `daysAgo`(서버가 쓴다). 폴링과 지연 로딩 없음. 위쪽 탭 링크(`a[data-bs-toggle=tab]`)마다 Bootstrap의 `shown.bs.tab`을 들어(`user.View.js`), 보인 탭의 `href`가 `issues`, `pullRequests`, `projects`, `postings` 중 하나이면 지금 탭으로 기억하고(`_onShownTab`) 곧바로 `history.replaceState`로 주소를 `?daysAgo=<입력란 값>&selected=<탭>`(주소에 `groups`가 있으면 그대로 이어 붙임)으로 바꾼다(`_rememberCurrentTab`, `_getTabQueryString`). 하위 탭 `openIssues`, `closedIssues`, `personalProjects`, `joinedProjects`는 무시한다. 며칠 전 입력에서 Enter를 누르면 기억한 지금 탭으로 이동하므로 보던 탭이 유지된다(`user-F4`). 처음 값은 서버가 넘긴 `selected`이다(`view.html`).

### 2.6 단축키

이 화면 범위의 단축키 없음. 두 칼럼 모드가 켜져 있으면 제목 링크 클릭이 오프캔버스를 열고 `history.pushState`로 주소를 바꾼다(`twoColumnMode.js`). 전역 키는 `common` 담당.

### 2.7 팝업, 툴팁, 오류

`data-bs-toggle="tooltip"` 툴팁(프로젝트명, 작성자, 마일스톤, 마감일), 확인창 `confirm`(탈퇴). 서버 오류: 없는 사용자 `404`, 읽기 불가 프로젝트는 목록에서 빠진다(오류 아님).

### 2.8 권한 행렬

| 기능 | 비로그인 | 로그인 | 본인 페이지 | 사이트 관리자 | 서버 규칙 |
|---|---|---|---|---|---|
| 페이지 열람 | 익명 접근 허용 사이트면 가능 | 가능 | | 가능 | `@AnonymousCheck`(기본 `requiresLogin=false`) |
| 활동 목록 | 읽을 수 있는 프로젝트의 것만(`hideProjectListing`이면 빈 목록) | 같음 | 같음 | 모두 읽을 수 있음 | `accessControl.isAllowed(viewer, project, READ)` |
| 프로필 수정 단추 | 안 보임 | 안 보임 | 보임 | 안 보임 | 서버는 `/user/editform`이 본인 것만 다룬다 |
| 탈퇴 단추 | 안 보임 | 안 보임 | 보임(소유자가 아닌 프로젝트만) | 안 보임 | 서버는 `LEAVE`로 따로 검사 |
| 구독 단추 | 보임(누르면 로그인 창) | 보임 | 소유 프로젝트는 숨김 | 같음 | 서버는 로그인과 `READ`를 검사 |

시험: `TT/web/user/UserPageTest.kt`, `UserLeaveTest.kt`.

## 3. 내 설정 사이드바 `user/partial-edit-tabmenu.html`

`tabmenu(tabId)`: v1.6의 가로 탭 줄을 사이드바(`shell/sidebar`)로 바꾼 것이다(D-141). 항목은 `K/web/shell/ShellNav.kt`의 `userSettings`가 정하고 넘긴 `tabId`의 항목이 활성이다. 항목 이름이 `tabId`와 같다.

| 항목(보이는 순서) | 링크 | `tabId` |
|---|---|---|
| 프로필 수정 | `/user/editform` | `profile` |
| 비밀번호 변경 | `/user/editform/password` | `password` |
| 이메일 | `/user/editform/emails` | `emails` |
| 연결된 계정 | `/user/editform/linked-accounts` | `linked-accounts` |
| 알림 | `/user/editform/notifications` | `notifications` |
| 토큰 | `/user/editform/token` | `token` |
| SSH | `/user/editform/ssh` | `ssh` |
| GPG | `/user/editform/gpg` | `gpg` |
| 2단계 인증 | `/user/editform/two-factor` | `two-factor` |
| 보안 기록 | `/user/editform/audit` | `audit` |
| OAuth 앱 | `/user/editform/oauth-apps` | `oauth-apps` |

OAuth 앱 항목은 사이트가 사용자의 앱 만들기를 켜 두었을 때만 보이고(`oauthUserAppsEnabled`), 나머지 10개는 늘 보인다. 경로 라우팅: `K/web/user/AccountController.kt`의 `@RequestMapping("/user/editform/{tabId}")`는 `password`, `emails`, `token`, `profile`, `notifications`만 처리하고 그 밖의 `tabId`는 `404` 화면이다(v1.6은 예외로 `500`이었다, R-162). `gpg`, `ssh`, `two-factor`, `oauth-apps`, `linked-accounts`, `audit`은 더 구체적인 매핑이 우선해 각자의 컨트롤러가 받는다(`user-F5`). 모든 설정 컨트롤러는 `@AnonymousCheck(requiresLogin=true, displaysFlashMessage=true)`로 비로그인을 `303 /users/loginform?redirectUrl=<경로>`+flash `user.login.alert`로 보낸다(`K/web/access/AnonymousCheckStage.kt`).

## 4. 프로필 설정 `user/edit.html`

### 4.1 개요

`GET /user/editform`(`AccountController.kt`)과 `GET,POST /user/editform/profile`. 모델 `title`(로그인 ID), `tabId=profile`, `account`(`AccountView`: loginId, name(HTML 정리본), rawName, email, avatarUrl80, avatarUrl256).

### 4.2 레이아웃

머리 `userinfo.accountSetting`, 사이드바, 본문(`.shell-main`)의 왼쪽 기본 정보 폼 `#frmBasic`(float-start), 오른쪽 `#frmAvatar`(왼쪽 여백 50px + 왼쪽 테두리 `1px solid #ddd`, 아바타 128px 고정 `max-width:none`(아바타 `img`의 `src`는 `@{...}`로 컨텍스트 경로가 붙는다, `T/user/edit.html`), 업로드 진행 막대 `.upload-progress.avatar`), 아래 `reset-user-visited-list`, 자르기 모달 `#avatarCropWrap`(정적 백드롭, 이미지 최대 폭 500px)(`T/user/edit.html`). 스크립트 `lib/cropperjs/cropper.js`(Cropper.js 2)와 `user.Setting.js`.

### 4.3 동작 요소

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 로그인 ID | 읽기 전용 입력 | | 표시 | | | | `edit.html` |
| 이름 `name` | 입력 | | | `POST /user/edit` 필드 `name` | | | |
| 이메일 `email` | `type=email` | | 바꾸면 확인 메일을 보내고 링크의 화면에서 확인을 누른 뒤에 바뀐다(D-165, D-166) | 필드 `email` | | | `edit.html` |
| 프로필 수정 단추 | submit | | 제출(`data-submit-once`라 두 번 보내지 않는다) | `POST /user/edit` 필드 `name`, `email` | 성공 `303 /{loginId}?daysAgo=14&selected=projects`. 확인이 필요한 새 이메일이면 flash 안내 `user.email.changeRequested`. 실패 `400`으로 이 화면에 flash 경고. 비로그인 `303` 로그인 | 본인(세션 사용자)만 수정, 대상 id 파라미터 없음 | `AccountController.kt` |
| 아바타 파일(`#avatarFile`) | 파일 입력 | | 선택하면 업로드 → 자르기 모달 | `POST /files`(파일 업로더, `T/common/scripts.html`) | 응답 `{id,url,mimeType,...}` | 로그인 | `user.Setting.js` |
| 자르기 모달 "저장"(`.btnSubmitCrop`) | 단추 | 모달 열림 | 선택 영역을 128x128 PNG로 만들어 업로드, 끝나면 `#frmAvatar`에 `avatarId` 숨은 입력을 더해 제출 | `POST /files`, 그다음 `POST /user/edit` 필드 `name`(raw), `email`, `avatarId` | 성공 `303 /{loginId}?daysAgo=14&selected=projects` | | `user.Setting.js` |
| 모달 "취소" | 단추 | | `data-bs-dismiss=modal`, 모달이 닫히면 자르기 상자 제거 | 없음 | | | `user.Setting.js` |
| 방문 프로젝트 목록 초기화 | submit | | 제출(확인창 없음) | `POST /user/resetVisitedList` | `303 /user/editform`+flash 정보 `userinfo.reset.visited.project.list.done` | 메서드에 `@AnonymousCheck`가 없고 `currentUser`가 없으면 아무것도 지우지 않고 같은 `303`(그 뒤 설정 화면이 로그인으로 보냄) | `AccountController.kt` |

서버 검사(`K/domain/user/AccountService.kt`): 정화한 이름이 255자를 넘으면 `user.name.tooLong`(`AccountController.kt`). 이메일이 비었거나 형식이 틀리거나 255자를 넘으면 `user.wrongEmail.alert`. 현재 이메일과 다르고 다른 사용자가 이미 쓰는 이메일(주 이메일 또는 확인된 보조 이메일)이면 `user.email.duplicate`. `avatarId`가 있으면 이미지 MIME이어야 하고(아니면 아바타를 무시하고 진행), 크기 1,024,000바이트 초과면 `user.avatar.fileSizeAlert`, 업로더가 본인이 아니면 `user.avatar.uploadError`. 이름은 `HtmlSanitizer.sanitizeName`으로 정화해 저장한다(`<`가 든 이름만 `defaultSanitize`를 거친다). 이미 확인한 자기 보조 이메일, 연결된 SSO가 확인한 주소, 대소문자만 다른 주소는 바로 바꾼다. 그 밖의 새 이메일은 다른 사용자의 같은 미확인 보조 이메일을 지우고 자기 미확인 보조 이메일로 추가한 뒤 확인 메일을 보낸다(D-165). 이때 메일 서버가 없으면 `user.email.cannotConfirm`으로 거부한다. 거부하면 이름과 아바타도 저장하지 않는다. 이름이 바뀌면(또는 이메일의 대소문자만 바뀌면) 감사 `account.profile_changed`에 전후 값을 남기고, 새 이메일은 `account.email_added`, 확인을 누를 때 `account.email_confirmed`와 `account.email_main_changed`로 남긴다. 아바타 크기 제한은 클라이언트 업로드 단계에는 없어 제출 후 `400`으로 나타난다.

### 4.4 스크립트

`user.Setting.js`(프로필, 비밀번호, 이메일, 알림 화면이 함께 쓴다). 이 화면에서 쓰는 부분: `yona.Files.attach/getUploader(".avatar-frm")`, 이미지가 아니면 `$yona.alert(user.avatar.onlyImage)`, 업로드 실패는 `$yona.alert(user.avatar.uploadError + (상태))`, 올린 파일의 MIME이 `image/`가 아니면 업로드 파일을 지운다. 자르기: 최소 한 변 32px, 비율 1:1, 처음 선택은 왼쪽 위 128x128. 진행 막대는 100%가 되면 1초 뒤 숨긴다. 올리는 동안 다른 그림을 고르면 마지막에 고른 것만 쓰고, 자르기 저장은 올리는 동안 다시 눌러도 한 번만 보낸다. 자르기 창을 닫으면 올리던 그림은 쓰지 않고 지운다. 단축키 없음.

### 4.5 권한

모든 처리가 세션 사용자 한 명만 대상으로 한다. 사이트 관리자도 다른 사용자의 프로필을 이 화면으로 바꿀 수 없다. 시험 `TT/web/user/ProfileEditTest.kt`.

## 5. 비밀번호 변경 `user/edit-password.html`

`GET,POST /user/editform/password`. 폼 `#frmPassword`(`POST /user/resetPassword`): 숨은 `loginId`(서버가 읽지 않음), `oldPassword`, `password`, `retypedPassword`. 그 아래 카드(`.pw-reset-card`)에 안내 `site.resetPasswordEmail.desc`와 단추 모양의 링크 `site.resetPasswordEmail.title`(`GET /lostPassword`)이 있다(A-586).

서버(`AccountController.kt`): `oldPassword`나 `password`가 null이면 `400 error.badrequest`. 현재 비밀번호를 5번 틀리면 15분 동안 맞는 값도 받지 않고 프로필 탭을 `429`로 다시 그리며 flash 경고 `user.wrongPassword.tooMany`이다(맞히면 횟수를 지운다). 현재 비밀번호가 틀리면 **프로필 탭을 `400`으로** 다시 그리고 flash 경고 `user.wrongPassword.alert`(비밀번호 탭이 아니다. v1.6 `UserApp.java:596-598`과 같다). 이어서 `retypedPassword`가 요청에 있고 `password`와 다르면 프로필 탭 `400` + flash 경고 `user.confirmPassword.alert`(`PasswordConfirmation.mismatched`, 확인 입력을 보내지 않으면 건너뜀). 이어서 새 비밀번호 정책(`PasswordPolicy.check(새 비밀번호, 로그인 ID, 이메일)`, 8자 이상 128자 이하, 흔한 비밀번호와 아이디나 이메일과 같은 값 거절)을 어기면 프로필 탭 `400` + flash 경고 `validation.tooShortPassword`, `tooLongPassword`, `commonPassword`, `passwordSameAsId` 중 하나([user-security.md](user-security.md) 3.3절 정책 설명). 모두 통과하면 새 비밀번호(argon2id)로 저장, 감사 `account.password_changed`(`via=settings`), **현재 세션만** 끊고 `303 /users/loginform`+flash 경고 `user.loginWithNewPassword`([user-security.md](user-security.md) `usersec-F2`).

스크립트(`user.Setting.js`): 세 입력란에서 포커스가 나갈 때 `yona.ui.FormValidator`(필수, 새 비밀번호 8자 이상, 확인 일치)로 검증해 오른쪽 팝오버로 오류를 보인다. 오류가 없으면 팝오버를 모두 지운다. 제출 단추는 서버 `POST`. 단축키 없음. 시험 `TT/web/user/ProfileEditTest.kt`(비밀번호 변경 시험 포함).

## 6. 이메일 `user/edit-emails.html`

`GET,POST /user/editform/emails`(모델 `subEmails`: id, email, valid, avatarUrl(40px)). 위쪽 폼(`data-submit-once`) `POST /user/email` 필드 `email`(`user.email.new` 자리표시자)와 "추가" 단추. 아래 표 첫 행은 주 이메일(`account.email`, `emails.main.email` 라벨, 단추 없음), 이어서 보조 이메일 행마다 단추 2개.

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 이메일 추가 | submit | 항상 | 제출 | `POST /user/email` 필드 `email` | `303 /user/editform`+flash(경고만): 비었으면 `error.required`, 형식 오류나 255자 초과 `error.email`, 중복이거나 이미 내 보조 이메일이면 `user.email.duplicate`. 성공하면 flash 없이 `303`(미확인 행으로 저장, 감사 `account.email_added`). 로그인하지 않았으면 `403` 오류 화면 | 로그인 | `edit-emails.html`, `AccountController.kt`, `AccountService.kt` |
| 삭제 | 단추 `data-request-method=delete` `data-request-uri=/user/email/delete/{id}` | 행마다 | `esm/Request.js`가 `fetch DELETE`(헤더 `X-Requested-With`, CSRF 헤더 포함, 확인창 없음) | `DELETE /user/email/delete/{emailId}` | 성공(`303 /user/editform`, 따라가지 않는다)이면 페이지 새로고침. 실패(2xx와 303이 아님, 네트워크 오류)는 `request:error`를 알린 뒤 취소되지 않았으면 `$yona.alert`로 오류 문구를 띄운다(403 `error.forbidden`, 404 `error.notfound`, 그 밖과 네트워크 오류 `error.internalServerError`, `Request.js`) | 본인 이메일, 또는 사이트 관리자(`AccessControl.isAllowed`가 사이트 관리자에게 항상 참). 권한이 없으면 `403` 권한 없음 화면, 비로그인이거나 없는 번호이면 `403`+404 화면(`forbiddenNotFound`) | `AccountController.kt` |
| 주 이메일로 | 단추 `data-request-method=put` `th:href=/user/email/setAsMain/{id}` | `mail.valid` | 주소를 `href`에서 읽어 `PUT` | `PUT /user/email/setAsMain/{emailId}` | 주 이메일과 보조 이메일을 맞바꾸고(옛 주 이메일은 연결된 SSO가 확인한 것이면 확인됨, 아니면 미확인 보조로) 새로고침. 확인하지 않은 이메일이거나 비로그인이거나 없는 번호이면 `403`+404 화면. 남의 이메일이면 일반 사용자는 `403` 권한 없음 화면, 사이트 관리자는 `403`+404 화면. 다른 사용자가 주 이메일로 쓰는 주소이면 바꾸지 않고 flash 경고 `user.email.duplicate`. 감사 `account.email_main_changed` | 본인 이메일만. 사이트 관리자도 남의 이메일은 바꾸지 못한다 | `AccountController.kt`, `AccountService.kt` |
| 확인 메일 보내기 | 단추 `data-request-method=post` `th:href=/user/email/sendValidationEmail/{id}` | `!mail.valid` | `POST` | `POST /user/email/sendValidationEmail/{emailId}` | 50자리 숫자 토큰(앞 10자리는 발급 시각)을 만들고 메일 이벤트 발행, flash 경고 `user.email.validationSent`("확인 메일을 전송했습니다.", 메시지 키라서 언어 설정대로 번역된다) 뒤 새로고침. 메일 서버가 없으면 보내지 않고 flash 경고 `user.email.cannotConfirm`, 그 사이 확인했거나 지운 주소이면 안내 없이 새로고침 | 삭제와 같음 | `AccountController.kt`, `AccountService.kt` |
| 메일 안의 확인 링크 | 링크(메일) | | 열기 | `GET /user/email/confirm/{emailId}/{token}` | 확인 화면(`user/confirm-email.html`): 계정, 주소, 확인 단추 `form.device-card`. 아무것도 바꾸지 않는다(D-166). 쓸 수 없는 링크(토큰이 다름, 이미 확인함, 발급한 지 24시간이 지남, 그 주소를 이미 누가 확인함)이면 `403` 404 화면 | 링크를 가진 누구나(로그인 불필요) | `AccountController.kt` |
| 확인 화면의 확인 단추 | 폼 | | 제출 | `POST /user/email/confirm/{emailId}/{token}` | 토큰이 맞으면 확인됨으로 바꾸고, 프로필에서 바꾼 이메일의 링크이면 주 이메일로도 올리고(D-165)(같은 주소의 다른 미확인 행 삭제), **그 이메일의 사용자로 로그인**(2단계 사용자는 코드 화면 경유) 후 `303 /user/editform`. SSO 전용 모드이면 사이트 관리자만 로그인시키고 나머지는 확인만 한 뒤 `303 /users/loginform`(D-80). 틀리면 `403` 404 화면 | 링크를 가진 누구나(로그인 불필요) | `AccountController.kt`, `AccountService.kt` |

`data-request-*` 단추는 `Request.js`가 문서 로딩 시 처리기를 달고 커서를 `pointer`로 바꾼다. Enter 키도 같은 동작이고, 같은 요청이 끝나기 전에는 다시 보내지 않는다. 서버의 `303`은 따라가지 않고 화면을 새로고침하므로, 위 flash 경고(`user.email.validationSent`, `user.email.cannotConfirm`, 주 이메일의 `user.email.duplicate`)가 새로고침한 화면에 보인다(2026-12-29부터, A-764. 전에는 `fetch`가 따라가며 안내를 써 버렸다). 이 화면의 세 단추(삭제, 주 이메일로, 확인 메일 보내기)는 `request:error`를 따로 듣지 않으므로 실패하면 모두 위 기본 오류 알림이 뜬다. 발견 사항 `user-F6`: 토큰만 알면 확인 화면을 거쳐 로그인되는 것은 v1.6 동작이다. 시험 `TT/web/user/EmailSettingsTest.kt`.

## 7. 알림 설정 `user/edit-notifications.html`

`GET,POST /user/editform/notifications`(`AccountController.kt`). 모델 `notificationProjects`: 내가 구독(`watch`) 중이고 지금 읽을 수 있는 프로젝트(A-673)마다 `id`, `owner`, `name`, `rows`(알림 종류 `EventType`을 `order` 순으로 `type`, `descrKey`, `enabled`). 왼쪽(`col-lg-3`)의 거르는 입력란(`#notification-project-filter`)과 프로젝트 목록(`#notification-projects`, 첫 항목 `active`), 오른쪽의 프로젝트 이름(`#notification-project-title`)과 탭 내용(프로젝트별 표, 행마다 스위치). 구독 프로젝트가 없으면 목록이 비어 있고 안내 문구는 없다(`T/user/edit-notifications.html`).

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 프로젝트 거르기(`#notification-project-filter`) | 검색 입력 | 항상 | 적은 글자가 든 항목만 보인다(대소문자 무시). 맞는 것이 없으면 `notification.project.filter.empty` | 없음 | | | `user.NotificationProjects.js` |
| 프로젝트 탭 링크 | 링크 `href=#<projectId>` | 프로젝트마다 | Bootstrap 탭 전환. 처음 로딩 때 `location.hash`가 있으면 그 탭을 보인다(`$yona.showTab`). 탭이 바뀌면 오른쪽 위의 프로젝트 이름도 바꾼다 | 없음 | | | `user.Setting.js`, `user.NotificationProjects.js` |
| 알림 스위치(`.notiUpdate`) | 체크박스 `data-href=/noti/toggle/{projectId}/{type}` | 행마다 | 바꾸면 답이 올 때까지 스위치를 잠그고 `POST`, 성공하면 상태 유지, 실패하면 되돌리고 `$yona.alert(error.failedTo(userinfo.changeNotifications, 상태))` | `POST /noti/toggle/{projectId}/{notificationType}` | `200`(본문 없음). 알 수 없는 종류 `400`, 프로젝트 없음 `404`, 읽기 권한 없음 `403`, 구독하지 않았으면 `400 text/plain`(`error.notfound.watch`) | 로그인(비로그인은 `303` 로그인 화면), 프로젝트 `READ` | `user.Setting.js`, `K/web/project/WatchProjectController.kt` |

스위치는 `data-toggle="switch"`로 표시한다. 켜짐과 꺼짐 라벨 `On`/`Off`는 영어 고정(`data-on-label`, `data-off-label`). 시험 `TT/web/project/ProjectWatchTest.kt`.

## 8. 보안 기록 `user/edit-audit.html`

`GET /user/editform/audit`(`K/web/audit/AuditControllers.kt`, 로그인 필요). 머리 `userinfo.audit`, 설명 `audit.description.user`, 그 아래 `audit/list :: auditList(false, false, true)`를 쓴다. 곧 필터 폼은 있고 **내려받기와 무결성 검증 단추는 꺼져 있다**. 표(열: 시각, 행위자, 동작, 결과, 대상, IP)와, 행이 없으면 `audit.empty`, 이전/다음(`audit.pager.prev`/`next`) 링크가 있다. 쪽 크기는 `size` 파라미터(1 이상 `MAX_PAGE_SIZE`(200) 이하, 기본 50, `K/domain/audit/AuditQueryService.kt`), 쪽 번호 `page`(1 이상). 데이터 범위는 `AuditScope.User(내 id, 내 로그인 ID)`로 본인 기록만. 같은 조각의 다른 모드는 `audit/` 담당. 단축키, 스크립트 없음(`verifiable`이 거짓이라 인라인 스크립트도 출력되지 않는다).

## 9. 내 파일 `user/files.html`

### 9.1 개요

`GET /user/files?pageNum=&filter=`(`UserFilesController.kt`). 컨트롤러에 `@AnonymousCheck`(로그인 강제 아님). 로그인하지 않았으면 로그인 ID가 빈 문자열인 파일(v1.6 `User.anonymous`의 로그인 ID)만 조회하므로 `anonymous`라는 이름의 실제 사용자의 파일은 보이지 않는다(`user-F7`). `pageNum`이 숫자가 아니거나 1 미만이면 1쪽(R-48-6), 쪽 크기 50(`PAGE_SIZE`). 모델 `rows`(`FileRow`: id, name, mimeType, size, createdDate, location), `totalPages`, `filter`(요청의 `filter` 값. 템플릿은 쓰지 않는다), `menuTab=TAB_MY_FILES`. 창 제목은 `user.files`이다(`siteLayout(#{user.files}, 'SITE_HOME', ...)`. 모델의 `title` 값 `User Files`는 쓰지 않는다).

### 9.2 레이아웃

왼쪽에 프로젝트 밖 사이드바(`shell/home-sidebar :: sidebar('myFiles')`)가 있고 본문 제목은 `h3.shell-page-title`이다. v1.6의 탭 줄은 사이드바로 옮겼다(D-141). `common/my-series-menu-tab :: defaultPageButton(menuTab)`은 `TAB_MY_FILES`이면 아무것도 그리지 않는다. 그 아래 검색 폼(입력란 `name=filter`의 값은 늘 비어 있다, A-500), 파일 표(Bootstrap 12칸 그리드: 미리보기 1, 파일명 4, 크기 1, 다운로드 1, 날짜 2, 위치 3. 머리글은 메시지 키 `common.editor.preview`, `code.filename`, `user.files.size`, `user.files.date`, `user.files.location`이고 다운로드는 아이콘이다, A-499), `#pagination` 영역(`T/user/files.html`). 행이 없을 때의 안내 문구는 없고 머리글만 보인다. 행에는 마우스 올림 시 `hover` 클래스가 붙는다.

### 9.3 동작 요소

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 검색 입력/단추 | 폼 `GET` | 항상 | 제출. 목록 영역만 바꾸고 입력란은 비워진다 | `GET /user/files?filter=<값>`(htmx) | 첨부 이름 필터 | 컨트롤러는 현재 사용자 소유만 조회 | `files.html` |
| 미리보기 링크 | 링크 `target=_blank` | 항상(이미지면 `<img>`) | 새 창 | `GET /files/{id}` | 파일 보기 | 파일 영역 규칙 | |
| 파일명 링크 | 링크 `target=_blank` | 항상 | 새 창, 확장자로 아이콘 선택(`lib/filetype.js`) | `GET /files/{id}` | | | |
| 다운로드 단추 | 링크+버튼 | 항상 | 이동 | `GET /files/{id}?action=download` | | | |
| 위치 링크 | 링크 `target=_blank` | `row.location != null` | 새 창 | 파일이 붙은 리소스 주소(`ResourceUrls.urlOf`) | | | `UserFilesController.kt` |
| 쪽 나누기 | `yona.Pagination.update($("#pagination"), totalPages)` | 항상 | 쿼리 `pageNum`만 바꿔 목록 영역을 바꾼다(htmx) | `GET /user/files?pageNum=n` | | | `files.html`, `J/esm/Pagination.js` |

검색한 뒤에도 입력란은 v1.6처럼 비어 있다(`user-F8`을 A-500에서 되돌렸다). 검색과 쪽 이동은 `div[list-container]` 안에서 htmx로 목록만 바꾼다(A-500). `Pagination.js`는 지금 주소의 쿼리에서 `pageNum`만 바꾸므로 쪽을 옮겨도 `filter`가 이어진다. 날짜는 24시간제 `yyyy-MM-dd HH:mm`(`helper.dateString`, A-499), 크기는 `humanReadableByteCount(size, true)`.

단축키, 팝업, 모달 없음. 시험 `TT/web/user/UserFilesTest.kt`.

## 10. 사용자 메뉴와 내 이슈 컨트롤러 요약 (템플릿은 타 영역)

- `GET /user/usermenuTabContentList`(`K/web/user/UserMenuController.kt`): `index/usermenu-tab-content-list`를 그린다. `@AnonymousCheck`가 없고 `currentUserProvider.get().user`가 null이어도 조립기가 처리한다. 모델 `menu`(`UserMenuModel`: loginId, 내 프로젝트, 조직, 즐겨찾기, 최근 방문, 구독, 내가 만든, 참여, 최근 이슈). 지금 읽을 수 있는 것만 담는다(A-672, A-673). 자세한 화면 계약은 `web/user-menu.md`.
- `GET /user/sidebar?path=&hash=`: `layout/layout-framed`. `hash` 파라미터가 **없으면** `NoSuchElementException`으로 500(빈 값 `hash=`은 정상, v1.6 `getQueryString("hash").get` 재현, R-123). `path`가 없거나 이 사이트의 경로가 아니면 사용자 설정의 로그인 기본 화면(없으면 `/notifications`)을 iframe 경로로 쓴다.
- `GET /user/issues`(`K/web/issue/MyIssuesController.kt`)는 이슈 영역 담당이다.

## 11. 발견 사항

| 번호 | 내용 | 근거 |
|---|---|---|
| user-F1 **[검증: v1.6 결함 유지, 미수정(v1.6과 같아 지침대로 유지)]** | `GET /user/editform/{tabId}`가 `GET`과 `POST` 둘 다 받는다. 화면은 `GET`만 부르지만 `POST`로도 열린다(v1.6 라우트 재현으로 보이나 v1.6 대조는 하지 않음) | `AccountController.kt` |
| user-F2 **[검증: v1.6 결함 유지, 미수정(v1.6과 같아 지침대로 유지)]** | `POST /user/resetVisitedList`에 로그인 강제 어노테이션이 없다. 비로그인이면 아무것도 하지 않고 `303 /user/editform`+flash를 돌려주며 이 `303`을 따라가면 다시 로그인으로 간다 | `AccountController.kt` |
| user-F3 **[검증: v1.6 결함 유지, 수정함(A-462, 2026-11-11)]** | 이메일 확인 안내 flash가 한국어 고정 문자열 `확인 메일을 전송했습니다.`이다(다른 언어 설정에서도 한국어). `messageText`는 경고 키만 번역한다(2026-11-11 수정: 메시지 키 `user.email.validationSent`를 넘겨 언어 설정대로 번역한다) | `AccountController.kt` |
| user-F4 **[검증: v1.6 결함 유지, 수정함(A-462, 2026-11-11)]** | 사용자 페이지의 며칠 전 입력 Enter 이동이 탭을 눌러도 갱신되지 않는 `sTabSelected`(처음 값)를 쓴다(2026-11-11 수정: 위쪽 탭이 바뀔 때마다 지금 탭을 기억해 Enter 이동이 보던 탭을 유지한다) | `J/esm/service/user.View.js` |
| user-F5 **[브라우저로 확인됨 2026-11-11, R-162, 그 뒤 수정됨]** | 알 수 없는 설정 탭 id(`/user/editform/foo`)는 예외가 되어 500 화면이었다(v1.6과 같음). 지금은 404 화면이다. 11개 항목 중 5개만 이 메서드가 처리한다 | `AccountController.kt` |
| user-F6 **[검증: v1.6 결함 유지, 미수정(v1.6과 같아 지침대로 유지)]** | 이메일 확인 링크는 토큰(숫자 50자리)만으로 해당 사용자로 로그인한다. 2단계 인증 사용자는 코드 화면을 거친다(추가 항목). 지금은 링크의 화면에서 확인을 눌러야 하고(D-166), 한 번만 24시간 안에 쓸 수 있다(보안 점검 M-2) | `AccountController.kt` |
| user-F7 **[검증: v2 신규 결함, 수정됨 A-460]** | `/user/files`는 로그인하지 않으면 로그인 ID가 `anonymous`인 사용자의 파일을 보여 준다(익명 접근이 허용된 사이트일 때). 이 이름의 실제 사용자가 있으면 그의 파일이 노출된다(2026-11-11 수정: 로그인하지 않은 방문자는 로그인 ID가 빈 문자열인 첨부만 본다) | `UserFilesController.kt` |
| user-F8 **[검증: v1.6 결함 유지, 수정했다가 2026-11-12 v1.6과 같게 되돌림(A-500)]** | `files.html`의 검색 입력란이 `value=""` 고정이라 검색어가 화면에 유지되지 않고, 죽은 `submit` 핸들러(콘솔 로그 `searche!`)가 남아 있다(2026-11-11에 입력란이 `filter` 값을 채우게 고쳤다가 A-500에서 v1.6처럼 늘 비우는 것으로 되돌렸다. 죽은 `submit` 핸들러는 A-500에서 지웠다) | `T/user/files.html` |
| user-F9 **[검증: v1.6 결함 유지, 수정함(A-768, 2026-12-29)]** | 사용자 페이지의 구독 단추가 비로그인에도 보인다(`showWatchButton = viewer?.loginId != project.owner`). 비로그인 요청은 `@AnonymousCheck(requiresLogin=true)`가 `303` 로그인 화면으로 보낸다. 스크립트는 따라간 화면을 성공으로 보고 새로고침만 하므로 눌러도 구독되지 않고 안내도 없다(2026-12-29 수정: 로그인하지 않았으면 단추가 로그인 창을 연다) | `UserPageAssembler.kt`, `WatchProjectController.kt` |
| user-F10 **[검증: v1.6 결함 유지, 수정함(A-462, 2026-11-11)]** | 이슈 탭의 열림/닫힘 분류가 `OPEN`, `CLOSED`뿐이라 초안(`DRAFT`)은 건수 배지에도, 어느 목록에도 나타나지 않는다. 작성자 본인의 초안만 `activity.issues`에 들어오지만 표시되지 않는다(2026-11-11 수정: 초안은 작성자 본인의 것도 `activity.issues`에서 뺀다. 건수 배지와 목록의 합이 같다) | `UserPageAssembler.kt`, `T/user/view.html` |
| user-F11 **[검증: 결함 아님]** | 위키와 코드 불일치는 발견하지 못했다. `web/user-page.md`, `web/account.md`의 내용과 이 글이 어긋나는 곳은 확인한 범위에서 없다(두 글을 전부 대조하지는 않았음) | |
| user-F12 **[검증: 수정함(A-466, 2026-11-11)]** | 이메일 화면의 삭제 단추만 `data-request-uri`에 `/user/email/delete/{id}`를 컨텍스트 경로 없이 적는다. 같은 화면의 "주 이메일로"와 "확인 메일 보내기"는 `th:href="@{...}"`라 컨텍스트 경로가 붙는다. 하위 경로 배포에서 삭제 요청이 컨텍스트 경로 없이 가는지는 `Request.js`가 주소를 그대로 쓰는 것으로 읽었을 뿐 실행해 확인하지 않았다(추측) (2026-11-11 수정: `data-request-uri`를 `@{\|/user/email/delete/${mail.id}\|}`로 고쳤다(`user/edit-emails.html`)) | `T/user/edit-emails.html` |

## 12. 범위 점검

| 템플릿 | 다룬 절 |
|---|---|
| `user/view.html` | 2 |
| `user/partial-issues.html` | 2.3, 2.4 |
| `user/partial-pull-requests.html` | 2.4 |
| `user/partial-projectlist.html` | 2.4 |
| `user/files.html` | 9 |
| `user/edit.html` | 4 |
| `user/edit-password.html` | 5 |
| `user/edit-emails.html` | 6 |
| `user/confirm-email.html` | 6 |
| `user/edit-notifications.html` | 7 |
| `user/edit-audit.html` | 8 |
| `user/partial-edit-tabmenu.html` | 3 |
| 나머지 `user/` 22개 | [user-security.md](user-security.md) 또는 [oauth.md](oauth.md) |

## 갱신 기록 (2026-11-11 재조사)

- 다시 확인한 템플릿: 11개(`user/view`, `partial-issues`, `partial-projectlist`, `partial-pull-requests`, `files`, `edit`, `edit-password`, `edit-emails`, `edit-notifications`, `edit-audit`, `partial-edit-tabmenu`). 바뀐 것은 `view`(배경 이미지 컨텍스트 경로), `edit`(아바타 `src`), `edit-emails`(아바타 `src`), `files`(`th:value`)이다. 나머지 7개는 변경이 없다.
- 다시 확인한 소스: `UserPageController`, `UserPageAssembler`, `UserFilesController`, `AccountController`, `PasswordConfirmation`, `PasswordPolicy`, `user.View.js`, `user.Setting.js`, `Request.js`, `UserMenuController`.
- 고친 행과 문장: 약 14곳(2.2 초안 규칙, 2.3 배경 이미지와 초안 건수, 2.5 스크립트와 저장소, 4.2 아바타, 5절 서버 규칙과 스크립트, 6절 삭제 행과 확인 메일 행과 `Request.js` 문단, 9.1 익명 파일과 `filter`, 9.2, 9.3 검색 행과 문단, 발견 사항 F3, F4, F7, F8, F10).
- 줄 번호만 고친 곳: 약 22곳(`AccountController`, `UserPageAssembler`, `UserFilesController`, `user.View.js`).
- 더한 행: 5절 확인 입력과 정책 거절 문장, 발견 사항 1행. 없앤 행: 없음(옛 동작은 현재 동작으로 바꿈).
- 새 발견 사항: `user-F12`(삭제 단추 주소에 컨텍스트 경로가 없음).
- 다시 확인했으나 바뀌지 않은 곳: 3절 탭 줄 11개, 7절 알림 스위치, 8절 보안 기록, 10절 사용자 메뉴 요약. 10절의 `UserMenuController.kt`과 `edit-notifications.html`은 변경 없음을 `git diff`로 확인했다.
