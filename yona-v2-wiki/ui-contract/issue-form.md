---
title: 이슈 작성과 수정 폼 화면 계약
type: ui-contract
sources:
  - src/main/resources/templates/issue/create.html
  - src/main/resources/templates/issue/edit.html
  - src/main/resources/templates/issue/partial-select-subtask.html
  - src/main/resources/templates/issue/partial-select-label.html
  - src/main/resources/templates/issue/partial-assignee.html
  - src/main/kotlin/dev/yona/web/issue/IssueCreateController.kt
  - src/main/kotlin/dev/yona/web/issue/IssueEditController.kt
  - src/main/kotlin/dev/yona/web/issue/IssueFormSupport.kt
  - src/main/kotlin/dev/yona/web/api/IssueFormApiController.kt
  - src/main/resources/static/assets/javascripts/esm/service/issue.Write.js
  - src/main/resources/static/assets/javascripts/esm/Subtask.js
updated: 2026-12-29
---

# 이슈 작성, 수정 폼 계약

> 실패 문구의 표는 요청이 서버의 처리기에 닿은 경우이다. 화면을 연 뒤 세션이 끝났거나 2단계 인증이 의무가 되어 요청이 로그인 화면이나 2단계 인증 설정 화면으로 넘어갔으면, 표의 상태별 문구 대신 그 까닭(`user.login.alert`, `twoFactor.enforced`)을 보인다. `error.failedTo`처럼 상태를 함께 적는 문구에는 상태 자리에 401이나 403과 그 까닭이 들어가고, `data-request-method` 단추는 새로 고친 화면에 서버의 안내가 보인다. 후보 검색과 주기 갱신은 알리지 않는다. 규칙은 [shell-scripts.md](shell-scripts.md) 3.1절과 3.2절에 있다(A-768).

공통 계약, 권한 행렬, 발견 사항(`issue-F1`...)은 [issue.md](issue.md)에 있다. 서버 서술은 [web/issue-create.md](../web/issue-create.md), [web/issue-edit.md](../web/issue-edit.md)에 있다. 경로 약어: `T/` = `src/main/resources/templates/`, `K/` = `src/main/kotlin/dev/yona/`, `J/` = `src/main/resources/static/assets/javascripts/`, `S/` = `app/assets/stylesheets/scss/`, `TEST/` = `src/test/kotlin/dev/yona/web/issue/`.

## 1. 화면 개요

| 화면 | URL | 컨트롤러 | 템플릿 | 어노테이션 |
|---|---|---|---|---|
| 작성 폼 | `GET /:user/:project/issueform?parentIssueId=&commentId=` | `IssueCreateController.newIssueForm` | `issue/create` | `@AnonymousCheck(requiresLogin, displaysFlashMessage)`, `@IsCreatable(ISSUE_POST)` |
| 작성 폼(최근 방문 프로젝트) | `GET /user/issues/new?commentId=` | `newDirectIssueForm` | `issue/create`(`fromGlobalMenu=true`) | 클래스 `@AnonymousCheck`만 |
| 작성 폼(내 프로젝트) | `GET /user/issues/new/mine` | `newDirectMyIssueForm` | 같음 | 같음 |
| 작성 | `POST /:user/:project/issues/latest`(멀티파트) | `newIssue` | 오류면 `issue/create`를 400으로 | `@IsCreatable(ISSUE_POST)` |
| 수정 폼 | `GET /:user/:project/issue/:number/editform` | `IssueEditController.editIssueForm` | `issue/edit` | `@NullProjectCheck` |
| 수정 | `POST /:user/:project/issue/:number/edit`(멀티파트) | `editIssue` | 오류면 `issue/edit`를 400으로 | `@NullProjectCheck` |

