---
title: 팀 기능 단계 7 상세 명세 (REST, yona-cli, Magpie)
type: architecture
sources:
  - team-plan.md
  - src/main/kotlin/dev/yona/web/api/ExternalOrganizationApiController.kt
  - src/main/kotlin/dev/yona/security/ApiScopeRules.kt
  - src/main/kotlin/dev/yona/web/api/ExternalPullRequestWriteApiController.kt
  - docs/magpie/tools-yona/operations.md
updated: 2027-01-01
---

# 팀 기능 단계 7 상세 명세: REST, yona-cli, Magpie (X-44, T7)

> **상태: 구현 완료(2026-12-31).** 코드 리뷰에서 토큰의 범위를 더 좁혔다(I-81, [단계 8](team-stage-8.md) 4.1절). 진행 상태와 이슈는 [2.1 로드맵](../roadmap-2.1.md)에서 추적한다.

## 1. 외부 REST

토큰 전용이고 규칙은 화면과 같은 `TeamService`와 `TeamDirectory`가 정한다. 응답은 조직 REST처럼 `{"result": …}`이다. 권한은 `read`, `write`, `admin`, 역할은 `member`, `maintainer`로 쓴다(조직의 `admin`, `member`처럼 소문자).

| 동작 | 범위 | 할 수 있는 사람 | 답 |
|---|---|---|---|
| `GET /orgs/{org}/teams` | `read:org` | 조직에 속한 사람, 사이트 관리자 | 팀 목록 |
| `POST /orgs/{org}/teams` `{name, description, notificationsEnabled}` | `write:org` | `canCreate` | 201. 이름이 틀리면 400, 겹치면 409 |
| `GET /orgs/{org}/teams/{team}` | `read:org` | 위와 같다 | 팀 하나 |
| `PATCH …/teams/{team}` `{name, description, notificationsEnabled, allProjectsPermission}` | `write:org` | 팀을 관리하는 사람. `allProjectsPermission`은 조직 관리자 | 보낸 항목만 바꾼다. `allProjectsPermission`이 `null`이면 거둔다 |
| `DELETE …/teams/{team}` | `write:org` | 조직 관리자 | 204 |
| `GET …/teams/{team}/members` | `read:org` | 위와 같다 | `{loginId, name, role}` |
| `PUT …/members/{loginId}` `{role}` | `write:org` | 팀을 관리하는 사람 | 넣거나 역할을 바꾼다. 역할을 생략하면 새 사람은 `member`이고 이미 있으면 그대로 둔다. 없는 사용자는 404, **조직 구성원이 아니거나 잠긴 계정이면 409**(I-652) |
| `DELETE …/members/{loginId}` | `write:org` | 팀을 관리하는 사람, 본인 | 204. 팀에 없으면 404 |
| `GET …/teams/{team}/projects` | `read:org` | 위와 같다 | 읽을 수 있는 프로젝트만 `{owner, name, permission}` |
| `PUT …/projects/{project}` `{permission}` | `write:org` | 그 프로젝트의 관리자, 조직 관리자 | 200. 없거나 읽을 수 없으면 404 |
| `DELETE …/projects/{project}` | `write:org` | 그 프로젝트의 관리자, 조직 관리자 | 204. 권한이 없던 프로젝트이면 404 |
| `GET /owners/{owner}/projects/{projectName}/teams` | `read:repo` | 그 프로젝트의 관리자, 조직 관리자 | 들어온 팀과 권한의 출처 `{…, permission, direct, allProjects}` |

- 팀 하나: `{name, path, description, organization, memberCount, projectCount, allProjectsPermission, notificationsEnabled, createdAt, role}`. `path`는 `조직/팀`이고 `role`은 토큰 주인이 팀에 있을 때만 있다. `projectCount`는 토큰 주인이 읽을 수 있고 토큰의 범위가 닿는 것만 센다.
- 팀을 볼 수 없는 사람은 팀이 있는지와 상관없이 403이다. 화면과 같다. 다만 그 조직의 프로젝트를 관리하는 사람은 조직에 속하지 않아도 `PUT`과 `DELETE …/teams/{team}/projects/{projectName}`으로 그 프로젝트의 권한을 주고 거둔다(I-671).
- **제한을 켠 조직(D-78)이 승인하지 않은 OAuth 앱의 토큰**으로는 구성원이라도 팀을 보지 못한다. `TeamDirectory.visibleTo` 한곳에서 막는다.

### 1.1 풀 리퀘스트

- 풀 리퀘스트의 JSON에 `requestedTeams`(`{name, path, organization}`)를 더한다. `requestedReviewers`는 바꾸지 않는다.
- `POST …/requestedreviewers`의 `reviewer`에 `조직/팀`을 넣으면 팀이다. 취소는 `DELETE …/requestedreviewers/{org}/{team}`이다. 사람의 취소 주소는 그대로이다.
- 리뷰어 후보(`reviewercandidates`)의 답에 `teams`를 더한다. `users`는 바꾸지 않는다.

모두 `ApiScopeRules`와 OpenAPI에 올린다. `OpenApiDocumentTest`가 빠진 것을 찾는다.

## 2. yona-cli (다른 저장소, `main`에 커밋만 한다)

