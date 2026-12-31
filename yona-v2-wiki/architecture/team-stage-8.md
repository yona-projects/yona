---
title: 팀 기능 단계 8 상세 명세 (문서, 코드 리뷰, CI)
type: architecture
sources:
  - team-plan.md
  - v16-migration-guide.md
  - src/main/kotlin/dev/yona/domain/project/ProjectRepositories.kt
  - src/test/kotlin/dev/yona/audit/MembershipStructureTest.kt
updated: 2026-12-31
---

# 팀 기능 단계 8 상세 명세 (문서, 코드 리뷰, CI)

팀 기능(X-44)을 마무리한다. 새 기능은 없다. 진행은 [2.1 로드맵](../roadmap-2.1.md)의 T8에서 추적한다.

## 1. 쓰지 않는 함수 삭제 (I-15)

- `ProjectUserRepository.findFirstByUserIdAndProjectId`를 지운다(선생님 승인, 2026-12-31). 역할을 가리지 않아 사이트 관리자 역할의 행을 구성원으로 읽을 수 있는 조회이다.
- 이 함수를 쓰던 시험 세 파일(`ProjectTransferTest`, `SiteUserManagementTest`, `ProjectMemberTest`)은 사이트 관리자 역할을 빼는 `findFirstByUserIdAndProjectIdAndRoleIdNot`을 쓴다.
- 같은 종류의 함수 11개도 지운다(I-78, I-79, 선생님 승인, 2026-12-31). `UnusedRepositoryFunctionTest`가 저장소 전체에 제품이 부르지 않는 함수가 없는지 지킨다.

## 2. 이전 안내와 릴리스 노트 (I-17, I-18)

- 새 테이블은 33개이다. 29개에 `team`, `team_user`, `team_project`, `pull_request_review_team_request`를 더한다.
- 기존 테이블에 더해지는 열은 13개이다. 12개에 `organization.members_can_create_teams`를 더한다. `NULL`이면 구성원이 팀을 만들 수 있다.
- `v16-migration-guide.md`의 숫자와 이름이 코드의 목록(`SchemaMetadata`)과 같은지 시험이 지킨다. 리허설 기록처럼 그때 잰 숫자는 고치지 않는다.
- 릴리스 노트의 본문을 `release-note-2.1.md`로 쓴다. 코드를 구성원에게만 연 프로젝트에서 바뀌는 점(D-168)과 할 일을 맨 앞에 적는다. GitHub 위키는 2.1을 낼 때 고친다.

## 3. 계획서 정리 (I-13)

`team-plan.md` 4.8절에서 하위 팀, 비밀 팀, Triage, Maintain에만 해당하는 조사는 "이번 범위가 아닌 조사"로 옮기고, 구현과 다른 내용은 구현에 맞춘다.

## 4. 코드 리뷰

- **대상**: 2.1에서 바꾼 모든 파일이다. 제품, 시험, 템플릿, SCSS, 자바스크립트, 메시지, `e2e`, 위키, Magpie 문서, yona-cli의 T7 커밋을 포함한다.
- **지적의 범위**: 이번에 생긴 것뿐 아니라 사소한 것과 전부터 있던 문제도 포함한다.
- **진행**: 확인한 지적은 모두 로드맵의 항목으로 올린다. 고칠 때는 시험을 먼저 써서 실패를 보고 고친다. 화면이나 요청이 바뀌면 Playwright로 확인한다. 고친 뒤 다시 리뷰하고, 새 지적이 0건이 될 때까지 되풀이한다.
- 같은 유형의 결함은 찾은 곳만 고치지 않고 전수로 찾는다.

### 4.1 첫 리뷰의 지적을 고치는 방법