- **메뉴 꺼짐 검사**: 프로젝트 설정에서 이슈 메뉴(`menuSetting.issue`)를 끈 프로젝트에서는 작성 폼 `GET .../issueform`과 작성 `POST .../issues/latest`가 404(`error.notfound`, 프로젝트 레이아웃)이다. 경로 셋째 구간이 `issues`, `issue`, `issueform`, `copyLabels`이면 `ProjectCheckStage.checkMenuEnabled`가 막는다(`ProjectCheckStage.kt`). 수정 폼과 수정 제출의 `@NullProjectCheck` 단계도 같은 검사를 하므로 역시 404이다. `/user/issues/new`, `/user/issues/new/mine`은 프로젝트 어노테이션이 없어 이 검사를 거치지 않지만, 컨트롤러가 이슈 메뉴를 켠 프로젝트만 고른다(`IssueFormSupport.usesIssues`). 이슈 메뉴를 끈 프로젝트를 `targetProjectId`로 보내도 404이다.
- 레이아웃: `project-layout(제목, projectView, 'ISSUE', createPage|editPage)` + 왼쪽 사이드바 `project/menu :: sidebar(projectView, 'ISSUE')`(`create.html`, `edit.html`). 제목은 모델 `title`(메시지 키): 작성 `title.newIssue`, 검증 오류 `error.validation`, 수정 `title.editIssue`.
- 작성 폼 모델: `title`, `bodyValue`, `commentId`, `errors`, `fromGlobalMenu`, `projectView`, `canAssign`, `canMilestone`, `openMilestones`, `closedMilestones`, `hasMilestones`, `labelGroups`, `selectedLabelIds`, `movableProjects`, `parentOptions`, `selectedParent`, `targetProjectId`, `showSubtask`, `logoUrl`(`IssueCreateController.kt`, `IssueFormSupport.kt`). 입력이 틀려 다시 그릴 때는 받은 값으로 `titleValue`, `bodyValue`, `dueDateValue`, `assigneeLoginId`, `milestoneId`, `selectedLabelIds`를 채운다. 수정 폼은 그 위에 `issueNumber`, `issueId`, `draft`, `titleValue`, `bodyValue`, `authorId`, `dueDateValue`, `stateName`, `assigneeLoginId`, `milestoneId`, `hasChild`, `canUpdate`, `canUpdateState`, `canUpdateAssignee`, `canUpdateMilestone`, `authoredByViewer`, `notifiesByMail`, `hiddenParent`를 더한다(`IssueEditController.kt`).
- 작성 폼의 본문 초기값: 저장소의 `ISSUE_TEMPLATE.md`(비어 있지 않으면). `parentIssueId`를 주면 템플릿을 쓰지 않고 빈 본문(`IssueCreateController.kt`). `/user/issues/new`에 `commentId`를 주면 `{댓글 본문}\n\n_Originally posted by @작성자 in {댓글 주소}`(읽을 수 없는 프로젝트의 댓글이거나 남의 초안에 달린 댓글이면 404). `issueform`의 `commentId`는 숨은 `referCommentId`에만 실린다. 작성한 이슈가 초안이 아니고 원 댓글의 이슈에 댓글을 쓸 수 있으면 그 이슈에 `issue.derived: 새 이슈 주소` 한 줄 댓글을 단다.
- `/user/issues/new*`: `new`는 최근 방문한 프로젝트 가운데 지금 읽을 수 있고 이슈 메뉴를 켠 가장 최근 것, `new/mine`은 이슈 메뉴를 켠 내 프로젝트(`inbox`, `_private`, 최근 만든 비공개, 최근 만든 공개 순)를 쓴다. 그런 프로젝트가 없으면(비로그인 포함) 경고 `project.is.empty`를 남기고 같은 주소에서 첫 화면(`forward:/`)을 그린다. `fromGlobalMenu=true`이면 스크립트가 `.subtask-message`를 자동 클릭해 하위 이슈/프로젝트 선택을 펼친다(`create.html`).

## 2. 레이아웃 계약

- `.page-wrap-outer > .project-page-wrap.shell.shell-below-banner > (사이드바) + .shell-main > .content-wrap.frm-wrap > form#issue-form[multipart]`(`create.html`).
- 위 줄 `col-lg-12`: (수정은 `dt`에 번호 `#N` 또는 `Draft` 표시) 제목 `title-input`(`col-lg-11`) + "옵션"(`.subtask-message`, `issue.option`, `col-lg-1`), 제목 오류(`.message.w-100`), 하위 이슈 선택 `div.subtask-wrap`(`create.html`).
- 아래 줄: 왼쪽 `col-lg-9.span-left-pane`(에디터, 파일 올리기, 단추 줄 `.actrow.right-txt`), 오른쪽 `col-lg-3.span-hard-wrap.right-menu`(상태, 담당자, 마일스톤, 마감일, 라벨, 숨은 입력).
- 모바일(720px 이하)에서는 `col-lg`가 세로로 쌓이고 `.span-left-pane`은 100%지만(`S/_responsive.scss`), 이 폼에는 `hide-in-mobile`이 없으므로 모든 항목이 그대로 있다(`.span-right-pane`이 아니라 `right-menu`이기 때문이다).
- 상태별 차이:
  - 작성: 하위 이슈 선택은 `showSubtask`(= `parentIssueId != null`, 또는 다시 그린 폼에서 `targetProjectId != null`)일 때만 펼침. 아니면 접혀 있고 두 select는 `disabled`.
  - 수정: `showSubtask`는 항상 참(수정 중이므로 `current != null`, `IssueFormSupport.kt`), 펼쳐져 있고 select 활성.
  - 담당자 `dl`: 작성은 `canAssign`(프로젝트 구성원 이상), 수정은 `canUpdateAssignee`.
  - 마일스톤 `dl`: 작성은 `canMilestone`(마일스톤 메뉴 켬 + 구성원 이상), 수정은 메뉴 켬 + `canUpdateMilestone`. 열린 마일스톤이 없으면(작성) 또는 마일스톤이 하나도 없으면(수정) "새 마일스톤" 링크.
  - 수정 단추 줄: 초안이면 `button.draft.publish`(한국어 "발행")와 `button.draft.save`("초안으로 저장"), 초안이 아니면 `저장`(둘 다 `canUpdate`일 때만), `취소`는 항상.

