---
title: 화면 동작 계약, 코드 주고받기(풀 리퀘스트)
type: ui-contract
sources:
  - src/main/resources/templates/pullrequest/*.html
  - src/main/resources/templates/code/partial-comment-thread.html
  - src/main/resources/templates/common/review-form.html
  - src/main/resources/templates/common/comment-form.html
  - src/main/kotlin/dev/yona/web/pullrequest/*.kt
  - src/main/kotlin/dev/yona/web/code/ReviewCommentController.kt
  - src/main/kotlin/dev/yona/web/access/*.kt
  - src/main/kotlin/dev/yona/web/project/MentionListController.kt
  - src/main/kotlin/dev/yona/access/AccessControl.kt
  - src/main/resources/static/assets/javascripts/esm/service/git.View.js
  - src/main/resources/static/assets/javascripts/esm/service/git.Write.js
  - src/main/resources/static/assets/javascripts/esm/service/pullrequest.Meta.js
  - src/main/resources/static/assets/javascripts/esm/service/pullrequest.Reviewers.js
  - src/main/resources/static/assets/javascripts/esm/service/pullrequest.Timeline.js
  - src/main/resources/static/assets/javascripts/esm/service/project.Fork.js
  - src/main/resources/static/assets/javascripts/esm/service/twoColumnMode.js
  - src/main/resources/static/assets/javascripts/esm/Request.js
updated: 2027-01-01
---

# 화면 동작 계약: 코드 주고받기(풀 리퀘스트)

> 이 문서의 실패 문구는 요청이 서버의 처리기에 닿은 경우이다. 요청이 로그인 화면이나 2단계 인증 설정 화면으로 넘어간 경우의 안내는 [shell-scripts.md](shell-scripts.md) 3.4절에 있다(A-768).

`templates/pullrequest/`(14개)를 기준으로 화면 하나하나의 요소, 요청, 권한, 스크립트를 정리한 계약이다. 새 UI는 이 표의 요청과 응답 계약, 권한 규칙, 조건을 그대로 지키면 기존 기능과 같다. **코드 비교(diff) 화면 안의 줄 댓글, 미니맵, 접기, 드래그 선택** 같은 스크립트 동작은 [code-diff-script.md](code-diff-script.md)에, 코드 쪽 화면은 [code.md](code.md)에, 저장소 종류별 차이와 프로토콜 서빙은 [code-vcs.md](code-vcs.md)에 있다. 기존 위키(`web/pull-request-*.md`, `web/fork.md`, `subsystems/pull-request-merge.md`, `subsystems/access-control.md`, `architecture/ui-shortcuts.md`)와 같은 내용은 다시 쓰지 않고 링크로 가리키며, 이 문서는 새로 확인한 사실, 빠진 부분, 어긋난 부분을 더한다.

## 근거 표기 규칙

| 표기 | 뜻 |
|---|---|
| `T:` | `src/main/resources/templates/` |
| `K:` | `src/main/kotlin/dev/yona/web/` |
| `D:` | `src/main/kotlin/dev/yona/domain/` |
| `S:` | `src/main/resources/static/assets/javascripts/` |
| `M:` | `src/main/resources/messages_ko_KR.properties`(기준 언어) |



## 0. 영역 요약

### 0.1 화면 목록

| 템플릿 | URL(메서드) | 컨트롤러 | 용도 |
|---|---|---|---|
| `pullrequest/list.html` + `partial-search.html` | `GET /:user/:project/pullRequests`, `closedPullRequests`, `sentPullRequests` | `K:pullrequest/PullRequestListController.kt`(공통 본문) | 열림, 닫힘, 보냄 목록. htmx 요청이면 `partial-search :: search` 조각만 |
| `pullrequest/view.html` + `partial-info`, `partial-branch`, `partial-state`, `partial-timeline` | `GET /:user/:project/pullRequest/:id` | `K:pullrequest/PullRequestViewController.kt` | 개요 탭: 본문, 상태, 타임라인, 리뷰, 담당자와 라벨 |
| `pullrequest/changes.html` | `GET .../pullRequest/:id/changes`, `.../changes/:commitId` | `K:pullrequest/PullRequestViewController.kt` | 변경 탭: 병합 기준 차이(또는 커밋 하나)와 코드 리뷰 스레드 |
| `pullrequest/partial-timeline.html` | `GET .../pullRequest/:id/timeline` | `K:pullrequest/PullRequestViewController.kt` | 타임라인 `<li>`만. 담당자, 라벨, 리뷰 요청을 바꾼 뒤 Ajax로 다시 읽는다 |
| `pullrequest/partial-state-page.html` + `partial-state.html` | `GET .../pullRequest/:id/state` | `K:pullrequest/PullRequestViewController.kt` | 상태 조각. XHR이면 JSON(`html` 필드 포함), 아니면 조각 HTML |
| `pullrequest/create.html` + `partial-merge-result.html` | `GET /:user/:project/newPullRequestForm`, `GET .../newPullRequest/mergeResult`, `POST .../pullRequests` | `K:pullrequest/PullRequestCreateController.kt` | 새 요청 폼, 브랜치를 고르면 가져오는 커밋 표, 만들기 |
| `pullrequest/edit.html` | `GET .../pullRequest/:id/editform`, `GET .../:id/mergeResult`(`PullRequestCreateController.kt`, 열린 요청만), `POST .../:id/edit` | `K:pullrequest/PullRequestActionController.kt` | 제목과 본문 수정(브랜치는 고정) |
| `pullrequest/fork.html` | `GET /:user/:project/newFork`, `POST .../fork` | `K:pullrequest/ForkController.kt` | 포크 만들기 폼 |
| `pullrequest/clone.html` | `POST .../fork`의 응답(화면), 이어서 `POST .../clone`(JSON) | `K:pullrequest/ForkController.kt` | 포크 진행 안내 화면. 3초 뒤 복제 요청 |

### 0.2 이 화면이 부르는 동작 요청(화면 밖 컨트롤러)

| 요청 | 컨트롤러 | 권한(서버) | 호출하는 화면 |
|---|---|---|---|
| `POST .../pullRequest/:id/accept` | `K:pullrequest/PullRequestActionController.kt` | 로그인, `ACCEPT`(`PULL_REQUEST`), 열린 요청만 | 머리의 병합 단추 |
| `POST .../:id/close`, `POST .../:id/open` | 같은 파일 | 로그인, `CLOSE`, `REOPEN`. 닫기는 열린 요청만, 다시 열기는 병합되지 않은 닫힌 요청만 | 개요 하단 단추 |
| `DELETE .../:id/deletefrombranch`, `POST .../:id/restorefrombranch` | 같은 파일 | 로그인, `READ`(`PULL_REQUEST`) 다음 `canManageFromBranch`: 받는 프로젝트에서 요청을 고칠 수 있는 사람(`UPDATE`) 또는 요청을 보낸 사람이고, 그 사람이나 보낸 사람이 보내는 프로젝트의 코드에 올릴 수 있어야 한다. 아니면 `403`. 지우거나 되살리지 못하면 `303` 개요에 경고(`pullRequest.fromBranch.notDeleted`, `notRestored`) | 병합된 요청의 상태 칸 |
| `POST .../:id/reviews`, `POST .../:id/reviews/:reviewId/dismissals` | `K:pullrequest/PullRequestReviewController.kt` | 로그인, `READ`(해제는 `ACCEPT`) | 리뷰 판정 폼, 해제 폼 |
| `POST .../:id/reviewRequests`, `.../reviewRequests/:reviewer/delete`, `.../teamReviewRequests/:teamId/delete`(팀의 요청 취소), `GET .../reviewRequestCandidates` | `K:pullrequest/PullRequestReviewRequestController.kt` | 로그인, `UPDATE` | 리뷰어 상자 |
| `POST .../:id/assignees`, `POST .../:id/labels` | `K:pullrequest/PullRequestAssigneeLabelController.kt` | 로그인, `UPDATE` | 담당자와 라벨 상자 |
| `POST .../:id/pendingReview/comments/:commentId/delete`, `POST .../:id/pendingReview/discard` | `K:pullrequest/PendingReviewController.kt` | 로그인, 프로젝트 읽기와 코드 접근(`@CodeAccessCheck`), 내 임시 댓글만 | 임시 리뷰 막대, 임시 댓글 삭제 |
| `POST .../pullRequest/:pullRequestId/comments` | `K:code/ReviewCommentController.kt` | 로그인, 프로젝트에 `REVIEW_COMMENT` 만들기, 코드 접근(`@CodeAccessCheck`). 번호의 요청이 경로의 프로젝트(받는 프로젝트) 것이 아니면 `404` | 변경 탭의 댓글 입력 |
| `DELETE /:user/:project/pushedBranch/:id/delete` | `K:pullrequest/PullRequestListController.kt` | 로그인, 프로젝트 `DELETE` | 목록의 최근 푸시 알림 닫기 |
| `POST /watch`, `POST /unwatch` (쿼리 `resource.type=pull_request&resource.id=<DB번호>`) | `K:WatchController.kt` | 둘 다 로그인, `READ` | 개요의 구독 단추 |
| `GET .../mentionListAtPullRequest?pullRequestId=&commitId=` | `K:project/MentionListController.kt` | `READ`(프로젝트)와 코드 접근(`@CodeAccessCheck`, 커밋 작성자를 알리기 때문이다). 요청 번호가 경로의 프로젝트(받는 프로젝트) 것이 아니면 `404` | 개요, 변경 탭의 `@` 멘션 |
| `GET .../mentionList` | `K:project/MentionListController.kt` | `READ` | 만들기, 수정 폼의 멘션 |
| `GET /:owner/:project/assignableUsers` | `K:api/IssueFormApiController.kt` | `READ`, `Accept: application/json` 필요(아니면 406). `target=pullRequest`이면 풀 리퀘스트의 담당자 후보이고 코드를 볼 수 없으면 403(I-619) | 담당자 상자의 후보 검색 |
| `GET .../issue/labels.css` | 이슈 영역 | 읽기. 이슈 메뉴를 꺼도 막지 않는다(`ProjectCheckStage.checkMenuEnabled`가 `issue/label...`은 통과시킨다) | 라벨 색 CSS(`T:pullrequest/list.html`, `view.html`) |

### 0.3 모든 요청에 공통인 규칙

- **CSRF**: `S:common/yona.Csrf.js`가 쿠키 `XSRF-TOKEN`을 읽어 `fetch`와 `XMLHttpRequest`에는 헤더 `X-XSRF-TOKEN`을, 폼 제출에는 숨은 `_csrf` 입력을 더한다. 같은 사이트로 가는 안전하지 않은 메서드(POST, PUT, PATCH, DELETE)에만 붙는다. `multipart/form-data` 폼도 같다(`_csrf` 입력). 이 문서의 모든 POST와 DELETE에 적용된다.
- **`data-request-method` 요소**(`S:esm/Request.js`): 클릭이나 Enter에서 `fetch(주소, {method, headers:{X-Requested-With: XMLHttpRequest}})`를 보낸다. 2xx이면 `204`+`Location`일 때만 그 주소로 이동하고 **그 밖에는 모두 `location.reload()`**이다. 303은 따라가지 않고(`redirect: "manual"`) 성공으로 보아 새로 고치므로, 서버가 남긴 flash 안내가 새로 고친 화면에 보인다(A-764). 실패(그 밖의 상태, 네트워크 오류)는 `request:error` 이벤트를 보내고, 처리기가 `preventDefault()`하지 않았으면 `$yona.alert`로 오류 알림을 띄운다. 글자는 상태 `403`이면 `error.forbidden`, `404`이면 `error.notfound`, 그 밖(네트워크 오류 포함)이면 `error.internalServerError`이다. `GET`을 건 `<a>`는 처리하지 않는다. 같은 방식과 주소의 요청이 끝나기 전에는 다시 보내지 않는다. `bind`는 문서 준비 때 걸고, 나중에 들어온 요소는 영역을 바꾼 쪽이 `contentReplaced(루트)`(`S:esm/content.js`)로 알리면 건다.
- **접근 검사 순서**(`K:access/AccessChainInterceptor.kt`): 메서드에 선언한 어노테이션을 소스 순서대로, 그다음 클래스 것을 실행한다. 이 영역의 변경 요청은 `@AnonymousCheck(requiresLogin=true, displaysFlashMessage=true)`가 맨 앞이라 익명은 `303 /users/loginform?redirectUrl=<경로>`(경고 `user.login.alert`)이다. 읽기 화면은 `@IsAllowed`가 `@AnonymousCheck`보다 먼저라, 익명 접근을 막은 사이트에서는 익명이 `403`(로그인 화면 본문)을 받는다(`K:access/ProjectCheckStage.kt`).
- **프로젝트 검사 결과**: 프로젝트가 없거나 읽을 수 없으면 익명에게 로그인 화면 `403`, 로그인한 사용자에게 `403`(`error.forbidden.or.notfound`)이다. 로그인한 사용자가 없는 프로젝트를 열어도 `404`가 아니라 이 `403`이다. 대상 PR 번호가 없으면 `404`(`error.notfound`, 프로젝트 레이아웃). 권한이 없으면 `403`(`error.forbidden`). `@RequiresVcs(PULL_REQUESTS)`를 못 채우는 저장소(Subversion)는 `400`(`error.badrequest.only.available.for.git`)이다. 오류 응답은 `Accept`와 무관하게 HTML 오류 화면이다. 풀 리퀘스트의 모든 요청(조각, 병합, 닫기, 수정, 리뷰, 담당자, 라벨, 댓글, 임시 리뷰)에 `@CodeAccessCheck`가 붙어 있다(2026-12-29부터 상태를 바꾸는 요청에도, A-764). 목록과 만들기 폼의 요청은 안에서 같은 조건을 확인한다. `CodeAccessCoverageTest`가 등록된 주소를 모두 확인한다. 코드 접근을 구성원으로 제한한 프로젝트(`isCodeAccessibleMemberOnly`)의 비구성원은 익명이면 로그인 화면 `403`, 로그인한 사용자이면 `403`(`error.forbidden.or.notfound`)이다(`K:access/ProjectCheckStage.kt`, `ProjectCheckAnnotations.kt`).
- **리다이렉트**: `RedirectSupport.see`는 `303 See Other`이다(`K:RedirectSupport.kt`). flash 메시지는 세션 FlashMap으로 다음 요청 한 번만 보인다.
- **저장소 종류**: `PULL_REQUESTS`는 Git과 Mercurial이 지원한다(`D:vcs/VcsType.kt`). Subversion 프로젝트에서는 이 영역의 모든 화면이 `400`이다.

---

## 1. 코드 주고받기 목록

### 1.1 화면 개요

- 컨트롤러 `K:pullrequest/PullRequestListController.kt`. 권한은 `@IsAllowed(READ)`(프로젝트), `@RequiresVcs(PULL_REQUESTS)`. 코드 접근을 구성원으로 제한한 프로젝트(`isCodeAccessibleMemberOnly`)는 코드를 볼 수 있는 사람(구성원, 직접 추가한 팀의 사람, 사이트 관리자)이 아니면 `403`(`error.forbidden`, 프로젝트 레이아웃)이다. 개별 풀 리퀘스트의 요청에도 같은 검사가 `@CodeAccessCheck`로 있다(발견 PR-F3, A-764).
- 모델: `title="menu.pullRequest"`, `projectView`, `categoryCode`(`open|closed|sent`), `filter`, `hasContributorFilter`(보냄 탭이 아니면 true), `searchAction`, `openAction`, `closedAction`, `sentAction`, `openCount`, `closedCount`, `sentLabel`(`병합된 수 / 보낸 수`. 보는 사람이 읽을 수 없는 받는 프로젝트로 보낸 요청은 보냄 목록과 이 수에서 뺀다), `forked`(`originalProject != null`), `newPullRequestUrl`, `contributors`, `assignees`, `reviewRequestedMe`(로그인 때만), `labelGroups`, `selectedLabelIds`, `hasLabels`, `pushedBranches`, `rows`, `totalPages`. 최근 푸시 줄(`pushedBranches`)의 각 항목은 `label`, `ago`, `newPullRequestUrl`, `creatable`(그 프로젝트에서 풀 리퀘스트를 보낼 수 있는지, I-658), `deleteUrl`, `deletable`(보는 사람이 그 포크 프로젝트에 `DELETE` 권한이 있는지)을 가진다.
- 레이아웃: `layout/project-layout`(메뉴 `PULL_REQUEST`) 안의 `div.page-wrap-outer > .project-page-wrap.shell`에 프로젝트 사이드바(`project/menu :: sidebar`)와 본문 `.shell-main > partial-search`가 있다(`T:pullrequest/list.html`).
- 한 쪽 15개(`D:pullrequest/PullRequestSearch.kt`의 `itemsPerPage`). 정렬은 열림 `number` 내림차순, 닫힘 `received` 내림차순, 보냄 `created` 내림차순, 같은 값은 `id` 내림차순([web/pull-request-list.md](../web/pull-request-list.md)).
- 응답 헤더: htmx 요청(`HX-Request: true`이고 사이드바 이동의 `HX-Boosted: true`가 아님)이면 뷰가 `pullrequest/partial-search :: search`이고 `Cache-Control: no-cache, no-store`가 붙는다. 같은 URL을 일반으로 열면 전체 페이지(`pullrequest/list`).

### 1.2 레이아웃 계약

- `div[list-container]`(htmx 교체 영역) 하나가 `row cb`로 좌측 검색 단(`col-lg-2 left-menu search-wrap hide-in-mobile`)과 본문 단(`col-lg-10 span-hard-wrap#span10`)을 갖는다(`T:pullrequest/partial-search.html`).
  - `hide-in-mobile`: 화면 너비 720px 이하에서 `display:none !important`(`app/assets/stylesheets/scss/_responsive.scss`). 따라서 모바일에서는 검색 단 전체(필터 입력, 보낸 사람, 담당자, 라벨)가 사라지고 탭과 목록만 남는다.
  - 목록 줄의 오른쪽 열(`col-lg-2 hide-in-mobile`: 담당자 또는 받은 사람 아바타, 상태 글자)도 모바일에서 사라진다.
- 본문 단 위쪽: 최근 푸시 브랜치 알림(`h5` + `alert alert-info`), 한 줄(`.pr-tab-row`)에 놓인 탭(`nav nav-tabs.pullrequeset-tab-menu`: 열림, 닫힘, 포크일 때 보냄, 마지막 `li`에 두 단 보기 체크박스)과 오른쪽 `새 코드 보내기` 단추(`.pr-new-wrap`, A-569. `projectView.canSendPullRequest`일 때만), 목록 `ul.post-list-wrap`.
- **빈 상태**: 행이 없으면 `div.error-wrap`(`i.ico.ico-err1` + `pullRequest.is.empty`)을 `ul` 안에 그리고 페이지 막대(`#pagination`)는 그리지 않는다.
- 목록 줄에는 `th:attr="href=${r.href}"`로 `<li>`에 `href` 속성이 붙는다(링크가 아니라 두 단 보기 스크립트가 쓰는 표지).

### 1.3 동작 요소 표

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답과 이어지는 동작 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 필터 입력 `input[name=filter]` + 돋보기 단추 | 폼 제출 | 항상(모바일 숨김) | 제출 | `GET <현재 탭 주소>?filter=&contributorId=&assigneeId=&reviewRequestedId=&labelIds=`(htmx `hx-get`) | 응답에서 `div[list-container] > *`만 골라 `innerHTML`로 교체, 주소창 갱신(`hx-push-url`), 시간 초과 3000ms(`hx-request`) | 읽기 | `T:pullrequest/partial-search.html` |
| 탭 열림, 닫힘, 보냄 | 링크 `a[data-type=state]` | 보냄은 `forked`일 때만 | 클릭이면 폼 `action`을 `data-url`(열림, 닫힘, 보냄 주소)로 바꾸고 `yona.Htmx.submit('#search')`, `return false` | 위와 같음(경로만 바뀜) | 교체. 탭 숫자는 `openCount`, `closedCount`, `sentLabel` | 읽기 | `T:pullrequest/partial-search.html`의 스크립트, `S:common/yona.Htmx.js`(요청 시점에 폼의 `action`을 따름) |
| 보낸 사람 `#contributors` | select2(`data-format=user`) | `hasContributorFilter`(보냄 탭 아님) | 값이 바뀌면 `yona.Htmx.submit('#search')` | 위와 같음, `contributorId=<사용자 번호>` | 교체. 선택지: 전체(`common.order.all`), 내가 보낸 것(`pullRequest.sentByMe`, 로그인하고 보낸 적이 있을 때), 보낸 적이 있는 사용자(이름, 아바타) | 읽기 | `K:...ListController.kt` |
| 담당자 `#assignees` | select2(`data-toggle=select2`, `data-format=user`) | `hasContributorFilter` | 선택지: 전체, 로그인하면 `내게 할당됨`(값=내 번호), `담당자 없음`(값 `none`), 담당 가능 사용자 | `assigneeId=<번호\|none>` | 값이 바뀌면 `yona.Htmx.submit('#search')`로 바로 제출한다(같은 템플릿의 change 처리기, 발견 PR-F10) | 읽기 | `K:...ListController.kt` |
| 리뷰 요청 `#reviewRequested` | select | 로그인(`reviewRequestedMe != null`) | 전체 또는 `나에게 요청됨` | `reviewRequestedId=<내 번호>` | 위와 같음(값이 바뀌면 바로 제출) | 읽기 | `K:...ListController.kt` |
| 라벨 `#labelIds` | select2 다중 | `hasLabels`(프로젝트 라벨이 있음) | 라벨 고르기 | `labelIds=<번호>&labelIds=...`(라벨마다 하나씩 AND) | 위와 같음(값이 바뀌면 바로 제출). 라벨 색 CSS는 `list.html`이 불러온다 | 읽기 | `T:issue/partial-select-label.html`, `D:pullrequest/PullRequestSearch.kt` |
| `새 코드 보내기` | 링크 | `projectView.canSendPullRequest`일 때(로그인하지 않은 사람에게도 보인다) | 이동 | `GET .../newPullRequestForm` | 만들기 폼(익명이면 로그인으로) | 로그인, FORK 만들기, 구성원 | `K:...ListController.kt` |
| 최근 푸시 알림의 `pullRequest`(링크) | 링크 | 최근 한 시간 안에 푸시한 브랜치가 있고 `creatable`일 때 | 이동 | `GET <포크 주소>/newPullRequestForm?fromBranch=<브랜치>&toBranch=<원본 기본 브랜치>` | 만들기 폼 | 위와 같음 | `K:...ListController.kt`의 `pushedBranchRows` |
| 최근 푸시 알림 닫기 `a.btn-close` | `data-request-method=delete` | 그 줄의 `deletable`이 참일 때만(보는 사람이 포크 프로젝트에 `DELETE` 권한이 있을 때) | 클릭이면 `DELETE`(주소는 `data-request-uri`) | `DELETE <포크 주소>/pushedBranch/:id/delete` | `200` 빈 응답이면 **페이지 새로 고침**(`Request.js`가 `stopPropagation`하므로 부트스트랩 `alert` 닫힘 애니메이션은 동작하지 않는다) | 서버는 프로젝트 `DELETE`(매니저, 조직 관리자, 사이트 관리자)와 로그인 필요. 화면도 같은 권한(`deletable`)이 있을 때만 단추를 그린다(발견 PR-F9) | `K:...ListController.kt` |
| 목록 줄 | `li.post-item` 안의 링크들 | 행이 있을 때 | 제목 링크 `a.title`(충돌이면 `conflict` 클래스), 아바타(보낸 사람 `/로그인ID`), 라벨 배지(`r.href`로 이동), 리뷰 진행(`/changes`로), 리뷰어 수(`<PR>#reviewers`), 담당자 또는 받은 사람 아바타 | 모두 `GET` 이동 | 보낸 사람 아바타는 기본 아바타이면 Gravatar | 읽기 | |
| 두 단 보기 체크박스 `#two-column-mode` | 체크박스 | 항상 | 아래 1.4 | | | | |
| 페이지 막대 `#pagination` | `yona.Pagination.update` | 행이 있을 때 | `pageNum` 입력과 이전, 다음 링크. htmx 링크로 바꿔 교체 영역만 갱신 | `GET ...?pageNum=` | `totalPages`가 0 이하면 그리지 않음 | 읽기 | `S:esm/Pagination.js` |
| `.title-prefix` 클릭 | 제목 머리말 | `headerWordsHtml`이 클래스를 가질 때 | 필터 입력에 그 글자를 넣고 폼 제출 | 필터 검색 | 교체 | 읽기 | `T`가 아니라 `K:TemplateHelper.headerWordsHtml` 산출 |

### 1.4 스크립트 동작

- 불러오는 것: `common/select2`(select2 4.1.0), `S:esm/service/twoColumnMode.js`(모듈), 인라인 `$(document).ready(_initTwoColumnMode)`(`T:pullrequest/list.html`).
- **두 단 보기**(`S:esm/service/twoColumnMode.js`): `localStorage.useTwoColumnMode`가 `'true'`이면 체크박스를 켜고, 제목 링크(`.title, .twoColumeModeTarget`) 클릭을 가로채 `#pageslide`(부트스트랩 Offcanvas, 오른쪽, 배경 없음, `keyboard:false`, `scroll:true`)에 `iframe`으로 그 주소를 연다. 같은 링크를 다시 누르면 닫고, 다른 링크를 누르면 iframe을 지우고 300ms 뒤 새 주소를 읽는다. 바깥 클릭과 Esc로는 닫히지 않는다. 열려 있는 동안 `.left-menu`와 `.user-info-box`를 숨기고 닫으면 다시 보인다. Ctrl, Command, Shift를 누른 클릭은 가로채지 않는다. 클릭 때 `history.pushState/replaceState`로 주소를 제목 링크 주소로 바꾼다. 체크박스를 켜고 끌 때마다 `localStorage`에 `true/false`를 쓴다. 체크박스에는 호버 팝오버(`bootstrap.Popover`)가 붙는다.
  - 처리기는 문서 준비 때 한 번 붙는다. htmx로 목록이 교체된 뒤 이 처리기를 다시 붙이는 코드는 이 화면에서 찾지 못했다(`S:common/yona.Htmx.js`에 `twoColumn` 참조 없음, `_initTwoColumnMode`를 부르는 스크립트는 교체 영역 밖의 `list.html`에 있음). 처리기는 문서 준비 때의 제목 링크와 체크박스에 직접 거므로 교체 뒤의 새 제목 링크와 체크박스에는 처리기가 없다(코드로 읽은 결과이고 브라우저로 확인하지 않았다). 발견 PR-F11.
- htmx 설정(`S:common/yona.Htmx.js`): 이력 캐시 0, 속성 정착 끔, `htmx:configRequest`에서 폼의 현재 `action`을 요청 경로로 쓰고, 응답에 `list-container`도 `data-swap-safe`도 없으면 교체하지 않고 같은 주소를 일반 이동으로 다시 연다. 오류, 전송 실패, 시간 초과도 일반 이동으로 대체한다. 뒤로 가기는 서버에서 다시 읽는다(`refreshOnHistoryMiss`).
- 단축키: 이 화면 범위 키 없음(전역 키는 `common` 담당).

### 1.5 요청과 응답 계약

| 상황 | 응답 |
|---|---|
| 정상 | `200` HTML(전체 또는 조각) |
| `pageNum`, `contributorId`, `assigneeId`가 숫자가 아님 | 무시하고 기본값(`toIntOrNull`, `toLongOrNull`). `pageNum` 0 이하는 첫 쪽(`coerceAtLeast(0)`) |
| 프로젝트가 없거나 읽을 수 없음 | `403`(`error.forbidden.or.notfound`, 익명이면 로그인 화면) |
| 코드 접근 제한 프로젝트의 코드를 볼 수 없는 사람 | `403`(`error.forbidden`, 프로젝트 레이아웃) |
| Subversion | `400` |

### 1.6 빈 상태, 경계 값

- 한 쪽 15개. 보낸 사람 선택지는 `users.findPullRequestContributors`(이 프로젝트로 요청을 보낸 적이 있는 사용자), 담당자 선택지는 풀 리퀘스트의 담당자로 정할 수 있는 사람(볼 수 있는 활성 사용자, I-444, I-545)과 이미 담당자인 사람.
- 최근 푸시 기록은 **한 시간**(`RECENT_MILLIS`, `K:...ListController.kt`). 보여 주는 대상: 포크 프로젝트이면 그 프로젝트의 기록 전부(작성자 구분 없음), 아니면 현재 사용자가 `PULL_REQUEST`를 만들 수 있고 로그인했을 때 그 사용자가 이 프로젝트에서 포크한 프로젝트들의 기록.

---

## 2. 풀 리퀘스트 보기(개요 탭)

### 2.1 화면 개요

- 컨트롤러 `K:pullrequest/PullRequestViewController.kt`. `@CodeAccessCheck`, `@IsAllowed(READ, PULL_REQUEST)`, `@RequiresVcs(PULL_REQUESTS)`. 최근 방문 기록(`recentVisits.visits`)을 남긴다.
- 모델: `title`, `projectView`, `header`, `contributor`, `branchInfo`, `bodyHtml`, `attachments`, `state`, `canWatch`, `watching`, `watchUrl`, `unwatchUrl`, `stateUrl`, `canEdit`, `reviewArea`, `assigneeArea`, `labelArea`, `editUrl`, `canClose`, `closeUrl`, `canReopen`, `reopenUrl`, `timeline`, `commentable`, `mentionUrl`.
- 레이아웃 `T:pullrequest/view.html`: 머리(`partial-info`: 제목 띠, 오른쪽 위 병합 영역, 탭) 다음 `div.board-body.row`가 왼쪽 `col-lg-9 span-left-pane`(보낸 사람과 브랜치, 본문, 첨부, `#state`, 하단 단추, `#comments`, 임시 리뷰 막대, 리뷰 판정 폼)과 오른쪽 `col-lg-3 span-right-pane`(`#review-area`, `#pr-meta`)으로 나뉜다. 맨 아래 오른쪽에 `title.help` 모달 링크.
- 모바일: `hide-in-mobile`은 타임라인 커밋 줄의 아바타와 날짜(`partial-timeline.html`)에 쓰인다. `col-lg-*`는 부트스트랩 lg(992px) 미만에서 세로로 쌓인다.

### 2.2 머리(partial-info)

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| `#번호 제목`, 상태 배지, 시각 | 표시 | 항상 | 배지 클래스 `badge-issue-<상태>`(충돌이면 `badge-issue-conflict`), 글자 `pullRequest.state.*` | 없음 | | | `T:pullrequest/partial-info.html`, `K:pullrequest/PullRequestPageAssembler.kt` |
| 리뷰어 아바타 줄 `#reviewers` | 표시 | `canAccept`(받아들일 권한) | 승인 수 안내 `pullRequest.review.participants`와 작성자 제외 리뷰어 아바타 | 없음 | | 서버가 같은 판정(ACCEPT) | `K:...Assembler.kt` |
| `리뷰` 단추 | 링크 | `canAccept`이고 열린 요청(`reviewUrl != null`) | `<개요 주소>#review-form`으로 이동(개요 하단 리뷰 판정 폼으로 스크롤). 필요한 승인 수를 못 채웠으면 초록(`ybtn-success`), 채웠으면(필요한 승인 수가 0이면 언제나) 기본색 | 이동 | | | `K:...Assembler.kt` |
| **병합 상자** `#merge-box` | 분할 단추 | `canAccept`이고 병합 가능(`accept.enabled`) | 아래 2.3 | | | `ACCEPT` | |
| 병합 우회 안내 `#accept-bypass-note` | 글 | `accept.bypassNote != null`(관리자가 리뷰 조건을 우회하는 경우) | 표시만 | | | | |
| 막힌 병합 단추 | `button.ybtn-disabled` | `canAccept`이고 `!accept.enabled` | 툴팁(`data-bs-toggle=tooltip`)으로 이유(`disabledReason`) 표시, 누르면 아무 동작 없음 | 없음 | | | `K:...Assembler.kt` |
| 탭 `개요`, `변경` | 링크 `.nav-link` | 항상 | 이동. 활성 탭 `activeTab`. `변경`에는 열린 스레드 수 배지(`num-badge`, 0이면 없음) | `GET <개요>`, `GET <개요>/changes` | | 읽기 | |

### 2.3 병합 상자(분할 단추와 확인 칸)

- 구성: `div#merge-box`(상대 위치) 안에 `btn-group`(주 단추 `#btnAccept`, 방식이 둘 이상이면 `#btnMergeOptions` 드롭다운 토글과 `ul#merge-method-menu`)와 숨은 폼 `form#merge-options`(`display:none`, 오른쪽 위치, 폭 560px이고 화면이 좁으면 `100vw - 32px`, `z-index:1000`, 방식 목록은 그 위 `1010`, A-510)이 있다(`T:pullrequest/partial-info.html`). 스크립트는 같은 파일 인라인 IIFE이다.
- 동작:
  1. `#btnAccept` 클릭은 폼을 **보이기/숨기기 전환**만 한다. 요청을 바로 보내지 않는다.
  2. 방식 목록 항목(`li.merge-method-item`의 `a`) 클릭: `preventDefault`, 항목이 `disabled`이면 `stopPropagation`하고 끝. 아니면 폼의 `method`(숨은 입력), `commitTitle`, `commitMessage`를 항목의 `data-title`, `data-message`로 채우고, 주 단추와 제출 단추의 글자를 `data-label`로 바꾸고, `method === 'rebase'`이면 제목과 본문 칸(`#merge-message-fields`)을 숨기고(그 밖에는 보임), 방식 확인 표시(`.merge-method-check` ✓)를 고른 항목으로 옮긴다. 표시는 모든 항목에 있고 처음에는 기본 방식(`defaultMethod`)의 것만 보인다.
  3. `취소`(`#btnMergeCancel`) 클릭: 폼 숨김. 바깥 클릭이나 Esc로는 닫히지 않는다.
  4. 제출 단추(`#btnMergeSubmit`, `type=submit`): 일반 폼 제출.
- 요청: `POST <개요 주소>/accept`(폼 `action`은 `header.accept.formAction`, 쿼리 `?method=`는 뺀 주소), 본문 `method`(`merge|squash|rebase`), `commitTitle`(최대 길이 255, `maxlength`), `commitMessage`. 방식 목록 항목의 `li`에는 `data-method`, `data-label`, `data-title`, `data-message`, `title`(불가 이유)이 있다. 항목 아래 작은 글자(`small.text-body-secondary`)는 방식의 설명이고, 불가능한 방식은 `disabled` 클래스와 함께 그 자리에 이유를 보인다.
- 방식이 하나뿐이면 드롭다운 토글과 목록이 없다. 고를 수 있는 방식이 하나도 없으면 병합 상자 대신 막힌 병합 단추와 이유가 나온다.
- 서버 응답(`K:pullrequest/PullRequestActionController.kt`): 요청이 열려 있지 않으면(병합됨, 닫힘) 먼저 `400`(`error.badrequest`)이다. `method`가 비어 있지 않은데 알 수 없는 값이면 `400`(`error.badrequest`), 병합 조건 미충족 `400`(`pullRequest.not.enough.review.point`), 업데이트 제한 규칙 `400`(`pullRequest.not.acceptable.because.updates.restricted`), 허용하지 않은 방식 `400`(기본 메시지). 병합되거나 충돌이어도 **`303`으로 PR 개요로 돌아간다**(충돌은 `AcceptResult.CONFLICT`가 별도 응답 없이 같은 리다이렉트로 빠진다). 다른 병합이나 병합 검사가 돌고 있으면(`IN_PROGRESS`, `BUSY`) 병합하지 않고 `303` 개요에 경고 `pullRequest.merge.busy`, 보내는 브랜치가 없으면(`SOURCE_MISSING`) 경고 `pullRequest.source.missing`이다(A-717). 그사이 병합되었거나 닫혔으면(`NOT_OPEN`) 알림 없이 `303`이다. 병합 중 표시는 조건을 모두 확인한 뒤에 켜고 병합하지 못하거나 예외가 나면 거둔다. 이 메서드는 `@Transactional`이 아니다(주석, R-76). 열림 상태 검사는 컨트롤러가 한다(발견 PR-F6).

### 2.4 본문 영역

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 보낸 사람 `a.usf-group` | 링크 | 항상 | `/로그인ID`로 이동 | GET | | | `T:pullrequest/view.html` |
| 브랜치 줄 `code.from`, `code.to` | 링크 4개 | 항상 | `보낸소유자/보낸프로젝트: 보낸브랜치`, `받는소유자/받는프로젝트: 받는브랜치`. 각 `code`에 툴팁 `pullRequest.from`, `pullRequest.to`. 브랜치 링크는 `/code/<브랜치>`로 | GET | | 읽기 | `T:pullrequest/partial-branch.html` |
| 본문 `.markdown-wrap` | 표시 | 항상 | 마크다운을 서버가 렌더링한 HTML(`th:utext`) | | | | `view.html` |
| 첨부 `.attachments[data-attachments]` | 표시 | 항상 | `yona.Attachments`가 목록을 그림 | 첨부 내려받기 | | | `view.html`, `S:esm/service/git.View.js` |
| 상태 칸 `#state` | 표시 | 항상 | 아래 2.5 | | | | |
| 구독 `#watch-button` | 토글 단추 | `canWatch`(`WATCH` 권한) | 클릭이면 현재 `data-watching`에 따라 `watchUrl`/`unwatchUrl`로 `$yona.sendForm`(POST). 성공하면 `data-watching` 반전, `ybtn-watching` 토글, 글자를 `project.watch`/`project.unwatch`로, 토스트(`pullRequest.watch.start`/`unwatch.start`) 3초. 실패하면 토스트 `error.failedTo` | `POST /watch?resource.type=pull_request&resource.id=<PR DB번호>` 또는 `/unwatch` | `/watch` 성공 `200` 빈 본문. 익명 `403`(`Anonymous cannot watch it.`), 읽기 불가 `403`. 알 수 없는 대상은 `400`(바인딩 실패). `/unwatch`는 `Accept`가 JSON을 앞세우지 않으면 `303`으로 요청 화면(fetch가 따라가 `200`), 익명과 읽기 불가는 `403` 오류 화면 | 화면은 `WATCH`, 서버는 로그인과 `READ`만 검사(발견 PR-F8) | `S:git.View.js`, `K:WatchController.kt` |
| `수정` | 링크 | `canEdit`(`UPDATE`) | `GET <PR>/editform` | | 수정 폼 | `UPDATE`(서버 동일, 로그인 필요) | |
| `닫기` | `a[data-request-method=post]` | `canClose` = 열린 요청이고 `CLOSE` 권한 | `POST <PR>/close` 후 새로 고침. `href`도 같은 주소라 JS 없이 열면 GET이 되어 `405`(발견 PR-F7) | `POST .../close` | 열려 있는 요청이면 `303`으로 개요, 이어서 새로 고침. 열려 있지 않으면(병합됨, 닫힘) `400`(`error.badrequest`). 확인한 뒤 다른 사람이 병합했거나 닫았으면 `303`에 경고 `pullRequest.close.not.open` | `CLOSE`. 서버는 열린 요청만 닫는다(발견 PR-F6) | `K:...ActionController.kt`, `D:pullrequest/PullRequestWorkflow.kt` |
| `다시 열기` | 같음 | `canReopen` = 닫힌 요청이고 `REOPEN` 권한 | `POST <PR>/open` | | 병합되었거나 이미 열려 있으면 `400`(`error.badrequest`), 아니면 `303` 개요 | `REOPEN` | `K:...ActionController.kt` |
| 타임라인 `#comments` | 목록 | 이벤트가 하나라도 있을 때만 `ul` 그림 | 2.6 | | | | |
| 임시 리뷰 막대 `#pending-review` | 알림 | `reviewArea.pendingCount > 0` | `리뷰 보기` 링크(`/changes`), `버리기` 폼 제출(폼의 `data-confirm`이 `pullRequest.review.pending.discard.confirm`을 `window.confirm`으로 먼저 묻는다) | `POST <PR>/pendingReview/discard` | `303` 개요 | 로그인만. 내 임시 댓글만 지움 | `T:pullrequest/view.html`, `T:common/scripts.html`, `K:pullrequest/PendingReviewController.kt` |
| 리뷰 판정 폼 `#review-form` | 폼 | `reviewArea.formUrl != null` = 로그인한 사용자 | 제목(`h5`), `textarea[name=contents]`(4줄), 라디오 `name=verdict`(선택지 `reviewArea.verdictOptions`, 기본 `COMMENTED`), `리뷰 제출`. 숨은 `checkedCommitId`는 화면을 그릴 때 병합 검사가 본 커밋이다(있을 때만) | `POST <PR>/reviews` 본문 `contents`, `verdict`, `checkedCommitId` | 성공 `303` 개요. `verdict` 모름 `400`(`error.validation`). 승인, 변경 요청인데 `ACCEPT` 권한 없음 `403`. 작성자의 승인과 변경 요청 `403`. 열리지 않은 요청의 승인, 변경 요청 `400`. 승인이 아닌데 본문이 비고 내 임시 줄 댓글도 없으면 `400`. 승인, 변경 요청의 `checkedCommitId`가 지금 검사한 커밋과 다르거나, 승인인데 보지 않았을 수 있는 새 커밋이 있으면 저장하지 않고 `303` 개요에 경고 `pullRequest.review.sourceChanged`("보내는 브랜치에 새 커밋이 있어 리뷰를 저장하지 않았습니다. …", A-714) | 화면: 선택지는 `canAccept && !작성자 && 열림`일 때만 승인, 변경 요청을 낸다. 서버는 위 응답 | `K:...ReviewController.kt`, `D:pullrequest/PullRequestReviewService.kt` |
| 도움말 링크 `title.help` | 링크 | 항상 | 모달 `#helpMessage` 열기(`data-bs-toggle=modal`). 안에 이미지 `/assets/images/fork-pull/merge.jpg`, 설명 3문단, `확인`(`data-bs-dismiss=modal`) | 없음 | | | |

폼 `#review-form`의 `id`는 변경 탭의 줄 댓글 팝업(`common/review-form`의 `div#review-form`)과 같다(발견 PR-F12).

### 2.5 상태 칸(partial-state)

상태는 `PullRequestPageAssembler.state`(`K:pullrequest/PullRequestPageAssembler.kt`)가 `kind`로 정한다.

| `kind` | 조건(서버) | 표시 | 안의 동작 요소 |
|---|---|---|---|
| `merging` | `isMerging == true` | 경고 `pullRequest.is.merging` | 없음 |
| `merged` | 병합됨(받은 사람이 없으면 그리지 않음) | 받은 사람 링크와 아바타(`pullRequest.merged.the.pullrequest` 메시지) | **보낸 사람 본인**(`isContributor`)에게만 `branchActions`: `deleteUrl`(`branches.canDelete`가 참)이면 보낸 브랜치 이름 `code`와 `삭제`(`button[data-request-method=delete]`, `float-end`), `restoreUrl`(`canRestore`)이면 `복원`(`a[data-request-method=post]`) |
| `none` | 닫힘 | 아무것도 그리지 않음 | |
| `safe` | 충돌 없음(`isConflict == false`) | 초록 `pullRequest.is.safe` | |
| `conflict` | 그 밖(충돌) | 빨강 `pullRequest.is.not.safe` | 보낸 사람 본인에게만 충돌 해결 방법 10단계(`ol`. 접혀 있고 단추로 펼치는 `#conflictHelp`, A-568)와 `button.page.refresh` 링크(`conflictHelp.refreshUrl` = PR 개요 주소). 복제 주소는 구성원이면 로그인 ID를 포함 |

- 요청: 삭제 `DELETE <PR>/deletefrombranch`, 복원 `POST <PR>/restorefrombranch`. 둘 다 `@IsAllowed(READ, PULL_REQUEST)`를 통과한 뒤 `canManageFromBranch`로 판정한다: 받는 프로젝트에서 이 PR에 `UPDATE` 권한이 있거나, 요청을 보낸 사람(`pullRequest.contributor`)이고, 그 사람이나 보낸 사람이 보내는 프로젝트의 코드에 올릴 수 있으면 허용이고 아니면 `403`(`error.forbidden`, 프로젝트 레이아웃)이다. 허용되면 `303` 개요이고 `Request.js`가 새로 고침한다. 병합된 요청이 아니거나, 이미 없는 브랜치이거나, 그사이 움직였거나, 저장소의 현재 브랜치이거나, 삭제를 막는 규칙 묶음이 있거나, Mercurial topic이면 지우지 않고 경고를 남긴다(`D:pullrequest/PullRequestBranchService.kt`). 화면 조건(`isContributor`와 브랜치 상태)과 서버 판정이 이어져, 받는 프로젝트의 구성원이 아닌 보낸 사람도 자기 포크에 올릴 수 있으면 눌러서 된다(`K:pullrequest/PullRequestActionController.kt`, 발견 PR-F5).
- 변경 탭에서는 상태 칸을 `canDelete=false, canRestore=false`로 그려 삭제, 복원 단추가 없다(`K:...ViewController.kt`).
- **자동 갱신 폴링**: 2.7을 본다.

### 2.6 타임라인(partial-timeline)

`li.event#comment-<이벤트번호>`마다 `span.state.<stateClass>`(글자 `stateKey` 메시지), 메시지 HTML(`th:utext`, 사용자 링크와 아바타 포함), 날짜 링크(`#comment-<번호>`, 툴팁 정확한 시각), 새 커밋이면 `추가 변경` 링크(`compareUrl` = `/compare/<이전>..<새>`)와 커밋 목록(`ul.commit-list`)이 온다(`T:pullrequest/partial-timeline.html`).

- 이벤트 종류: 리뷰 상태 변경(이전 방식), 상태 변경(열림, 닫힘, 병합, 충돌 등), 병합 이벤트, 새 커밋, 담당자 지정과 해제, 라벨 추가와 삭제(라벨 색 상자), 리뷰 요청과 취소, 리뷰 제출(판정별 `review-<판정>`, 본문 HTML), 리뷰 해제(시스템 해제 포함), 리뷰 규칙 안내(`K:...Assembler.kt`). 새 PR 이벤트처럼 `null`을 돌려주는 종류는 그리지 않는다.
- 리뷰 본문은 `div.review-body`에 그린다. 커밋 줄 `li.commit-info`(`outdated`이면 클래스 추가): 짧은 ID 링크(`/pullRequest/:번호/changes/<커밋>`), 작성자 아바타(`hide-in-mobile`, 툴팁), 날짜(`hide-in-mobile`), 첫 줄 링크(`code.commitMsg.empty`이면 대체 문구), 더 있으면 `…` 단추(`button.moreBtn`)와 `pre.commitMsg.desc.hidden`.
- `…` 단추: `view.html` 인라인 `$(document).on("click", "button.moreBtn", ...)`이 다음 `pre`의 `hidden`을 전환한다(문서에 위임해 걸므로 Ajax로 새로 읽은 타임라인 줄에도 동작한다, 발견 PR-F13).
- 타임라인 라벨 상자 글자색: `S:esm/EventLabel.js`가 `.event > .label`마다 `$yona.getContrastColor`로 `dimgray/white` 클래스를 붙인다. 문서가 준비될 때와, Ajax로 새로 읽은 타임라인을 `contentReplaced`로 알릴 때 모두 한다(`S:esm/service/pullrequest.Timeline.js`가 불러온다, 발견 PR-F14).
- `GET <PR>/timeline`: `@IsAllowed(READ, PULL_REQUEST)`. 응답은 항상 조각(`pullrequest/partial-timeline :: timeline`)이다.

### 2.7 오른쪽 열: 리뷰어와 담당자, 라벨

**리뷰어 영역 `#review-area`**(`T:pullrequest/view.html`, 모델 `K:...Assembler.kt`)

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 승인 수 `dd.review-count` | 표시 | 프로젝트가 필요한 승인 수를 켰을 때(`requiredReviewerCount>0`) | `승인 n/m` | 없음 | | | |
| 작성자 안내 | 표시 | 필요 승인 수가 있고 작성자가 리뷰어 목록에 있을 때 | `pullRequest.review.author.not.counted` | | | | |
| 빈 상태 | 표시 | 리뷰 줄도 대기 줄도 없을 때 | `pullRequest.review.area.empty` | | | | |
| 대기 중 줄 `dd.reviewer-row.pending` | 표시 | 리뷰 요청이 대기 중인 사람과 팀 | 아바타, 이름 링크, `리뷰 대기 중` 라벨. **`취소` 단추 `button.review-cancel`**(`data-url`)는 `canRequest`(수정 권한 + 열림)일 때만 | `POST <PR>/reviewRequests/<로그인ID>/delete`(본문 `{}`). 팀이면 `POST <PR>/teamReviewRequests/<팀 번호>/delete` | JSON `{"pending":[{loginId,name,avatarUrl}]}`. 성공하면 토스트(`pullRequest.review.request.cancelled`) + 리뷰 영역과 타임라인을 다시 읽음 | `UPDATE`. 서버는 열림 여부를 보지 않고 대기 중이 아니면 아무 일 없이 현재 목록을 돌려줌. 없는 사용자는 `404` | `K:...ReviewRequestController.kt` |
| 리뷰어 줄 `dd.reviewer-row[data-verdict]` | 표시 | 리뷰어별 최신 판정(대기 중인 사람은 빠짐) | 아바타, 이름, 판정 글자(`verdict-<판정>`, 툴팁은 시각), 해제됨 표시(툴팁은 시스템 해제면 새 커밋 때문일 때 `pullRequest.review.dismissed.stale`, 브랜치가 바뀌었을 때 `pullRequest.review.dismissed.branches`, 아니면 사유) | | | | |
| 다시 요청 `button.review-rerequest` | 단추 | `canRequest`이고 작성자가 아닌 리뷰어 | 클릭이면 JSON `{reviewer:<로그인ID>}` | `POST <PR>/reviewRequests` | JSON 대기 목록. 후보가 아니거나 닫힌 요청은 `400`(`error.validation`). 성공이면 토스트 `pullRequest.review.request.done` | `UPDATE` | `K:...ReviewRequestController.kt` |
| 해제 폼 `form.review-dismiss` | 폼 | `canAccept`이고 아직 해제되지 않았고 판정이 `COMMENTED`가 아닌 줄 | 사유 입력(`name=message`, 최대 255자) + `리뷰 해제` | `POST <PR>/reviews/<리뷰번호>/dismissals` | 성공 `303` 개요. 사유 없음, 이미 해제 `400`, 없는 리뷰 `404` | `ACCEPT` | `K:...ReviewController.kt` |
| 리뷰 요청 상자 `select#review-request` | select2(원격 검색) | `canRequest`(수정 권한 + 열림) | 한 글자 이상 입력(`minimumInputLength:1`)해 후보를 고르면 즉시 요청. 아래 스크립트 | `GET <PR>/reviewRequestCandidates?query=` → `POST <PR>/reviewRequests` | 후보 응답은 최대 20명이고 그 뒤에 요청할 수 있는 팀(`조직/팀`)이 온다. 빈 검색어는 빈 목록 | `UPDATE` | `K:...ReviewRequestController.kt` |

**스크립트 `pullrequest.Reviewers.js`**(`view.html`: 요청 상자가 있거나 리뷰 줄이나 대기 줄이 있을 때만 불러옴): 상자 값이 바뀌면 `POST <data-request-url>`(JSON `{reviewer}`)를 보내고 성공하면 토스트와 함께 `window.location.href`를 다시 읽어 `DOMParser`로 `#review-area`만 바꾸고(스크립트 제거) 요청 상자를 다시 묶는다. 읽어 온 문서에 `#review-area`가 없으면 바꾸지 않는다. 고른 요청이 실패하면 상자를 비운다. 타임라인은 `data-timeline-url`(담당자 영역이 있을 때만 값이 있고 없으면 빈 문자열)로 다시 읽는다. 취소와 다시 요청 단추는 문서에 위임하고, 응답을 기다리는 동안 거듭 누르면 보내지 않는다. 실패하면 토스트 `error.failedTo`(`pullRequest.review.area.title`, 상태 코드, 상태 글자).

**담당자와 라벨 `#pr-meta`**(`T:pullrequest/view.html`, `assigneeArea != null`일 때만)

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 담당자 `select#assignee` | select2(원격) | `assigneeArea.canEdit`(= `UPDATE`) | 고르거나 지우면(`allowClear`) 즉시 JSON | `POST <PR>/assignees` 본문 `{"assignees":["로그인ID"]}`(지우면 `[]`). 후보는 `GET /:owner/:project/assignableUsers?query=`(JSON) | 성공이면 토스트 `이슈 담당자: <이름>`(이름은 `$yona.escapeHtml`로 감싼다) 3초 + 타임라인 다시 읽기. 응답 JSON `{assignee, assignees}`. 한도 1명 초과, 모르는 사용자, 후보 아님 `400` | `UPDATE` | `S:pullrequest.Meta.js`, `K:...AssigneeLabelController.kt` |
| 담당자 읽기 전용 | 링크 | `!canEdit` | 담당자가 있으면 아바타, 표시 이름, `@로그인ID`, 없으면 `issue.noAssignee` | | | | |
| 라벨 `select#labelIds`(다중) | select2 | `labelArea.canEdit && labelArea.hasLabels` | 선택이 바뀌면 `yona.ui.Select2.selectionChanges`로 붙인 것과 뗀 것의 번호만 | `POST <PR>/labels` 폼 인코딩 `attachingLabelIds=..`, `detachingLabelIds=..`(`traditional`) | JSON `{"labels":[번호]}`. 없는 라벨, 다른 프로젝트 라벨 `400`(아무것도 바꾸지 않음). 성공이면 토스트 `issue.update.labelIds` + 타임라인 | `UPDATE` | `S:Meta.js`, `K:...AssigneeLabelController.kt` |
| 라벨 읽기 전용 | 칩 `a.badge.issue-label` | `!canEdit`이고 라벨이 있을 때 | 목록 `<프로젝트>/pullRequests?labelIds=<번호>`로 이동 | GET | | | |

`Meta.js`는 `view.html`에서 `assigneeArea != null and (assigneeArea.canEdit or labelArea.canEdit)`일 때만 로드된다. 후보와 라벨 목록의 주소는 `#pr-meta`의 `data-assignees-url`, `data-labels-url`, `data-timeline-url`, `data-candidates-url`에 있다. `data-mode="form"`이면(만들기 폼) 요청을 보내지 않고 선택 상자만 꾸민다. 담당자와 라벨의 요청은 고른 순서대로 하나씩 보내고, 실패하면 토스트 `error.failedTo`를 띄우고 저장된 값으로 되돌린다(`saveInOrder`).

### 2.8 개요 화면의 스크립트

`view.html`이 불러오는 것과 호출: `S:esm/service/pullrequest.Timeline.js`, `S:esm/service/git.View.js`(`$yona.loadModule("git.View", {sWatchUrl, sUnwatchUrl, sStateUrl})`), `yona.Mention({target:'textarea[id^=editor-]', url: mentionUrl})`, 멘션 강조(내 이름이 든 `.comment-body`의 `.comment`에 `mentioned`, `.user-link`에 `me`. 타임라인을 다시 읽은 뒤에도 한다).

- **상태 폴링**(`S:git.View.js`): 10초(`nStateUpdateInterval`)마다 `GET <PR>/state`(`yona.http.get`이 `X-Requested-With`를 보내므로 서버는 JSON `{id,isOpen,isClosed,isMerged,isMerging,isConflict,canDeleteBranch,canRestoreBranch,html}`을 줌, `K:...ViewController.kt`)를 보낸다. 마지막 사용자 입력(스크롤, 마우스 누름과 이동, 키 입력)이 **60초** 전이면 건너뛴다. 응답 `html`이 직전 값(처음에는 서버가 그린 상태 칸)과 다르면(들여쓰기 차이는 무시) `#state`를 통째로 바꾸고, 항상 `#btnAccept`와 `#merge-box`의 `display`를 충돌이면 `none`, 아니면 `inline-block`으로 맞춘다. 실패는 조용히 무시한다.
  - 상태가 바뀌지 않았으면 다시 그리지 않으므로 펼쳐 둔 충돌 해결 안내가 닫히지 않는다. 다시 그리면 `contentReplaced`로 알려 `삭제`, `복원`(`data-request-method`)에 처리기를 다시 건다(발견 PR-F4).
  - 충돌이면 병합 상자 `#merge-box` 전체(주 단추, 드롭다운 토글 `#btnMergeOptions`, 방식 목록)가 숨는다(발견 PR-F15).
- 이 화면 범위 단축키 없음.

### 2.9 권한 행렬(개요)

`R`=보임/허용, `-`=안 보임/거부. "서버"는 요청을 막는 규칙이다.

| 기능 | 비로그인 | 로그인, 비구성원(공개) | 구성원 | 매니저 | 조직 구성원(공개, 보호) | 사이트 관리자 |
|---|---|---|---|---|---|---|
| 개요 읽기 | 공개 프로젝트면 R | 공개면 R | R | R | R | R |
| 구독(화면) | 공개면 보임(`WATCH`: 공개 ∧ 로그인이라 익명은 -) | R | R | R | R | R |
| 수정, 닫기, 다시 열기, 담당자, 라벨, 리뷰 요청 | - | -(PR 작성자도 구성원이 아니면 -) | R | R | R | R |
| 병합(`ACCEPT`), 리뷰 해제 | - | - | R | R | R | R |
| 리뷰 판정 `COMMENTED` | 로그인 필요 | R | R | R | R | R |
| 리뷰 판정 `APPROVED`, `CHANGES_REQUESTED` | - | - | R(작성자 제외, 열림만) | 같음 | 같음 | 같음 |
| 보낸 브랜치 삭제, 복원 | - | 화면은 작성자에게만 보임. 서버는 작성자가 보내는 프로젝트(자기 포크)의 구성원이면 허용, 아니면 `403` | 화면은 작성자에게만 보임. 서버는 받는 프로젝트의 `UPDATE` 권한자(구성원)이면 허용 | 같음 | 같음 | 같음 |

근거: `src/main/kotlin/dev/yona/access/AccessControl.kt`(수정, 닫기, 병합은 멤버 또는 조직 구성원, `PULL_REQUEST`는 작성자 규칙에 없음), `K:pullrequest/PullRequestActionController.kt`(`canManageFromBranch`), 위 표들.

---

## 3. 변경 탭(changes)

### 3.1 화면 개요

- 컨트롤러 `K:pullrequest/PullRequestViewController.kt`. `@CodeAccessCheck`, `@IsAllowed(READ, PULL_REQUEST)`, `@RequiresVcs(PULL_REQUESTS)`. diff를 그릴 수 있는 요청(`diffable`)에서 `commitId`가 목록에 없으면 `404`(`error.notfound.commit`, 프로젝트 레이아웃).
- 모델: `title`, `commitInfo`(커밋 하나를 골랐고 그 커밋이 이 PR 것일 때), `projectView`, `header`(활성 탭 `changes`), `contributor`, `branchInfo`, `hasThreads`(공개 스레드나 내 임시 스레드가 하나라도 있음), `commitId`, `selectedLabel`, `choices`, `allUrl`, `state`, `diffHtml`, `nonRangedHtml`, `pendingCount`, `pendingDiscardUrl`, `overviewUrl`, `commentable`, `commentAction`, `openCards`, `closedCards`, `openCount`, `closedCount`, `mentionUrl`, `canComment`(`commentable`과 같은 값), `resourceAllowed`(이 PR의 읽기 허용 여부).
- 레이아웃 `T:pullrequest/changes.html`: `.code-browse-wrap` 안에 머리, 보낸 사람과 브랜치 줄(`author-info right-txt`), 임시 리뷰 막대(`#pending-review-bar`), 그 아래 `div.codediff-wrap`(스레드가 없으면 `diffs-only` 클래스). 왼쪽 `div#changes.diffs-wrap`(`margin-right:282px`)에 커밋 선택, 커밋 정보, `.diff-body.diffs-wrap-scroll`(상태 칸 + diff + `.btnPop`), `.board-comment-wrap`(파일 단위 스레드, 댓글 폼, 줄 댓글 팝업 폼). 오른쪽 `div.review-wrap`(폭 260px, 절대 위치, 안쪽 `sticky`)에 리뷰 카드.
- 변경 파일이 둘 이상이면 `S:esm/service/code.DiffTree.js`가 diff 왼쪽에 파일 트리를 만들고, 고른 파일이나 폴더의 diff만 보인다(추가 기능, A-571).
- 반응형: 720px 이하에서 `.codediff-wrap .diffs-wrap { margin-right: inherit }`, `.review-wrap { position: inherit }`로 카드가 아래로 쌓인다(`_responsive.scss`).

### 3.2 동작 요소 표

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 임시 리뷰 막대 `#pending-review-bar` | 알림 | `pendingCount > 0`(본인 것) | `리뷰 제출` 링크(`<개요>#pending-review`로 이동), `버리기` 폼(`data-confirm`으로 물은 뒤 POST) | `POST <PR>/pendingReview/discard` | `303` 개요 | 로그인만 | |
| 커밋 선택 `#commits` 드롭다운 | 부트스트랩 dropdown | 항상 | 토글 글자는 `selectedLabel.kind`: `all`(`pullRequest.changes.all`), `prior`(짧은 ID와 메시지와 `(어긋남)`), `current`, `missing`(`전체 (어긋남 - <ID>)`). 목록 항목은 `전체 변경`(`allUrl`)과 현재 커밋마다(`choices`) 링크 | `GET <PR>/changes` 또는 `/changes/<커밋>` | 전체 페이지 이동 | 읽기 | `K:...ViewController.kt`, `K:...Assembler.kt` |
| 커밋 정보 `p.commitInfo` | 표시 | 커밋을 골랐고 이 PR의 커밋(`commitInfo != null`) | 작성자(알려진 사용자면 링크), 시각, 서명 배지, 메시지 `pre` | | | | |
| 상태 칸(`partial-state`) | 표시 | 항상 `.diff-body` 안 | 삭제, 복원 단추 없음 | | | | |
| diff 본문 `th:utext=diffHtml` | 표시 | `diffable`일 때 서버가 그림 | 줄, 줄 번호, 코드 스레드. 동작은 [code-diff-script.md](code-diff-script.md) | | | | `K:code/DiffHtmlRenderer.kt` |
| `.btnPop` | 팝업 단추 | 댓글을 달 수 있고 코드를 드래그 선택했을 때 JS가 표시 | 줄 댓글 팝업 열기 | | | | |
| 파일 단위 스레드 `.non-ranged-threads-wrap` | 표시 | 항상 | `nonRangedHtml`(스레드 조각, `full=true`이므로 코드 스레드와 같은 조각) | | | | |
| 댓글 폼 `#comment-form` | 폼 | `commentable` = 프로젝트에 `REVIEW_COMMENT` 만들기 가능. 아니면 비활성 상자(`data-login="required"`, 툴팁 `error.auth.unauthorized.comment`) | 전체 PR(파일 단위) 댓글. `textarea[name=contents]`, 첨부, `댓글 쓰기` | `POST <PR>/comments`(+`?commitId=`) multipart | `303`이 `…/changes[/<커밋>]#comment-<번호>`로(JS가 해시로 스크롤과 강조) | 로그인, 만들기. 번호가 경로 프로젝트의 요청이 아니면 `404` | `T:common/comment-form.html`, `K:code/ReviewCommentController.kt` |
| 줄 댓글 팝업 폼 `#review-form` | 폼 | `commentable`일 때만 | 코드 줄 댓글 팝업. `리뷰 시작`/`리뷰에 추가`(`name=pending value=true`, `pendingCount != null`이므로 항상 이 단추가 있음)와 `단일 댓글 쓰기`. 글자는 `pendingCount>0`이면 `리뷰에 추가` 아니면 `리뷰 시작` | `POST <PR>/comments[?commitId=]` 폼 + 숨은 입력(`path`, `startSide`, ... [code-diff-script.md] 참조) | 위와 같음. 임시이면 알림 없이 임시 저장(리뷰를 제출할 때 한꺼번에 공개) | 로그인, 만들기 | `T:common/review-form.html` |
| 리뷰 카드 영역 `.review-wrap` | 목록 | `hasThreads` | 탭 `열림 n`, `닫힘 n`(`data-bs-toggle=tab`). 카드 `a.review-card.<state>`(`outdated`이면 클래스 추가): 첫 댓글 내용, 댓글 수(스레드의 댓글이 2개 이상이면 첫 댓글을 포함한 전체 댓글 수, 1개 이하이면 0이라 표시 없음, 템플릿 조건 `>0`), `어긋남` 표시, 시각, 아바타. 클릭은 [code-diff-script.md 5절] | `GET <스레드 주소>` 또는 같은 페이지의 `#thread-<id>` | | 읽기 | `K:...Assembler.kt` |
| 카드 영역 접기 `.btn-hide-reviewcards` / 펴기 `.btn-show-reviewcards` | 단추 | `hasThreads` | 클릭이면 `.codediff-wrap`에 `diffs-only` 토글 | JS만 | | | |
| 파일 머리 `.diff-partial-meta` 클릭 | 영역 | diff가 있을 때 | `.diff-partial-code`를 `toggle`(파일 접기). 마우스 커서 `pointer` | JS만 | | | `T:pullrequest/changes.html`(커밋 보기에도 같은 처리기가 있음, 발견 code-F8) |
| `…`(커밋 메시지 더 보기) | 단추 | 타임라인이 아니라 diff 쪽에는 없음. 문서에 `button.moreBtn`이 있을 때 | `pre.commitMsg.desc` 토글 | | | | |

### 3.3 스크립트 동작

`changes.html`: `CodeCommentBox.js`, `CodeCommentBlock.js`, jQuery UI 1.14.2(강조 효과용), `service/code.Diff.js`, `service/code.DiffTree.js`, `service/review.CommentEdit.js`를 불러오고 `yona.Mention({target:'textarea[id^=editor-]', url: mentionUrl})`, `$yona.loadModule("code.Diff", {bCommentable: <commentable>})`과 `$yona.loadModule("code.DiffTree", {sContainer: ".diff-body"})`를 호출한다. 자세한 이벤트와 DOM 계약은 [code-diff-script.md](code-diff-script.md).

- 댓글 삭제 모달: `common/comment-delete-modal`(컨테이너 `#changes`). 삭제 단추 `[data-toggle=comment-delete]` 클릭이 `#comment-delete-modal`을 열고, `예`(`#comment-delete-confirm`)가 `DELETE <data-request-uri>`를 `yona.Request.send`로 보낸 뒤 새로 고침한다. 실패하면 창을 닫고 까닭을 알린다(A-764)(`S:esm/Comment.js`). 삭제 주소는 `/comments/review_comment/<번호>`(`K:code/ReviewCommentController.kt`, `DELETE` 권한 필요: 작성자, 프로젝트 관리자, 조직 관리자, 사이트 관리자, 응답 `200` 빈 본문, 권한 없음 `403`, 종류 모름이나 없는 대상 `400`).
- 댓글 고치기: `review.CommentEdit.js`(아래 3.5).
- 두 번째 `yona.Mention`은 없다(개요 화면은 하나).

### 3.4 요청과 응답 계약

| 요청 | 응답 |
|---|---|
| `GET <PR>/changes` | 정상 `200`. `diffable`이 아니면(충돌이거나 기준 커밋이 없음) diff를 그리지 않음(빈 본문) |
| `GET <PR>/changes/<커밋>` | `diffable`이고 커밋이 이 PR 커밋 목록에 없으면 `404`(`error.notfound.commit`). `diffable`이 아니면 `200`이고 diff가 비어 있음 |
| `POST <PR>/comments` | 내용 비어 있음 `400`(`error.validation`, 메뉴 `PROJECT_HOME`), 존재하지 않거나 경로의 프로젝트(받는 프로젝트) 것이 아닌 PR DB번호 `404`(`error.notfound`), `thread.id`가 다른 프로젝트나 다른 요청의 스레드이거나 남의 임시 스레드 `400`(메뉴 `PULL_REQUEST`), 새 스레드인데 병합 기준 커밋이 없음 `400`. 성공 `303` |
| 댓글 삭제, 고치기, 스레드 열기와 닫기 | [code.md](code.md) 7절(리뷰 댓글 공통) |

### 3.5 리뷰 댓글 고치기 스크립트

`.comment-edit`(스레드 조각의 연필 단추, `data-url`) 클릭이 본문 `.comment-body`를 숨기고 그 자리에 `textarea`(원문은 숨은 `textarea.comment-raw`의 값)와 `취소`, `저장`을 넣는다. 저장은 빈 값이면 토스트(`post.comment.empty`), 아니면 `POST /comments/review_comment/<번호>/edit`(본문 `contents`)을 보내고 `{id, edited:true, bodyHtml}` 응답으로 본문만 바꾸고 `(수정됨)` 표시를 더한다. 응답을 기다리는 동안 입력란과 단추를 잠근다. 실패하면 토스트 `error.failedTo`. 서버는 로그인 필요, 공개 댓글은 `UPDATE` 권한(구성원이면 남의 것도 고칠 수 있음, 작성자도 가능), 작성자 권한은 작성자가 그 프로젝트를 볼 수 있을 때(공개 프로젝트, 구성원, 그룹 구성원)만 주어진다(`AccessControl.kt`), 임시 댓글은 작성자만(남에게는 `404`), 본문이 공백이면 `400`, 권한 없음 `403`이다(`K:code/ReviewCommentController.kt`, `S:esm/service/review.CommentEdit.js`).

### 3.6 권한 행렬(변경 탭)

| 기능 | 비로그인 | 로그인, 비구성원(공개) | 구성원 이상 |
|---|---|---|---|
| 읽기 | 공개면 R | R | R |
| 줄 댓글, 파일 댓글 만들기 | -(비활성 상자) | R(공개 프로젝트의 `REVIEW_COMMENT`는 로그인 사용자 모두. 코드 접근을 구성원으로 제한한 프로젝트는 `403`) | R |
| 임시 리뷰 막대, 버리기 | - | 자기 것만 | 자기 것만 |
| 스레드 열기와 닫기 | - | 자기 스레드만(작성자 규칙) | R |

서버 근거: `K:code/ReviewCommentController.kt`, `src/main/kotlin/dev/yona/access/AccessControl.kt`.

---

## 4. 만들기 폼(create + partial-merge-result)

### 4.1 화면 개요

- `GET /:user/:project/newPullRequestForm`(`K:pullrequest/PullRequestCreateController.kt`): 어노테이션 순서 `@AnonymousCheck(requiresLogin)`, `@IsCreatable(FORK)`, `@Transactional`, `@RequiresVcs(PULL_REQUESTS)`. 현재 URL 프로젝트에서 **구성원이 아닌 로그인 사용자(게스트)는 `403`**(`guestError`, 메시지 `Guest is not allowed this request`). 보내는 쪽이나 받는 쪽 프로젝트를 읽을 수 없는 사용자(읽기 권한이 없거나, 코드 접근을 구성원으로 제한한 프로젝트의 코드를 볼 수 없는 사람)는 `403`(`error.forbidden`, 현재 프로젝트 레이아웃)이다(`unreadable`, 발견 PR-F1). 고른 보내는 프로젝트에서 풀 리퀘스트를 보낼 수 없는 사람(게스트, 읽기 팀으로만 코드를 보는 사람)도 `403`이다(`maySendFrom`, I-664). 쿼리 `fromProjectId`, `toProjectId`, `fromBranch`, `toBranch`로 초기값을 정한다. 번호의 프로젝트가 없으면 `404`이다. 브랜치를 주지 않으면 보내는 쪽은 첫 브랜치, 받는 쪽은 받는 프로젝트의 기본 브랜치이다. 어느 쪽 저장소든 브랜치가 없으면 `400`(`error.pullRequest.empty.from.repository`, `...to.repository`, 메뉴 `PULL_REQUEST` 또는 `PROJECT_HOME`).
- 모델: `title="title.newPullRequest"`, `action=$base/pullRequests`, `mergeResultUrl=$base/newPullRequest/mergeResult`, `mentionUrl`(받는 프로젝트의 `mentionList?code=true`, I-610), `fromProjects`(연관 프로젝트 가운데 내가 구성원이거나 쓰기 이상의 팀으로 들어갔고 풀 리퀘스트를 보낼 수 있는 것. 읽기 팀으로만 코드를 보는 곳은 뺀다), `toProjects`(연관 프로젝트 가운데 내가 읽을 수 있는 것), `fromBranches`, `toBranches`, `state="OPEN"`, `body=""`, `assigneeArea`, `labelArea`(받는 프로젝트에 대한 `UPDATE` 권한이 있을 때만, 없으면 `null`), `labelsCssUrl`.
- 레이아웃 `T:pullrequest/create.html`: `form.nm`(multipart) 안에 `.pull-request-wrap`(왼쪽 `float-start` 보내는 곳 + 화살표 + 오른쪽 `float-end` 받는 곳), 상태 칸 `#status`, `div.row`(왼쪽 `span-left-pane`: 제목, 편집기, 첨부, 단추. 오른쪽 `col-lg-3 right-menu`: `#pr-meta` 담당자와 라벨, 담당자 영역이 있을 때만, 없으면 왼쪽이 `col-lg-12`), `커밋` 탭 + `#__commits` 영역.

### 4.2 동작 요소 표

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 보내는 프로젝트 `#fromProjectId`, 받는 프로젝트 `#toProjectId` | select2 | 항상 | 값이 바뀌면 **페이지를 새로 읽음**: `location.search = "?fromProjectId=..&toProjectId=.."`(입력 중인 제목과 본문, 브랜치, 담당자, 라벨은 사라짐) | `GET .../newPullRequestForm?fromProjectId=&toProjectId=` | 전체 화면 | 같음 | `T:pullrequest/create.html`, `S:git.Write.js` |
| 보내는 브랜치 `#fromBranch`, 받는 브랜치 `#toBranch` | select2(`data-format=branch`) | 항상 | 값이 바뀌면 병합 결과를 Ajax로 읽음 | `GET .../newPullRequest/mergeResult?title=&fromProjectId=&toProjectId=&fromBranch=&toBranch=` | HTML 조각 `#mergeResult`(응답 헤더 `Cache-Control: no-cache, no-store`) | 로그인, FORK 만들기, 게스트 `403`, 읽을 수 없는 프로젝트 `403`, 없는 브랜치 `400` | `S:git.Write.js` |
| 상태 칸 `#status` | 알림 | 항상 | 처음 글자 `pullRequest.is.merging`(노랑). 병합 결과 뒤 `alert-info`(변경 없음 `pullRequest.diff.noChanges`), `alert-success`(`pullRequest.is.safe`), `alert-danger`(`pullRequest.is.not.safe`)로 바뀜. 실패하면 `alert-danger`와 `pullRequest.error.newPullRequestForm`(상태 코드, 글자). 로그인 화면 등으로 넘어갔으면 그 까닭만 보인다 | | | | `S:git.Write.js` |
| 제목 `#title` | 입력 | 항상 | 최대 255자(`maxlength`). 키를 처음 누르면(Enter 제외) `isUserHasTyped` 표시 후 그 처리기를 뗌 | | | | `git.Write.js` |
| 본문 편집기 `body` | `common/editor` | 항상 | 입력 이름 `body`. 임시 저장(`temporarySaveHandler`)이 붙고, 검사를 통과해 제출하면 초안을 지움 | | | | |
| 첨부 | `common/file-uploader('PULL_REQUEST', null)` | 항상 | 업로드, 본문에 삽입 | | | | |
| 담당자 `#assignee`, 라벨 `#labelIds` | select2 | `assigneeArea != null`(받는 프로젝트 `UPDATE`) | 고른 값은 폼과 함께 제출(`data-mode=form`이라 즉시 요청 없음) | 폼 필드 `assigneeLoginId`, `labelIds`(여러 개) | | `UPDATE`(받는 프로젝트) | `S:pullrequest.Meta.js` |
| `보내기` | submit | 항상 | 제출 전 검사(아래) | `POST .../pullRequests` multipart: `title`, `fromProjectId`, `toProjectId`, `fromBranch`, `toBranch`, `body`, 첨부, `assigneeLoginId`, `labelIds` | 4.5 | | |
| `취소` | `href="javascript:history.back();"` | 항상 | 뒤로 | | | | |
| 커밋 탭, `#numOfCommits` | 표시 | 항상 | 커밋 수 배지(병합 결과가 채움) | | | | |
| 커밋 목록 `#__commits` | 영역 | 항상 | 병합 결과 조각의 커밋 표를 넣음. 메시지가 여러 줄이면 `…`(`button.moreBtn`)로 `pre.commitMsg.desc` 전환(`document.body` 위임이라 새로 넣은 줄에도 동작) | | | | `git.Write.js` |

### 4.3 스크립트(`git.Write.js`)

- 문서 준비 때 `$yona.loadModule("git.Write", {mergeResultURL, fromProject, toProject, fromBranch, toBranch, state})`와 `yona.Mention({target, url: mentionUrl})`(`T:pullrequest/create.html`). `state === "OPEN"`이면 시작할 때 `_checkMergeResult()`를 한 번 부른다(`git.Write.js`).
- **병합 결과 읽기**: 두 브랜치 값 가운데 하나라도 비면 아무 것도 하지 않는다. 브랜치를 거듭 바꾸면 마지막 요청의 응답만 쓴다. 그 외에는 상태 칸에 `pullRequest.is.merging`을 보이고 `NProgress`를 시작해 `yona.http.ajax(mergeResultURL, {data: {title, fromProjectId, toProjectId, fromBranch, toBranch}})`를 부른다. 성공이면 `#__commits`를 응답 HTML로 바꾸고 `#mergeResult`의 `data-commits`, `data-conflict`, `data-pullrequest-title`, `data-pullrequest-body`를 읽어 상태 칸과 커밋 수 배지를 갱신하고, 사용자가 제목 또는 본문을 한 번도 입력하지 않았을 때만(`isUserHasTyped` 둘 다 없음) 제목과 본문을 제안 값으로 채운다. 되살린 초안이 있으면 본문은 채우지 않는다. 실패하면 상태 칸에 오류 문구를 보이고, 같은 조건에서 제목과 본문을 빈 값으로 채운다.
- **제출 검사**: 병합 결과를 기다리는 중이면 `$yona.alert(pullRequest.is.merging)`하고 막는다. (1) 커밋이 없으면(`numOfCommits`가 0) `$yona.alert(pullRequest.diff.noChanges)`하고 막는다. (2) 충돌이면 `$yona.confirm(pullRequest.ignore.conflict)`가 `확인`(`nButtonIndex === 1`)일 때만 `forceSubmit`하고 다시 제출. (3) `title`, `fromProjectId`, `toProjectId`, `fromBranch`, `toBranch` 중 비어 있는 첫 필드에 대해 `$yona.alert(Messages("pullRequest.<필드>.required"))`. **`pullRequest.fromProjectId.required`, `pullRequest.toProjectId.required` 메시지는 어느 언어의 메시지 파일에도 없다**(`title`, `fromBranch`, `toBranch`, `body`만 있음, `M:`, 발견 PR-F16).
- **제출 폼의 위치**: `form.nm`(`$("form.nm")`). `submit` 처리기가 `false`를 돌려주면 막는다.

### 4.4 병합 결과 조각 `GET .../newPullRequest/mergeResult`

- 컨트롤러 `K:pullrequest/PullRequestCreateController.kt`. 권한은 `@IsCreatable(FORK)`, 게스트 `403`, 보내는 쪽이나 받는 쪽 프로젝트를 읽을 수 없으면 `403`(`error.forbidden`). 번호가 없으면 보내는 곳은 현재 프로젝트, 받는 곳은 (포크이고 원본이 PR을 받으면) 읽을 수 있는 원본이다(`selectedProject`). 번호의 프로젝트가 없으면 `404`이다. 브랜치를 주지 않으면 첫 번째 브랜치(받는 쪽은 Mercurial topic이 아닌 첫 브랜치)이고, 준 브랜치가 없으면 `400`(`error.validation`)이다.
- 응답 `T:pullrequest/partial-merge-result.html`: `div#mergeResult.code-browser-wrap`에 `data-commits`, `data-conflict`(커밋이 있을 때만), `data-pullrequest-title`, `data-pullrequest-body`. 커밋이 없으면 `h5`(`pullRequest.commits.empty`). 있으면 표(`@`, 메시지, 날짜, 작성자). 각 행: 짧은 ID 링크(보내는 프로젝트의 `/commit/<ID>`), 댓글 수(`yobicon-comments`, 0이면 없음), 메시지 첫 줄(비면 `code.commitMsg.empty`), `…` 단추와 숨은 본문, 날짜(툴팁은 정확한 시각), 작성자 아바타(가입 사용자면 링크, 아니면 Gravatar).
- 제안: 커밋이 하나이면 첫 줄이 제목, 나머지가 본문. 둘 이상이면 제목은 비우고 각 첫 줄을 본문으로 나열.

### 4.5 만들기 요청 `POST .../pullRequests`

- 컨트롤러 `K:pullrequest/PullRequestCreateController.kt`: `title`, `fromBranch`, `toBranch`가 비었거나 `title`이 255자 초과이면 `400`(`error.validation`, 메뉴 `PULL_REQUEST`). 프로젝트 번호가 숫자가 아니거나 프로젝트가 없으면 `400`. 그 프로젝트에 없는 브랜치이면 `400`. 보내는 쪽이나 받는 쪽 프로젝트를 읽을 수 없으면(읽기 권한 없음, 또는 코드 접근 제한 프로젝트의 코드를 볼 수 없는 사람), 또는 고른 보내는 프로젝트에서 풀 리퀘스트를 보낼 수 없으면(게스트, 읽기 팀으로만 코드를 보는 사람, I-664) `403`(`error.forbidden`). `body` 파라미터가 없으면 `413`(`requestTextEntityTooLarge`). 받는 프로젝트에 `UPDATE` 권한이 있으면 `assigneeLoginId`(후보가 아니면 `400`)와 `labelIds`(받는 프로젝트의 라벨이 아니면 `400`)를 받고, 없으면 무시한다.
- 같은 두 프로젝트와 두 브랜치 사이에 열린 요청이 이미 있으면 새로 만들지 않고 그 요청으로 `303`. 만들면 첨부를 옮기고 담당자, 라벨을 적용하고 병합 검사를 백그라운드로 시작한 뒤 `303`으로 새 PR 개요(flash는 첨부 결과).
- **서버가 확인하지 않는 것**: 두 프로젝트가 연관 프로젝트인지. 확인하는 것은 URL의 프로젝트에 대한 `FORK` 만들기, URL의 프로젝트와 고른 보내는 프로젝트에서 풀 리퀘스트를 보낼 수 있는지(게스트와 읽기 팀으로만 코드를 보는 사람은 `403`, I-658, I-664), 보내는 쪽과 받는 쪽 프로젝트의 읽기 권한(코드 접근 제한 포함)이다(발견 PR-F1).

### 4.6 권한과 경계

| 항목 | 값 | 정의 |
|---|---|---|
| 제목 최대 길이 | 255 | `K:...CreateController.kt`(`MAX_TITLE`), 입력 `maxlength=255` |
| 폼에 보이는 보내는 곳 | 연관 프로젝트 가운데 내가 구성원이거나 쓰기 이상의 팀으로 들어갔고 풀 리퀘스트를 보낼 수 있는 것. 읽기 팀으로만 코드를 보는 곳은 뺀다 | |
| 폼에 보이는 받는 곳 | 연관 프로젝트(현재, 그 포크, 포크이고 원본이 코드와 PR 메뉴를 켰으면 원본) 가운데 내가 읽을 수 있는 것 | |
| 담당자, 라벨 선택 | 받는 프로젝트 `UPDATE` 권한자 | |

---

## 5. 수정 폼(edit)

- `GET <PR>/editform`: `@AnonymousCheck(requiresLogin)`, `@IsAllowed(UPDATE, PULL_REQUEST)`, `@RequiresVcs`. 보내는 프로젝트의 코드를 볼 수 없는 사람에게는 `fromBranches`에 이 요청의 브랜치만 담는다. 모델 `title="title.editPullRequest"`, `action=<PR>/edit`, `pullRequestId`, `fromLabel`, `fromProjectId`, `fromBranch`, `toLabel`, `toProjectId`, `toBranch`, `fromBranches`, `toBranches`, `state`(대문자 `OPEN` 등), `open`, `prTitle`, `body`, `mergeResultUrl`(`<PR>/mergeResult`), `mentionUrl`(받는 프로젝트의 `mentionList?code=true`), `markdownProject`(`K:...ActionController.kt`). 병합 확인의 주소가 만들기 폼과 다른 것은, 보낼 수 있는지가 아니라 고칠 수 있는지를 보기 때문이다(I-678). 수정 화면은 `isEditing`을 넘겨, 보낼 커밋이 없거나 확인하지 못했거나 병합되고 닫힌 요청이어도 제목과 본문을 저장한다(I-681). 충돌하면 전처럼 되묻는다.
- 요소: 보내는 곳과 받는 곳의 프로젝트, 브랜치 선택은 **`disabled`**이고 같은 값을 숨은 입력(`fromProjectId`, `fromBranch`, `toProjectId`, `toBranch`)으로 보낸다(`T:pullrequest/edit.html`). 제목 `#title`(255, `data-is-user-has-typed=true`로 병합 결과가 덮어쓰지 못함), 편집기(`body`, `data-is-user-has-typed=true`), 첨부(`PULL_REQUEST`, PR 번호), `저장`(`button.save`), `취소`(history.back), `커밋` 탭 + `#__commits`. 열린 요청(`open`)이면 상태 칸 `#status`를 그린다.
- 스크립트는 만들기와 같은 `git.Write`와 `yona.Mention`. `state`가 `OPEN`이면 병합 결과를 한 번 읽어 커밋 표를 채운다. 담당자와 라벨 영역은 이 폼에 없다(개요에서 고친다).
- `POST <PR>/edit`: `title`, `fromBranch`, `toBranch` 비었거나 255자 초과 `400`(`error.validation`), `body` 파라미터 없음 `413`. 브랜치가 바뀌었는데(숨은 입력이라 화면에서는 안 바뀜) 같은 조건의 다른 열린 요청이 있으면 `303`으로 `<받는 프로젝트>/pullRequest/<번호>/editform`에 경고(`pullRequest.duplicated`). 바꾼 브랜치가 그 프로젝트에 없으면 `400`(`error.validation`), 보내는 프로젝트에 푸시할 수 없는데(코드를 볼 수 없는 사람 포함) 보내는 브랜치를 바꾸면 `403`(I-633), 병합된 요청의 브랜치를 바꾸면 저장하지 않고 `303` 개요에 경고(`pullRequest.merged.branches.fixed`)이다. 브랜치를 바꾸면 그때까지의 승인을 해제한다(A-713). 성공은 `303`으로 개요(첨부 flash).
- 권한: `UPDATE`(화면의 `수정` 링크 조건과 같음).

---

## 6. 포크(fork)와 복제 안내(clone)

### 6.1 포크 폼

- `GET /:user/:project/newFork?forkOwner=`: `@AnonymousCheck(requiresLogin)`, `@IsCreatable(FORK)`, `@CodeAccessCheck`, `@RequiresVcs(FORK)`(`K:pullrequest/ForkController.kt`). 포크의 세 요청 모두 코드 접근을 구성원으로 제한한 프로젝트에서는 코드를 볼 수 있는 사람(구성원, 직접 추가한 팀의 사람, 사이트 관리자)만 쓴다. `forkOwner`가 내가 관리자(`ORG_ADMIN`)인 조직의 이름이면 그 조직, 아니면 내 로그인 ID가 대상(`D:pullrequest/ForkService.kt`). 모델: `original`(`소유자 / 이름`), `forkAction=$base/fork`, `cancelUrl=$base/pullRequests`, `forkOwner`, `forkName`(소유자에게 같은 이름이 있으면 `이름-1` 형태), `owners`(나 + 내가 관리자인 조직), `existing`(대상이 이미 포크한 프로젝트), `scopes`(고를 수 있는 공개 범위. 원본보다 넓지 않고, `PROTECTED`는 대상이 조직일 때만).
- 요소(`T:pullrequest/fork.html`):

| 요소 | 조건 | 동작 | 요청 | 응답 |
|---|---|---|---|---|
| 소유자 select `#project-owner` | 항상 | 바꾸면 `document.location.href = <option data-url>`(`.../newFork?forkOwner=<값>`)로 이동. 첫 항목은 내 로그인 ID(`selected` 없음), 조직은 현재 대상이면 selected | `GET` | 폼 다시 그림 |
| 이름 `#inputName` `name=name` | 항상 | 입력. 옆에 `project.name.alert`. 소유자 레이블은 `for="project-owner"`로 소유자 select를 가리킴(발견 PR-F18) | | |
| 공개 범위 라디오 `name=projectScope` | `scopes`에 든 `PUBLIC`, `PROTECTED`, `PRIVATE`(원본의 공개 범위보다 넓지 않은 것). 처음 값은 고를 수 있는 가장 넓은 것 | 선택 | | |
| 이미 포크함 안내 | `existing`이 있을 때 | `fork.already.exist`와 `원본 > 포크` 링크 목록. 없으면 도움말 이미지 `/assets/images/fork-pull/fork.jpg`와 `fork.help.*` 글 | | |
| `포크`(submit)와 `취소` | 항상 | | `POST <원본>/fork` 폼 인코딩: `owner`(숨은 입력과 select가 같은 이름), `name`, `projectScope` | 6.2 |

- 스크립트: `project.Fork.js`는 소유자 select의 `change`만 묶는다.

### 6.2 `POST .../fork`와 clone 화면

- `K:pullrequest/ForkController.kt`: `bind`가 `ProjectNameRules.violations(name)`이 있거나 `projectScope`가 모르는 값이거나 원본보다 넓은 공개 범위이면(D-169) `null`을 돌려주고, `/fork`는 `400`(`error.validation`, 프로젝트 레이아웃, 메뉴 `PULL_REQUEST`) 오류 화면이다(발견 PR-F17). 대상 소유자에게 같은 이름이 이미 있으면 `303`으로 `.../newFork?forkOwner=<대상>`에 경고 `project.name.duplicate`(조직의 팀이 쓰는 이름이면 `project.name.duplicate.team`). 아니면 **화면** `pullrequest/clone`(상태 200)을 그린다. 어노테이션 `@Transactional(readOnly = true)`.
- `T:pullrequest/clone.html`: `legend`(`fork.forking(원본 소유자, 원본 이름, 대상 소유자, 대상 이름)`)와 안내 2문단. 문서 준비 때 `NProgress.start()` 후 **3초 뒤** `yona.http.post(cloneUrl, {owner, name, projectScope}, cb)`를 보낸다. 응답 `{status, url}`: `status === "failed"`이면 `$yona.alert(fork.failed)` 확인 뒤 `location.replace(data.url)`, 아니면 곧바로 `location.replace(data.url)`. 요청 자체가 실패하면(시간 초과, 세션 만료, 서버 오류) 진행 막대를 끝내고 같은 알림(2단계 인증 설정 화면으로 넘어갔으면 그 까닭) 뒤 원본의 `pullRequests`로 간다.
- `POST .../clone`: `@IsCreatable(FORK)`, `@CodeAccessCheck`, `@RequiresVcs(FORK)`, `@ResponseBody`. 이름 규칙 위반이나 모르는 공개 범위, 원본보다 넓은 공개 범위, 같은 이름의 프로젝트나 팀이 있거나 원본이 없으면 `{"status":"failed","url":"<원본>/pullRequests"}`. 포크 중 예외도 같은 실패. 성공이면 `{"status":"success","url":"<새 프로젝트>"}`. 이 메서드에는 메서드 수준 `@AnonymousCheck(requiresLogin)`가 없고 클래스 수준만 있다(익명은 `IsCreatable`에서 `403`).

### 6.3 권한

`FORK` 만들기(누가 되는지는 [접근 제어](../subsystems/access-control.md)에 있다). Git과 Mercurial이 지원한다(`VcsCapability.FORK`).

---

## 7. 메시지(화면 글자) 점검

- 템플릿 14개가 `#{}`와 `msg()`로 쓰는 정적 키 118개(`git.View`, `git.Write`, `pullrequest.*`, `project.Fork` 스크립트의 `Messages()`까지 126개, 2026-12-29에 셈) 중 `messages_ko_KR.properties`와 기본 번들에 없는 것은 없다(동적 접두어 `pullRequest.review.form.`, `pullRequest.review.state.`, `pullRequest.state.`는 값 `commented|approved|changes_requested|dismissed|notice|pending`, `open|closed|merged|conflict`로 모두 있음. 다만 `State.REJECTED`, `RESOLVED`, `DRAFT`에는 `pullRequest.state.*` 키가 없어 이 상태 값이 나오면 키 이름이 그대로 보인다, `D:enumeration/Enumerations.kt`).
- 일본어, 러시아어, 우즈베크어 파일에도 이 키가 모두 있다(2026-11-11 조사 때는 일본어에 `pullRequest.merge` 등 일곱 개, 러시아어와 우즈베크어에 `pullRequest.merge`가 없었다). 없는 키는 기본 번들(영어 `messages.properties`)로 대체된다(`MessageSourceConfig`의 `setFallbackToSystemLocale` 기본 true).

---

## 8. 발견 사항(pullrequest-F)

번호는 이 영역 안에서 부른다. "서버 확인"은 컨트롤러와 서비스 코드를 읽은 사실, "추측"은 실행해 보지 못한 것이다.

| 번호 | 구분 | 내용 | 근거 |
|---|---|---|---|
| pullrequest-F1 **[재현됨, 심각, 수정됨, A-459]** | 서버 허점(화면은 제한, 서버는 없음) | 만들기와 병합 결과 요청은 보내는 프로젝트 구성원 여부, 연관 프로젝트 여부, 받는 프로젝트의 읽기 권한을 확인하지 않았다. 화면의 선택지만 제한했다. `mergeResult`는 번호만 주면 임의 프로젝트의 커밋 목록(작성자, 메시지)을, `newPullRequestForm`은 임의 프로젝트의 브랜치 이름을 돌려주었고 만들기도 임의 두 프로젝트 사이에 PR을 만들었다. (2026-11-11 수정: 세 요청 모두 보내는 쪽과 받는 쪽 프로젝트의 읽기 권한과 코드 접근 제한을 확인하고 못 읽으면 `403` `error.forbidden`. 2027-01-01부터 보내는 프로젝트에서 풀 리퀘스트를 보낼 수 있는지도 확인한다(I-664). 연관 프로젝트 여부는 확인하지 않는다) | `K:pullrequest/PullRequestCreateController.kt`, `D:pullrequest/PullRequestService.kt` |
| pullrequest-F2 **[재현됨, 수정됨, A-459]** | 서버 허점 | 변경 탭의 댓글 등록(`POST /:user/:project/pullRequest/:pullRequestId/comments`)은 `:pullRequestId`를 DB 번호로 찾고 그 PR이 URL의 프로젝트에 속하는지 확인하지 않았다. 스레드는 URL의 프로젝트 소속으로 만들어졌다. 위키도 "번호가 아니라 DB 번호"라고만 적었다. (2026-11-11 수정: 번호의 PR이 URL의 프로젝트(받는 프로젝트) 것이 아니면 `404`. 멘션 후보 `mentionListAtPullRequest`도 같다) | `K:code/ReviewCommentController.kt`, `K:project/MentionListController.kt`, `D:comment/ReviewCommentService.kt`, [web/review-comments.md](../web/review-comments.md) |
| pullrequest-F3 **[수정됨, R-159, A-459]** | 화면 일관성 | 코드 접근 구성원 제한은 목록에만 있고 개요, 변경(diff 내용), 타임라인, 상태에는 없었다. (2026-11-11 수정: 개요, 변경, 타임라인, 상태 GET에 `@CodeAccessCheck`를 붙여 비구성원은 `403`. 2026-12-29 수정: 상태를 바꾸는 요청과 멘션 후보에도 붙였다, A-764) | `K:pullrequest/PullRequestListController.kt`, `K:pullrequest/PullRequestViewController.kt`. v1.6 대조는 하지 않음 |
| pullrequest-F4 **[수정함, A-728, R-148]** | 스크립트 결함 | 지금은 처음 그린 상태와 같으면 다시 그리지 않고, 다시 그린 영역에는 처리기를 건다(시험 `gitview.test.mjs`). 고치기 전: 상태 폴링이 `#state`를 다시 그린 뒤 `yona.Request.bind`를 부르지 않는다. 첫 폴링은 항상 다시 그리므로(`sStateHTML` 초기값 `""`) 병합된 요청의 `삭제`와 `복원`(`data-request-method`)은 첫 폴링(10초) 이후 클릭에 반응하지 않는다. `복원`은 `<a href>`라 GET으로 이동해 `405`가 되었다 | `S:esm/service/git.View.js`, `S:esm/Request.js` |
| pullrequest-F5 **[검증: 수정함(A-464, 2026-11-11)]** | 화면과 서버 불일치 | 보낸 브랜치 `삭제`, `복원` 단추는 보낸 사람(`isContributor`)에게 보이지만 서버는 PR `UPDATE`를 요구하고, PR 작성자는 작성자 권한 목록(`AUTHOR_TYPES`)에 없어 받는 프로젝트의 구성원이 아니면 `403`이었다. (2026-11-11 수정: `canManageFromBranch`가 받는 프로젝트의 `UPDATE` 권한자 또는 보내는 프로젝트(자기 포크)의 구성원인 작성자를 허용한다. 2027-01-01부터는 보내는 프로젝트의 코드에 올릴 수 있는 작성자이다(I-602). 받는 쪽의 권한자도 자신이나 보낸 사람이 보내는 프로젝트에 올릴 수 있을 때만 지운다(I-618)) | `K:pullrequest/PullRequestPageAssembler.kt`, `K:pullrequest/PullRequestActionController.kt`, `src/main/kotlin/dev/yona/access/AccessControl.kt` |
| pullrequest-F6 **[검증: v1.6 결함 유지, 수정함(A-462, 2026-11-11)]** | 서버 허점 | 병합(`accept`)과 닫기(`close`)는 PR의 상태를 확인하지 않았다(화면은 열린 요청에서만 단추를 보임). 병합 충돌 결과(`CONFLICT`)는 별도 응답 없이 개요로 `303`이다. (2026-11-11 수정: 열려 있지 않은 요청의 병합과 닫기는 `400` `error.badrequest`. 충돌 결과의 `303`은 그대로) | `D:pullrequest/PullRequestWorkflow.kt`, `K:...ActionController.kt` |
| pullrequest-F7 **[검증: 결함 아님]** | 화면과 서버 | `닫기`, `다시 열기` 링크의 `href`가 POST 전용 주소라 JS 없이 열면 GET이 되어 `405`가 된다 | `T:pullrequest/view.html` |
| pullrequest-F8 **[검증: 결함 아님]** | 화면과 서버 불일치 | 구독 단추는 `WATCH` 권한으로 보이지만 서버(`POST /watch`)는 로그인과 `READ`만 본다 | `K:pullrequest/PullRequestViewController.kt`, `K:WatchController.kt` |
| pullrequest-F9 **[검증: v1.6 결함 유지, 수정함(A-462, 2026-11-11)]** | 화면과 서버 불일치 | 목록의 최근 푸시 알림 닫기(`DELETE .../pushedBranch/:id/delete`)는 서버가 프로젝트 `DELETE`(매니저, 조직 관리자, 사이트 관리자)를 요구하는데 화면은 포크 프로젝트를 읽을 수 있는 누구에게나 알림을 보이고, 닫기 단추는 조건이 없었다. (2026-11-11 수정: 닫기 단추는 보는 사람이 그 포크 프로젝트에 `DELETE` 권한이 있을 때만 그린다(`deletable`). 알림 줄은 그대로 보인다) | `K:pullrequest/PullRequestListController.kt`, `T:pullrequest/partial-search.html` |
| pullrequest-F10 **[검증: v2 추가 기능의 결함, 수정됨 A-460]** | 스크립트 누락(추측: 실행 안 함) | 목록에서 담당자 `#assignees`, 리뷰 요청 `#reviewRequested`, 라벨 `#labelIds`에는 이 화면에 change 처리기가 없었다. 보낸 사람 상자만 자동 제출했다. 이슈 목록은 `[data-search]` change에서 제출하는데(`S:esm/service/issue.List.js`) 코드 주고받기 목록에는 같은 코드가 없었다. (2026-11-11 수정: 세 상자의 change에서 `yona.Htmx.submit('#search')`를 부른다) | `T:pullrequest/partial-search.html` |
| pullrequest-F11 **[검증: v1.6 결함 유지, 미수정(v1.6과 같아 지침대로 유지)]** | 스크립트(브라우저 확인 안 함) | 두 단 보기 처리기를 htmx 교체 뒤 다시 붙이는 코드를 찾지 못했다 | `S:esm/service/twoColumnMode.js`, `S:common/yona.Htmx.js` |
| pullrequest-F12 **[검증: 결함 아님]** | 마크업 | 개요의 리뷰 판정 폼 `form#review-form`과 변경 탭의 줄 댓글 팝업 `div#review-form`(`common/review-form`)이 같은 `id`를 쓴다. 개요의 머리 `리뷰` 링크(`#review-form`)는 개요에서만 의미가 있다. 지금은 개요가 `CodeCommentBox.js`를 불러오지 않는다(조사한 때에는 `yona.git.View`가 `CodeCommentBox.init`을 불러 `#review-form`을 팝업용으로 읽었지만 그 안에 `form`, `textarea`가 없어 동작하지 않았다) | `T:pullrequest/view.html`, `T:common/review-form.html`, `S:esm/service/git.View.js`, `S:esm/CodeCommentBox.js` |
| pullrequest-F13 **[검증: v2 추가 기능의 결함, 수정됨 A-460]** | 스크립트 | `button.moreBtn` 처리기는 개요에서 문서 준비 때 한 번만 붙어, Ajax로 다시 읽은 타임라인 줄에는 붙지 않았다(만들기 폼은 `document.body` 위임이라 영향 없음). (2026-11-11 수정: 개요도 `$(document).on("click", "button.moreBtn", ...)`로 위임한다) | `T:pullrequest/view.html`, `S:pullrequest.Meta.js` |
| pullrequest-F14 **[검증: v2 추가 기능의 결함, 수정됨 A-460]** | 스크립트 | 타임라인 라벨 상자 글자색을 개요 인라인은 `.event > .label`에, `pullrequest.Meta.js`는 `.event > .badge`에 맞췄다. 서버가 그리는 라벨 상자는 `div.label.issue-label`이라 Ajax 새로 읽기 뒤에는 글자색이 다시 맞춰지지 않았다. (2026-11-11 수정: `pullrequest.Meta.js`도 `.event > .label`을 맞춘다. 지금은 두 곳의 코드를 `EventLabel.js` 하나로 합쳤다) | `S:esm/EventLabel.js`, `S:esm/service/pullrequest.Timeline.js`, `K:pullrequest/PullRequestPageAssembler.kt` |
| pullrequest-F15 **[검증: v2 추가 기능의 결함, 수정됨 A-460]** | 스크립트 | 상태 폴링이 충돌이면 `#btnAccept`만 숨겼다. v1.6에는 없던 분할 단추의 드롭다운 토글과 확인 폼은 그대로 남았다. 폴링은 `#btnAccept`가 있다고 가정해 병합 상자가 없는 화면에서도 호출하나 `$()`가 비어 아무 일 없다. (2026-11-11 수정: 충돌이면 `#merge-box` 전체를 숨기고 아니면 `inline-block`으로 보인다) | `S:esm/service/git.View.js`, `T:pullrequest/partial-info.html` |
| pullrequest-F16 **[검증: v1.6 결함 유지, 미수정(v1.6과 같아 지침대로 유지)]** | 메시지 누락 | `pullRequest.fromProjectId.required`, `pullRequest.toProjectId.required`가 메시지 파일에 없다(다섯 언어 모두) | `S:esm/service/git.Write.js`, `M:` |
| pullrequest-F17 **[검증: v1.6 결함 유지, 수정함(A-462, 2026-11-11)]** | v1.6 결함 재현 | 포크 이름 규칙 위반, 공개 범위 값 오류는 `500`이었다. (2026-11-11 수정: `/fork`는 `400` 오류 화면, `/clone`은 `{"status":"failed",...}`) | `K:pullrequest/ForkController.kt` |
| pullrequest-F18 **[검증: v1.6 결함 유지, 수정함(A-462, 2026-11-11)]** | 마크업 | 포크 폼 `label for="inputOwner"`가 가리키는 id가 없었다(select의 id는 `project-owner`). (2026-11-11 수정: `for="project-owner"`) | `T:pullrequest/fork.html` |
| pullrequest-F19 **[검증: 결함 아님]** | 서버 허점 | 임시 리뷰 삭제, 버리기 요청(`PendingReviewController`)에는 `@IsAllowed`가 없어 프로젝트 읽기 검사가 없다. 서비스가 내 임시 댓글만 다루므로 영향은 `404` 또는 무동작이다 | `K:pullrequest/PendingReviewController.kt` |
| pullrequest-F20 **[검증: 결함 아님]** | 시험 | `code.Diff`와 병합 상자 인라인 스크립트, 상태 폴링 후 바인딩을 직접 확인하는 JS 시험이 조사한 때에는 없었다. 지금은 `gitview.test.mjs`가 폴링 뒤의 바인딩과 충돌일 때의 병합 상자를, `scriptedges.test.mjs`와 `screenedges.test.mjs` 등이 `code.Diff`를, `splitbutton.test.mjs`가 분할 단추의 모양을 확인한다. 병합 상자 인라인 스크립트(방식 고르기와 확인 칸)를 실행하는 JS 시험은 여전히 없다 | `src/test/js/` |
| pullrequest-F21 **[검증: 결함 아님]** | 마크업 | 병합 상자의 `<script>`가 `partial-info` 조각 안에 인라인으로 들어 있어(함께 있던 `style` 규칙은 A-508에서 없앴다), 조각을 불러오는 모든 페이지(개요, 변경)에서 매번 다시 실행된다 | `T:pullrequest/partial-info.html` |

---

## 9. 범위 점검(담당 템플릿 14개)

| 템플릿 | 다룬 절 |
|---|---|
| `pullrequest/list.html` | 1 |
| `pullrequest/partial-search.html` | 1 (목록 줄, 필터, 탭, 푸시 알림, 두 단 보기, 페이지 막대) |
| `pullrequest/view.html` | 2.1, 2.4, 2.7, 2.8, 2.9 |
| `pullrequest/partial-info.html` | 2.2, 2.3 |
| `pullrequest/partial-branch.html` | 2.4 |
| `pullrequest/partial-state.html` | 2.5 |
| `pullrequest/partial-state-page.html` | 0.1, 2.5(상태 조각 틀), 2.8(폴링) |
| `pullrequest/partial-timeline.html` | 2.6 |
| `pullrequest/changes.html` | 3 |
| `pullrequest/create.html` | 4 |
| `pullrequest/partial-merge-result.html` | 4.4 |
| `pullrequest/edit.html` | 5 |
| `pullrequest/fork.html` | 6.1 |
| `pullrequest/clone.html` | 6.2 |

함께 읽은 공용 조각: `common/review-form.html`, `common/comment-form.html`, `common/comment-delete-modal.html`, `common/file-uploader.html`, `issue/partial-select-label.html`, `code/partial-comment-thread.html`(스레드 조각, [code.md](code.md) 8절).

---

## 갱신 기록 (2026-11-11 재조사)

기준: 커밋 `5ef425c98` 이후 소스(`git diff 5ef425c98..HEAD`)와 지금 코드를 다시 대조했다.

- 다시 확인한 템플릿: 14개(위 9절 목록 전부) + 공용 `common/review-form.html`, `code/partial-comment-thread.html`. 템플릿의 변경은 이미지 주소의 `@{}` 정리(컨텍스트 경로), 검색 자동 제출 스크립트, 닫기 단추의 `deletable` 조건, `fork.html` 레이블, 개요의 `moreBtn` 위임뿐이다.
- 내용을 고친 행과 문장: 30곳(Request.js 실패 알림 포함, 권한 행 `deletefrombranch`/`restorefrombranch`, 병합과 닫기의 열림 검사, 목록 필터 세 행과 닫기 단추 행, 상태 칸 요청 문단, 리뷰 카드 댓글 수, 만들기 폼 세 요청의 읽기 권한 `403`, 코드 접근 검사 `@CodeAccessCheck`, 댓글 등록과 멘션의 소속 검사, 병합 상자 충돌 처리, 포크 400과 실패 응답, 담당자 토스트 이스케이프, 라벨 글자색, `moreBtn` 위임, 권한 행렬 1행, 메시지 점검 문장, 발견 사항 F1, F2, F3, F5, F6, F9, F10, F13, F14, F15, F17, F18에 "2026-11-11 수정" 설명).
- 줄 번호만 고친 곳: 약 55곳(`PullRequestListController`, `PullRequestViewController`, `PullRequestActionController`, `PullRequestCreateController`, `ForkController`, `ReviewCommentController`, `MentionListController`, `AccessControl`, `ProjectCheckStage`, `git.View.js`, `view.html`).
- 더한 행: 0.2의 `labels.css` 설명 보강, 3.1 모델의 `canComment`, `resourceAllowed`, 1.1 모델의 `pushedBranches` 항목 필드. 없앤 행: 없음.
- 새로 더한 발견 사항: 없음.
