---
title: 풀 리퀘스트 리뷰 판정
type: web
sources: [app/controllers/ReviewApp.java:36-75, app/models/PullRequest.java:194, app/models/PullRequest.java:626-650, app/models/PullRequest.java:1032-1062, app/controllers/PullRequestApp.java:435, app/actors/PullRequestActor.java:36-52, app/models/enumeration/EventType.java:31, app/views/git/partial_info.scala.html:43-60, app/views/git/partial_list.scala.html:61-65]
updated: 2026-12-31
---

# 풀 리퀘스트 리뷰 판정 (X-12, D-35)

**상태: 구현 완료(2026-10-29).** 결정과 이유는 [decisions.md D-35](../decisions.md)에 있고 이 문서는 구현할 때 따른 상세이다. 필요한 승인 수와 병합 차단은 그 뒤 프로젝트 설정의 리뷰어 수에서 받는 브랜치의 규칙 묶음으로 옮겨 갔다(D-45, D-46, [../architecture/rulesets.md](../architecture/rulesets.md)). 아래에서 달라진 곳은 "지금은"으로 적는다. v1.6의 "리뷰 완료/취소"를 GitHub의 리뷰(Comment, Approve, Request changes) 하나로 합친다. 동치 점검이 끝났으므로 v1.6 동작을 의도해서 바꾸며 바뀐 점은 [differences-from-v16.md](../architecture/differences-from-v16.md)에 올린다.

## v1.6의 지금 동작 (바뀌는 대상)

| 항목 | v1.6 |
|---|---|
| 리뷰 완료 | `POST .../review`(`ReviewApp.review`, `ACCEPT` 권한)가 `pull_request_reviewers`에 본인을 넣고 알림과 이벤트(`PULL_REQUEST_REVIEW_STATE_CHANGED`, DONE)를 남긴다 |
| 리뷰 취소 | `POST .../unreview`가 본인을 빼고 이벤트(CANCEL)를 남긴다. 짧은 시간(`notificationDraftTime`) 안에 되돌리면 직전 이벤트를 지운다 |
| 병합 조건 | 프로젝트가 리뷰어 수를 켜면(`isUsingReviewerCount`) 리뷰어 수가 `defaultReviewerCount` 이상이어야 한다(`PullRequest.isReviewed`, `PullRequestApp.accept:435`). 우회 없음 |
| 새 커밋 | 새 커밋이 들어오면 리뷰어를 모두 비운다(`PullRequestActor:46`) |
| 병합 커밋 | 리뷰어마다 `Reviewed-by: 이름 <이메일>` 줄을 붙인다 |
| 화면 | 개요 상태 영역의 리뷰어 아바타와 버튼(`partial_info`), 목록의 리뷰어 수 표시(`partial_list`) |

## 바뀌는 점