## 3. 동작 요소 표

### 3.1 작성 폼(`create.html`)

| 요소 | 종류 | 조건 | 동작 | 요청(바디 필드) | 응답과 이어지는 동작 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 제목 `title-input#title[name=title]` | 커스텀 요소(`lib/title-input/title-input.min.js`) | 항상 | 자동 초점. Enter를 누르면 본문 textarea로 초점 이동(전송하지 않음). 입력 중 제목 머리말 자동 완성: `src`로 `GET /{owner}/{name}/titleHeads?query=` 호출, 후보 중 라벨을 고르면 라벨 선택 상자에서 그 라벨을 선택(배타 분류면 같은 분류의 앞 선택 해제) 후 `Label: 이름` 알림 3초(이름은 `$yona.escapeHtml`로 감쌈, `TitleHeadAutoCompletion.js`) | `title=`(`maxlength=250`) | | 제출 때 서버가 255자 초과를 `error.maxLength`로 거부(`issue-F11`) | `create.html`, `J/esm/service/issue.Write.js`, `J/esm/TitleHeadAutoCompletion.js`, `K/web/api/IssueFormApiController.kt` |
| "옵션" `.subtask-message` | 단추형 글자 | 항상 | 클릭하면 하위 이슈 영역 토글, 켜지면 `option-on` 클래스, 두 select의 `disabled`를 뒤집는다(접히면 비활성이라 폼에 실리지 않음) | | | | `create.html`, `J/esm/Subtask.js` |
| 대상 프로젝트 `select#targetProjectId[name=targetProjectId]` | select2(`data-format=projects`) | 하위 이슈 영역이 펼쳐졌을 때 활성. 옵션: 현재 프로젝트, 그 밖에 즐겨찾기했거나 최근 방문했거나 속한 프로젝트 가운데 읽을 수 있고 이슈 메뉴를 켠 것(`movableProjects`)(소유자, 로고) | 현재 프로젝트가 아닌 것을 고르면 부모 이슈 select를 첫 빈 값으로 되돌리고 비활성, 부모 칸(`.subtask-parent`)을 숨기고 `issue.subtask.willMove` 알림 4초(이름은 `$yona.escapeHtml`로 감쌈, `Subtask.js`). 현재 프로젝트로 되돌리면 다시 활성이 되고 앞서 고른 부모가 돌아온다 | `targetProjectId=`(활성일 때) | | 대상 프로젝트에 `ISSUE_POST` 생성 권한 필요, 없으면 403. 이슈 메뉴를 끈 프로젝트면 404(`IssueCreateController.kt`) | `partial-select-subtask.html`, `Subtask.js` |
| 부모 이슈 `select#parentId[name=parentIssueId]` | select2(`data-format=issues`) | 위와 같음. 옵션: 빈 값(안내 `issue.subtask.select`), 미리 고른 부모(`selectedParent`), 그 프로젝트의 부모 없는 이슈 최대 300개(최신순, 초안 제외)(`#번호. 제목`) | 선택 | `parentIssueId=` | 하위 이슈로 만들어진다 | 같은 프로젝트의 읽을 수 있는 이슈만 부모가 된다. 이미 하위 이슈인 것과 없는 번호는 무시한다(`IssueService.kt`) | `partial-select-subtask.html`, `IssueFormSupport.kt`, `IssueListService.kt` |
| 본문 에디터 `textarea[name=body]#editor-body-*` | `common/editor`(탭: 편집, 미리보기, 체크리스트 추가 단추, 서식 도구) | 항상. `tabindex=2` | 임시 저장(5초), `beforeunload` 경고(`issue.error.beforeunload`, 본문이 비어 있지 않을 때만, 한 번 초점을 받은 뒤부터), `@`와 `#` 자동 완성 | `body=` | | | `create.html`, `issue.Write.js`, `yona.Mention({url: {base}/mentionList})`(`create.html`) |
| 파일 올리기 | `common/file-uploader('ISSUE_POST', null)` | 로그인 사용자(`!currentUser.anonymous`) | 업로드 영역 `#upload`. 올린 파일은 임시 첨부 | `POST /files`, 폼의 `temporaryUploadFiles` | 작성 때 이슈 첨부로 옮겨진다 | 로그인 | `create.html` |
| 담당자 `select#assignee[name=assigneeLoginId]` | select2(`yonaAssgineeModule`, 업데이트 주소 없음) | `canAssign` | 열면 `GET /{owner}/{name}/assignableUsers`(검색어 없음: "나에게 할당" + 담당 가능 사용자들, 검색어 있음: 활성 사용자 10명). 선택해도 저장 요청은 없다(알림 문구가 있으면 담당자 이름을 `$yona.escapeHtml`로 감싸 보임, `issue.Assginee.js`) | `assigneeLoginId=` | | `@IsAllowed(READ)`, JSON이 아니면 406 | `create.html`, `partial-assignee.html`, `J/esm/service/issue.Assginee.js`, `K/web/api/IssueFormApiController.kt` |
| 마일스톤 `select#milestoneId[name=milestoneId]` | select2(`data-format=milestone`) | `canMilestone`이고 열린 마일스톤이 있을 때. 없으면 "새 마일스톤" 링크(`target=_blank`, `@{${base}/newMilestoneForm}`) | 선택 | `milestoneId=`(`-1`은 없음) | 서버는 번호의 마일스톤이 이슈의 프로젝트 소속일 때만 붙이고, 다른 프로젝트의 번호는 없는 것으로 보아 마일스톤 없이 만든다(`IssueService.kt`) | 마일스톤 칸 표시는 `canMilestone` (`issue-F11`) | `create.html` |
| 마감일 `input#issueDueDate[name=dueDate][data-toggle=calendar]` | 달력 | 항상 | 날짜 선택. 제출 때 `isValidDate` 검사 | `dueDate=yyyy-MM-dd` | 형식이 틀려 400으로 다시 그리면 입력란 아래에 `issue.error.invalid.duedate` | | `create.html` |
| 라벨 `select#labelIds[multiple]` | select2(`data-format=issuelabel`, `data-close-on-select=false`) | 프로젝트에 라벨이 있을 때. `[편집]` 링크는 `view.manager`일 때 | 배타 분류의 라벨을 고르면 같은 분류의 앞 선택을 해제 | `labelIds=`(여러 번) | 대상 프로젝트가 다르면 서버가 라벨을 버린다. 배타 분류의 라벨을 둘 이상 보내면 400으로 폼을 다시 그리고 경고 `issue.massUpdate.exclusiveLabels`(`IssueCreateController.kt`) | | `create.html`, `partial-select-label.html` |
| 숨은 `referCommentId` | 숨은 입력 | 항상(값 = `commentId`) | | `referCommentId=` | 초안이 아니면 원 댓글에 파생 이슈 댓글 | | `create.html` |
| 숨은 `isDraft` | 숨은 입력 | 항상, 초기값 `false` | "초안으로 저장"이 제출하는 동안만 `true`로 바꾼다 | `isDraft=true\|false` | | | `create.html` |
| "저장" `#button-save` | 제출 단추 | 항상 | 클릭하면 3초간 `disabled`, 폼 제출(`submit` 핸들러가 제목 비었는지(`issue.error.emptyTitle` 경고창), 마감일 형식(`issue.error.invalid.duedate`)을 검사하고 임시 저장 내용 삭제) | `POST {base}/issues/latest` 멀티파트: `title`, `body`, `parentIssueId`, `targetProjectId`, `assigneeLoginId`, `milestoneId`, `dueDate`, `labelIds`, `referCommentId`, `isDraft=false`, `filePath`, `temporaryUploadFiles` | 성공 `303 → {대상 프로젝트}/issue/{번호}`(첨부 처리 결과 flash). 검증 오류는 `400`으로 이 폼을 다시 그린다 | `@IsCreatable(ISSUE_POST)`: 비로그인 403, 공개 프로젝트의 로그인 사용자 허용, 비공개 프로젝트의 비구성원 403 | `create.html`, `issue.Write.js`, `IssueCreateController.kt` |
| "초안으로 저장" `#draft-save-btn` | 단추 | 항상(툴팁 `button.draft.save.description`, 위쪽) | 3초 `disabled`, `isDraft=true`로 바꾸고 제출한 뒤 `false`로 되돌린다(제출이 막혔을 때 값이 남지 않게) | 위와 같음 | 초안 상태로 저장, 알림과 활동 이벤트를 만들지 않는다 | 같음 | `create.html` |
| "취소" | 링크 | 항상 | `javascript:history.back()` | | | | `create.html` |

