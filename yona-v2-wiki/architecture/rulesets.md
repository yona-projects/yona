---
title: 규칙 묶음(Ruleset, 브랜치 보호)
type: architecture
sources:
  - app/models/Project.java (isUsingReviewerCount, defaultReviewerCount, 60a5ac406)
  - app/models/PullRequest.java (getRequiredReviewerCount, isReviewed, 60a5ac406)
  - https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/about-rulesets
  - https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/available-rules-for-rulesets
updated: 2026-12-29
---

# 규칙 묶음 (X-32, X-33, X-34, D-42~D-46)

v1.6은 프로젝트 설정의 "리뷰어 사용/사용 안함"과 "N 명"으로 프로젝트의 모든 풀 리퀘스트에 승인 수를 강제했다. GitHub는 기본으로 강제하지 않고, 지금은 규칙 묶음(Ruleset)이라는 이름 있는 규칙 묶음을 만들어 브랜치의 병합과 푸시에 조건을 건다. 선생님 결정([D-46](../decisions.md))으로 같은 구조로 옮겼다. 리뷰(승인, 변경 요청) 기능은 GitHub처럼 항상 쓸 수 있고, 필요한 승인 수는 규칙 묶음이 정한다.

## 규칙 묶음

테이블 `ruleset`이다(내보내기와 가져오기 대상, 프로젝트 삭제 때 함께 지운다). 프로젝트 안에서 이름이 유일하다.

| 컬럼 | 뜻 | GitHub 대응 |
|---|---|---|
| `name` | 규칙 묶음 이름(필수) | Ruleset Name |
| `enforcement` | 적용 상태: `active`, `disabled` | Enforcement status(평가 모드는 없다, X-35) |
| `pattern` | 대상 브랜치 이름이나 별표 패턴(`release/*`). 별표 하나는 `/`를 넘지 않고 둘(`**`)은 넘는다 | Target branches(◐ 패턴 하나) |
| `bypass_admins` | 켜면 프로젝트 관리자와 사이트 관리자가 이 규칙 묶음을 우회한다. 기본은 끔 | Bypass list(◐) |
| `restrict_updates` | 갱신 제한. 켜면 바이패스 대상이 아닌 사용자는 직접 푸시도 풀 리퀘스트 병합도 못 한다. 기본 끔 | Restrict updates |
| `restrict_deletions` | 삭제 제한. 기본 켬 | Restrict deletions |
| `block_force_pushes` | 강제 푸시 차단. 기본 켬 | Block force pushes |
| `require_pull_request` | 직접 푸시 차단, 풀 리퀘스트로만 반영 | Require a pull request before merging |
| `require_linear_history` | 풀 리퀘스트를 병합 커밋 방식으로 병합하지 못한다 | Require linear history(◐ 병합 때만) |
| `required_approvals` | 병합에 필요한 승인 수(0~100, 0이면 승인으로 막지 않음). 작성자 본인의 승인은 세지 않는다(D-35 12번) | Required approvals(◐ 범위) |
| `require_no_changes_requested` | 변경 요청이 남으면 병합 불가 | (GitHub는 승인 수와 함께 다룬다) |
| `require_conversation_resolution` | 열린 리뷰 스레드가 있으면 병합 불가 | Require conversation resolution |
| `require_signed_commits` | 푸시하는 새 커밋과 병합하는 풀 리퀘스트의 커밋이 모두 Verified GPG 서명이어야 한다. 서버가 만드는 병합 커밋은 검사하지 않는다(X-4, D-65, [gpg-signing.md](gpg-signing.md)) | Require signed commits |

승인 수, 변경 요청, 대화 해결은 GitHub와 달리 "풀 리퀘스트 필요" 체크와 상관없이 병합 때 적용한다(v1.6의 리뷰어 수 동작을 이전하기 위한 ◐ 차이이다).

## 적용 (합산)