1. **판정**: Comment, Approve(승인), Request changes(변경 요청) 세 가지. 요약 본문과 함께 제출한다. 본문은 Comment와 Request changes에서 필수, Approve에서 선택(GitHub과 같다). 마크다운으로 그리고 길이 한도는 댓글과 같다. 이 단계에서는 첨부와 임시 저장(PENDING)과 다시 리뷰 요청을 두지 않았다. 임시 저장과 리뷰 요청은 그 뒤 더했다(아래 절).
2. **이력과 최신 판정**: 제출한 리뷰는 모두 `pull_request_review`에 쌓는다. 정책(병합 조건, 표시)에는 리뷰어별 **최신 유효 판정**만 쓴다. 해제된 리뷰는 Comment로 취급한다. 댓글 판정도 최신 판정이 될 수 있어 승인 뒤의 댓글 리뷰는 승인을 거둔다(A-195). GitHub 동작은 문서로 확인되지 않았고 자료가 엇갈린다. 선생님이 이 동작을 **유지하기로 확정**하셨다(2026-10-29). 승인을 유지한 채 의견만 남기려면 의견을 승인과 함께 제출한다(승인 판정에는 본문을 쓸 수 있다).
3. **리뷰 완료는 Approve**: 버튼 이름과 위치는 판정 폼으로 대체한다. "리뷰 취소"는 없애고 다음 판정(Comment)으로 대체한다. 승인한 사람 집합은 v1.6 테이블 `pull_request_reviewers`를 그대로 쓴다(Approve하면 넣고 이후 다른 판정이나 해제가 오면 뺀다). 그래서 `Reviewed-by:`, 목록의 리뷰어 수, 병합 조건은 구조 변경 없이 같은 집합을 읽는다.
4. **작성자 본인**: Approve와 Request changes를 할 수 없다(서버 403, 폼에서 선택지 숨김). Comment는 가능하다. 승인 개수에도 세지 않는다.
5. **권한**: 읽기 권한이 있는 로그인 사용자는 Comment(코드 접근을 구성원으로 제한한 프로젝트에서는 코드를 볼 수 있는 사람만, A-764), 프로젝트 구성원(쓰기)은 Approve와 Request changes. 판정 제출은 열린 요청에만 Approve와 Request changes가 가능하고 Comment는 상태와 상관없다(v1.6 "리뷰 완료" 버튼도 열린 요청에만 있었다). 승인한 뒤 쓰기 권한을 잃은 사람의 승인은 집합에 남지만 새 판정은 못 한다(권한 변동 시 자동 정리는 하지 않는다).
6. **Request changes의 효과**: 프로젝트가 리뷰어 수를 켠 경우 리뷰어별 최신 유효 판정에 변경 요청이 하나라도 있으면 병합할 수 없다. 켜지 않은 프로젝트는 표시만 한다. 해제하거나 같은 리뷰어가 다시 Approve하면 풀린다. 지금은 받는 브랜치의 규칙 묶음이 변경 요청 해결을 요구할 때만 막는다.
7. **해제(dismiss)**: 쓰기 권한자가 사유를 적어 리뷰를 해제한다. 해제된 리뷰는 Comment로 바뀌고(승인 집합에서 빠진다) 타임라인에 이벤트가 남는다. 사유는 필수이다. GitHub 문서는 관리자와 쓰기 권한자만 해제할 수 있다고 하며 작성자나 리뷰어 본인(쓰기 권한이 없는 경우)은 해제할 수 없다.
8. **새 커밋**: 설정 "새 커밋이 올라오면 오래된 승인을 해제한다"(기본 켬, v1.6 동작)가 켜져 있으면 현재 승인들을 시스템이 해제 처리한다(`dismissed_date` 기록, 사유 "새 커밋", 해제한 사람 비움). 꺼져 있으면 승인이 남는다. Request changes와 Comment는 어느 쪽이든 남는다. 보내거나 받는 브랜치를 바꾸면 설정과 상관없이 해제한다(A-713). 설정은 프로젝트 설정의 코드 구역에 있다(프로젝트 열 `is_dismissing_stale_approvals`, 기본 켬, 선생님 확정, D-35 5번).
9. **병합 우회**: 프로젝트 관리자(매니저)와 사이트 관리자는 리뷰어 수와 변경 요청에 막혀도 병합할 수 있다. 병합 화면에 요건 미달 안내를 보이고 `Reviewed-by:`는 실제 승인자만 담는다. 지금은 막고 있는 규칙 묶음이 모두 바이패스를 허용할 때만 우회할 수 있고 기본은 허용하지 않음이다(D-46).

## 저장 구조

프로젝트 테이블에 열 `is_dismissing_stale_approvals`(기본 켬)을 더한다(위 8번). 아래는 새 테이블이다.

새 테이블 `pull_request_review`. 이름과 열은 v1.6의 풀 리퀘스트 계열 테이블 규칙(소문자 스네이크, `pull_request_` 접두사, `<대상>_id`, 사용자 `author_id`와 `author_login_id` 쌍)을 따른다.

| 열 | 형식 | 설명 |
|---|---|---|
| `id` | `BIGINT` 자동 증가 | 기본 키 |
| `pull_request_id` | `BIGINT` | 풀 리퀘스트. 색인 |
| `author_id` | `BIGINT` | 리뷰어 사용자 번호. 색인 |
| `author_login_id` | `VARCHAR` | 리뷰어 로그인 ID 사본 |
| `verdict` | `VARCHAR(17)` | `APPROVED`, `CHANGES_REQUESTED`, `COMMENTED` |
| `contents` | `LONG_TEXT` | 요약 본문 |
| `created_date` | 시각 | 제출 시각 |
| `dismissed_date` | 시각, 없을 수 있음 | 해제 시각 |
| `dismissed_by_login_id` | `VARCHAR` | 해제한 사람. 시스템 해제면 비어 있음 |
| `dismissed_reason` | `LONG_TEXT` | 해제 사유 |

