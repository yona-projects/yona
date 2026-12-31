---
title: 조직, 웹훅, 검색, 포크 REST(X-30) 추적표
type: architecture
sources:
  - app/controllers/OrganizationApp.java (60a5ac406)
  - app/controllers/WebhookApp.java (60a5ac406)
  - app/controllers/SearchApp.java (60a5ac406)
  - app/controllers/PullRequestApp.java (60a5ac406)
  - https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/scopes-for-oauth-apps
  - https://docs.github.com/en/rest/orgs
  - https://docs.github.com/en/rest/repos/webhooks
updated: 2027-01-01
---

# 조직, 웹훅, 검색, 포크 REST (X-30) 추적표

결정은 [D-49](../decisions.md)이다. 이 표는 **빠지는 것이 없게** 엔드포인트마다 상태를 적은 추적표이고, 네 단계(a~d)를 모두 구현했다. 경로 규칙은 X-29와 같다: 프로젝트에 묶인 것은 v1.6의 `/-_-api/v1/owners/{owner}/projects/{projectName}` 접두사 아래 GitHub 자원 경로를 쓰고, 프로젝트에 묶이지 않는 조직과 검색은 `/-_-api/v1/orgs/{org}`, `/-_-api/v1/search`처럼 GitHub 경로에서 `/repos` 같은 접두사만 없앤 형태를 쓴다. 모두 토큰 전용이며([api-auth-split.md](api-auth-split.md)), 토큰이 할 수 있는 일은 범위와 사용자의 실제 권한의 교집합이다(D-36 4번).

상태: **완료**.

## 이미 있는 것

| 메서드와 경로 | 설명 | 상태 |
|---|---|---|
| `GET /-_-api/v1/owners/{owner}/projects` | 소유자(사용자나 조직)의 프로젝트. 조직의 프로젝트 목록은 이것으로 충분하다. 사이트가 프로젝트 목록을 숨기면 내가 구성원이거나 그 조직에 속한 프로젝트만 나온다 | 완료(X-19) |
| `GET /-_-api/v1/admin/users`, `PATCH /-_-api/v1/admin/users/{user}` | 사용자 상태 변경(사이트 관리자, `site_admin`). 로드맵의 "사용자 상태"는 이것이라 이번에 뺐다(A-267) | 완료(X-5) |

## 범위 대응

| 범위 | 허용하는 일 |
|---|---|
| `read:org` | 조직과 구성원 조회(구성원은 조직 관리자만), 팀 조회 |
| `write:org` | 구성원 더하기, 역할 변경, 빼기. 팀 만들기, 고치기, 지우기와 팀의 구성원, 프로젝트 권한 |
| `admin:org` | 조직 만들기, 설정 변경, 삭제, 조직 감사 로그 조회 (`write:org`와 `read:org`를 포함) |
| `read:repo_hook` | 웹훅 목록 |
| `write:repo_hook` | 웹훅 만들기 (삭제 제외) |
| `admin:repo_hook` | 웹훅 삭제 (`write:repo_hook`와 `read:repo_hook`를 포함) |
| `repo` | 웹훅 세 범위를 포함하고(`public_repo`는 포함하지 않는다), 검색(전체와 조직)과 포크에도 쓴다. 프로젝트 검색과 포크는 공개 프로젝트에 한해 `public_repo`도 받는다. 검색은 `read:repo`로도 된다(D-72) |

## a단계: 조직 (X-30a)

구현은 `ExternalOrganizationApiController`이다. 웹 화면과 같은 서비스(`OrganizationManagementService`, `OrganizationService`)와 판정을 쓴다. 역할 이름은 GitHub처럼 `admin`과 `member`이다.

