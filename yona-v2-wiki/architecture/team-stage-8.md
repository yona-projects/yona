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

## 5. 마지막 확인

- 관련 시험을 H2와 Cubrid에서 돌린다. 팀의 Playwright 시나리오 여덟 개와 `magpiecheck.mjs`를 모두 다시 돌리고, `membership.mjs`의 차이가 명세한 것뿐이다.
- 리뷰가 끝난 뒤 선생님의 허락을 받아 푸시하고 GitHub CI에서 DB 5종을 돌린다. 그 전에는 푸시하지 않는다.

## 6. 끝나는 기준

- 리뷰의 새 지적이 0건이고, T8의 항목이 모두 완료이다.
- GitHub CI가 DB 5종에서 통과한다.
