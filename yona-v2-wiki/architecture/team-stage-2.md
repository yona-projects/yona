---
title: 팀 기능 단계 2 상세 명세 (접근 제어: 쓰기와 관리)
type: architecture
sources:
  - team-plan.md
  - team-stage-0.md
  - team-stage-1.md
  - src/main/kotlin/dev/yona/access/AccessControl.kt
  - src/main/kotlin/dev/yona/access/MembershipConditions.kt
  - src/main/kotlin/dev/yona/access/MembershipReader.kt
  - src/main/kotlin/dev/yona/security/SessionPermissions.kt
  - src/main/kotlin/dev/yona/web/access/RepositoryAccess.kt
  - src/main/kotlin/dev/yona/ssh/SshAccess.kt
updated: 2027-01-01
---

# 팀 기능 단계 2 상세 명세: 쓰기와 관리 권한 (X-44, T2)

> **상태: 구현 완료(2026-12-31). 결과는 7절이다.** 진행 상태와 이슈는 [2.1 로드맵](../roadmap-2.1.md)에서 추적한다.

## 1. 목적과 범위

팀의 쓰기와 관리 권한이 실제로 프로젝트를 연다. 쓰기는 프로젝트 구성원, 관리는 프로젝트 관리자와 같은 일을 한다.

- **읽기 팀은 T3이다.** 읽기만 받은 팀은 이 단계에서 비공개 프로젝트를 열지 못한다.
- "참여 중인 프로젝트" 목록은 T4이다(I-01). `joined`와 `projectsOf`는 이 단계에서 바꾸지 않는다.
- 팀을 다루는 화면(T4), 멘션(T5), 팀 리뷰 요청(T6), REST(T7)는 없다.
- **팀이 없고 코드를 구성원에게만 여는 설정도 켜지 않은 프로젝트의 동작은 바뀌지 않는다.**

## 2. 팀 권한을 구하는 곳: `TeamAccess`

`dev.yona.domain.team.TeamAccess.of(사용자, 프로젝트)`가 두 값을 돌려준다.

| 값 | 뜻 |
|---|---|
| `permission` | 직접 받은 권한과 "조직의 모든 프로젝트" 권한 가운데 가장 높은 것. 없으면 `null` |
| `direct` | 그 프로젝트에 직접 추가한 팀에 들어 있는지. 단계는 보지 않는다 |

- 팀의 조직과 프로젝트의 조직이 같을 때만 센다. 가져온 데이터가 어긋나 있어도 다른 조직의 팀이 들어오지 않는다.
- 팀이 몇 개여도 질의는 한 번이고, 읽기 요청 안에서는 결과를 기억한다.
- 구성원인지, 읽을 수 있는지, 코드를 볼 수 있는지는 개인으로 등록된 구성원이면 팀을 묻지 않는다. 관리할 수 있는지는 등록된 관리자가 아니면 팀도 묻는다.

## 3. 판정을 바꾸는 곳

T0에서 모은 세 곳만 고친다. 이 함수를 부르는 곳은 고치지 않는다.

| 곳 | 바뀌는 뜻 |
|---|---|
| `SessionPermissions.projectMember` | 등록되었거나 팀 권한이 **쓰기 이상** |
| `SessionPermissions.projectManager`, `projectManagerNow` | 관리자로 등록되었거나 팀 권한이 **관리** |
| `SessionPermissions.registeredInProject` | 그대로. 탈퇴할 등록이 있는지를 묻는다 |
| `SessionPermissions.codeMember`(새로) | 등록되었거나 **직접 추가한 팀**에 있다. 코드를 구성원에게만 여는 설정이 이것을 본다 |
| `MembershipConditions.member`, `accessibleTo` | `projectMember`와 같은 조건을 질의로 쓴 것 |
| `MembershipConditions.codeMember`(새로) | `codeMember`와 같은 조건을 질의로 쓴 것 |
| `MembershipReader.projectMemberIds`, `projectMembers` | 등록된 사람 뒤에 팀으로 들어온 사람을 붙인다. 등록된 사람의 순서는 그대로이고 한 사람은 한 번만 나온다 |
| `MembershipReader.codeMemberIds`(새로) | 코드를 볼 수 있는 사람의 번호 |

### 3.1 `projectMember`를 쓰는 곳과 필요한 단계 (I-07)

이 단계에서는 모두 **쓰기**이다. T3에서 읽기를 넣을 때 "읽기부터"로 바꿀 곳을 이 표에서 고른다.

