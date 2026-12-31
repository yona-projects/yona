---
title: 조직 (생성, 홈, 목록, 설정, 구성원, 삭제, 가입 신청)
type: web
sources: [app/controllers/OrganizationApp.java, app/controllers/EnrollOrganizationApp.java, app/controllers/EnrollProjectApp.java, app/views/organization/*.scala.html, app/views/organizationLayout.scala.html, app/models/Organization.java, app/models/OrganizationUser.java, app/utils/ReservedWordsValidator.java, app/models/User.java:66]
updated: 2027-01-01
---

# 조직

주소는 `/organizations/...`이고 목록은 `/orgs`이다. 이름은 로그인 ID와 같은 규칙을 쓰며 사용자 로그인 ID와 겹칠 수 없다.

## 이름 규칙 (`LoginIdRules`)

영문, 숫자, 한글, `-`와 그 사이의 점, 밑줄로 이루어지고 255자까지이다. 점이나 밑줄이 이어지거나 끝에 오면 안 된다(`a..b` 거부, organization-F5. v1.6은 허용했다). 예약어 41개(v1.6의 34개와 v2가 더한 최상위 주소 `sso`, `mcp`, `oauth2`, `internal`, `translation`, `-_-actuator`, `-_-error`, A-765): v1.6의 것은 라우트 표의 첫 구간(`-_-api`, `assets`, `files`, `users`, `projects`, `messages.js` 등)에 `new`, `projects`, `orgs`, `organizations`를 더한 것이며 대소문자를 무시한다. v1.6은 기동 때 라우트에서 모으지만 v2는 고정 목록이고, `ReservedTopLevelPathTest`가 등록된 최상위 주소가 빠지지 않았는지 확인한다.

## 생성 (`GET/POST /organizations/new`)

로그인해야 하고 게스트는 쓸 수 없다. 검증 순서: 이름 없음(`error.required`) -> 형식(`user.wrongloginId.alert`) -> 예약어(`validation.reservedWord`) -> 중복(`organization.name.duplicate`, 사용자 로그인 ID나 다른 조직과 대소문자 무시). 실패하면 `400`으로 폼을 입력값과 함께 다시 보여 주고 안내가 폼 위(`.n-alert .warning`)와 알림에 같이 보인다. 설명은 255자까지이다. 성공하면 만든 사람이 조직 관리자가 되고 `303`으로 조직 홈에 간다.

## 홈 (`GET /organizations/:name`)

조직 로고 배경 머리글(그룹 표시, 이름), 왼쪽 사이드바의 메뉴(조직 홈, 이슈, 게시판, 풀 리퀘스트, 조직에 속한 사람과 사이트 관리자에게만 보이는 [팀](teams.md), 조직 관리자와 사이트 관리자에게만 보이는 설정. v1.6은 머리글 아래의 탭과 설정 아이콘), 조직 관리자와 사이트 관리자에게만 보이는 새 프로젝트 버튼. 가입 신청 버튼은 조직에 속하지 않은 로그인 사용자(사이트 관리자 제외)에게만 보이고 신청했으면 취소 버튼이다.

프로젝트 목록은 이름순이며 보는 사람에 따라 다르다: 조직 관리자와 사이트 관리자는 모두, 일반 구성원은 비공개가 아니거나 구성원인 것, 그 밖은 목록 숨김 설정이 꺼져 있을 때 공개(게스트 제외)이거나 구성원인 것. 프로젝트의 라벨은 `/projects?labelIds=`로 가는 링크이고, 목록을 숨긴 사이트에서는 링크 없이 글자만 보인다(A-764).

오른쪽 구성원 영역은 사이트 관리자, 일반 구성원, 조직 관리자에게만 보인다. 탈퇴 버튼은 탈퇴할 수 있는 사람에게만 보인다(아래 탈퇴의 규칙과 같다).

> **운영 환경의 지연 로딩 주의**: 홈의 프로젝트 줄에 붙는 라벨은 `OrganizationService.labelsOf`로 트랜잭션 안에서 읽어 `ProjectRow.labels`로 넘긴다. 템플릿이 `project.labels`를 직접 읽으면 `open-in-view=false`인 운영에서 `LazyInitializationException`이 나고, 응답이 이미 시작된 뒤라 화면이 끝나지 않는다. 대부분의 화면 테스트는 메서드 전체가 하나의 트랜잭션이라 이를 잡지 못하므로 `CommittedDataRenderTest`(커밋된 데이터)로 확인한다. 2026-10-25 브라우저 점검에서 프로젝트가 있는 조직의 홈이 열리지 않는 것을 발견해 고쳤다.

## 목록 (`GET /orgs`)

게스트는 막힌다. 사이트가 목록을 숨기면 403, 쪽 번호가 1보다 작으면 404. 이름이나 설명에 검색어가 들어 있는 조직을 최신순으로 30개씩 보여 준다(대소문자 무시, v1.6 운영 DB MariaDB와 같게). 조직 읽기 권한은 누구에게나 있으므로 접근 불가 줄은 나오지 않는다.

## 설정 (`GET settingform`, `POST setting`)

조직 관리자(와 사이트 관리자)만 쓴다: 없는 조직 404, 권한 없음 403. 하위 메뉴(`ShellNav.organizationSettings`)는 설정, 구성원, OAuth 앱, OAuth 앱 정책, 감사 로그, 삭제이다(v1.6은 설정, 구성원, 삭제). 저장은 이름, 설명(255자까지), 로고이다.

- 이름 형식이 틀리거나 예약어이면 `400`과 `organization.name.alert` 안내이다(v1.6은 500). 나중에 예약어가 된 이름을 이미 쓰는 조직은 이름을 그대로 두고 설명을 고칠 수 있다(A-765). 중복이면 `400`과 이름 아래 안내. 오류로 다시 그릴 때는 보낸 값을 유지한다. 대소문자만 바꾸는 것은 된다(v1.6은 자기 자신과 겹친 것으로 보아 거부했다, R-19-2).
- 로고는 jpg, jpeg, png, gif, bmp이고 5MB 이하여야 한다. 아니면 `400`과 알림. 새 로고는 이전 로고를 대체한다.
- 이름이 바뀌면 조직의 모든 프로젝트 소유자를 바꾸고 저장소 디렉터리(Git, Subversion, Mercurial)를 옮기며, 즐겨찾기한 조직 이름도 바꾼다. 성공하면 `303`으로 새 이름의 설정 폼에 가고 `organization.setting.saved` 안내가 보인다. 이름을 바꾸는 동안에는 그 조직에 프로젝트를 만들거나 이전하지 못한다. 그 사이 다른 요청이 조직의 이름이나 프로젝트를 바꿨으면 아무것도 바꾸지 않고 `400`(안내 `project.changedMeanwhile`), 외부 REST는 `409`이다(A-761). 다른 작업이 끝나지 않아 15초 안에 시작하지 못한 때도 같다.
- 대상 조직은 주소로 정한다. 폼의 `id`는 쓰지 않는다(A-24).

## 구성원 (`GET/POST members`, `POST member/:id/edit`, `DELETE member/:id/delete`)

구성원 화면은 조직 관리자만 본다. 구성원 추가는 일반 구성원으로 넣으며 검사 순서는 사용자 없음(`organization.member.unknownUser`), 게스트 사용자(`error.forbidden.to.guest.user`), 조직 없음, 권한(`needManagerRole`), 이미 구성원(`alreadyMember`)이고 어느 경우든 flash와 함께 `303`으로 구성원 화면에 간다.

역할 변경과 삭제는 거부 이유를 flash로 남기고 `200 {"location": 구성원 화면}`으로 알린다. 역할 변경에 성공하면 `204`이다. 역할 변경은 조직 관리자와 조직 멤버 역할 번호만 받는다(그 밖은 `organization.member.unknownRole`, A-24). 마지막 관리자를 멤버로 낮추거나 내보낼 수 없다(`atLeastOneAdmin`). 삭제 성공 시 본인이면 조직 홈, 아니면 구성원 화면 주소를 돌려준다.

## 탈퇴 (`DELETE member/leave`, 로그인 필요)

마지막 남은 관리자이면 `403 {"errorMsg": "organization.member.atLeastOneAdmin"}`, 없는 조직은 `404` JSON. 성공하면 `200 {"location": 조직 홈}`.

**고친 v1.6 결함(R-19, C157)**: v1.6은 조건이 거꾸로라서 관리자는 한 명뿐이어도 탈퇴할 수 있었고(관리자가 없는 조직이 된다) 일반 구성원은 관리자가 한 명뿐이면 탈퇴할 수 없었다. 홈의 탈퇴 버튼도 같은 규칙으로 보였다. v2는 마지막 관리자만 막는다.

## 삭제 (`GET deleteForm`, `DELETE /organizations/:name`)

화면은 설정과 같은 권한이고, 조직 이름을 입력해 확인해야 지울 수 있다. 삭제는 없는 조직, 삭제 권한 없음, 프로젝트가 남아 있음을 모두 **`404` JSON**(`errorMsg`)으로 알린다(v1.6이 `notFound`를 쓴다). 성공하면 조직의 팀(구성원, 프로젝트 권한, 리뷰 요청까지), 구성원 행, 가입 신청, 즐겨찾기, 로고와 조직의 알림(v1.6은 남겼다, A-768), 조직이 가진 OAuth 앱과 조직을 지우고 `303` `/`.

## 가입 신청 (`POST /organizations/:name/enroll`, `.../cancel/enroll`, `POST /:user/:project/enroll`, `.../cancel/enroll`)

조직에 속하지 않은(게스트) 로그인 사용자만 쓸 수 있다. 다만 신청한 기록이 남아 있으면 구성원이 된 뒤에도 취소할 수 있다(C097). 조직은 아니면 `400`(익명, 구성원, 없는 조직 포함), 성공하면 `202`와 `{"message": "You enrolled in 이름.", "statusMonitorUrl": "http://호스트/organizations/이름"}`(취소는 `You canceled to enroll in 이름.`). 프로젝트는 로그인해야 하고 게스트가 아니면 `400`, 성공하면 빈 `200`. 이미 신청했는데 다시 신청하거나 신청하지 않고 취소하면 아무 일도 하지 않고 성공으로 답한다. 신청과 취소는 이벤트(`ProjectMemberRequestEvent`, `OrganizationMemberRequestEvent`)로 알리고 `NotificationListener`가 받아 알림을 만든다.

## 다른 문서에 있는 조직 화면

팀과 조직 설정의 "팀 만들기"는 [teams.md](teams.md)에 있다. 조직의 이슈와 풀 리퀘스트 목록은 [organization-lists.md](organization-lists.md), 게시판 목록은 [board.md](board.md)에 있다.

## 검증

`LoginIdRulesTest`, `OrganizationCreateTest`, `OrganizationViewTest`, `OrganizationSettingTest`, `OrganizationMemberTest`, `EnrollTest`.
