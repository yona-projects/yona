---
title: 풀 리퀘스트 병합
type: subsystem
sources: [app/models/PullRequest.java:356-570, app/models/PullRequest.java:872-1010, app/actors/PullRequestActor.java, app/actors/PullRequestMergingActor.java, app/models/PullRequestMergeResult.java, app/models/PullRequestCommit.java, app/models/PullRequestEvent.java, app/models/NotificationEvent.java:1420-1470, app/playRepository/GitRepository.java:1065-1221]
updated: 2026-12-29
---

# 풀 리퀘스트 병합

## 구성

| 클래스 | 역할 | v1.6 |
|---|---|---|
| `PullRequestMerger` | `attempt`(시험), `update`(요청이 있는 동안의 결과), `merge`(받아들이기). 저장소 종류에 맞는 구현을 골라 넘긴다 | `PullRequest.Merger`, `attemptMerge`, `updateMerge`, `merge` |
| `GitPullRequestBackend`, `HgPullRequestBackend` | 받는 프로젝트의 저장소에서 가져오기(fetch)와 병합. Git은 JGit의 RECURSIVE 전략, Mercurial은 hg4j를 쓴다(D-86) | `PullRequest.Merger` |
| `PullRequestMergeProcessor` | 병합 검사 결과를 풀 리퀘스트에 반영하는 상태 흐름(충돌, 새 커밋, 병합됨) | `PullRequestActor.processPullRequestMerging` |
| `BackgroundJobRunner` | 위 처리를 별개의 스레드에서 단계별 트랜잭션으로 실행 (`yona.background-async`) | Akka 액터 |
| `PullRequestService` | 번호 매기기, 만들기, 이슈 언급 이벤트 | `PullRequest.save`, `createPullRequest` |
| `PullRequestEventService` | 타임라인 이벤트 기록(리뷰 상태 중복 제거 포함) | `PullRequestEvent.add…` |
| `RelatedAuthorsService` | 바뀐 줄의 마지막 작성자(blame) | `GitRepository.getRelatedAuthors` |
| `NotificationReceivers` | 풀 리퀘스트 구독자, 변경 수신자, 관련 작성자 포함 수신자 | `PullRequest.getWatchers`, `NotificationEvent.getReceivers…` |

## 저장소 참조

Git의 이름이다. v1.6은 `refs/yona` 대신 `refs/yobi`를 썼다. Mercurial은 숨은 이름표 `yona/pull/<번호>/head`, `yona/pull/<번호>/merged`를 쓴다.

- `refs/yona/pull-check/<보내는 프로젝트 번호>/<브랜치>`: 새 요청을 만들기 전 충돌 확인과 받아들이기, 리베이스 확인에 쓰는 임시 참조. 확인 뒤 지운다.
- `refs/yona/pull/<번호>/head`: 병합 검사가 본 보내는 브랜치의 사본.
- `refs/yona/pull/<번호>/merged`: 사이트 이름과 시스템 메일 주소로 만든 시험 병합 커밋.
- 받아들이면(5c-5) 받는 브랜치를 받아들인 사람 이름의 병합 커밋으로 갱신한다. 스쿼시와 리베이스 방식도 고를 수 있다(X-28, D-41). 병합하는 사이 받는 브랜치가 움직이면 새 끝에서 다시 병합한다(최대 5번). 기본 병합 커밋 메시지는 `Merge branch '<브랜치>' [of <소유자>/<이름>] [into '<받는 브랜치>']`, `from pull-request <번호>`, 커밋 목록, `Reviewed-by` 줄이다.
- 푸시로 `refs/yona/*`를 만들 수 없다(Git 훅).
- 같은 저장소에 대한 가져오기와 참조 갱신은 프로젝트 단위 잠금으로 한 번에 하나씩 실행한다.

## 병합 검사 흐름

`start`(병합 중 표시, 별도 트랜잭션) → `process`: `update` → 충돌 여부와 병합 기준 커밋 저장 → 커밋 동기화 → 이벤트와 알림(새 커밋이 있거나 보내는 끝이 움직였으면 옛 승인 해제) → 병합 중 표시 해제. 처리 중 오류가 나도 표시를 끈다(R-42-2). 자세한 단계와 v1.6 결함은 `PullRequestMergeProcessor` 주석과 R-42를 본다.

## 알림 이벤트

| 활동 | 알림 종류 | 받는 사람 |
|---|---|---|
| `PullRequestCreatedActivity` | `NEW_PULL_REQUEST` | 구독자 + 본문 멘션 + 관련 작성자(병합 커밋이 있을 때) − 보낸 사람 |
| `PullRequestChangedActivity` 상태 | `PULL_REQUEST_STATE_CHANGED` | 구독자 + 본문 멘션 − 보낸 사람 |
| 〃 커밋 | `PULL_REQUEST_COMMIT_CHANGED` | 같음. 본문은 현재 커밋 목록 |
| 〃 병합 상태 | `PULL_REQUEST_MERGED` | `merged`이면 관련 작성자 포함, 아니면 구독자 + 본문 멘션 − 보낸 사람 |
| 〃 담당자(X-14) | `PULL_REQUEST_ASSIGNEE_CHANGED` | 직접 구독자, 작성자, 담당자, 이 종류를 받겠다고 한 사용자, 이전 담당자 − 바꾼 사람 |
| 〃 리뷰 요청(X-27) | `PULL_REQUEST_REVIEW_REQUESTED` | 요청받은 사람만 |
| 〃 리뷰 판정과 해제(X-12) | `PULL_REQUEST_REVIEW_SUBMITTED`, `PULL_REQUEST_REVIEW_DISMISSED` | 구독자 + 작성자(해제이면 그 리뷰어도) − 보낸 사람 |

관련 작성자는 Git 저장소에서만 구한다(A-381). 웹훅은 [webhooks.md](webhooks.md)를 본다.
