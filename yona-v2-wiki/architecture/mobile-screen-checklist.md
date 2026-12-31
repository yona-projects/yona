---
title: 폰, 폴드, 태블릿 화면 전수 검사 체크리스트
type: architecture
updated: 2026-12-29
sources:
  - src/main/resources/templates
  - decisions.md
---

# 폰, 폴드, 태블릿 화면 전수 검사 체크리스트 (D-155)

선생님 지시(2026-12-26): "모든 url의 화면 전수 검사해. 폰 세로, zfold7 펼치기, 태블릿 모두 모든 화면에서 잘 보여야 함", "체크 리스트 만들어서 작업해".

Z Fold7을 펼친 폭은 삼성의 공식 CSS 값이 없다. 해상도 1968x2184를 배율 2.625로 나눈 750x832와 외부 자료의 984x1092를 모두 검사한다.

이 표는 2026-12-26의 검사 기록이다. 그 뒤에 더한 전체 화면은 이 검사에 들어 있지 않다: `user/confirm-email`(이메일 확인 단추 화면, 2026-12-29, D-166).

## 작업 단계

- [x] 1. 검사할 화면 전체 뽑기: 컨트롤러가 그리는 전체 화면 템플릿 131개
- [x] 2. 시험 데이터 채우기: 긴 제목과 브랜치 이름, 넓은 표, 큰 이미지, 첨부, SVN과 Mercurial과 빈 저장소, 키, 토큰, 웹후크, 앱, 2단계 인증
- [x] 3. 검사 도구 만들기: 넘침, 잘림, 글자 겹침, 지나치게 좁은 칸, 열린 메뉴와 대화상자의 넘침
- [x] 4. 빠짐 검사: 서버가 그린 템플릿 이름을 131개와 대조해 열지 않은 화면이 없는지 확인
- [x] 5. 폰 세로 검사(360, 390, 411px)
- [x] 6. Z Fold7 펼침 검사(750, 832, 984, 1092px)
- [x] 7. 태블릿 검사(세로 768, 800, 820px, 가로 1024, 1180, 1280px)
- [x] 8. 드롭다운, 선택 상자, 대화상자 열어 보기
- [x] 9. 찾은 문제 고치기
- [x] 10. 고친 뒤 전체 다시 검사
- [x] 11. 데스크톱(1360px)이 바뀌지 않았는지 비교
- [x] 12. 시험 추가와 실행, 새 jar로 최종 확인
- [x] 13. 결정 기록과 로그 갱신, 커밋과 푸시

## 화면별 확인

전체 131개 가운데 131개 확인. `확인`은 문제가 없음, `고침`은 문제를 찾아 고친 뒤 다시 확인함이다.

### 첫 화면, 로그인, 도움말, 오류

| 화면 템플릿 | 폰 | 폴드 | 태블릿 | 비고 |
|---|---|---|---|---|
| `error/badrequest` | 확인 | 확인 | 확인 |  |
| `error/badrequest-default` | 확인 | 확인 | 확인 |  |
| `error/forbidden` | 확인 | 확인 | 확인 |  |
| `error/forbidden-default` | 확인 | 확인 | 확인 |  |
| `error/forbidden-organization` | 고침 | 확인 | 확인 |  |
| `error/internal-server-error-default` | 확인 | 확인 | 확인 | 서버가 낸 500 화면을 받아서 염 |
| `error/notfound` | 확인 | 확인 | 확인 |  |
| `error/notfound-default` | 고침 | 확인 | 확인 |  |
| `error/request-text-entity-too-large` | 확인 | 확인 | 확인 |  |
| `help/toc` | 고침 | 고침 | 고침 |  |
| `index/notifications` | 확인 | 확인 | 확인 |  |
| `layout/layout-framed` | 확인 | 확인 | 확인 |  |
| `migration/home` | 고침 | 고침 | 고침 | GitHub 응답은 모의 값 |
| `oauth2/consent` | 확인 | 확인 | 확인 |  |
| `search/result-organization` | 고침 | 고침 | 확인 |  |
| `search/result-project` | 고침 | 고침 | 확인 |  |
| `search/result-site` | 고침 | 고침 | 확인 |  |
| `welcome/restart` | 확인 | 확인 | 확인 | 최초 설치 서버에서 받음 |
| `welcome/secret` | 확인 | 확인 | 확인 | 최초 설치 서버에서 받음 |

### 사용자

