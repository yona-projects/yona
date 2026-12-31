---
title: 풀 리퀘스트 보기
type: web
sources: [app/controllers/PullRequestApp.java:369-420, app/controllers/ReviewApp.java, app/views/git/view.scala.html, viewChanges.scala.html, partial_info.scala.html, partial_state.scala.html, partial_branch.scala.html, partial_pull_request_event.scala.html, partial_reviewlist.scala.html, app/models/PullRequest.java:1005-1184, app/models/CodeCommentThread.java, app/controllers/ProjectApp.java:541-600]
updated: 2026-12-31
---

# 풀 리퀘스트 보기

| 주소 | 설명 |
|---|---|
| `GET /:user/:project/pullRequest/:id` | 보기. 읽기 권한(풀 리퀘스트) |
| `GET .../:id/state` | 상태 조각. Ajax(`X-Requested-With`)이면 JSON(`id, isOpen, isClosed, isMerged, isMerging, isConflict, canDeleteBranch, canRestoreBranch, html`), 아니면 HTML 조각 |
| `GET .../:id/changes`, `.../changes/:commitId` | 변경 내용(전체 또는 커밋 하나) |
| `GET .../:id/timeline` | 타임라인 조각 |
| `POST .../:id/reviews`, `.../reviews/:reviewId/dismissals` | 리뷰 판정 제출과 해제. v1.6의 `review`, `unreview`를 대체했다([pull-request-review.md](pull-request-review.md)) |
| `GET /:user/:project/mentionListAtPullRequest` | 편집기 멘션 후보. 풀 리퀘스트가 없거나 경로의 프로젝트에 속하지 않으면 404(`mentionListAtCommitDiff`의 `pullRequestId`도 같다, A-459). 개요, 변경, 타임라인, 상태 화면은 코드 접근을 구성원으로 제한한 프로젝트에서 코드를 볼 수 있는 사람만 볼 수 있다(목록과 같다, A-459). 두 멘션 후보와 리뷰, 댓글, 병합 같은 요청도 같다(A-764) |

## 보기

- 머리: 번호와 제목, 상태 뱃지(충돌이면 `Conflict`), 시각. 받아들일 권한이 있으면 승인 수와 아바타, 열린 요청에서 리뷰 판정 폼으로 가는 단추, 병합 상자(방식 고르기와 확인 칸, 조건을 못 채우면 이유를 툴팁으로 담은 막힌 단추).
- 상태 조각(`#state`): 병합 중이면 경고, 병합되었으면 받은 사람(보낸 사람에게는 보낸 브랜치 삭제 또는 복원 단추), 닫힘이면 없음, 충돌이 없으면 "안전", 충돌이면 오류(보낸 사람에게는 해결 방법 열 단계). 화면은 10초마다 상태 조각을 다시 읽는다.
- 오른쪽 열: 리뷰어(최신 판정, 리뷰 요청), 담당자, 라벨.
- 타임라인: 새 풀 리퀘스트를 뺀 이벤트(리뷰 제출과 해제, 리뷰 요청, 담당자와 라벨 변경, 상태 변경, 병합 상태, 새 커밋 + 커밋 목록 + "추가 변경" 비교 버튼, 옛 리뷰 상태).
- 하단: 구독 단추(구독 권한), 수정(수정 권한), 닫기(열림이고 닫기 권한), 다시 열기(닫힘이고 열기 권한), 리뷰 판정 폼(로그인한 사용자).

## 변경 화면

병합 기준 커밋 사이의 차이(충돌했거나 기준이 없으면 보이지 않음)를 공용 diff 조각으로 그린다. 코드 범위 스레드는 줄 사이에, 파일 단위 스레드는 아래에 보인다. 오른쪽 리뷰 카드는 열림, 닫힘 탭으로 나뉘고 어긋난(outdated) 스레드는 표시한다. 커밋 선택 상자는 현재 커밋만 담는다. 파일이 둘 이상이면 왼쪽에 파일 트리가 있다(A-571). 스레드 댓글 등록과 상태 변경은 [review-comments.md](review-comments.md)를 본다.

받는 저장소에 없는 커밋은 404이다(A-78).

어긋남 판단은 `PullRequestChangesService.isOutdated`이다. 위치 정보가 없거나 병합 기준이 없으면 어긋나지 않았고, 커밋 하나에 단 코멘트는 그 커밋이 요청에 없으면 어긋났다. 그 밖에는 이전, 현재 기준 커밋과 스레드의 커밋에서 파일 내용(blob)이 달라졌는지를 본다.

v1.6의 잘못된 인수(R-43)는 지금 고쳐져 있다. 충돌 안내의 저장소 주소에는 구성원의 로그인 ID가 들어간다.
