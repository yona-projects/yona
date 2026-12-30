---
title: Git smart-HTTP 서비스
type: subsystem
sources: [app/controllers/GitApp.java, app/playRepository/RepositoryService.java:183-300, app/utils/BasicAuthAction.java, app/playRepository/hooks/*]
updated: 2026-12-29
---

# Git smart-HTTP 서비스

`git clone`, `fetch`, `push`가 쓰는 주소이다. 구현: `GitHttpController`(웹), `VcsServingGate`(인증과 권한. Mercurial과 함께 쓴다), `GitHttpService`(JGit `UploadPack`, `ReceivePack`), `GitHooks`(푸시 전후 훅). 프로젝트 위키의 저장소는 같은 주소에 `<이름>.wiki.git`으로 받는다(X-17, D-60).

| 요청 | 동작 |
|---|---|
| `GET /:owner/:project/info/refs?service=git-upload-pack\|git-receive-pack` | `# service=…` 한 줄과 ref 광고. `service`가 없으면 `403`("getanyfile") |
| `POST /:owner/:project/git-upload-pack` | 복제와 가져오기 |
| `POST /:owner/:project/git-receive-pack` | 푸시 |

## 인증과 권한

- 인증은 HTTP Basic(`loginId:토큰`, ISO-8859-1)이다. 비밀번호 칸에는 개인용 API 토큰만 받고 비밀번호는 거부한다(D-70). Basic 헤더가 없거나 자격이 틀리면 세션이나 로그인 유지 쿠키로 식별한 사용자이고, 그것도 없으면 익명이다. 콜론이 없는 헤더는 `400`. 같은 주소에서 토큰이 연달아 5번 틀리면 15분 동안 `429`이다. 토큰의 범위(`repo`, `read:repo`, `public_repo`)가 모자라면 `403`이다.
- 복제는 읽기, 푸시는 수정 권한(`CODE` 리소스)이다. 코드를 구성원에게만 여는 프로젝트(`is_code_accessible_member_only`)는 화면에서 코드를 볼 수 있는 사람(구성원, 직접 추가한 팀, 사이트 관리자)만 받고 올린다(D-168. v1.6은 수정 권한이 있는 조직 사람도 받았다).
- 권한이 없을 때 익명이면 `401`과 `WWW-Authenticate: Basic realm="Yona"`(v1.6은 `Yobi`), 로그인한 사용자이면 `403`과 `git.error.permission` 문구이다. 클라이언트가 Git 2.1.0 미만이거나 `User-Agent` 버전이 올바른 세 자리 버전이 아니면 문자 집합 없이 `git.error.notAllowedCharset` 문구를 보낸다(JGit 클라이언트도 여기 해당한다).
- 프로젝트가 없으면 `404`, 이름이 바뀌었으면 이전 이름으로도 찾는다. Git이 아닌 프로젝트는 `404`. 지원하지 않는 서비스는 `403`.
- 푸시나 복제 요청을 처리한 로그인 사용자는 최근 방문한 프로젝트로 기록한다.

## 푸시 훅

- 푸시 전(`PushPolicy`): `refs/yona` 아래 ref는 거부한다(내부용 예약, v1.6은 `refs/yobi`). 규칙 묶음이 막는 삭제, 강제 푸시, 직접 푸시와 서명 없는 커밋(D-45, D-65), 관리자가 아닌 사람의 이슈 템플릿 변경(A-565)도 거부한다. 같은 ref를 두 번 담은 푸시도 거부한다.
- 푸시 뒤(`PushEvents`): 프로젝트의 마지막 푸시 시각(`last_pushed_date`)을 갱신하고, 최근 푸시한 브랜치(`pushed_branch`)를 기록한다. 한 시간이 지난 기록은 지우고, 태그와 이미 열린/거절된 풀 리퀘스트가 있는 브랜치는 새로 기록하지 않으며, 지운 브랜치의 기록은 지운다.
- 이슈 언급 이벤트(`IssueReferredFromCommitEvent`), 풀 리퀘스트 확인(`PullRequestCheck`), 새 커밋 알림(`NotifyPushedCommits`)은 `PostReceiveJobs`가 요청과 별개로 한다([post-receive.md](post-receive.md)). 끝으로 푸시, 강제 푸시, ref 삭제를 감사 기록에 남긴다(D-63). 기본 브랜치가 아직 없는 저장소이면 올라온 브랜치를 기본 브랜치로 정한다(`DefaultBranchAdoption`).

## v1.6과 달라진 점

[decisions.md] A-66 참고. 요약: 서블릿 스레드에서 응답에 바로 쓴다(v1.6은 스레드와 파이프), gzip으로 압축된 요청 본문을 풀어서 읽는다, 푸시 뒤 훅 하나가 실패해도 다음 훅을 계속 돌린다.

## 테스트

`GitHttpTest`. 서버를 임의 포트로 띄우고 실제 JGit 클라이언트로 푸시와 복제를 한다(구성원 푸시와 익명 복제, 마지막 푸시 시각과 최근 푸시 브랜치, 익명과 잘못된 비밀번호 거부, 비구성원 거부, 예약 ref 거부, 비공개와 구성원 전용 프로젝트, 지원하지 않는 서비스, 없는 프로젝트, 광고 콘텐츠 유형, 규칙 묶음과 서명 검사 등).

## 보안 점검 명세 (2026-12, 사후 작성)
결정: 2026-12-18 선생님이 점검의 높음 8건과 중간 항목을 TDD로 고치라고 하셨다(D-152). 항목마다 v1.6 원본을 먼저 읽어 정상 동작인지 결함인지 판정했고 근거는 `decisions.md`의 A-행에 있다. 이 절은 고친 뒤의 동작을 표로 고정한다.

### 푸시 검사의 새 커밋 판정 (M-8, A-656)
새 커밋을 구할 때 "이미 있는 커밋"으로 빼는 ref는 `refs/heads/`의 브랜치만이다. 서명 검사는 서명을 요구하는 브랜치와(새 브랜치를 만들 때는) 기본 브랜치만 뺀다(A-715). 태그처럼 검사 없이 올릴 수 있는 ref에 먼저 올린 커밋도 브랜치로 다시 올릴 때 서명과 이슈 템플릿 검사를 받는다. 시험은 `GitHttpTest` `태그로 먼저 올린 커밋을 브랜치로 다시 올려도 이슈 템플릿 검사를 피하지 못한다`. 한계: 태그 삭제와 덮어쓰기 보호는 없다. 보호하지 않는 다른 브랜치를 거치는 경로는 2026-12-28에 Git과 Mercurial 모두 막았다(A-715. 기본 브랜치가 서명을 요구하지 않을 때의 한계는 R-169).