서버 검사 순서(`IssueCreateController.kt`): 프로젝트 없음 404, 제목 비었음 `error.required`, 255자 초과 `error.maxLength`, 마감일 형식 `error.invalid.java.util.Date` → 오류가 있으면 쓰던 내용을 채운 폼을 400으로 다시 그린다(제목과 마감일 오류가 화면에 나온다, `issue-F14`). 그다음 `targetProjectId`가 숫자가 아니거나 없는 프로젝트면 경고 `error.notfound.project`와 400 폼, 생성 권한이 없으면 403, 이슈 메뉴를 끈 프로젝트면 404. `body` 파라미터가 없으면 `413` 화면(멀티파트에서는 본문 크기 한도가 적용되지 않아 파라미터 자체가 없을 때만 해당). 마지막으로 배타 분류의 라벨이 둘 이상이면 400 폼과 경고 `issue.massUpdate.exclusiveLabels`이다.

### 3.2 수정 폼(`edit.html`)

작성 폼과 같은 요소는 같다(제목, 하위 이슈, 에디터, 파일, 담당자, 마감일, 라벨). 다른 점:

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 숨은 `authorId`, `isDraft`(false), `isPublish`(false) | 숨은 입력 | 항상 | `isDraft`, `isPublish`는 아래 단추가 제출하는 동안만 `true`로 바꾼다 | `authorId=`(서버는 읽지 않는다), `isDraft=`, `isPublish=` | | | `edit.html`, 서버 `IssueEditController.kt` |
| 상태 `#state[data-name=state]` | 드롭다운 | `canUpdateState`. 항목 `OPEN`, `CLOSED`(현재 상태에 `active`, `data-selected`) | **동작한다**(정정, 브라우저 확인). `common/scripts.html`가 `.btn-group[data-name]`(`data-activate="manual"`이 아닌 것)을 `yona.ui.Dropdown`으로 초기화해 숨은 입력 `state`와 라벨을 만든다. 항목을 누르면 `state=OPEN\|CLOSED`가 폼에 실린다 | `state=OPEN\|CLOSED` | 서버는 `state`가 없거나 `OPEN`, `CLOSED`가 아니면 현재 상태를 유지한다 | 이슈 `UPDATE` | `edit.html`, `common/scripts.html`, `IssueEditController.kt`, `K/domain/issue/IssueService.kt` |
| 마일스톤 | select | 메뉴 켬 + `canUpdateMilestone`. 열린/닫힌 optgroup 모두. 마일스톤이 없으면 "새 마일스톤" 링크(`@{${base}/newMilestoneForm}`) | | `milestoneId=`(보내지 않으면 **마일스톤 없음**으로 지워진다) | 다른 프로젝트의 마일스톤 번호도 없는 것으로 보아 지워진다(`IssueService.kt`). 다른 프로젝트로 옮기는 수정이면 마일스톤은 늘 비운다 | | `edit.html` |
| 마감일 | 달력 | 항상, 값 `dueDateValue` | | `dueDate=` | | | `edit.html` |
| "알림 메일" 체크 `#notificationMail[name=notificationMail][value=yes]` | 체크박스 | `!draft and authoredByViewer`(작성자 본인이 초안이 아닌 이슈를 고칠 때), 기본 체크(다시 그린 폼에서는 보낸 값, `notifiesByMail`) | 체크되면 작성자가 고쳐도 변경 이벤트와 알림을 남긴다 | `notificationMail=yes` | | | `edit.html`, `IssueEditController.kt` |
| "저장" `#button-save` | 제출 단추 | `canUpdate and !draft` | 3초 `disabled` 후 제출 | `POST {base}/issue/{n}/edit` | `303 → {이슈 위치}/issue/{번호}`(옮겼으면 새 위치) | 이슈 `UPDATE` | `edit.html` |
| "발행" `#button-draft-publish` | 제출 단추 | `canUpdate and draft` | 기본 제출을 막고 `confirm(button.draft.publish.description)`. 확인하면 3초 `disabled`, `isPublish=true`, 제출. 툴팁(위 왼쪽) | 위와 같음 + `isPublish=true` | 새 번호, 열림 상태, 이력 비움, 생성 활동 발행 | 같음 | `edit.html` |
| "초안으로 저장" `#draft-save-btn` | 단추 | `canUpdate and draft` | `isDraft=true`로 제출 | 같음 + `isDraft=true` | 초안 상태 유지 | 같음 | `edit.html` |
| 임시 저장 지우기 `.editor-clear-temporary-button` | 단추(`common/editor` 안 `#button-clear-temporary`) | `localStorage[location.pathname]`이 있을 때만 `.editor-clear-temporary`를 보인다(`edit.html`) | 저장된 초안을 지우고 페이지 새로고침, 툴팁 `button.clear.temporary.description` | 없음 | | | `edit.html` |
| "취소" | 링크 | 항상 | `history.back()` | | | | `edit.html` |

