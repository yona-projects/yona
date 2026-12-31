---
title: 팀 기능 단계 1 상세 명세 (테이블과 관리 규칙)
type: architecture
sources:
  - team-plan.md
  - team-stage-0.md
  - src/main/kotlin/dev/yona/domain/project/OwnedNames.kt
  - src/main/kotlin/dev/yona/domain/project/OrganizationManagementService.kt
  - src/main/kotlin/dev/yona/domain/project/ProjectDeletionService.kt
  - src/main/kotlin/dev/yona/domain/project/ProjectTransferService.kt
  - src/main/kotlin/dev/yona/domain/site/SiteUserService.kt
  - src/main/kotlin/dev/yona/domain/site/DataTables.kt
updated: 2026-12-31
---

# 팀 기능 단계 1 상세 명세: 테이블과 관리 규칙 (X-44, T1)

> **상태: 구현 완료(2026-12-31). 결과는 10절이다.** 진행 상태와 이슈는 [2.1 로드맵](../roadmap-2.1.md)에서 추적한다.

## 1. 목적과 범위

팀을 저장하는 테이블과 팀을 바꾸는 규칙을 만들고, 조직과 프로젝트와 사용자가 바뀔 때 팀의 기록을 함께 정리한다.

- **팀의 권한은 아직 아무 일도 하지 않는다.** 권한을 주어도 프로젝트가 열리지 않는다. T2와 T3에서 한다.
- 팀을 다루는 화면(T4)과 REST(T7)는 없다. 팀은 서비스로만 만들 수 있다.
- **팀이 하나도 없는 사이트의 동작은 바뀌지 않는다.**

## 2. 데이터

| 테이블 | 열 | 제약 |
|---|---|---|
| `team` | `id`, `organization_id`, `name`(255), `description`(255), `all_projects_permission`(10), `notifications_enabled`, `created_date` | `(organization_id, name)` 유일. `organization_id` 외래 키 |
| `team_user` | `id`, `team_id`, `user_id`, `role`(10), `created_date` | `(team_id, user_id)` 유일. 두 외래 키. `user_id` 인덱스 |
| `team_project` | `id`, `team_id`, `project_id`, `permission`(10), `created_date` | `(team_id, project_id)` 유일. 두 외래 키. `project_id` 인덱스 |

기존 테이블에는 `organization.members_can_create_teams` 하나를 더한다. 비어 있으면 참으로 본다. 조직 구성원이 팀을 만들 수 있다는 뜻이다.

- 권한과 역할은 이름으로 저장한다(`READ`, `WRITE`, `ADMIN`, `MEMBER`, `MAINTAINER`). `EnumNameConverter`를 써서 `CHECK`가 생기지 않는다.
- 유일 제약은 대소문자를 구분하는 DB가 있으므로 이름이 겹치는지는 코드가 잠근 뒤에 확인한다. 제약은 마지막 방어이다.
- 대소문자만 다른 이름을 구분하지 않는 것은 프로젝트와 같다.

## 3. 팀을 바꾸는 규칙: `TeamService`

모두 `dev.yona.domain.team`에 둔다. 거절하면 `TeamError`를 돌려주고 아무것도 바꾸지 않는다.

| 동작 | 할 수 있는 사람 | 거절하는 경우 |
|---|---|---|
| `create` | 조직 관리자, 사이트 관리자, 조직이 막지 않았으면 조직 구성원 | 이름 규칙 위반, 이름이 겹침, 설명이 255자를 넘음 |
| `update`(이름, 설명, 알림) | 팀 담당자, 조직 관리자, 사이트 관리자 | `create`와 같다. 자기 이름의 대소문자만 바꾸는 것은 된다 |
| `delete` | 조직 관리자, 사이트 관리자 | |
| `addMember` | 팀 담당자, 조직 관리자, 사이트 관리자 | 없는 사용자, 조직 구성원이 아님, 이미 있음 |
| `changeRole` | 위와 같다 | 팀에 없는 사람 |
| `removeMember` | 위와 같다. **본인은 스스로 나갈 수 있다** | 팀에 없는 사람 |
| `setProjectPermission`(`null`이면 회수) | 그 프로젝트의 관리자, 조직 관리자, 사이트 관리자 | 다른 조직의 프로젝트 |
| `setAllProjectsPermission`(`null`이면 회수) | 조직 관리자, 사이트 관리자 | |
| `setMembersCanCreate` | 조직 관리자, 사이트 관리자 | |

- 만든 사람은 팀 담당자로 들어간다. 조직 구성원이 아닌 사이트 관리자가 만들면 들어가지 않는다. 팀에는 조직 구성원만 있을 수 있기 때문이다.
- 팀 담당자가 한 명도 없어도 된다. 조직 관리자가 항상 관리할 수 있다.
- 이름은 `ProjectNameRules`를 따른다. 공백을 쓸 수 없다.
- 값이 지금과 같으면 저장하지 않고 감사 기록도 남기지 않는다.
- `addMember`는 조직을 잠근다(`lockById`). 조직에서 내보내는 요청과 겹쳐도 조직 구성원이 아닌 사람이 팀에 남지 않는다.

