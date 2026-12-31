---
title: 팀 기능 단계 0 상세 명세 (구성원 판정 모으기)
type: architecture
sources:
  - team-plan.md
  - sub-organization-plan.md
  - src/main/kotlin/dev/yona/security/SessionPermissions.kt
  - src/main/kotlin/dev/yona/access/AccessControl.kt
  - src/main/kotlin/dev/yona/access/ReadConditions.kt
  - src/main/kotlin/dev/yona/domain/project/ProjectService.kt
  - src/test/kotlin/dev/yona/security/SessionPermissionsTest.kt
  - e2e/lib/server.mjs
updated: 2027-01-01
---

# 팀 기능 단계 0 상세 명세: 구성원 판정 모으기 (X-44)

> **상태: 구현 완료(2026-12-31). 결과는 9절이다.** 진행 상태와 이슈는 [2.1 로드맵](../roadmap-2.1.md)에서 추적한다. 전체 계획은 [team-plan.md](team-plan.md)이고 모든 단계에 공통인 진행 규칙은 그 문서의 5.1절이다.

## 1. 목적과 범위

프로젝트와 조직의 구성원인지 묻는 코드를 한곳으로 모은다. 단계 2에서 팀 권한을, X-66에서 상위 조직의 권한을 그곳에만 더하면 되게 한다.

- **사용자가 보는 동작은 바뀌지 않는다.** 화면, 응답, 알림, 질의 결과가 모두 같다.
- 새 테이블, 새 화면, 새 메시지가 없다.
- 팀의 권한 단계(읽기, 쓰기, 관리)는 여기서 만들지 않는다. 쓰는 곳이 없는 코드가 되기 때문이다. 단계 2에서 더한다.
- 찾은 결함이 있어도 이 단계에서 고치지 않고 [2.1 로드맵](../roadmap-2.1.md) 3절에 항목으로 올린다. 여기서 고치면 동작이 같은지 견줄 수 없게 된다.

## 2. 핵심: "접근할 수 있는가"와 "등록되어 있는가"를 나눈다

지금은 둘 다 `project_user`에 행이 있는지로 묻는다. 지금은 답이 같지만 팀이 생기면 달라진다. 팀으로 들어온 사람은 접근할 수 있지만 등록된 구성원은 아니다.

| 물음 | 이름 | 팀이 생긴 뒤 | 쓰는 곳의 예 |
|---|---|---|---|
| 이 프로젝트에 구성원으로 접근하는가 | `projectMember` | 팀을 포함한다 | 이슈 고치기, 코드 보기, 풀 리퀘스트 만들기 |
| 이 프로젝트에 구성원으로 등록되어 있는가 | `registeredInProject` | 포함하지 않는다 | 탈퇴, 가입 신청, 구성원 목록과 역할 바꾸기 |

나누지 않으면 단계 2에서 팀으로 들어온 사람에게 지울 행이 없는 탈퇴 단추가 보이고, 반대로 가입 신청은 막힌다. 단계 0에서는 두 물음의 답이 같으므로 동작은 바뀌지 않는다.

## 3. 만드는 것

### 3.1 한 사람을 묻는 함수: `SessionPermissions`

이미 "판정의 단일 진입점"이라고 적혀 있는 클래스이다. 새 클래스를 만들지 않고 여기에 채운다.

| 함수 | 뜻 | 지금 |
|---|---|---|
| `projectMember(userId, projectId)` | 역할과 상관없이 구성원으로 접근하는가. 기억하지 않는다 | 있으나 부르는 곳이 없다 |
| `projectManager(userId, projectId)` | 매니저인가. 한 요청 안에서 기억한다 | 있음 |
| `projectManagerNow(userId, projectId)` | 매니저인가. 기억하지 않는다. `AccessControl`이 프로젝트의 수정과 삭제를 판정할 때 쓴다 | `AccessControl`이 직접 조회 |
| `registeredInProject(userId, projectId)` | 등록되어 있는가(역할 무관) | 새로 만든다 |
| `organizationRole(userId, organizationId, roleType)` | 조직에서 이 역할인가 | 있음 |
| `belongsToOrganization(userId, organizationId)` | 역할과 상관없이 조직의 구성원인가 | 새로 만든다 |
| `administeredOrganizations(userId)` | 관리자인 조직의 목록 | 7곳이 직접 조회 |