| 메서드와 경로 | 설명 | 범위 | 상태 |
|---|---|---|---|
| `GET /-_-api/v1/user/organizations` | 내가 속한 조직(`name`, `description`, `createdAt`, `projectCount`, `role`) | `read:org` | **완료**(2026-10-30) |
| `GET /-_-api/v1/orgs/{org}` | 조직 한 건. 누구나 읽고 `role`은 구성원일 때만 있다 | `read:org` | **완료**(2026-10-30) |
| `GET /-_-api/v1/orgs/{org}/members` | 구성원과 역할. 조직 관리자만 본다(웹과 같다) | `read:org` | **완료**(2026-10-30) |
| `POST /-_-api/v1/orgs/{org}/members` | 구성원 더하기(`loginId`, `role`은 `member` 기본이나 `admin`). 이미 구성원 409, 없는 사용자 404, 게스트 403 | `write:org` | **완료**(2026-10-30) |
| `PATCH /-_-api/v1/orgs/{org}/members/{loginId}` | 역할 바꾸기(`role`). 마지막 관리자를 내리면 409 | `write:org` | **완료**(2026-10-30) |
| `DELETE /-_-api/v1/orgs/{org}/members/{loginId}` | 구성원 빼기. 자신이면 나가기. 마지막 관리자는 409 | `write:org` | **완료**(2026-10-30) |
| `POST /-_-api/v1/orgs` | 조직 만들기(`name`, `description`). 만든 사람이 관리자. 형식과 예약어 400, 중복 409, 게스트 403 | `admin:org` | **완료**(2026-10-30) |
| `PATCH /-_-api/v1/orgs/{org}` | 이름과 설명 바꾸기(보낸 항목만). 이름이 바뀌면 프로젝트 소유자와 저장소도 옮겨진다. 예약어는 400이지만 지금 이름을 그대로 보내면 받는다(A-765) | `admin:org` | **완료**(2026-10-30) |
| `DELETE /-_-api/v1/orgs/{org}` | 조직 지우기. 프로젝트가 남아 있으면 409, 관리자가 아니면 403 | `admin:org` | **완료**(2026-10-30) |

## 조직의 팀 (X-44, T7)

구현은 `ExternalTeamApiController`이다. 웹 화면과 같은 `TeamService`, `TeamDirectory`를 쓴다. 조직에 속한 사람과 사이트 관리자가 아니면 팀이 있는지와 상관없이 403이다. 다만 그 조직의 프로젝트를 관리하는 사람은 조직에 속하지 않아도 `PUT`과 `DELETE …/teams/{team}/projects/{projectName}`으로 그 프로젝트의 권한을 주고 거둔다(I-671). 권한은 `read`, `write`, `admin`, 팀 안의 역할은 `member`, `maintainer`이다. 자세한 규칙은 [team-stage-7.md](team-stage-7.md)에 있다.

| 메서드와 경로 | 설명 | 범위 | 상태 |
|---|---|---|---|
| `GET /-_-api/v1/orgs/{org}/teams` | 이름 순서의 팀 목록 | `read:org` | **완료**(2026-12-31) |
| `POST /-_-api/v1/orgs/{org}/teams` | 팀 만들기(`name`, `description`, `notificationsEnabled`). 만든 사람이 담당자. 규칙에 맞지 않는 이름 400, 겹치면 409 | `write:org` | **완료**(2026-12-31) |
| `GET /-_-api/v1/orgs/{org}/teams/{team}` | 팀 한 건 | `read:org` | **완료**(2026-12-31) |
| `PATCH /-_-api/v1/orgs/{org}/teams/{team}` | 보낸 항목만 바꾼다. `allProjectsPermission`은 조직 관리자만 바꾸고 `null`이면 거둔다. 이 항목은 토큰에 `repo`도 있어야 한다. 하나라도 할 수 없으면 아무것도 바꾸지 않는다 | `write:org` | **완료**(2026-12-31) |
| `DELETE /-_-api/v1/orgs/{org}/teams/{team}` | 팀 지우기. 조직 관리자만 | `write:org` | **완료**(2026-12-31) |
| `GET /-_-api/v1/orgs/{org}/teams/{team}/members` | 구성원과 역할 | `read:org` | **완료**(2026-12-31) |
| `PUT /-_-api/v1/orgs/{org}/teams/{team}/members/{loginId}` | 넣거나 역할(`role`)을 바꾼다. 조직 구성원이 아니거나 활성 계정이 아니면 409, 없는 사용자 404 | `write:org` | **완료**(2026-12-31) |
| `DELETE /-_-api/v1/orgs/{org}/teams/{team}/members/{loginId}` | 빼기. 자신이면 나가기 | `write:org` | **완료**(2026-12-31) |
| `GET /-_-api/v1/orgs/{org}/teams/{team}/projects` | 직접 권한을 가진 프로젝트 가운데 토큰 주인이 읽을 수 있고 토큰의 범위(`read:repo`, 공개는 `public_repo`)가 닿는 것 | `read:org` | **완료**(2026-12-31) |
| `PUT /-_-api/v1/orgs/{org}/teams/{team}/projects/{projectName}` | 권한(`permission`)을 정한다. 그 프로젝트의 관리자와 조직 관리자. 읽을 수 없는 프로젝트는 404. 그 프로젝트에 닿는 범위(`repo`, 공개는 `public_repo`)도 있어야 한다 | `write:org` | **완료**(2026-12-31) |
| `DELETE /-_-api/v1/orgs/{org}/teams/{team}/projects/{projectName}` | 직접 준 권한을 거둔다. 범위는 위와 같다 | `write:org` | **완료**(2026-12-31) |
| `GET /-_-api/v1/owners/{owner}/projects/{projectName}/teams` | 프로젝트에 들어온 팀과 권한의 출처. 그 프로젝트의 관리자와 조직 관리자 | `read:repo` | **완료**(2026-12-31) |