## 4. 이름이 겹치지 않게 하기 (I-05)

`OwnedNames.taken`과 `holder`가 팀의 이름도 본다. T0에서 모든 경로가 이 함수를 쓰게 했으므로 부르는 곳은 고치지 않는다.

- 누가 쓰고 있는지에 따라 안내가 달라야 한다. `holder(owner, name, exceptProjectId)`가 `PROJECT`, `TEAM`, `null`을 돌려주고 화면과 REST가 문구를 고른다.
- 새 메시지: `project.name.duplicate.team`("같은 이름의 팀이 있어 이 이름을 쓸 수 없습니다."). 지원하는 언어 모두에 넣는다. REST는 `a team with the same name exists`이다.
- 팀을 만들거나 이름을 바꿀 때는 `ProjectNameLocks`로 `조직/이름`을 잠근 뒤 확인한다.

## 5. 함께 정리하는 것

| 일어난 일 | 팀에 하는 일 | 고치는 곳 |
|---|---|---|
| 조직에서 나가거나 내보내짐 | 그 조직의 모든 팀에서 뺀다 | `OrganizationManagementService.removeRows` |
| 조직 삭제 | 팀과 딸린 행을 지운다 | `OrganizationManagementService.delete` |
| 프로젝트 삭제 | 그 프로젝트의 권한 행을 지운다 | `ProjectDeletionService` |
| 프로젝트를 다른 소유자로 이전 | 그 프로젝트의 권한 행을 지운다 | `ProjectTransferService.accept` |
| **같은 조직으로** 포크 | 직접 추가한 팀과 단계를 복사한다 | `ForkService.fork` |
| 다른 조직이나 개인으로 포크 | 아무것도 하지 않는다 | |
| 사용자 삭제 | 모든 팀에서 뺀다 | `SiteUserService` |

## 6. 내보내기와 가져오기

- `DataTables`에 `TEAM`, `TEAM_PROJECT`, `TEAM_USER`를 더한다(84개에서 87개). `ORGANIZATION`에 `members_can_create_teams`를 더하고, 없는 파일은 참으로 읽는다.
- 옛 파일(조직은 있고 팀이 없는 파일)을 가져오면 남아 있던 팀을 비운다. 없는 조직, 사용자, 프로젝트를 가리키는 행은 지운다(`DataService.cleanTeams`).

## 7. 감사 기록

계획서는 `team.*`이라고 적었으나 **`org.team_*`으로 한다.** 감사 화면의 범주가 여덟 가지로 정해져 있고 팀은 조직에 딸린 것이다.

`org.team_created`, `org.team_updated`, `org.team_deleted`, `org.team_member_added`, `org.team_member_role_changed`, `org.team_member_removed`, `org.team_project_permission_changed`, `org.team_all_projects_permission_changed`, `org.team_policy_changed`

- 대상은 팀이고 이름은 `조직/팀`이다. 프로젝트 권한의 기록에는 프로젝트 번호도 담아 프로젝트의 감사 화면에도 나오게 한다.
- 권한은 전후 값을 `from`, `to`로 남긴다. 처음 주거나 거두는 것은 한쪽이 `null`이다.
- 5절의 정리는 따로 기록하지 않는다. 원인이 된 일(탈퇴, 삭제, 이전, 포크)이 이미 기록된다.

## 8. 시험

### 8.1 먼저 실패해야 하는 새 시험

엔티티만 만들고 서비스는 `TODO()`로 둔 상태에서 돌린다.

| 시험 | 확인하는 것 | 실패하는 까닭 |
|---|---|---|
| `TeamServiceTest` | 3절의 표를 동작마다 할 수 있는 사람과 없는 사람을 함께 확인한다. 거절하면 바뀌지 않는 것, 감사 기록 | 구현이 없다 |
| `OwnedNamesTest`(더한 것) | 팀의 이름을 쓰고 있는 것으로 본다. 다른 조직의 팀은 아니다. 누가 쓰는지 구분한다 | 팀을 보지 않는다 |
| `TeamNameConflictTest` | 프로젝트의 여섯 경로(만들기, 이전 REST, 가져오기, 이름 바꾸기, 이전, 포크)가 팀의 이름을 피한다. 제안하는 이름도 피한다 | 팀을 보지 않는다 |
| `TeamCleanupTest` | 5절의 표. 관계없는 팀과 사람은 남는 것까지 본다 | 정리하지 않는다. 삭제는 외래 키 때문에 실패한다 |
| `DataExchangeTest`(더한 것) | 6절. 내보내고 비운 뒤 가져오면 돌아온다. 옛 파일은 비운다 | 표에 없다 |
| `AddedTablesSchemaTest`(더한 것) | 2절의 열, 외래 키, 유일 인덱스 | 엔티티가 없을 때 실패한다. 엔티티를 만들기 전에 따로 돌린다 |

