---
title: 팀 화면 (조직의 팀, 프로젝트의 팀 접근)
type: web
sources: [src/main/kotlin/dev/yona/web/organization/TeamController.kt, src/main/kotlin/dev/yona/web/project/ProjectTeamController.kt, src/main/kotlin/dev/yona/domain/team/TeamDirectory.kt, src/main/resources/templates/organization/team-*.html, src/main/resources/templates/project/teams.html]
updated: 2027-01-01
---

# 팀 화면

조직 구성원을 팀으로 묶고 팀에 프로젝트 권한을 주는 화면이다. v1.6에 없는 추가 항목이다([X-44](../architecture/team-plan.md), D-84). 바꾸는 규칙은 `TeamService`, 읽기는 `TeamDirectory`, 권한 판정은 [access-control.md](../subsystems/access-control.md)에 있다.

## 볼 수 있는 사람

팀은 **조직에 속한 사람과 사이트 관리자**만 본다. 다른 사람은 팀이 있는지와 상관없이 403이고 사이드바에 "팀"이 없다. 읽을 수 없는 비공개 프로젝트는 팀의 프로젝트 목록과 개수에 나오지 않는다.

## 조직 (`/organizations/:조직/teams`)

| 화면 | 주소 | 내용 |
|---|---|---|
| 목록 | `teams` | 이름, 설명, 구성원 수, 프로젝트 수, "그룹의 모든 프로젝트" 권한. "새 팀"은 만들 수 있는 사람에게만 있다 |
| 새 팀 | `teamform` | 이름과 설명. 만든 사람이 담당자가 된다. 잘못되면 400으로 넣은 값과 까닭을 다시 보인다 |
| 구성원 | `teams/:팀` | 담당자가 먼저이다. 팀을 관리하는 사람은 조직 구성원을 넣고 역할을 바꾸고 뺀다. 본인은 "팀 나가기"로 나간다 |
| 프로젝트 | `teams/:팀/projects` | "그룹의 모든 프로젝트"는 조직 관리자만 정하고, 켤 때 비공개 프로젝트까지 열린다는 확인 창이 뜬다. 프로젝트마다의 권한은 그 프로젝트를 관리하는 사람이 정한다 |
| 설정 | `teams/:팀/settings` | 이름, 설명, 멘션 알림. 삭제는 조직 관리자에게만 있다 |

누가 팀을 만들 수 있는지는 조직 설정(`settingform`)의 "팀 만들기"에서 정한다(`POST team-policy`). 고치는 요청은 모두 일반 폼의 `POST`이고 성공하면 303이다. 거절한 까닭은 다음 화면의 알림으로, 권한이 없으면 403, 목록에 없는 값이면 400이다.

## 프로젝트 (`/:소유자/:프로젝트/setting/teams`)

조직의 프로젝트에만 있고 프로젝트를 고칠 수 있는 사람만 본다. 팀마다 권한의 출처("직접 추가", "그룹의 모든 프로젝트")를 적고, 직접 추가한 팀만 여기서 바꾸고 뺀다. 구성원 수를 누르면 구성원이 펼쳐진다. 조직에 속하지 않은 프로젝트 관리자는 팀 화면을 볼 수 없기 때문이다. 자신을 관리자로 만들던 팀을 빼면 프로젝트 홈으로, 읽을 수도 없게 되면 첫 화면으로 간다.

## 참여 중인 프로젝트

사이드바, `/projects?tab=joined`, 사용자 페이지, 외부 REST(`/user/projects`)는 `MembershipConditions.joined`를 쓴다: 등록되었거나(사이트 관리자 역할은 뺀다) 읽기 이상의 팀으로 들어간 프로젝트. 사이드바와 `/projects?tab=joined`는 내 소유를 뺀다. 사용자 페이지와 외부 REST는 역할과 상관없이 내 소유를 언제나 넣는다(I-687). 이슈를 옮길 프로젝트는 `MembershipConditions.reader`를 쓰고 즐겨찾기, 최근 방문, 사이트 관리자 역할로 들어간 것을 더한다. `JoinedProjectsTest`가 다섯 곳을 견준다.

## 팀에 리뷰 요청

풀 리퀘스트의 리뷰어 칸에서 사람과 함께 팀(`조직/팀`)을 찾아 요청한다. 후보는 팀을 볼 수 있는 사람과 프로젝트 관리자에게만 나오고, 풀 리퀘스트를 볼 수 있는 구성원이 있는 팀뿐이다. 구성원 한 명이 리뷰하면 그 사람이 든 팀의 요청이 모두 지워진다. 팀을 지우거나 프로젝트를 다른 소유자에게 이전하면 함께 지워지지만, 팀의 프로젝트 권한만 거두면 남으므로 직접 취소한다. 구성원에서 뺀 사람에게 한 요청도 그렇다(A-789). 요청은 `POST …/pullRequest/:번호/reviewRequests`에 `{"reviewer": "조직/팀"}`, 취소는 `POST …/teamReviewRequests/:팀 번호/delete`이다. 규칙은 [team-stage-6.md](../architecture/team-stage-6.md) 2절에 있다.

## 외부 REST와 명령

화면의 일은 외부 REST와 `yona team` 명령으로도 할 수 있다(T7). 조직 설정의 "구성원의 팀 만들기"만 화면에서 바꾸며 REST의 응답에도 없다. 경로와 범위는 [api-org-search-webhook.md](../architecture/api-org-search-webhook.md)의 "조직의 팀"에 있다.

## 검증

`OrganizationTeamsTest`, `TeamPagesTest`, `ProjectTeamsTest`, `UsableControlsTest`, `JoinedProjectsTest`, `TeamConcurrencyTest`, `TeamReviewRequestTest`, `TeamReviewScreenTest`, `e2e/team-screens.mjs`, `e2e/team-review.mjs`, `ExternalTeamApiTest`, `ExternalTeamReviewApiTest`, `e2e/team-api.mjs`.