| 쓰는 곳 | 하는 일 | T3에서 읽기에 |
|---|---|---|
| `AccessControl`의 읽기(프로젝트, 리소스), 구독 | 비공개 프로젝트를 연다 | 연다 |
| `AccessControl`의 수정, 받아들이기, 닫기, 다시 열기, 담당자 지정 | 구성원의 일 | 열지 않는다 |
| `AccessControl`의 만들기 | 모든 종류를 만든다 | 공개 프로젝트에서 만들 수 있는 종류만 |
| `hasProjectAccess` | 작성자와 담당자의 권한이 살아 있는 조건 | 연다 |
| `ReadConditions`, `SearchService`, `OrganizationService.visibleProjects` | 목록과 검색 | 연다 |
| `ProjectService.isGuest`, `hasMember`, `ProjectViewContext.guest` | 가입 신청 단추, 게스트 화면 | T3에서 정한다 |
| `ProjectViewContext.projectMember` | 이슈 일괄 변경 | 열지 않는다 |
| `IssueListService.assignableUsers`, `ApiUserNodes`, `MentionListService` | 담당자, 리뷰어, 멘션 후보 | T3에서 정한다 |
| `IssueListService.movableProjects`, `IssueService`(라벨 옮기기) | 이슈 옮기기 | 열지 않는다 |
| `PullRequestCreateController`, `PullRequestPageAssembler`, `NoheadViews` | 푸시하는 사람의 화면 | 열지 않는다 |
| `PullRequestActionController`(보내는 브랜치 관리) | 브랜치 삭제와 복구 | 열지 않는다 |
| `MigrationService`(관리) | 프로젝트 내보내기 | 열지 않는다 |

### 3.2 바뀌지 않는 것

구성원 목록과 구성원 수, 새 커밋 알림, `@소유자/프로젝트` 멘션, 마지막 관리자 확인, 탈퇴(팀으로 들어온 사람에게는 탈퇴 단추가 없다), 전체 메일.

## 4. 코드를 구성원에게만 여는 설정 (I-06, D-168)

**Git, Mercurial, Subversion, SSH, Git LFS가 화면과 같은 기준을 쓴다.** 지금은 수정 권한만 있으면 받을 수 있어 조직 관리자와 일반 조직 구성원이 화면에서 막힌 코드를 복제한다.

| 사람 | 화면과 REST | Git 등 받기(지금) | Git 등 받기(바뀐 뒤) |
|---|---|---|---|
| 프로젝트 구성원, 사이트 관리자 | 보인다 | 된다 | 된다 |
| 조직 관리자 | 막힌다 | 된다 | **막힌다** |
| 조직 구성원(공개, 그룹 공개 프로젝트) | 막힌다 | 된다 | **막힌다** |
| 직접 추가한 팀 | 보인다 | | 된다. 올리기는 쓰기부터 |
| "조직의 모든 프로젝트"로만 들어온 팀 | 막힌다 | | 막힌다. 관리 권한이어도 같다 |

- `AccessControl`이 `ResourceType.CODE`도 숨긴 코드로 본다. `RepositoryAccess`와 `SshAccess`에 따로 있던 확인은 없앤다. 새 프로토콜을 더해도 빠지지 않는다.
- **올리기도 막는다.** 화면에서 파일을 고쳐 커밋하는 것(온라인 커밋)과 태그를 만드는 REST는 푸시와 같은 규칙이므로 함께 막힌다. 볼 수 없는 코드를 고칠 수 있으면 앞뒤가 맞지 않는다.
- 배포 키는 프로젝트에 등록한 열쇠라 이 설정과 관계없다. 위키 저장소에도 적용하지 않는다.
- 조직이 승인하지 않은 앱(D-78)의 토큰으로는 구성원이어도 코드를 받지 못한다. 화면과 같다.
- 조직 관리자는 프로젝트 설정에서 자신을 구성원으로 넣거나 팀을 추가할 수 있다. 릴리스 노트에 적는다(I-18).

## 5. 시험

### 5.1 먼저 실패해야 하는 새 시험

`TeamAccess`는 항상 없음을 돌려주고 `codeMember`는 등록만 보는 상태에서 돌린다. 허용과 거절을 한 시험에 함께 둔다.

| 시험 | 확인하는 것 | 실패하는 까닭 |
|---|---|---|
| `TeamAccessTest` | 직접, 모든 프로젝트, 둘 다, 여러 팀에서 가장 높은 것, 다른 조직의 팀, 읽기 팀. 질의 한 번 | 항상 없음 |
| `TeamPermissionTest` | 판정 함수 다섯 개가 단계마다 3절의 표와 같다. `AccessControl`의 연산마다 쓰기는 구성원, 관리는 관리자와 답이 같다 | 팀을 보지 않는다 |
| `TeamQueriesTest` | 질의 조건, 번호 읽기, `ReadConditions`가 한 사람 판정과 같다. 등록된 사람이 앞이고 겹치지 않는다 | 위와 같다 |
| `TeamCodeAccessTest` | 4절의 표를 사람마다 화면 판정, HTTP 저장소, SSH, 온라인 커밋, 목록 조건에서 견준다 | 지금은 조직 사람이 받는다 |
| `TeamScreenTest` | 프로젝트 홈, 설정, 이슈 일괄 변경, 가입 신청 단추, 탈퇴 단추, 담당자 후보, 외부 REST | 비공개 프로젝트가 403이다 |
| `MembershipStructureTest`(더한 것) | 팀 구성원 표를 읽는 파일의 목록 | `TeamAccess`에 질의가 없다 |

