---
title: hg4j 1.2.0(클린룸 재작성) 전환 (2026-12-12)
type: architecture
sources:
  - architecture/hg-topics.md
updated: 2026-12-29
---

# hg4j 1.2.0(클린룸 재작성) 전환 (2026-12-12)

## 배경

hg4j는 GPL 코드를 옮겨 온 상태로 Apache 라이선스를 적용한 문제가 있어 Mercurial 서버 쪽을 클린룸으로 다시 썼다(1.2.0, Apache-2.0). Maven Central 좌표 `io.github.search5.hg4j:hg4j:1.2.0`으로 받는다(`build.gradle.kts`). `jspecify`, `zstd-jni`, `xz`는 직접 선언으로 남겨 두었고 BouncyCastle은 1.87로 올렸다. **Central에 올라간 뒤 이 직접 선언이 중복인지 의존 트리로 확인하고 정리한다.** 인계 문서는 `tmp-docs/hg4j-upgrade-notes.md`, `tmp-docs/hg4j-1.2.0-migration-guide.md`이며 저장소에는 넣지 않은 작업 파일이다. 직접 선언의 중복 확인은 하지 않았고 세 선언이 그대로 있다.

## 아키텍처가 달라진 점

- `HgRepositories`가 `HgEnvironment` 하나를 만들어 모든 핸들과 서버가 함께 쓴다. 동시 요청 한도(기본 읽기 32, 쓰기 16)는 환경마다 세기 때문이다. 예약 이름표 `yona/`의 교환 제외, 원격 주소 정책, 받은 체인지셋 검사 훅을 이 환경이 갖는다.
- 기본 핸들은 secret 체인지셋을 보지 않는다. 풀 리퀘스트 head가 secret이므로 내용을 읽는 곳(코드, 커밋, diff, PR 병합)은 `includingSecret()` 핸들을 쓰고, 기본 위치와 브랜치, 태그 목록, 16진 접두어가 아닌 해석은 기본 핸들을 쓴다. wire 서버는 secret을 내보내지 않는다.
- `HgException`은 `IOException`이 아니다. 잡는 곳은 `ProjectImportService`, `HgSshHandler`, `AutoLinkRenderer`, `HgSignatures`, `HgRewrites`, `HgMaintenance`이다. `HgInternalException`은 비체크이며 원인 글에 경로가 있을 수 있어 화면에 내지 않는다.
- wire 서버는 요청마다 저장소를 다시 연다. push 뒤 처리는 새로 연 핸들로 하고, push 훅 안에서는 훅이 건넨 `repository()`만 아직 확정하지 않은 체인지셋을 본다(서명 검증이 새로 연 핸들로 읽다가 `unverifiable`이 났다).
- 쓰기 판정은 `server.isWriteRequest(request)`이다(`batch` 안의 쓰기까지 본다). 읽기로 인가한 요청은 `readOnlyResolver`로 읽기 전용이 된다. SSH는 `handle(..., readOnly)`이다.
- `prechangegroup` 훅은 적용 전에 불려 체인지셋 목록이 비어 있다. 확정 전에 내용을 보는 검사는 설정의 `pretxnchangegroup.yona = java:yona-receive`로 연결하고, 요청마다 같은 이름의 훅을 덮어쓴다(환경의 기본 훅은 통과). phase 변경까지 모두 적용한 뒤의 검사는 `pretxnclose.yona = java:yona-close`로 같은 방식으로 연결한다(D-148).
- LFS 파일 목록, 그래프트 결과, 스쿼시 결과는 예외가 아니라 결과 타입이다.

## 새로 생긴 동작

- Mercurial 프로젝트에서도 화면의 파일 편집과 생성, README와 이슈 템플릿 커밋이 된다(`HgOnlineCommit`, `VcsCapability.ONLINE_EDITING`). `HgOnlineCommit` 자체는 Git과 같게 push 훅을 거치지 않고, 부르는 쪽(`BoardWriteController`)이 먼저 push와 같은 `PushPolicy`로 보호 규칙을 따진다(A-691, 2026-12-28).
- 이슈 템플릿을 바꾸는 Mercurial push는 관리자만 된다(A-565, 이전에는 Git push에만 적용). 이름표 없이 올려도 막는다.
- 원격 가져오기는 루프백, 링크 로컬, 서버 안의 경로를 라이브러리도 거절한다(`yona.import-allow-local-sources`를 켜면 허용).
- Tomcat 요청 머리 한도를 합 64KB, 500개로 넓혔다(`RequestHeaderLimitConfig`). Mercurial이 긴 인자를 `X-HgArg-N` 머리로 나눠 보내기 때문이다.

## 기본 브랜치와 유지보수 (D-147, A-634)

- 기본 브랜치는 이름 붙은 브랜치 `default`이다. `HgRevisions.branchHeads`가 `default`의 끝과 이름표를 함께 브랜치로 준다. Mercurial에는 `VcsCapability.DEFAULT_BRANCH`가 없어 설정 화면, 브랜치 화면, API에서 바꿀 수 없다. 저장소의 `.hg/yona-default-branch` 파일은 더는 읽지 않는다.
- `HgMaintenance`가 상태(`ok`, `interrupted`, `halfrolledback`, `broken`)를 읽고 복구하거나 다시 만든다. 화면은 위험 구역(`/setting/danger`)의 두 구역이다.

- `default`의 보호 규칙은 `pretxnchangegroup`에서 검사한다(`HgHooks.checkDefaultBranch`). 이 전환 때의 서버는 publishing이었으나 D-148(2026-12-13)로 non-publishing이 되었고 topic과 evolve를 지원한다. topic이 없는 체인지셋은 push를 받은 뒤 바로 public으로 바꾼다([hg-topics.md](hg-topics.md)).

## 남은 일(결정 필요 또는 선택)

그 밖의 저장소 생성 옵션, clone bundle, largefiles, hg4j diff API 사용, `revisionMaxBytes`, 예열은 후순위로 둔다. 역프록시가 TLS를 끝내는 배치는 `enforceWebPermissions(false)`라서 hg4j의 TLS 요구를 받지 않는다(시험이 평문 HTTP로 push한다).
