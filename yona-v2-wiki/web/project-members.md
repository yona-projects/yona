---
title: 프로젝트 구성원 관리
type: web
sources: [app/controllers/ProjectApp.java:358-366, app/controllers/ProjectApp.java:937-1052, app/views/project/members.scala.html, app/models/ProjectUser.java, app/models/Project.java:642-656, app/models/Role.java:75-83]
updated: 2026-12-29
---

# 프로젝트 구성원 관리

## 목록 (`GET /:user/:project/members`)

프로젝트를 고칠 수 있는 사용자(관리자)만 볼 수 있다. 화면을 열 때마다 **이미 구성원인데 가입 신청이 남은 사용자의 신청을 정리**하고 승인 이벤트를 알린다(v1.6 `cleanEnrolledUsers`가 화면 조회 때 부작용으로 실행된다).

- 왼쪽에 설정 사이드바, 본문 위쪽에 구성원 추가 폼(`loginId` 입력, 형식 `^[a-zA-Z0-9가-힣\-]+([_.][a-zA-Z0-9가-힣\-]+)*$`, 자동 완성 `/users`).
- 구성원은 사이트 관리자 역할을 뺀 목록을 이름 오름차순으로 보여 준다. 줄마다 아바타, 표시 이름, `@로그인ID`, 게스트 표시(`GUEST`).
- 소유자가 아닌 구성원: 역할 선택(관리자, 멤버)과 삭제 버튼. 소유자: `Project owner` 표시만 있다.
- 가입 신청이 있으면 "Sign-up request (n)" 아래에 신청자 목록과 추가 버튼(`enrollAcceptBtn`).

## 추가 (`POST /:user/:project/members`, 관리자)

| 상황 | 일반 요청 | `Accept: application/json` |
|---|---|---|
| 성공 | 멤버 역할로 등록, 가입 신청 정리, 승인 이벤트, **프로젝트 구독**, `303` 구성원 화면 | `200` `{}`(text/plain), **구독은 만들지 않음**(v1.6 동작) |
| 없는 사용자(`loginId`가 없는 경우 포함) | flash `project.member.notExist`, `303` 구성원 화면 | `400` `{"loginId":["User does not exist."]}` |
| 이미 구성원 | flash `project.member.alreadyMember`, `303` | `400` JSON |

화면의 추가 폼과 추가 버튼은 JSON 요청을 보내고 성공하면 새로 고친다. 그래서 화면에서 더한 구성원은 프로젝트를 구독하지 않는다(v1.6과 같다).

## 역할 변경 (`POST /:user/:project/member/:id/edit`, 관리자)

요청 파라미터 `id`가 새 역할 번호이다. 성공하면 `204`. 대상이 소유자이면 `400`으로 "소유자는 관리자 권한이어야 한다" 화면을 보여 준다. 새 역할은 관리자와 멤버만 받고 그 밖의 번호나 숫자가 아닌 값은 본문 없는 `400`, 대상이 없는 사용자이거나 구성원이 아니면 `404`이다. v1.6은 역할 번호를 검사하지 않아 프로젝트 역할이 아닌 번호도 받았다(아래 M-17).

## 삭제와 탈퇴 (`DELETE /:user/:project/member/:id/delete`)

프로젝트를 읽을 수 있어야 하고, **본인이거나 관리자**여야 한다. 아니면 `403`. 없는 사용자이면 `404`이다. 소유자는 내보내거나 탈퇴할 수 없다(`403`, "소유자는 프로젝트를 떠날 수 없다"). 성공하면 `200` `{"location": ...}`을 돌려준다. 본인 탈퇴이면 프로젝트를 읽을 수 있을 때 프로젝트 홈, 아니면 `/`, 다른 사람을 내보냈으면 구성원 화면이다.

## 알림 연결

v1.6은 구성원 승인 때 `NotificationEvent.afterMemberRequest`로 알림 이벤트를 저장하고 메일을 보낸다. v2는 `ProjectMemberRequestEvent`(프로젝트, 사용자, 상태, 처리한 사람)를 Spring 이벤트로 발행하고(D-14의 이벤트 방식), `NotificationListener.onProjectMemberRequest`가 받아 알림을 만든다. 받는 사람은 프로젝트를 구독 중인 관리자이고, 승인이면 신청한 사용자에게도 간다.

## 검증

`ProjectMemberTest`.

## 보안 점검 명세 (2026-12, 사후 작성)
결정: 2026-12-18 선생님이 점검의 높음 8건과 중간 항목을 TDD로 고치라고 하셨다(D-152). 항목마다 v1.6 원본을 먼저 읽어 정상 동작인지 결함인지 판정했고 근거는 `decisions.md`의 A-행에 있다. 이 절은 고친 뒤의 동작을 표로 고정한다.

### 사용자 검색(`GET /users`)과 역할 변경 (M-7, M-17)
| 상황 | 결과 | 시험 |
|---|---|---|
| 로그인하지 않고 `/users?query=`를 부른다(Referer를 흉내 내도) | 로그인 화면으로 보낸다. 사용자 정보를 주지 않는다(M-7, A-657) | `UserApiTest` `로그인하지 않은 요청은 Referer를 흉내 내도...` |
| 게스트가 부른다 | `403`(M-7) | `게스트 사용자도 사용자를 검색하지 못한다` |
| Referer가 `members`로 끝나지 않거나 Accept가 JSON이 아니다 | `406`(v1.6 화면 동작 그대로) | 기존 시험 |
| 역할 변경에 관리자(1)나 멤버(2) 밖의 역할을 보낸다(사이트 관리자, 익명, 없는 번호) | `400`, 역할은 그대로(M-17, A-662) | `ProjectMemberTest` `프로젝트 역할이 아닌 역할은 받지 않고...` |
| 구성원이 아닌 사용자의 역할을 바꾼다 | `404`, 행을 만들지 않는다 | `구성원이 아닌 사용자는 역할 변경으로 구성원이 되지 않는다` |
| 소유자의 역할 변경 | `400`(v1.6 그대로) | 기존 시험 |