### 8.2 고쳐야 하는 기존 시험

테이블이 늘어 기대값이 바뀌는 것이다: `DataTablesTest`(84개에서 87개, 첫 줄의 수), `SchemaMetadata`의 두 목록, `ProjectDeletionServiceTest`가 견주는 `DELETED_TABLES`, `AuditCoverageTest`의 목록, `MembershipStructureTest`. 그 밖의 기존 시험은 고치지 않는다.

### 8.3 Playwright: `e2e/team-data.mjs`

팀을 만드는 화면이 없으므로 서버를 내리고 H2에 팀을 직접 넣은 뒤, 지금 있는 화면을 누르고 사이트 관리의 내보내기 파일로 결과를 확인한다. 엔티티만 있는 jar로 먼저 돌려 **모두 실패하는 것**을 본다.

| # | 누르는 것 | 보아야 하는 것 |
|---|---|---|
| 1 | 팀과 같은 이름으로 프로젝트 만들기 | 팀이 있다는 안내가 보이고 만들어지지 않는다 |
| 2 | 프로젝트의 이름을 팀의 이름으로 바꾸기 | 같다 |
| 3 | 조직 관리자가 구성원을 내보내기 | 그 사람이 팀에서 빠지고 다른 사람은 남는다 |
| 4 | 구성원이 조직에서 스스로 나가기 | 같다 |
| 5 | 같은 조직으로 포크 | 원본의 팀 권한이 포크에도 있다 |
| 6 | 개인 계정으로 포크 | 포크에 팀 권한이 없다 |
| 7 | 프로젝트를 개인에게 이전 | 팀 권한이 없어진다 |
| 8 | 팀 권한이 있는 프로젝트를 삭제 | 삭제되고 팀은 남는다 |
| 9 | 사이트 관리자가 사용자를 삭제 | 팀에서 빠진다 |
| 10 | 내보낸 파일을 다시 가져오기 | 팀, 구성원, 권한이 그대로이다 |
| 11 | 팀만 있는 조직을 삭제 | 삭제되고 팀도 없어진다 |

6번은 정리하지 않아도 통과하므로 5번과 한 장면으로 묶어 견준다. 그래서 장면은 10개이다. 또 `e2e/membership.mjs`로 T0과 T1의 jar를 견줘 **팀이 없을 때 화면이 그대로인 것**을 확인한다.

## 9. 끝나는 기준

- 8.1절의 시험과 8.3절의 시나리오가 실패했다가 통과한 기록이 있다.
- 8.2절 말고는 기존 시험을 고치지 않았고 H2와 Cubrid에서 통과한다.
- 팀이 없을 때 화면 비교의 차이가 0건이다.
- 이전 버전의 데이터베이스로 시작하면 테이블 3개와 열 1개가 더해진다.
- 로드맵의 I-05가 완료이다.

## 10. 결과 (2026-12-31)

| 확인 | 결과 |
|---|---|
| 스키마 시험 3개 | 엔티티를 만들기 전에 모두 실패했고 만든 뒤 통과했다 |
| 새 시험 25개와 기대값을 바꾼 시험 4개 | 서비스가 빈 상태에서 모두 실패했고 구현한 뒤 통과했다 |
| 관련 시험 | H2 291개 클래스(16분 55초), Cubrid 26개 클래스(7분 39초)가 통과했다. 8.2절 말고는 기존 시험을 고치지 않았다 |
| `e2e/team-data.mjs` | 엔티티만 있는 jar에서 장면 10개가 모두 실패했고 구현한 jar에서 모두 통과했다 |
| `e2e/membership.mjs` | 팀이 없을 때 T0과 T1의 화면 1,457개 항목이 모두 같다 |
| 이전 버전에서 올리기 | 2.0.0-rc3로 만든 데이터베이스로 시작하면 테이블 3개와 열 1개가 더해지고 없어지는 것은 없다 |

- **진행 규칙을 한 번 어겼다.** 조직에서 내보내는 요청과 겹치는 시험(`TeamConcurrencyTest`)을 잠금을 구현한 뒤에 썼고, 시험이 잠금에 의존하는지 보려고 그 줄을 잠시 뺐다가 되돌렸다. 시험을 먼저 썼어야 한다. 다음 단계부터 동시 요청의 시험도 8.1절의 표에 미리 넣는다.
- `ProjectNameTakenException`이 누가 이름을 쓰는지(`NameHolder`)를 함께 알린다. 확인한 뒤에 겹친 경우에도 팀이 쓰고 있으면 그렇게 안내한다.