- 모든 함수는 번호가 `null`이면 `false`나 빈 목록이다.
- **기억하는 방식은 지금 그대로 둔다.** `SessionPermissionsTest`가 "멤버 여부는 기억하지 않는다"를 이미 정해 두었다. `AccessControl`은 지금처럼 읽기 요청 안에서만 `RequestMemo`로 감싼다.
- `belongsToOrganization`과 `organizationRole(…, ORG_MEMBER)`는 다르다. 뒤의 것은 관리자를 포함하지 않는다. 지금 쓰는 쪽을 그대로 따라 바꾼다.

### 3.2 질의에 넣는 조건: `dev.yona.access.MembershipConditions`

여러 프로젝트나 여러 사람을 한 번에 고르는 JPQL 조각을 만드는 객체이다. 문자열만 만들고 데이터베이스를 읽지 않는다.

| 함수 | 돌려주는 조건 |
|---|---|
| `member(path, user)` | `path`의 프로젝트에 `:user`가 구성원으로 접근한다 |
| `joined(path, user, siteManagerRole)` | 위와 같되 사이트 관리자 역할로 들어간 것은 뺀다. "참여 중인 프로젝트"의 뜻이다 |
| `accessibleTo(userPath, project)` | `userPath`의 사용자가 `:project`에 구성원으로 접근한다. 담당자 후보에 쓴다 |
| `inOrganization(path, user)` | `path`의 프로젝트가 속한 조직에 `:user`가 속한다(역할 무관) |
| `inAdministeredOrganization(path, user, adminRole)` | 그 조직의 관리자이다 |
| `belongsTo(userPath, organization)` | `userPath`의 사용자가 `:organization`에 속한다(역할 무관). 담당자 후보에 쓴다 |

- 매개변수의 이름은 부르는 쪽이 정한다. 같은 질의에 두 번 넣어도 별칭이 겹치지 않게 `exists` 안에서만 별칭을 쓴다.
- `ProjectListService`는 Criteria를 쓰므로 같은 뜻의 함수를 하나 더 둔다. `in (하위 질의)`는 Cubrid에서 실패하므로 `exists`를 쓴다.

### 3.3 번호와 목록을 읽는 컴포넌트: `dev.yona.access.MembershipReader`

멘션과 담당자 후보는 **등록한 순서**대로 모아 앞에서 자른다. 3.2절의 조건으로 바꾸면 순서가 달라지므로 순서를 지켜 읽는 함수를 따로 둔다. 구현을 준비하며 찾았다(2026-12-30).

| 함수 | 뜻 |
|---|---|
| `projectMemberIds(projectId, withSiteManagers)` | 구성원으로 접근하는 사용자의 번호. 등록한 순서이다 |
| `organizationMemberIds(organizationId, adminsOnly)` | 조직 구성원의 번호. 등록한 순서이다 |
| `projectMembers(projectId)`, `organizationMembers(organizationId)` | 위와 같은 순서로 사용자를 읽는다. 멘션 후보가 쓴다. 번호로 읽고 다시 사용자를 읽으면 질의가 늘어난다 |
| `organizationIdsOf(userId)` | 사용자가 속한 조직의 번호 |
| `projectsOf(userId)` | 사용자가 구성원인 프로젝트. 등록한 순서이고 사이트 관리자 역할로 들어간 것도 있다. `ProjectRepository.findProjectsByMember`를 옮긴다 |

### 3.4 이름 확인: `dev.yona.domain.project.OwnedNames`

"이 소유자 아래에서 이 이름을 쓸 수 있는가"를 답하는 컴포넌트이다.

| 함수 | 뜻 |
|---|---|
| `taken(owner, name)` | 대소문자를 구분하지 않고 이미 쓰이고 있는가 |
| `holder(owner, name, exceptProjectId)` | 이름을 쓰고 있는 것(프로젝트나 팀). `exceptProjectId`를 주면 자기 자신은 뺀다. 이름 바꾸기에 쓴다 |