수정 서버 검사 순서(`IssueEditController.kt`, 이슈 메뉴가 꺼진 프로젝트에서는 `@NullProjectCheck` 단계에서 404이다): 프로젝트가 없거나 프로젝트와 이슈를 모두 읽을 수 없으면 비로그인은 로그인 화면, 로그인 사용자는 오류 화면 403(`@NullProjectCheck`), 이슈 없음 404 프로젝트 오류 화면, 읽기 권한 없음(남의 초안 포함) 403, 제목, 마감일 오류 400 폼(보낸 값을 채운다. 제목이 비었으면 고치기 전 제목), 수정 권한 없음 403, `targetProjectId`가 없는 프로젝트면 400 폼과 `error.notfound.project` 경고, 생성 권한 없음 403, 옮길 프로젝트의 이슈 메뉴가 꺼져 있으면 404, `body` 없음 413, 새로 고른 라벨 때문에 하나만 고르는 분류의 라벨이 둘 이상이 되면 400과 쓰던 내용을 채운 폼, 경고 `issue.massUpdate.exclusiveLabels`(이미 달린 것만으로 둘 이상이면 받는다, A-750). 수정 폼 열기: 이슈가 없으면 **404 상태에 403 모양**의 화면, 남의 초안이면 403 상태에 404 모양의 화면, 읽기 권한 없음 403.