| 화면 템플릿 | 폰 | 폴드 | 태블릿 | 비고 |
|---|---|---|---|---|
| `user/device` | 확인 | 확인 | 확인 |  |
| `user/edit` | 고침 | 확인 | 확인 |  |
| `user/edit-audit` | 고침 | 고침 | 확인 |  |
| `user/edit-emails` | 확인 | 확인 | 확인 |  |
| `user/edit-gpg` | 확인 | 확인 | 확인 |  |
| `user/edit-gpg-new` | 확인 | 확인 | 확인 |  |
| `user/edit-linked-accounts` | 확인 | 확인 | 확인 |  |
| `user/edit-notifications` | 고침 | 고침 | 고침 |  |
| `user/edit-oauth-app-form` | 확인 | 확인 | 확인 |  |
| `user/edit-oauth-app-secret` | 확인 | 확인 | 확인 | 앱을 만들고 받음 |
| `user/edit-oauth-apps` | 확인 | 확인 | 확인 |  |
| `user/edit-password` | 고침 | 확인 | 확인 |  |
| `user/edit-ssh` | 확인 | 확인 | 확인 |  |
| `user/edit-ssh-new` | 확인 | 확인 | 확인 |  |
| `user/edit-token` | 확인 | 확인 | 확인 |  |
| `user/edit-token-edit` | 확인 | 확인 | 확인 |  |
| `user/edit-token-new` | 확인 | 확인 | 확인 |  |
| `user/edit-two-factor` | 확인 | 확인 | 확인 |  |
| `user/edit-two-factor-codes` | 확인 | 확인 | 확인 | 2단계 인증을 켜고 받음 |
| `user/edit-two-factor-key` | 확인 | 확인 | 확인 |  |
| `user/edit-two-factor-setup` | 확인 | 확인 | 확인 |  |
| `user/files` | 고침 | 고침 | 확인 |  |
| `user/login` | 고침 | 확인 | 확인 |  |
| `user/login-two-factor` | 확인 | 확인 | 확인 | 2단계 인증을 켠 계정으로 받음 |
| `user/reset-password` | 확인 | 확인 | 확인 | 메일의 링크로 받음 |
| `user/signup` | 고침 | 확인 | 확인 |  |
| `user/verified` | 확인 | 확인 | 확인 | 메일 인증을 켠 서버에서 받음 |
| `user/view` | 고침 | 고침 | 확인 |  |

### 조직

| 화면 템플릿 | 폰 | 폴드 | 태블릿 | 비고 |
|---|---|---|---|---|
| `organization/audit` | 고침 | 고침 | 고침 |  |
| `organization/board-list` | 고침 | 고침 | 확인 |  |
| `organization/create` | 확인 | 확인 | 확인 |  |
| `organization/delete-form` | 확인 | 확인 | 확인 |  |
| `organization/issue-list` | 고침 | 고침 | 확인 |  |
| `organization/list` | 확인 | 확인 | 확인 |  |
| `organization/members` | 고침 | 고침 | 확인 |  |
| `organization/oauth-app-form` | 확인 | 확인 | 확인 |  |
| `organization/oauth-app-secret` | 확인 | 확인 | 확인 | 앱을 만들고 받음 |
| `organization/oauth-apps` | 확인 | 확인 | 확인 |  |
| `organization/oauth-policy` | 확인 | 확인 | 확인 |  |
| `organization/pullrequest-list` | 고침 | 고침 | 확인 |  |
| `organization/setting` | 고침 | 고침 | 확인 |  |
| `organization/view` | 고침 | 확인 | 확인 |  |

### 프로젝트

| 화면 템플릿 | 폰 | 폴드 | 태블릿 | 비고 |
|---|---|---|---|---|
| `project/create` | 고침 | 고침 | 확인 |  |
| `project/danger` | 확인 | 확인 | 확인 |  |
| `project/deploykey-new` | 확인 | 확인 | 확인 |  |
| `project/deploykeys` | 고침 | 고침 | 고침 |  |
| `project/home` | 고침 | 확인 | 확인 |  |
| `project/importing` | 고침 | 고침 | 확인 |  |
| `project/issue-labels` | 확인 | 확인 | 확인 |  |
| `project/lfs` | 확인 | 확인 | 확인 |  |
| `project/lfs-hg` | 확인 | 확인 | 확인 |  |
| `project/list` | 확인 | 확인 | 확인 |  |
| `project/members` | 고침 | 고침 | 확인 |  |
| `project/ruleset-form` | 확인 | 확인 | 확인 |  |
| `project/rulesets` | 고침 | 확인 | 확인 |  |
| `project/setting` | 고침 | 확인 | 확인 |  |
| `project/statistics` | 확인 | 확인 | 확인 | 내용이 없는 화면(v1.6과 같음) |
| `project/watchers` | 확인 | 확인 | 확인 |  |
| `project/webhook-new` | 고침 | 확인 | 확인 |  |
| `project/webhooks` | 고침 | 고침 | 확인 |  |