지금은 프로젝트만 본다. 단계 1에서 팀을, X-66에서 서브 조직을 여기에 더한다. 잠금(`ProjectNameLocks`)은 바꾸지 않는다.

## 4. 바꾸는 곳

2026-12-30의 코드를 줄 단위로 읽고 나눴다.

### 4.1 `project_user`

**가. 한 사람의 접근 판정: `SessionPermissions`로 바꾼다**

| 파일 | 지금 | 바꾼 뒤 |
|---|---|---|
| `AccessControl.isProjectMember` | 직접 조회 | `projectMember` |
| `AccessControl.isProjectManager(user, projectId)` | 직접 조회 | `projectManagerNow` |
| `AccessControl`의 `LEAVE` 판정 | `isProjectMember` | **`registeredInProject`** |
| `ProjectService.hasMember` | 직접 조회 | `projectMember` |
| `ProjectService.isGuest` | 직접 조회 | `projectMember` |
| `ProjectViewContext.guest`, `projectMember` | 직접 조회 | `projectMember` |
| `ProjectViewContext.canLeave` | `projectMember` | **`registeredInProject`** |
| `EnrollController`의 프로젝트 가입과 취소 | `ProjectService.isGuest` | **사이트 관리자가 아니고 `registeredInProject`가 아님** |
| `IssueService`(이슈를 옮길 때 라벨) | 직접 조회 | `projectMember` |
| `MigrationService.isAllowedToSettings` | 직접 조회 | `projectManagerNow` |
| `NoheadViews`(복제 주소의 아이디) | 역할 행 | `projectMember`. 사이트 관리자를 먼저 빼므로 결과가 같은지 시험으로 확인한다 |
| `PullRequestCreateController`(보내는 프로젝트) | 직접 조회 | `projectMember` |
| `PullRequestPageAssembler`(충돌 도움말) | 직접 조회 | `projectMember` |

**나. 여러 건을 고르는 질의: `MembershipConditions`로 바꾼다**

| 파일 | 쓰는 조건 |
|---|---|
| `ReadConditions.member` | `member` |
| `OrganizationService.visible` | `member` |
| `SearchService`의 보이는 프로젝트 두 곳 | `member` |
| `ApiUserNodes.searchCandidates` | `accessibleTo` |
| `AccessControl.readersAmong`, `IssueListService.assignableUsers`, `MentionListService`의 두 곳 | `MembershipReader.projectMemberIds` |
| `ProjectRepository.findProjectsByMember`를 쓰는 세 곳 | `MembershipReader.projectsOf` |
| `UserMenuService.justMember`, `ProjectListService`(참여 중), `IssueListService.movableProjects` | `joined`나 `member`. 사이트 관리자 역할을 빼는지는 지금 그대로 둔다 |

**다. 등록된 구성원을 다루는 곳: 그대로 둔다**

`ProjectMemberService`, `ExternalProjectMemberApiController`, `ProjectCreateService`, `ExternalProjectService`, `ProjectImportService`, `ForkService`(역할 주기), `ProjectDeletionService`, `SiteUserService`, `SiteMailService`, `UserPageAssembler`(구성원 수), `MigrationService`(구성원 수), `UserRepository`의 구성원과 역할별 조회, `IssueSharerService`, `MentionService`, `NotificationReceivers`, `SearchService`(프로젝트 안의 사용자 찾기).

### 4.2 `organization_user`