- **잠그는 순서(I-80, I-82, I-83)**: 팀을 바꾸는 요청은 (1) 새 이름이 있으면 이름의 자물쇠, (2) 조직 행, (3) 팀과 조직을 다시 읽기, (4) 권한 다시 확인, (5) 저장의 순서로 한다. `Team`과 `Organization`은 바뀐 열만 쓴다. `TeamService.update`의 이름, 설명, 알림은 `null`이면 그대로 둔다는 뜻이다. REST의 `PATCH`는 보낸 항목만 넘긴다.
- **토큰의 범위(I-81)**: `GET …/teams/{team}/projects`는 토큰이 읽을 수 있는 프로젝트만, `PUT`과 `DELETE …/projects/{projectName}`은 `ApiScopeGuard`가 허용하는 프로젝트만 바꾼다. `allProjectsPermission`을 바꾸려면 `repo`가 있어야 한다. 구성원을 넣고 빼는 것은 `write:org`로 된다.
- **내보내기(I-84)**: 비어 있는 불리언은 `DataColumn.absentBoolean`이 있으면 그 값으로 쓴다.
- **멘션(I-85)**: `@`가 있는 본문에 `_`가 있으면 코드 표시가 있을 때처럼 화면과 같은 변환을 거쳐 읽는다.
- **설명(I-88, I-89)**: `\r\n`을 `\n`으로 바꾸고, 빈 설명은 없는 것으로 저장한다.

| 시험 | 확인하는 것 |
|---|---|
| `TeamConcurrencyTest`(더함) | 거둔 권한과 바뀐 이름이 되돌아가지 않는다. 기다리는 사이 담당자에서 빠진 사람은 거절된다. 내보내는 중인 사람은 팀을 만들지 못한다. 조직의 이름을 잠근 요청과 서로 기다리지 않는다. 조직 정보를 저장해도 팀 만들기 설정이 남는다 |
| `ExternalTeamApiTest`(더함) | 범위가 다른 토큰의 목록과 변경 |
| `DataExchangeTest`(더함) | 비어 있는 불리언의 내보내기 |
| `MentionReadingTest`(더함) | 밑줄 강조 안의 이름 |
| `TeamServiceTest`(더함) | 줄바꿈의 길이, 빈 설명의 감사 기록 |
| `StackedCommentTest`(새로) | 잇따른 주석 |

### 4.2 결정받은 지적 (D-173)

이슈 공유, 가입 신청 알림, 리뷰 규칙 안내에 팀으로 들어온 사람을 넣는다(I-86, I-87). `TeamPeopleTest`가 확인하고, `team-access.mjs`에 화면의 장면을 더한다. `MembershipConditions.member`를 지운다(I-91).

### 4.3 두 번째 리뷰의 지적을 고치는 방법 (I-120~I-133)

- 팀을 바꾸는 요청은 조직 행을 잠근 뒤 요청 안에서 기억한 판정을 잊고(`SessionPermissions.forget`) 다시 확인한다. 프로젝트의 권한은 다시 읽어 확인한다. 프로젝트 행의 잠금과, 조직과 사용자를 지울 때의 잠금은 I-449로 지웠다(D-177).
- 팀의 리뷰 요청을 취소하는 사람은 요청할 수 있는 사람과 같다. 팀을 볼 수 없으면 있는 팀이어도 404이다.
- 이슈 템플릿을 고치는 사람은 코드를 볼 수 있어야 한다. 화면, 저장, 푸시가 `AccessControl.canChangeIssueTemplate`을 함께 쓴다.
- 멘션은 늘 화면과 같은 변환을 거쳐 글자 마디마다 읽는다. 표시를 골라 변환하던 것은 빠지는 경우가 두 번 나와 없앴고, 마디를 이어 붙이던 것은 목록의 둘째 사람을 빠뜨렸다(I-161).
- 본문을 고친 알림은 합쳐진 뒤의 이전 본문과 견주어 새로 부른 사람을 정한다.

## 5. 마지막 확인

- 관련 시험을 H2와 Cubrid에서 돌린다. 팀의 Playwright 시나리오 여덟 개와 `magpiecheck.mjs`를 모두 다시 돌리고, `membership.mjs`의 차이가 명세한 것뿐이다.
- 리뷰가 끝난 뒤 선생님의 허락을 받아 푸시하고 GitHub CI에서 DB 5종을 돌린다. 그 전에는 푸시하지 않는다.

## 6. 끝나는 기준

- 리뷰의 새 지적이 0건이고, T8의 항목이 모두 완료이다.
- GitHub CI가 DB 5종에서 통과한다.