- 풀 리퀘스트와 푸시는 받는 브랜치에 맞는 **활성 규칙 묶음 전부**를 적용한다(`Project.rulesetsFor`). GitHub처럼 우선순위가 없고 합산한다. 승인 수는 가장 큰 값이고, 제한은 합집합이다. 비활성 규칙 묶음과 대상이 아닌 규칙 묶음은 아무것도 막지 않는다. Mercurial에서 병합하면 `default`처럼 함께 움직이는 브랜치가 있을 수 있고, 그 브랜치에 맞는 규칙 묶음도 함께 적용한다(`PullRequestMerger.alsoMoves`).
- **병합**(`PullRequestRules.kt`의 `blockingRulesets`, `PullRequestWorkflow.accept`): 규칙 묶음마다 갱신 제한이 켜져 있거나(병합도 갱신이다), 승인 수가 모자라거나, 변경 요청 조건을 켰는데 남아 있거나, 대화 해결 조건을 켰는데 열린 스레드가 있거나, 서명 커밋을 요구하는데 Verified가 아닌 커밋이 있으면(X-4) 그 규칙 묶음이 막는 것이다. 선형 이력을 요구하는 규칙 묶음이 하나라도 있으면 병합 커밋을 쓸 수 있는 방식에서 뺀다(같은 파일의 `allowedMergeMethods`).
- **바이패스는 규칙 묶음마다 판정한다**(`AccessControl.canBypass`): 막고 있는 규칙 묶음이 모두 바이패스를 허용할 때만 프로젝트 관리자와 사이트 관리자가 우회한다.
- **푸시**(`PushPolicy.evaluate`, `Ruleset.pushViolation`): Git과 Mercurial, HTTP와 SSH가 같은 검사를 거친다(`GitHooks`, `HgHooks`가 부른다). `refs/heads/` 아래 ref만 보며, 삭제, 강제 푸시, 갱신 제한이 켜진 브랜치의 갱신, 풀 리퀘스트를 요구하는 브랜치의 직접 푸시를 거부한다. 우회하지 못하는 규칙 묶음이 막으면 거부하고 메시지에 규칙 묶음 이름을 적는다. 브랜치를 새로 만드는 푸시는 이 네 가지로 막지 않지만, 서명 커밋을 요구하는 브랜치이면 더하는 커밋의 서명을 검사한다(기본 브랜치의 이력은 빼고, D-158). 웹에서 파일을 커밋하는 것도 푸시와 같은 규칙으로 따지며 웹 커밋은 서명이 없는 것으로 본다(A-691). 풀 리퀘스트 병합은 이 검사가 아니라 위의 병합 조건을 거친다. 규칙 묶음과 별개로 `ISSUE_TEMPLATE.md`는 관리자만 바꿀 수 있다(A-565).
- **삭제**: 브랜치 목록의 삭제는 같은 기준이고, 풀 리퀘스트의 "보내는 브랜치 삭제"는 삭제를 막는 규칙 묶음이 있으면 지우지 않는다(관리자 우회 없음).
- 화면의 승인 영역과 목록의 리뷰어 수, REST `approvals.required`도 규칙 묶음을 따른다. 규칙 묶음이 없으면 `required`는 0이다.

## 화면

프로젝트 설정의 사이드바(Git과 Mercurial 프로젝트)에 "규칙 묶음" 항목이 있다.

- **목록**(`GET .../setting/rulesets`): 이름순으로 이름, 대상, 적용 상태, 규칙 요약을 보인다. "새 규칙 묶음"으로 만든다.
- **편집**(`GET .../setting/rulesets/new`, `.../{id}`): 이름, 적용 상태, 바이패스, 대상 브랜치, 규칙을 GitHub의 편집 화면 순서로 둔다. 저장은 `POST .../setting/rulesets`(만들기)와 `.../{id}`(고치기), 삭제는 `.../{id}/delete`이다. 입력이 잘못되면 400으로 편집 화면을 다시 보인다. 프로젝트 설정을 고칠 수 있는 사용자만 쓰며, 브랜치 보호를 지원하는 종류(`PROTECTED_REFS`, Git과 Mercurial)에서만 동작한다. 그 밖의 종류는 400이다.
- 설정 화면의 "리뷰어" 영역에는 "새 커밋이 오면 오래된 승인을 해제"(X-12)만 남았다(규칙 묶음 단위 이전은 X-35).

## 기존 데이터와 무력화

`project.is_using_reviewer_count`와 `default_reviewer_count`는 **이번 버전부터 효력이 없고 차기 버전에서 컬럼을 제거한다.** 이전(`ReviewerSettingMigration`)은 서버를 시작할 때 자동으로 돌지 않고, 이관 명령(`scripts/migrate-v16.sh`, D-125)과 데이터를 가져온 뒤에 돈다. 리뷰어 사용이 켜진 Git 프로젝트는 **지금 있는 브랜치마다** "이전된 리뷰어 설정 (브랜치 이름)" 규칙 묶음을 하나씩(이름이 255자를 넘거나 겹치면 줄이고 해시를 붙인다. 대상은 브랜치 이름 그대로, 와일드카드 없음, 승인 수는 `default_reviewer_count`, 변경 요청 해결과 대화 해결은 끔(v1.6에는 없던 개념이라 승인 수만 요구), 바이패스 비움, 직접 푸시 차단과 삭제 제한과 강제 푸시 차단은 끔)로 옮기고, `is_using_reviewer_count`를 꺼 이전했다는 표시로 쓴다. 저장소를 읽을 수 없거나 브랜치가 없으면 기본 브랜치 이름 하나를 만든다. 이전한 뒤에 만든 브랜치에는 규칙 묶음이 없으므로 v1.6(모든 브랜치에 적용)보다 느슨해질 수 있고, 이는 목록 화면의 안내에 적었다. 몇 번을 돌려도 같다(A-257). 규칙 묶음 목록 화면에 그 사실을 알리는 안내가 보이고 로그에 옮긴 프로젝트 수가 남는다. 값을 바꾸고 싶으면 그 규칙 묶음을 고치거나 지우면 된다.

## 범위 밖(X-35 이후)

바이패스 목록(구성원, 조직 관리자, 개별 사용자)과 우회 방식(GitHub는 Always, Exempt, For pull requests only 세 가지), 대상 여러 개와 제외, 선형 이력의 푸시 검사, 승인 해제와 병합 방식의 규칙 묶음 단위 이전, 평가 상태. 상태 검사, 코드 소유자, 배포, 스캔류는 기반 기능이 생기면 규칙 목록에 더한다.