| 명령 | 하는 일 |
|---|---|
| `yona team list <조직>` | 팀 목록 |
| `yona team view <조직>/<팀>` | 팀, 구성원, 프로젝트 |
| `yona team create <조직>/<팀> [--description]` | 만들기 |
| `yona team edit <조직>/<팀> [--name] [--description] [--notifications=true\|false] [--all-projects read\|write\|admin\|none]` | 지정한 것만 바꾼다 |
| `yona team delete <조직>/<팀> --yes` | 지우기. `--yes`가 없으면 거절한다(`project delete`와 같다) |
| `yona team member add <조직>/<팀> <로그인ID> [--role]`, `member remove` | 구성원 |
| `yona team project add <조직>/<팀> <프로젝트> --permission`, `project remove` | 프로젝트 권한. `조직/프로젝트`로 적어도 된다 |
| `yona pr edit --add-reviewer <조직>/<팀>`, `--remove-reviewer` | 팀에 리뷰 요청과 취소 |

- 조회와 만들기는 다른 명령처럼 `--json`을 받는다. 팀 이름은 마지막 `/`로 나눈다. 서브 조직의 팀을 위해서이다.

## 3. Magpie 어댑터 (I-12)

- `add_team_member(<org>/<team>, <login>)`이 진짜 팀에 넣는다. 지금은 조직에 넣는다. 조리법은 `PUT …/teams/<team>/members/<login>`이다.
- **조직 구성원이 아니면 거절하고 알린다.** 조직에 먼저 넣어야 한다는 안내와 조리법(`add_org_member`)을 따로 둔다. 어댑터가 알아서 조직에 넣지 않는다. 조직에 들어가면 팀과 관계없는 권한까지 생기기 때문이다.
- 이미 팀에 있으면 그대로 성공이다. 전에는 `409`였다. GitHub 어댑터의 `PUT`과 같다.
- `docs/magpie/tools-yona`의 `README.md`와 `operations.md`에서 "팀은 조직이다"라는 설명을 고친다.

## 4. 시험

### 4.1 먼저 실패해야 하는 새 시험

| 시험 | 확인하는 것 |
|---|---|
| `ExternalTeamApiTest` | 1절의 표를 조직 관리자, 담당자, 팀 구성원, 조직 구성원, 밖의 사람으로 견준다. 범위(`read:org`만 가진 토큰은 고치지 못한다). 읽을 수 없는 프로젝트. 거절의 코드. OAuth 정책 |
| `ExternalTeamReviewApiTest` | 1.1절 |
| `OpenApiDocumentTest`, `ApiScopeRulesTest`(있던 것) | 대응표와 명세에 모두 있다 |
| yona-cli의 Go 시험 | 명령마다 보내는 요청과 나오는 글자, 잘못된 인자 |

### 4.2 실제 서버와 브라우저: `e2e/team-api.mjs`

실제 `yona` 실행 파일과 T7의 jar로 돌리고, 결과를 Playwright로 연 화면에서 확인한다. T6의 jar와 지금의 yona-cli로 먼저 돌려 모두 실패하는 것을 본다.

| # | 하는 것 | 보아야 하는 것 |
|---|---|---|
| 1 | `yona team create`, `member add`, `view` | 팀 화면에 구성원과 담당자가 나온다. 조직 구성원이 아닌 사람은 거절된다 |
| 2 | `yona team project add --permission write`, `--all-projects read` | 프로젝트의 "팀" 화면에 출처와 단계가 나온다 |
| 3 | `yona pr edit --add-reviewer acme/디자인`, `--remove-reviewer` | 풀 리퀘스트 화면에 대기 중으로 나왔다가 없어진다 |
| 4 | 담당자가 아닌 사람이 고치고 지운다 | 거절되고 화면이 그대로이다. 관리자가 `delete --yes`로 지우면 목록에서 없어진다 |

`e2e/magpiecheck.mjs`의 `add_team_member` 확인을 새 규칙으로 바꾼다. 먼저 지금의 조리법으로 실패하는 것을 본다.

## 5. 끝나는 기준

- 4절의 시험과 시나리오가 실패했다가 통과한 기록이 있다. H2와 Cubrid, Go 시험이 통과한다.
- 로드맵의 I-12가 완료이다.

## 6. 결과 (2026-12-31)

| 확인 | 결과 |
|---|---|
| 새 시험 9개(REST) | 경로가 없어 모두 실패했고 구현한 뒤 통과했다 |
| yona-cli의 시험 8개 | 처음에 7개가 실패하고 잘못된 인자를 거절하는 시험 하나가 우연히 통과했다. 명령이 없어도 오류가 나기 때문이었다. 오류의 내용까지 보게 고쳐 실패를 확인한 뒤 구현했다. Go 시험 전체가 통과한다 |
| 관련 시험 | H2 531개 클래스 5,476개(22분 2초), Cubrid 9개 클래스 44개(1분 9초) |
| `e2e/team-api.mjs` | T6의 jar와 고치기 전의 `yona`에서 장면 4개가 모두 실패했고 T7에서 모두 통과했다 |
| `e2e/magpiecheck.mjs` | 고치기 전의 조리법은 조직 밖의 사람을 조직에 넣어 실패했다. 고친 뒤 67개가 모두 통과했다 |
| `e2e/membership.mjs` | 1,457개 항목의 차이가 0건이다 |