## b단계: 웹훅 (X-30b)

웹 화면(`/{o}/{p}/webhooks`)에 있는 목록, 만들기, 삭제만 만든다. 수정은 v1.6에 없다. 구현은 `ExternalWebhookApiController`이다. 세 요청 모두 웹 화면처럼 프로젝트를 고칠 수 있는 사용자(프로젝트 관리자, 조직 관리자, 사이트 관리자)만 쓴다.

| 메서드와 경로(`.../projects/{projectName}` 뒤) | 설명 | 범위 | 상태 |
|---|---|---|---|
| `GET hooks` | 웹훅 목록(`id`, `payloadUrl`, `webhookType`, `gitPush`, `hasSecret`, `createdAt`). 비밀 값은 돌려주지 않는다 | `read:repo_hook` | **완료**(2026-10-30) |
| `POST hooks` | 웹훅 만들기. `payloadUrl`(필수, `http`나 `https` 주소, 2000자까지. 사이트 관리자가 내부 주소로 가는 웹훅을 막았으면 그런 주소는 400), `secret`(250자까지), `webhookType`(`SIMPLE` 기본, `DETAIL_SLACK`, `DETAIL_HANGOUT_CHAT`, `JSON`), `gitPush`(없으면 `JSON`일 때만 켠다) | `write:repo_hook` | **완료**(2026-10-30) |
| `DELETE hooks/{hookId}` | 웹훅 지우기. 다른 프로젝트의 웹훅은 404 | `admin:repo_hook` | **완료**(2026-10-30) |

## c단계: 검색 (X-30c)

구현은 `ExternalSearchApiController`이다. 웹 검색(`SearchController`)과 같은 서비스(`SearchService`)와 가시성 규칙을 쓰고, 화면 행(`SearchRowAssembler`)을 JSON 항목으로 바꾼다. 쿼리는 `keyword`(필수), `searchType`(`auto` 기본, `issue`, `post`, `milestone`, `issue_comment`, `post_comment`, `review`, `user`, `project`), `pageNum`(1부터)이다. 응답은 `{"keyword", "searchType", "counts", "items", "page", "totalPages"}`이고 한 쪽은 20개이다.

| 메서드와 경로 | 설명 | 범위 | 상태 |
|---|---|---|---|
| `GET /-_-api/v1/search` | 사이트 전체 검색 | `repo` | **완료**(2026-10-30) |
| `GET /-_-api/v1/orgs/{org}/search` | 조직 안 검색. 사이트가 프로젝트 목록을 숨기면 조직 구성원만 | `repo` | **완료**(2026-10-30) |
| `GET .../projects/{projectName}/search` | 프로젝트 안 검색. 읽을 수 있어야 하고 `searchType=project`는 400 | `repo`나 공개 프로젝트의 `public_repo` | **완료**(2026-10-30) |

## d단계: 포크 (X-30d)

구현은 `ExternalForkApiController`이다. 웹의 포크(`ForkController`)와 같은 서비스(`ForkService`)와 규칙을 쓴다.

| 메서드와 경로 | 설명 | 범위 | 상태 |
|---|---|---|---|
| `POST .../projects/{projectName}/forks` | 포크 만들기. 본문은 모두 선택이다: `owner`(내 로그인 ID 기본이나 내가 관리하는 조직, 그 밖은 403), `name`(규칙 위반 400, 같은 이름의 프로젝트나 조직의 팀이 있으면 409, 없으면 비어 있는 이름), `projectScope`(없으면 원본을 따름, 원본보다 넓은 범위는 400(D-169), `PROTECTED`는 조직만). Git과 Mercurial 프로젝트만(400), 포크할 권한이 있어야 하고 코드를 구성원에게만 연 프로젝트는 코드를 볼 수 있는 사람만 한다(403) | `repo`나 공개 프로젝트의 `public_repo` | **완료**(2026-10-30) |

## 다루지 않는 것

- 사용자 상태(이미 있다, A-267), 조직 로고 올리기(웹 화면 전용), OpenAPI 문서([X-31](openapi-docs.md)에서 만들었다).