### 3.3 `title-input`, 에디터 등 공통 부품

에디터(`common/editor`), 파일 올리기(`common/file-uploader`), 서식 도구, 임시 저장은 `common` 담당이 정리한다. 이 폼이 에디터에 주는 값: 이름 `body`, `tabindex=2`, 모드 `content-body`(`create.html`).

## 4. 스크립트 동작

- 불러오는 모듈: `Subtask.js`, `issue.Assginee.js`, `title-input.min.js`, `TitleHeadAutoCompletion.js`, `issue.Write.js`, 공통 `common/markdown`, `common/select2`, `common/calendar`, `labels.css`(`GET {base}/issue/labels.css`)(`create.html`). 폼 `action`, `labels.css` 링크, 스크립트에 넘기는 주소(`sIssueListURL`, 멘션 `url`, 담당자 `assignableUsers`, 제목 머리말 `titleHeads`)는 모두 `@{}`로 컨텍스트 경로를 가진다(`create.html`, `edit.html`). 라벨 선택 조각의 `[편집]` 링크도 같다(`partial-select-label.html`).
- `$yona.loadModule("issue.Write", {sMode, sIssueListURL, elTextarea, elDueDate})`(`create.html`). 수정 폼은 `sIssueId`를 더한다(`edit.html`).
  - 본문 입력란이 든 폼의 `submit`에 `_onSubmitForm`을 건다(머리글의 검색 폼은 제외, `issue.Write.js`): 제목을 trim해서 비었으면 알림창 `issue.error.emptyTitle` 후 제출 중단, 마감일이 `isValidDate`가 아니면 `issue.error.invalid.duedate` 알림 3초 후 중단, 통과하면 `beforeunload` 해제, 기다리던 임시 저장 타이머 취소와 임시 저장 삭제.
  - 도달하지 않던 마일스톤 새로고침 코드(`issue-F2`)는 지금 없다. `#options`를 찾는 `welIssueOptions`는 남아 있으나 쓰이지 않고 그 요소도 없다.
