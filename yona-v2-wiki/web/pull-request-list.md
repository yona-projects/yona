---
title: 풀 리퀘스트 목록
type: web
sources: [app/controllers/PullRequestApp.java:326-367, app/controllers/PullRequestApp.java:694-762, app/models/PullRequest.java:752-830, app/views/git/list.scala.html, app/views/git/partial_search.scala.html, app/views/git/partial_list.scala.html, app/views/git/partial_recently_pushed_branches.scala.html, app/controllers/ProjectApp.java:1325-1334]
updated: 2027-01-01
---

# 풀 리퀘스트 목록

## 주소

| 주소 | 분류 | 프로젝트 조건 | 상태 | 정렬 |
|---|---|---|---|---|
| `GET /:user/:project/pullRequests` | 열림(`open`) | 받는 프로젝트 | 열림 | `number` 내림차순 |
| `GET /:user/:project/closedPullRequests` | 닫힘(`closed`) | 받는 프로젝트 | 닫힘, 병합 | `received` 내림차순 |
| `GET /:user/:project/sentPullRequests` | 보냄(`sent`) | 보내는 프로젝트(받는 프로젝트를 읽을 수 없는 요청은 뺀다) | 전체 | `created` 내림차순 |
| `DELETE /:user/:project/pushedBranch/:id/delete` | | | | 최근 푸시 기록 닫기(삭제 권한, 로그인 필요) |

읽기 권한이 필요하다. 코드 접근을 구성원으로 제한한 프로젝트는 코드를 볼 수 있는 사람(구성원, 직접 추가한 팀의 사람, 사이트 관리자)이 아니면 403이다. 풀 리퀘스트를 지원하지 않는 저장소(Subversion)는 400이다. `HX-Request: true`(htmx, 사이드바 이동의 `HX-Boosted` 요청은 제외)이면 `div[list-container]` 조각(`pullrequest/partial-search :: search`)만 돌려주고 `Cache-Control: no-cache, no-store`를 붙인다.

## 검색

- `filter`: 제목, 본문, 병합 커밋(`mergedCommitIdTo`), 이 요청의 리뷰 댓글 내용, 현재(`CURRENT`) 커밋의 메시지와 해시에서 대소문자 구별 없이 찾는다. `%`, `_`는 글자 그대로 찾는다.
- `contributorId`: 보낸 사람. 보냄 목록에서는 입력란이 없다.
- `assigneeId`(번호 또는 `none`), `labelIds`(고른 라벨을 모두 가진 것), `reviewRequestedId`(리뷰 요청이 대기 중인 사람. 자신을 찾거나, 조직의 팀을 볼 수 있거나, 프로젝트를 관리하면 그 사람이 든 팀의 요청도 찾고(I-201) 그때는 자신이 만든 것을 뺀다, X-44): v1.6에 없는 추가 필터이다. 보냄 목록에는 이 입력란이 없다. [pull-request-assignee-label.md](pull-request-assignee-label.md), [pull-request-review.md](pull-request-review.md)를 본다.
- `pageNum`: 한 쪽 15개. 값이 없는 정렬 기준(`received` 등)은 뒤로 보낸다(MariaDB 동작에 맞춤). 같은 값이면 `id` 큰 것이 앞이다(A-74).

## 화면

- 탭 숫자: 열림, 닫힘 개수. 포크이면 "보냄" 탭이 더 나오고 `합쳐진 수 / 보낸 수`를 보여 준다.
- 한 줄: 보낸 사람 아바타(기본 아바타이면 Gravatar), 번호, 머리말, 제목(충돌이면 `conflict`), 라벨, 시각, 리뷰 스레드 진행(닫힌 수 / 전체 수), 리뷰어 수(승인한 사람이 있을 때, 내가 승인했으면 `over`. v1.6은 프로젝트가 리뷰어 수를 쓸 때만), 대상 브랜치(기본 브랜치이면 `to-default-branch`), 담당자, 받은 사람, 상태(충돌이면 `Conflict`).
- 보낸 사람 선택지: 전체, 내가 보냈으면 "내가 보낸 것", 이 프로젝트로 보낸 적이 있는 사람 이름순.
- 최근 푸시 브랜치(최근 한 시간): 포크이면 그 프로젝트의 것, 아니면 내가 포크한 프로젝트들의 것(풀 리퀘스트를 만들 권한이 있을 때). 닫기 단추는 그 프로젝트에 삭제 권한이 있을 때만 보인다. 링크는 원본의 기본 브랜치를 받는 브랜치로 넣는다.

## 클라이언트의 영역 교체 (htmx)

필터, 탭, 정렬, 검색, 페이지 이동은 문서를 새로 불러오지 않고 `div[list-container]` 안쪽만 바꾼다. 처음에는 jquery-pjax가 했고 지금은 htmx가 한다(`decisions.md` D-96, A-401). 컨테이너와 검색 폼의 `hx-*` 속성이 교체를 선언하고, 공통 설정(진행 막대, 오류와 시간 초과와 목록 영역이 없는 응답의 일반 이동 대체, 이동 이력 처리)은 `common/yona.Htmx.js`가 한다. 서버 응답 계약은 위와 같고 바뀌지 않았다. 뒤로 가기는 그 주소를 서버에서 새로 불러온다([differences-from-v16.md](../architecture/differences-from-v16.md)).
