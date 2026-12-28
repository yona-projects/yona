---
title: 구독과 이슈 즐겨찾기
type: web
sources: [app/controllers/WatchApp.java, app/models/Watch.java, app/models/resource/ResourceParam.java, app/controllers/api/UserApi.java:92-126, app/models/User.java:1072-1100]
updated: 2026-12-29
---

# 구독과 이슈 즐겨찾기

구현은 `WatchController`, `WatchService`, `FavoriteApiController`이다. 테스트 `WatchAndFavoriteTest`.

## 구독 (`POST /watch`, `POST|GET /unwatch`)

대상은 쿼리의 `resource.type`(예: `issue_post`)과 `resource.id`이다. 알 수 없는 종류나 없는 대상은 `400`(v1.6은 바인딩 실패 `400`).

- `watch`: 익명은 `403` 평문 `Anonymous cannot watch it.`, 읽을 수 없으면 `403` `You have no permission to watch it.`. 통과하면 구독 행을 만들고(있으면 그대로) 구독 해제 행을 지우며 `200`.
- `unwatch`: 익명이나 읽기 불가는 `403` 화면(프로젝트에 속한 대상이면 프로젝트 화면 안. `issue.error.unwatch.anonymous`, `issue.error.unwatch.permission`). 통과하면 해제 행을 만들고 구독 행을 지운다. JSON을 선호하면 `200`, 아니면 리소스 화면으로 `303`이며 처음 해제했을 때만 종류별 안내(`issue.unwatch.start` 등)를 성공 메시지로 남긴다.
- 구독 행과 해제 행은 배타적이다.

## 이슈 즐겨찾기

- `POST /user/favoriteIssues/:issueId`(v1.6은 `/-_-api/v1/favoriteIssues/:issueId`. [user-menu.md](user-menu.md)의 즐겨찾기와 같은 이유로 옮겼다): 토글하고 `{issueId, favored, message}`를 돌려준다.
- `GET /user/favoriteIssues`: `{projectIds, projects:[{issueId, issueTitle, issueAuthorName}]}`.
- 익명의 켜고 끄기는 `403`이다. 익명의 목록은 v1.6처럼 `500`이다. 숫자가 아니거나 없는 이슈는 `400`이다(v1.6은 예외 `500`, 화면에서 닿지 않아 정리했다).

## 보안 점검 명세 (2026-12, 사후 작성)
결정: 2026-12-18 선생님이 점검의 높음 8건과 중간 항목을 TDD로 고치라고 하셨다(D-152). 항목마다 v1.6 원본을 먼저 읽어 정상 동작인지 결함인지 판정했고 근거는 `decisions.md`의 A-행에 있다. 이 절은 고친 뒤의 동작을 표로 고정한다.

### 즐겨찾기의 읽기 권한 (H-3, A-645)
| 상황 | 결과 | 시험 |
|---|---|---|
| 이슈나 프로젝트를 즐겨찾기로 켠다 | 읽을 수 있어야 한다. 읽을 수 없으면 없는 번호와 같게 `400`으로 거절한다(존재 여부도 알리지 않는다) | `FavoriteApiTest` `읽을 수 없는 비공개 프로젝트는...`, `읽을 수 없는 비공개 이슈는...` |
| 즐겨찾기 이슈 목록 | 읽기 권한을 잃은 항목은 걸러 낸다 | 같은 클래스 |
| 즐겨찾기 프로젝트 목록, 사용자 메뉴의 기타 즐겨찾기, 이슈 폼의 옮길 프로젝트 선택지 | 읽기 권한을 잃은 프로젝트는 뺀다. 행은 남겨 권한이 돌아오면 다시 보인다(A-672, 이슈 861) | `FavoriteApiTest`, `UserMenuTest`, `IssueCreateTest`의 `(이슈 861)` 시험 |
| 최근 방문, 구독, 최근 읽은 이슈와 글, 알림 설정, `/user/issues/new` | 지금 읽을 수 있는 것만 보여 준다(A-673) | `LostProjectAccessTest` |
| 조직 즐겨찾기 | 이름이 공개되는 정보라 그대로 둔다 | |