| 나눔 | 파일 | 바꾼 뒤 |
|---|---|---|
| 가. 역할 하나 | `AccessControl.hasOrganizationRole`, `ProjectCreateService`, `ProjectImportService`, `ExternalProjectApiController`, `MigrationService.canExport`, `OrganizationViewContext.hasRole`, `OrganizationService.visible` | `organizationRole` |
| 가. 역할 무관 | `EnrollController`(조직), `OrganizationViewContext.guest`, `ExternalSearchApiController`, `SearchService.isOrganizationMember` | `belongsToOrganization` |
| 가. 관리하는 조직 목록 | `ForkService`, `MigrationService.sourceProjects`, `OAuthAppViewSupport` 두 곳, `ImportController`, `ProjectCreateController` | `administeredOrganizations` |
| 나. 질의 | `ReadConditions` 두 곳, `ApiUserNodes` | `MembershipConditions` |
| 나. 번호 | `SearchService.myOrganizationIds`, `IssueListService`, `MentionListService` 두 곳 | `MembershipReader` |
| 다. 그대로 | `OrganizationManagementService`, `OrganizationService.create`, `ExternalOrganizationApiController`, `OrganizationViewContext`의 목록과 마지막 관리자, `SiteUserService`, `OAuthAuthorization`, `OAuthOrgPolicy`, `MentionService`, `UserRepository`, `SearchService`(조직 안의 사용자 찾기) | |

`AccessControl.hasOrganizationRole`은 지금 기억하지 않는데 `organizationRole`은 한 요청 안에서 기억한다. 쓰기 요청이 역할을 바꾼 뒤 같은 요청에서 다시 묻는 곳이 있으면 결과가 달라진다. 구현할 때 그런 곳이 있는지 확인하고, 있으면 기억하지 않는 함수를 둔다.

### 4.3 이름 확인

`existsByOwnerIgnoreCaseAndNameIgnoreCase`를 직접 부르는 곳(`ExternalProjectService`, `ProjectCreateService` 2, `ProjectImportService` 2, `ProjectService.newProjectName` 2, `ProjectTransferService`, `ForkService` 2)은 `taken`으로, `ProjectSettingService`의 두 곳은 `takenByOther`로 바꾼다. 찾기에 쓰는 `ProjectService`의 두 곳과 위키(`WikiService`)는 그대로 둔다.

## 5. 시험

### 5.1 먼저 실패해야 하는 새 시험

새 함수는 컴파일만 되도록 `TODO()`로 두고 시험을 쓴다. 시험이 10개로 늘었다(8번을 둘로 나눴다). 표의 "실패하는 까닭"대로 실패하는지 확인한 뒤에 구현한다. 한 시험 안에 참이어야 하는 경우와 거짓이어야 하는 경우를 함께 넣는다. 거짓만 보는 시험은 구현이 없어도 통과할 수 있다.

| # | 시험 | 확인하는 것 | 고치기 전에 실패하는 까닭 |
|---|---|---|---|
| 1 | `MembershipStructureTest`: 프로젝트 | 4.1절 "다"에 적은 파일 말고는 `ProjectUserRepository`를 쓰거나 질의에 `ProjectUser`를 적지 않는다. 한 파일에 판정과 목록이 섞여 있을 수 있으므로 **파일마다 쓰는 함수와 질의의 수까지** 견준다. 적어 두고 쓰지 않는 것도 실패이다 | 가와 나의 파일이 모두 걸린다. **실패 목록이 4.1절의 표와 같은지 견준다** |
| 2 | 같은 시험: 조직 | `OrganizationUser`도 같다 | 4.2절의 가와 나가 걸린다 |
| 3 | 같은 시험: 이름 | `existsByOwner…`를 `OwnedNames`만 부른다 | 4.3절의 파일이 걸린다 |
| 4 | `SessionPermissionsTest`: `registeredInProject` | 구성원, 매니저, 사이트 관리자 역할은 참, 남과 `null`은 거짓 | 구현이 없다 |
| 5 | 같은 시험: `projectManagerNow` | 매니저는 참, 구성원은 거짓. 한 요청 안에서 역할을 바꾸면 바로 바뀐다. `projectManager`는 바뀌지 않는다 | 구현이 없다 |
| 6 | 같은 시험: `belongsToOrganization` | 관리자와 일반 구성원 모두 참, 남은 거짓 | 구현이 없다 |
| 7 | 같은 시험: `administeredOrganizations` | 관리자인 조직만, 번호 순으로 | 구현이 없다 |
| 8 | `MembershipQueriesTest`(처음 계획은 `MembershipConditionsTest`) | 사용자 7명과 프로젝트의 모든 짝에서 여섯 조건으로 고른 결과가 `SessionPermissions`의 답과 같다. 고른 것이 하나 이상이고 전부도 아닌지 함께 본다 | 구현이 없다 |
| 9 | `MembershipQueriesTest`(처음 계획은 `MembershipReaderTest`) | 번호와 프로젝트를 등록한 순서대로 돌려준다. 사이트 관리자 역할과 일반 구성원을 넣고 빼는 것이 다르다. 남의 것은 없다 | 구현이 없다 |
| 10 | `OwnedNamesTest` | 대소문자가 다른 이름도 쓰이는 것으로 본다. 다른 소유자의 같은 이름과 자기 자신은 아니다 | 구현이 없다 |