- 제출 단추는 `click`에서 3초간 `disabled`로 만들고 `form.submit()`을 부른다(`create.html`). 그래서 `submit` 핸들러의 검증이 실행된다. `#button-save`는 `type="submit"`이고 핸들러가 `preventDefault`를 하지 않지만, 핸들러가 먼저 단추를 `disabled`로 만들므로 HTML 표준에 따라 단추의 기본 제출은 이어지지 않는다.
- 담당자 모듈 `yonaAssgineeModule(/{owner}/{name}/assignableUsers, "", 메시지)`(`create.html`): 갱신 주소가 비어 있어 선택해도 저장 호출이 없다.
- 로컬 저장소: `localStorage[location.pathname]`에 본문 초안(5초 입력 멈춤 뒤), 두 폼 모두 저장된 초안이 있으면 열 때 `textarea`를 그것으로 채운다(`temporaryUploadFiles`와 별개).
- 툴팁: `tippy`(`#draft-save-btn` 등)로 `button.draft.save.description`, `button.draft.publish.description`을 `maxWidth: 'none'`으로 보인다.

## 5. 단축키

이 두 화면에 화면 범위 단축키 등록은 없다(`setKeymapLink` 호출 없음). 에디터 안의 입력 단축키와 전역 키는 `common` 담당이다. 폼 입력란에 초점이 있으면 전역 이동 키는 동작하지 않는다(`ShortcutKey.js`의 `bFormInput`). 제목 입력란의 Enter는 본문으로 초점을 옮긴다.

## 6. 팝업과 확인창

- `confirm()`(브라우저 기본): 초안 게시 확인(`edit.html`). 취소하면 `false` 반환(제출 안 함).
- `$yona.alert`: 제목 비었음. `$yona.notify`: 날짜 형식, 하위 이슈 프로젝트 이동 안내, 라벨 자동 선택 안내.
- 툴팁(`tippy`): 초안 저장, 게시, 임시 저장 지우기.
- 모달은 없다.

## 7. 요청과 응답 계약

| 요청 | 형태 | CSRF | 성공 | 오류 |
|---|---|---|---|---|
| `POST .../issues/latest` | 멀티파트 폼(브라우저 폼 제출) | 제출 직전 `_csrf` 숨은 입력(`yona.Csrf.js`) | `303 Location` | 400 폼(검증, 라벨 분류), 403(권한, 대상 프로젝트), 404(이슈 메뉴가 꺼진 프로젝트와 대상 프로젝트), 413(본문 없음) |
| `POST .../issue/{n}/edit` | 멀티파트 | 같음 | `303` | 400 폼(검증, 라벨 분류), 403, 404, 413 |
| `GET .../titleHeads?query=` | `title-input`이 fetch | | `{"result":[{name,frequency,category,searchText,...},...]}`: 머리말 후보 + 프로젝트의 모든 라벨(`id`, `labelColor`, `isExclusive`, `categoryId`) | JSON 아니면 406 |
| `GET .../assignableUsers?query=` | select2 | | 사용자 노드 배열 | 406 |
| `GET .../mentionList?...` | 멘션 | | `{result:[...]}` | 403, 404 |
| `POST /files` | 업로더 | 헤더 토큰 | 임시 첨부 JSON | 첨부 담당 |

`Accept`와 `HX-Request`에 따라 달라지는 응답은 이 화면에 없다(htmx를 쓰지 않는다).

## 8. 권한 행렬