### 코드

| 화면 템플릿 | 폰 | 폴드 | 태블릿 | 비고 |
|---|---|---|---|---|
| `code/branches` | 고침 | 고침 | 고침 |  |
| `code/compare` | 고침 | 고침 | 고침 |  |
| `code/compare-svn` | 고침 | 확인 | 확인 |  |
| `code/diff` | 고침 | 고침 | 고침 |  |
| `code/history` | 고침 | 확인 | 확인 |  |
| `code/nohead` | 확인 | 확인 | 확인 |  |
| `code/nohead-hg` | 확인 | 확인 | 확인 |  |
| `code/nohead-svn` | 확인 | 확인 | 확인 |  |
| `code/svn-diff` | 고침 | 고침 | 고침 |  |
| `code/tags` | 확인 | 확인 | 확인 |  |
| `code/view` | 고침 | 고침 | 고침 |  |

### 이슈와 마일스톤

| 화면 템플릿 | 폰 | 폴드 | 태블릿 | 비고 |
|---|---|---|---|---|
| `issue/create` | 고침 | 고침 | 확인 |  |
| `issue/edit` | 고침 | 고침 | 고침 |  |
| `issue/list` | 고침 | 고침 | 고침 |  |
| `issue/my-list` | 고침 | 고침 | 확인 |  |
| `issue/view` | 고침 | 고침 | 고침 |  |
| `milestone/create` | 고침 | 고침 | 고침 |  |
| `milestone/edit` | 고침 | 고침 | 고침 |  |
| `milestone/list` | 고침 | 확인 | 확인 |  |
| `milestone/view` | 고침 | 고침 | 고침 |  |

### 게시판과 위키

| 화면 템플릿 | 폰 | 폴드 | 태블릿 | 비고 |
|---|---|---|---|---|
| `board/create` | 확인 | 확인 | 확인 |  |
| `board/edit` | 확인 | 확인 | 확인 |  |
| `board/list` | 고침 | 확인 | 확인 |  |
| `board/view` | 고침 | 확인 | 고침 |  |
| `wiki/compare` | 확인 | 확인 | 확인 |  |
| `wiki/edit` | 고침 | 확인 | 확인 |  |
| `wiki/empty` | 확인 | 확인 | 확인 |  |
| `wiki/history` | 확인 | 확인 | 확인 |  |
| `wiki/view` | 고침 | 확인 | 확인 |  |

### 코드 주고받기와 리뷰

| 화면 템플릿 | 폰 | 폴드 | 태블릿 | 비고 |
|---|---|---|---|---|
| `pullrequest/changes` | 고침 | 고침 | 고침 |  |
| `pullrequest/clone` | 확인 | 확인 | 확인 |  |
| `pullrequest/create` | 고침 | 고침 | 고침 |  |
| `pullrequest/edit` | 고침 | 고침 | 고침 |  |
| `pullrequest/fork` | 확인 | 확인 | 확인 |  |
| `pullrequest/list` | 고침 | 고침 | 확인 |  |
| `pullrequest/view` | 고침 | 확인 | 확인 |  |
| `reviewthread/list` | 고침 | 고침 | 확인 |  |

### 사이트 관리

| 화면 템플릿 | 폰 | 폴드 | 태블릿 | 비고 |
|---|---|---|---|---|
| `site/audit` | 고침 | 고침 | 고침 |  |
| `site/data` | 확인 | 확인 | 확인 |  |
| `site/diagnostic` | 확인 | 확인 | 확인 |  |
| `site/issue-list` | 확인 | 확인 | 확인 |  |
| `site/lfs` | 확인 | 확인 | 확인 |  |
| `site/lost-password` | 고침 | 확인 | 확인 |  |
| `site/mail` | 고침 | 고침 | 확인 |  |
| `site/mass-mail` | 확인 | 확인 | 확인 |  |
| `site/oauth-apps` | 확인 | 확인 | 확인 |  |
| `site/post-list` | 고침 | 확인 | 확인 |  |
| `site/project-list` | 고침 | 고침 | 고침 |  |
| `site/security` | 고침 | 확인 | 확인 |  |
| `site/sso` | 확인 | 확인 | 확인 |  |
| `site/update` | 확인 | 확인 | 확인 |  |
| `site/user-list` | 고침 | 고침 | 고침 |  |