### 5.2 처음부터 통과하는 것이 맞는 기존 시험

동작이 같은지 보는 시험이라 고치기 전에도 통과한다. **고치지 않은 채** 전후 모두 통과해야 한다. 새로 만든 시험으로 세지 않는다.

`AccessControlTest`, `ReadConditionsTest`, `SessionPermissionsTest`의 기존 것, 그리고 4절에서 바꾸는 파일의 시험. 질의 수를 세는 시험(`QueryCounter`)도 그대로 통과해야 한다. 로컬은 H2로 돌리고, 질의를 바꾸므로 Cubrid를 더한다.

### 5.3 Playwright 화면 비교

`e2e/membership.mjs`를 새로 만든다. 고치기 **전**의 jar와 **후**의 jar에서 같은 데이터로 돌려 결과 파일을 견준다. 동작이 바뀌지 않는 단계라 전후가 같은 것이 합격이며, 먼저 실패해야 하는 시험이 아니다.

**사용자 8명:** 사이트 관리자, 조직 관리자, 조직 구성원, 프로젝트 매니저, 프로젝트 구성원, 다른 프로젝트의 구성원, 아무 데도 속하지 않은 사용자, 로그인하지 않은 사람

**조직 프로젝트 7개:** 공개, 보호, 비공개, 비공개이면서 코드를 구성원에게만 여는 것, 공개이면서 코드를 구성원에게만 여는 것, 한 사람만 구성원인 것, 저장소가 빈 것

| 장면 | 기록하는 것 |
|---|---|
| 프로젝트 홈 | 상태 코드, 메뉴 항목, 가입과 탈퇴 단추, 설정 단추 |
| 코드, 이슈 목록, 이슈 한 건 | 상태 코드, 새 이슈와 고치기, 담당자 바꾸기 |
| 풀 리퀘스트 만들기 | 상태 코드, 고를 수 있는 보내는 프로젝트 |
| 설정, 구성원 | 상태 코드 |
| 이슈의 담당자 고르기와 멘션 자동 완성 | 나오는 사람의 순서와 이름 |
| 사이드바의 프로젝트 목록, `/projects`의 "참여 중인" 탭, 사용자 페이지 | 나오는 프로젝트와 개수 |
| 통합 검색과 조직 검색 | 나오는 프로젝트와 이슈 |
| 조직 홈 | 나오는 프로젝트, 가입 단추 |
| 새 프로젝트, 가져오기, 포크 | 고를 수 있는 소유자 |

다음 네 가지는 화면에서 실제로 누르고 결과까지 본다.

1. 아무 데도 속하지 않은 사용자가 공개 프로젝트에 가입을 신청하고 취소한다.
2. 프로젝트 구성원이 탈퇴한다. 탈퇴한 뒤 비공개 프로젝트가 403이 된다.
3. 조직 관리자가 조직 이름으로 프로젝트를 만든다. 같은 이름을 대소문자만 바꿔 다시 만들면 거절된다.
4. 매니저가 구성원의 역할을 바꾸고, 바뀐 권한이 다음 화면부터 적용된다.

- 비교 도구가 아무것도 보지 않고 통과하지 않도록, 사용자마다 결과가 서로 다른지 확인한다. 예를 들어 비공개 프로젝트는 매니저에게 200이고 속하지 않은 사용자에게 403이어야 한다.
- 시각과 임의 값은 기록하지 않는다. 같은 jar로 두 번 돌려 결과가 같은 것을 먼저 확인한다.
- 화면마다 스크린샷을 남기고 전후를 직접 본다.