## 이벤트, 알림, 웹훅

- 타임라인 이벤트 종류 두 개를 새로 더한다: `PULL_REQUEST_REVIEW_SUBMITTED`(판정과 본문), `PULL_REQUEST_REVIEW_DISMISSED`. 이름은 열거형 이름 그대로 저장한다(`event_type`, 34자 이내). 옛 `PULL_REQUEST_REVIEW_STATE_CHANGED`는 그대로 남겨 기존 데이터를 표시한다. 새 판정에는 짧은 시간 되돌림 삭제 규칙을 쓰지 않는다.
- 알림은 작성자에게 보낸다(제출과 해제). 수신 규칙은 X-14와 같은 방식으로 `NotificationReceivers`에 더하고 사용자 알림 설정(`notiTypes`)에 새 종류를 올린다. 다섯 언어 메시지를 더하고 `MessageParityTest.addedKeys`에 올린다.
- 웹훅은 풀 리퀘스트 변경 이벤트로 판정 종류를 보낸다(`WebhookListener`, `WebhookPayloads`).

## 기존 데이터 보정 (D-35 13번)

멱등 보정을 이관 명령(`V16DataMigration`)과 가져오기(`DataService.import`) 끝에 부른다. 처음에는 서버를 시작할 때도 돌았으나 지금은 자동으로 돌지 않는다. DB를 그대로 쓰며 바이너리만 바꾸는 경우와 이관 두 경우 모두 같은 결과가 나온다.

1. `pull_request_reviewers`에 있고 `pull_request_review`에 그 사용자의 유효한 승인이 없는 행마다 `APPROVED` 리뷰를 만든다. 시각은 그 사용자의 가장 가까운 옛 리뷰 완료 이벤트 시각, 없으면 풀 리퀘스트 생성 시각이다. 본문은 비운다.
2. 이미 보정된 행은 건너뛰므로 몇 번을 돌려도 같다.
3. 가져오는 파일이 X-12 이전 것이라 새 테이블이 없어도 실패하지 않는다. 새 테이블이 든 파일은 중복을 만들지 않는다.
4. 작성자 본인의 옛 승인은 기록하되 개수에는 세지 않는다. 그 결과 병합 가능 여부가 바뀌는 열린 요청을 찾아(이전 규칙으로는 충족, 새 규칙으로는 미달) 작성자와 프로젝트 관리자에게 알림을 한 번만 보내고 타임라인에 시스템 이벤트를 남기며 로그에 건수와 목록을 적는다. 병합은 9번의 관리자 우회나 다른 구성원의 승인으로 풀린다. 개요 승인 영역에 "작성자의 승인은 세지 않습니다"를 안내한다.

## 내보내기와 가져오기

새 테이블은 `DataTables`(그때 49개에서 50개, 지금의 수는 `DataTablesTest`)에 넣는다. 함께 챙길 것: 가져온 뒤의 정리(`DataService.cleanReviews`), 프로젝트, 풀 리퀘스트, 사용자 삭제 연쇄(`ProjectDeletionService`, `SiteUserService`), `SchemaMetadata.INTENDED_ADDITIONS`, `AddedTablesSchemaTest`, `DataExchangeTest`, `DataTablesTest`.

## 경로 (D-35 14번, 선생님 확정)

GitHub 경로에서 `/repos/{owner}/{repo}/pulls/{n}` 접두사만 Yona의 `/:user/:project/pullRequest/:id`로 바꾼다. Yona도 만들기를 복수형으로 두므로(`POST .../pullRequest/:id/comments`) 모양이 어긋나지 않는다.