| 기능 | 비로그인 | 로그인 비구성원(공개) | 구성원 | 프로젝트 관리자 | 조직 관리자 | 사이트 관리자 |
|---|---|---|---|---|---|---|
| 작성 폼 열기(이슈 메뉴가 꺼진 프로젝트는 모두 404) | 로그인으로 303 | 허용 | 허용 | 허용 | 허용 | 허용 |
| 작성 폼에서 담당자, 마일스톤 칸 | 없음 | 안 보임(`ISSUE_ASSIGNEE`, `ISSUE_MILESTONE`은 공개 프로젝트 비구성원 생성 대상이 아님, `AccessControl.kt`) | 보임 | 보임 | 보임 | 보임 |
| 작성 | 403 | 허용(공개), 비공개는 403 | 허용 | 허용 | 허용 | 허용 |
| 수정 폼 열기 | 읽기 권한이면 열림("원본 보기") | 열림(저장 단추 없음) | 열림, 저장 가능 | 가능 | 가능 | 가능 |
| 수정 저장 | 403 | 작성자 또는 담당자만 | 가능 | 가능 | 가능 | 가능 |
| 초안 발행 | 403 | 작성자만(작성자 권한) | 작성자만 | 작성자만 | 작성자만 | 작성자만 |
| 다른 프로젝트로 이동(대상 프로젝트 선택) | 불가 | 대상 프로젝트에 이슈 생성 권한이 있을 때 | 같음 | 같음 | 같음 | 같음 |

위 표에서 초안 발행이 아닌 행은 초안이 아닌 이슈의 것이다. 초안은 작성자만 보고 고친다. 사이트 관리자도 남의 초안은 열지 못한다(`AccessControl.isAllowed`가 삭제가 아닌 연산을 거절, `IssueViewController.kt`). 남의 초안의 수정 폼은 403이고(`IssueEditController.editIssueForm`), 게시된 이슈를 초안으로 되돌리는 것도 작성자만 한다(A-711).

## 9. 경계 값

| 값 | 화면 | 서버 |
|---|---|---|
| 제목 길이 | `maxlength=250`(`create.html`, `edit.html`) | 255 초과 거부(`IssueCreateController.kt`, `IssueEditController.kt`) |
| 부모 이슈 후보 | | 최대 300개, 부모가 없는 이슈, 상태 구분 없음, 초안 제외(`IssueFormSupport.kt`, `IssueListService.kt`) |
| 마감일 형식 | `YYYY-MM-DD` | `yyyy-MM-dd` 엄격(비관용), 틀리면 `error.invalid.java.util.Date` |
| 마감일 저장 | | 그날의 마지막 초(`MilestoneService.lastSecondOfDay`) |
| 버튼 재활성화 | 3초 | |
| 임시 저장 | 입력 멈춤 5초, 보관 1시간 | |
| 본문 크기 | | 멀티파트에는 한도 없음(`TextBodyLimitFilter`는 urlencoded만) |

## 10. 시험 근거

`TEST/IssueCreateTest.kt`(폼, 등록, 직접 만들기), `TEST/IssueEditTest.kt`(폼, 수정), `src/test/kotlin/dev/yona/web/api/IssueFormApiTest.kt`(제목 머리말, 담당자 후보). 스크립트는 `src/test/js/writeforms.test.mjs`(`issue.Write.js`와 두 템플릿의 제출 단추), `tasklist.test.mjs`와 `screenedges.test.mjs`(`Subtask.js`), `titlehead.test.mjs`(`TitleHeadAutoCompletion.js`)가 확인한다. 상태 드롭다운 동작을 확인하는 시험은 없다(`IssueEditTest.kt`는 현재 값이 채워지는지만 본다).

## 갱신 기록 (2026-11-11 재조사)

- 다시 확인한 템플릿 5개: `issue/create.html`, `issue/edit.html`, `issue/partial-select-subtask.html`, `issue/partial-select-label.html`, `issue/partial-assignee.html`. `IssueCreateController`, `IssueEditController`, `IssueFormSupport`, `IssueFormApiController`, `IssueService`(마일스톤 소속 확인), `issue.Write.js`, `Subtask.js`, `TitleHeadAutoCompletion.js`, `issue.Assginee.js`, `ProjectCheckStage`도 대조했다. 컨트롤러와 `issue.Write.js`는 5ef425c98 이후 바뀌지 않았다.
- 내용을 고친 행: 약 8개(이슈 메뉴 꺼짐 404와 수정 폼의 예외, 작성과 수정의 마일스톤 소속 확인 두 행, 컨텍스트 경로가 붙는 주소, 알림의 `$yona.escapeHtml`, 요청과 응답표, 권한 행렬 한 줄).
- 줄 번호만 고친 곳: 2개(`IssueService.kt`, `AccessControl.kt`).
- 더한 행: 없음. 없앤 행: 없음. 새 발견 사항: 없음(발견 사항 번호는 [issue.md](issue.md)가 가진다).
- `issue.md`의 issue-F11(다른 프로젝트의 마일스톤 번호)은 이 파일이 가리키는 동작이 바뀌었으므로 issue.md 담당이 수정 표시를 확인해야 한다.