## 6. 순서

1. `e2e/membership.mjs`를 만들고 지금의 jar로 두 번 돌려 기준 결과를 남긴다.
2. 새 함수를 `TODO()`로 만들고 5.1절의 시험 10개를 쓴다. 10개가 모두 표의 까닭으로 실패하는지 확인한다. 통과하는 것이 있으면 시험을 고친다.
3. 3절의 함수를 구현한다. 시험 4~10이 통과한다. 1~3은 아직 실패한다.
4. 4.1절 가, 나, 4.2절, 4.3절의 차례로 바꾼다. 묶음마다 관련된 기존 시험을 돌린다. 마지막에 시험 1~3이 통과한다.
5. 관련 시험을 H2와 Cubrid에서 돌린다.
6. 바꾼 뒤의 jar로 화면 비교를 돌려 차이가 없는 것을 확인한다.
7. 문서를 고치고 커밋한다.

## 7. 끝나는 기준

- 5.1절의 시험 10개가 실패했다가 통과한 기록이 `log.md`에 있다.
- 기존 시험을 고치지 않았고 모두 통과한다.
- 화면 비교의 차이가 0건이다.
- 질의 수가 늘지 않았다.
- [team-plan.md](team-plan.md) 4.8절 (3)과 [sub-organization-plan.md](sub-organization-plan.md) 6.3절의 분류를 이 문서의 4절에 맞췄다.

## 8. 다음 단계로 넘기는 것

- **"참여 중인 프로젝트"의 기준이 화면마다 조금 다르다.** 사이드바와 `/projects`는 사이트 관리자 역할로 들어간 프로젝트를 빼고, 사용자 페이지와 외부 REST와 이슈 옮기기는 빼지 않는다. 소유자를 견줄 때 사이드바만 대소문자를 구분한다. **단계 4에서 반드시 하나로 맞춘다**(선생님 지시, [2.1 로드맵](../roadmap-2.1.md) I-01).
- 단계 2에서 `projectMember`와 `MembershipConditions`에 팀을 더하면 4.1절의 가와 나가 모두 바뀐다. `registeredInProject`는 바꾸지 않는다.

## 9. 결과 (2026-12-31)

| 확인 | 결과 |
|---|---|
| 새 시험 15개(함수 기준) | 구현하기 전에 모두 실패했다. 구조 시험 3개는 4절의 표와 같은 파일을 찾았고 나머지는 구현이 없어 실패했다. 지금은 모두 통과한다 |
| 관련된 기존 시험 | H2에서 새 시험을 포함해 216개 클래스가 통과했다(15분 32초). 기존 시험은 고치지 않았다 |
| Cubrid | 질의를 바꾼 곳의 36개 클래스가 통과했다(2분 19초) |
| 화면 비교 | 고치기 전과 후의 1,457개 항목이 모두 같다. 같은 jar로 두 번 돌렸을 때도 차이가 없었다. 스크린샷 1,144장에서 다른 것은 포트 번호와 지난 시각뿐이다 |
| 실제로 누른 것 | 가입 신청과 취소, 구성원을 매니저로 바꾸기, 탈퇴, 조직 이름으로 프로젝트 만들기와 겹치는 이름의 거절이 전후 모두 된다 |

- 명세를 쓸 때 찾지 못한 것이 하나 있었다. 멘션과 담당자 후보는 등록한 순서가 결과에 영향을 주어 `MembershipReader`를 더했다(3.3절).
- 역할을 바꾸는 요청은 모두 권한을 바꾸기 전에 묻고, 바꾼 뒤 다시 묻지 않는다. 그래서 조직 역할은 기억하는 함수로 합쳤다(I-02).
- `NoheadViews`는 사이트 관리자 역할의 행을 빼고 판정했는데 이제 빼지 않는다. 사이트 관리자에서 내려온 기본 관리자 계정만 달라지며, 그 사람의 복제 주소에 아이디가 들어간다. 프로젝트 홈의 복제 주소와 같아진 것이다(I-03).