| 동작 | 경로 | 요청 | GitHub |
|---|---|---|---|
| 판정 제출 | `POST /:user/:project/pullRequest/:id/reviews` | `verdict`(`APPROVED`, `CHANGES_REQUESTED`, `COMMENTED`), `contents`(Comment와 Request changes는 필수이고 내 임시 줄 댓글이 있으면 비워도 된다, Approve는 선택), `checkedCommitId`(화면이 본 커밋, 선택. 지금 검사한 커밋과 다르면 승인과 변경 요청을 저장하지 않는다, A-714) | `POST .../pulls/{n}/reviews` |
| 리뷰 해제 | `POST /:user/:project/pullRequest/:id/reviews/:reviewId/dismissals` | `message`(사유, 필수) | `PUT .../reviews/{id}/dismissals` (화면 폼 요청이라 POST) |

v1.6의 `POST .../review`와 `.../unreview`는 **없앤다**(둘 다 화면 버튼의 POST 폼 요청이라 북마크 대상이 아니고 풀 리퀘스트 REST도 v1.6에 없었다). GitHub에는 승인 철회 동작이 없다(제출한 리뷰는 지울 수 없고 해제나 새 판정만). 본인이 승인을 거두려면 자기 리뷰를 해제하거나 새 판정을 낸다. REST(X-15)는 같은 모양에 `/-_-api/v1/owners/{owner}/projects/{project}` 접두사를 붙여 얹었다. 대안은 옛 두 경로를 얇은 별칭으로 남기는 것이었다.

## 화면

- 개요 오른쪽 열(`#review-area`)에 "리뷰어" 영역: 리뷰어별 최신 판정(승인, 변경 요청, 댓글)을 아바타와 함께 보이고 해제된 것은 흐리게 표시한다. 승인 개수와 필요한 개수(규칙 묶음이 승인을 요구할 때)도 보인다.
- 판정 폼은 개요 하단의 댓글 영역 근처에 둔다(판정 선택, 본문, 제출). 작성자와 받아들일 권한이 없는 사람, 닫힌 요청에는 Comment만 보인다.
- 타임라인에 판정(본문 포함)과 해제 이벤트를 보인다.
- 목록의 리뷰어 수 표시는 현재 승인 집합을 그대로 읽는다.
- 병합 버튼 영역에 요건 미달 안내와 관리자 우회 표시를 보인다.

## 알림 설정과 문구 (A-203~A-205)

- 승인의 알림과 타임라인 문구는 v1.6 리뷰 완료 문구를 그대로 쓰고 변경 요청, 댓글, 해제는 새 문구를 쓴다.
- 옛 알림과 타임라인 기록은 그대로 둔다.
- **옛 알림 설정은 이어받지 않는다.** 옛 종류 "리뷰 상태 변경"을 꺼 둔 사용자도 새 종류(리뷰 제출, 리뷰 해제)는 기본이 켬이라 새 리뷰 알림을 받는다. 이어받는 보정은 필요할 때 더한다(A-205).

## 이 문서의 범위 밖 (X-12에서 하지 않은 것)

- **줄 단위 리뷰 댓글과의 묶음**(로드맵 X-26으로 올렸고 구현했다. 아래 "임시 저장 리뷰" 절): GitHub은 코드 줄에 단 댓글이 "리뷰 시작"으로 임시 저장되었다가 판정과 함께 한꺼번에 제출된다. 그때 Yona의 줄 댓글(`CommentThread`)은 즉시 올라가고 판정과 무관했다. 묶으려면 줄 댓글의 저장과 알림 구조를 바꿔야 해서 판정과 따로 정했다.
- **임시 저장 리뷰(PENDING)**: 위 묶음과 함께 구현했다.
- **리뷰 요청과 다시 요청**: 로드맵 X-27로 올렸고 구현했다(아래 "리뷰 요청" 절, D-37).
- **첨부**: GitHub 문서도 리뷰 본문 첨부를 말하지 않는다.
- REST(X-15)와 Magpie 연동(X-23)은 이 구조 위에 따로 얹었다(`ExternalPullRequestReviewApiController`).

## 시험 계획 (TDD 순서)