동시 요청에 관한 시험은 없다. 이 단계는 읽기만 하고 저장하지 않는다.

### 5.2 고쳐야 하는 기존 시험

I-06으로 기대값이 바뀌는 `AccessControlTest`의 "온라인 커밋은 푸시와 같은 규칙" 한 줄이다. 그 밖에 고쳐야 하는 시험이 나오면 까닭을 결과에 적는다.

### 5.3 Playwright: `e2e/team-access.mjs`

팀은 DB에 직접 넣고 화면과 `git`으로 확인한다. T1의 jar로 먼저 돌려 모두 실패하는 것을 본다.

| # | 하는 것 | 보아야 하는 것 |
|---|---|---|
| 1 | 쓰기 팀이 비공개 프로젝트를 연다 | 홈이 열리고 가입 신청과 탈퇴 단추가 없다. 팀이 없는 조직 구성원은 막힌다 |
| 2 | 쓰기 팀이 남의 이슈를 닫는다 | 닫힌다 |
| 3 | 쓰기 팀과 관리 팀이 설정을 연다 | 쓰기는 막히고 관리는 이름과 설명을 바꾼다 |
| 4 | 쓰기 팀이 `git push`하고 화면에서 커밋을 본다 | 올라간다. 팀이 없는 사람은 거절된다 |
| 5 | "모든 프로젝트" 팀이 나중에 만든 비공개 프로젝트를 연다 | 열린다 |
| 6 | 검색과 조직 화면 | 팀으로 들어온 비공개 프로젝트와 그 이슈가 나온다 |
| 7 | 담당자 고르기 | 팀으로 들어온 사람이 나온다 |
| 8 | 팀에서 뺀다 | 다음 요청부터 막힌다 |
| 9 | 구성원에게만 여는 프로젝트의 화면과 `git clone` | 4절의 표와 같다. 사람마다 화면과 Git이 같다. 읽기 팀은 보기만 하고 올리지 못한다(D-178. 처음에는 조직 구성원의 수정 권한으로 올릴 수 있었다) |

`e2e/membership.mjs`로 T1과 T2의 jar를 견준다. 팀이 없을 때 화면의 차이는 4절로 달라지는 것(코드를 구성원에게만 연 프로젝트에서 파일을 고치는 단추)뿐이어야 한다.

## 6. 끝나는 기준

- 5.1절의 시험과 5.3절의 시나리오가 실패했다가 통과한 기록이 있다.
- 5.2절 말고는 기존 시험을 고치지 않았고 H2와 Cubrid에서 통과한다.
- 로드맵의 I-06이 완료이고, I-07의 표가 3.1절에 있다(완료는 T3).

## 7. 결과 (2026-12-31)

| 확인 | 결과 |
|---|---|
| 새 시험 17개와 기대값을 바꾼 시험 1개 | `TeamAccess`가 빈 상태에서 모두 실패했고 구현한 뒤 통과했다 |
| 관련 시험 | H2 423개 클래스(21분 38초), Cubrid 32개 클래스(4분 48초). 아래의 시험 순서 문제 1건을 고친 뒤 모두 통과한다 |
| `e2e/team-access.mjs` | T1의 jar에서 장면 9개가 모두 실패했고 T2의 jar에서 모두 통과했다 |
| `e2e/membership.mjs` | 화면 1,457개 항목 가운데 3개가 다르다. 코드를 볼 수 없는 조직 사람에게서 README의 "수정" 단추가 사라진 것으로 4절대로이다 |

- **시험을 두 번 고쳤다.** 담당자 후보 시험은 주소의 대소문자가 틀려 다른 까닭으로 실패했고, 시나리오의 7번은 "지금 담당자인 사람"의 목록을 보고 있었다. 둘 다 고친 뒤 구현하지 않은 코드에서 맞는 까닭으로 실패하는 것을 다시 확인했다.
- **팀과 관계없는 시험 1개가 실패했다.** `MilestoneStatusServiceTest`와 `IssueLinkTransformerTest`가 스레드의 언어를 영어로 바꾸고 되돌리지 않아, 뒤에 돈 `SystemMailsTest`의 기대값이 영어가 되었다. 두 시험이 언어를 되돌리게 고쳤다. 제품의 결함이 아니다.
- 읽기 팀을 공개나 그룹 공개 프로젝트에 추가하면 올리기도 된다. 조직 구성원이 이런 프로젝트에 원래 수정 권한을 가지고, 팀은 이미 가진 권한을 줄이지 않기 때문이다(계획서 4.4절). 읽기로 제한되는 것은 비공개 프로젝트이다.