1. **저장과 보정**: `pull_request_review` 저장, 삭제 연쇄, 스키마와 내보내기와 가져오기(옛 파일 포함), 보정의 멱등과 영향 점검(작성자만 승인, 작성자와 타인이 함께 승인, 타인만 승인, 닫힌 요청은 대상 아님, 통지 한 번).
2. **서비스 규칙**: 판정별 권한, 작성자 제한, 본문 필수 규칙, 최신 유효 판정 계산, 승인 집합 동기화, Request changes 병합 차단, 관리자 우회, 새 커밋 해제.
3. **웹 계약**: 판정 제출과 해제 요청의 상태 코드, 폼 표시 조건, 개요 영역과 타임라인.
4. **알림과 웹훅**: 수신자, 알림 설정 항목, 메시지 5개 언어, 웹훅 페이로드.
5. **브라우저 검증**: 마지막에 한 번 Playwright로 화면을 캡처한다.

## 구현 결과 (2026-10-29)

- 저장: `PullRequestReview`(테이블 `pull_request_review`), `Project.isDismissingStaleApprovals`, 내보내기와 가져오기(그때 50개 테이블, 옛 파일의 프로젝트 행에 키가 없으면 켬), 프로젝트 삭제 연쇄, 가져온 뒤 정리(`cleanReviews`).
- 보정: `PullRequestReviewBackfill`(이관 명령과 가져온 뒤, 멱등)이 승인 리뷰를 만들고 `noticeIgnoredAuthorApprovals`가 작성자 승인을 세지 않아 요건을 잃은 열린 요청을 한 번만 안내한다.
- 서비스: `PullRequestReviewService.submit`, `dismiss`, `dismissStaleApprovals`. 규칙은 `PullRequestRules.kt`(`latestReviews`, `changesRequestedBy`, `countedApprovals`, `reviewBlocked`, `acceptable`).
- 웹: `PullRequestReviewController`(`POST .../reviews`, `.../reviews/:reviewId/dismissals`), 개요의 리뷰어 영역과 판정 폼, 타임라인 이벤트, 병합 우회(지금 이름은 `AccessControl.canBypass`), 프로젝트 설정의 승인 해제 항목.
- 알림과 웹훅: 새 이벤트 종류 세 개(번호 31~33), 알림 설정 항목, 다섯 언어 메시지.
- 구현 중 정한 세부 판단은 `decisions.md` A-195~A-202에 있다.

## 리뷰 요청 (X-27, D-37)

GitHub처럼 풀 리퀘스트에서 사람을 골라 "리뷰해 주세요"라고 요청하고, 요청받은 사람은 리뷰를 제출할 때까지 "리뷰 대기 중"으로 보인다. v1.6의 `pull_request_reviewers`는 **현재 승인한 사람 집합**이라 지정된 사람과 별개이다.

- **저장**: 연결 테이블 `pull_request_review_request`(`pull_request_id`, `user_id`)에 **대기 중인 요청만** 둔다(`PullRequest.reviewRequests`). 이력은 타임라인 이벤트(`PULL_REQUEST_REVIEW_REQUESTED`, `PULL_REQUEST_REVIEW_UNREQUESTED`)가 남긴다. 삭제 연쇄(풀 리퀘스트, 프로젝트, 사용자), 내보내기와 가져오기, 스키마 시험의 의도한 추가 목록에 들어 있다.
- **요청과 취소**: `PullRequestReviewRequestService`. 풀 리퀘스트 수정 권한(`UPDATE`)이 있는 사람이 열린 요청에만 한다. 대상은 받는 프로젝트의 구성원, 소속 조직의 구성원, 프로젝트에 권한이 있는 팀의 사람 가운데 이 풀 리퀘스트를 볼 수 있는 활성 사용자이고(I-202) 작성자는 뺀다. 이미 대기 중인 사람을 또 요청하면 아무 일도 하지 않는다. 이미 리뷰한 사람도 다시 요청할 수 있다. 새 커밋으로 승인이 해제되어도 자동으로 다시 요청하지 않는다.
- **리뷰 제출**: 리뷰(승인, 변경 요청, 댓글)를 제출하면 그 사람의 대기 요청이 말없이 지워진다.
- **알림과 웹훅**: 요청받은 사람에게만 알림(수신자에서 요청한 본인, 구독 해제자, 이 종류를 끈 사람은 제외)과 프로젝트 웹훅을 보낸다. 요청 취소는 타임라인에만 남긴다.
- **팀**(X-44): 같은 칸에서 `조직/팀`을 찾아 요청한다. 팀 구성원 한 명이 리뷰하면 채워진다. 규칙은 [team-stage-6.md](../architecture/team-stage-6.md) 2절에 있다.
- **화면**: 개요 오른쪽 열의 "리뷰어" 칸에 대기 중인 사람(리뷰 대기 중, 취소 단추), 최신 판정(다시 요청 단추), 요청 선택 상자(원격 검색, 수정 권한자만)가 있다. 고르는 즉시 Ajax로 보내고(`esm/service/pullrequest.Reviewers.js`) 리뷰 영역과 타임라인만 새로 읽는다. 대기 중인 사람은 그 사람의 이전 판정 줄 대신 보인다. 프로젝트 풀 리퀘스트 목록의 검색에는 "나에게 리뷰 요청됨" 필터(`reviewRequestedId`)가 있다.
- **병합과의 관계**: 대기 중인 요청은 병합을 막지 않는다. 필요한 승인 수와 변경 요청 차단은 규칙 묶음이 정한다.
- 요청, 취소, 후보 검색의 주소와 응답은 decisions.md A-219이다.

## 임시 저장 리뷰 (X-26, D-38)

GitHub처럼 변경 화면의 줄 댓글을 "리뷰 시작"으로 임시 저장했다가 리뷰를 제출할 때 한꺼번에 공개한다.

- **저장**: 같은 테이블(`comment_thread`, `review_comment`)에 시각 컬럼 `pending_date`를 더한다(값이 있으면 아직 제출하지 않은 임시 행). 엔티티에 항상 적용되는 조건(`@SQLRestriction("pending_date is null")`) 때문에 아이디 조회, 질의, 파생 질의, 연관 컬렉션 모두 임시 행을 보지 못한다. 조건을 빠뜨려도 숨겨지는 방향이라 새로 만드는 조회도 안전하다.
- **읽기**: 작성자 본인의 임시 행은 `PendingReviewReader`(네이티브 질의)로만 읽는다. 변경 화면은 컨트롤러가 읽어 요청 속성(`PendingOverlay`)에 두고 `ThreadViewAssembler`가 스레드를 그릴 때 덧붙인다. 공개 스레드에 단 임시 답글과 내 임시 스레드(대기 중 표시)가 본인에게만 보인다.
- **달기**: 줄 댓글 입력 상자와 스레드 답글 입력란의 "리뷰 시작"(임시 저장이 없으면) 또는 "리뷰에 추가" 단추가 `pending=true`로 보낸다. 임시 스레드의 답글은 항상 임시이다. 알림은 나가지 않는다.
- **제출**: 개요의 리뷰 폼(판정)을 제출하면 `PendingReviewService.publish`가 임시 행을 SQL 세 문장으로 공개한다(행 수와 무관). 임시 댓글이 있으면 본문 없이도 제출할 수 있다. 알림은 리뷰 제출 알림 하나이고 본문 뒤에 줄 댓글 요약이 붙는다. 줄 댓글에서 멘션된 사용자도 받는다.
- **지우기와 버리기**: 임시 댓글 하나 지우기(마지막 댓글이면 임시 스레드도), 임시 리뷰 전체 버리기. 변경 화면 위의 안내줄과 개요의 안내 칸에서 한다.
- **변경 전체 댓글 입력란**: 변경 화면 아래의 입력란은 파일이 아니라 변경 전체에 다는 댓글이라 임시 저장 대상이 아니다(D-38 9번 정정). 일반 커밋 화면의 줄 댓글도 즉시 올라간다.
- **댓글 고치기**: 줄 댓글(제출 전후)을 그 자리에서 고치고 "수정됨"을 보인다. 작성자와 프로젝트 구성원이 고치고 임시 댓글은 작성자만 고친다. 지우기는 작성자와 관리자만 한다(D-48). 알림은 없다(A-227~A-229).
- **범위 밖**: 임시 스레드를 열린 스레드 수에 세는 것은 하지 않는다(GitHub도 세지 않는다, A-225).
- 내보내기는 임시 행을 담지 않고 프로젝트와 풀 리퀘스트를 지울 때는 임시 행도 지운다(A-226). 상세 판단은 decisions.md A-220~A-226.
