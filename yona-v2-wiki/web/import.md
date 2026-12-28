---
title: 외부 저장소 가져오기
type: web
sources: [app/controllers/ImportApp.java, app/views/project/importing.scala.html]
updated: 2026-12-29
---

# 외부 저장소 가져오기

| 주소 | 설명 |
|---|---|
| `GET /_import?owner=` | 가져오기 폼(Git, Mercurial). 로그인 필요(안내 `user.login.alert`) |
| `POST /_import` | 가져오기. 성공하면 프로젝트 홈으로 303, 입력이나 저장소 오류이면 400과 함께 같은 폼 |

## 입력

`url`(필수), `authId`, `authPw`(필요할 때만), `owner`, `name`, `overview`, `projectScope`, 메뉴(`code`, `issue`, `pullRequest`, `review`, `milestone`, `board`, `wiki`: 값이 `true`인 것만 켬), `vcs`(선택 상자 `GIT`, `Mercurial`. 없으면 `GIT`이고 그 밖의 값은 오류이다. v1.6은 Git만 가져왔다).

## 검증과 오류

순서: 이름 규칙과 공개 범위, 설명 길이(255자) → 소유자(사용자도 조직도 아니거나 다른 사용자이면 `project.owner.invalidate`, 조직이면 관리자가 아닐 때 403) → 같은 이름 `project.name.duplicate` → 주소가 비면 `project.import.error.empty.url`. 이름 규칙을 어겼으면 이름에 `project.name.alert`를 더한다(v1.6은 다른 오류에도 더했다, R-46-5). Mercurial이면 문구 키 끝에 `.hg`를 붙인다.

저장소 복제 실패: 주소가 틀렸거나 저장소가 아니면 `project.import.error.wrong.url`. 접근 권한이 없으면 인증 정보가 없을 때 `repoAuth` 오류와 `…transport.unauthorized`, 있을 때 `authId`에 `…transport.failedToAuth`. 금지되면 `…transport.forbidden`. 그 밖의 전송 오류는 응답 코드를 넣은 `…transport`. 저장소는 임시 위치(`.importing`)에 복제하므로 실패하면 그 디렉터리만 지운다. 복제하는 사이 다른 요청이 소유자인 조직의 이름을 바꿨으면 `400` 오류 화면(`project.changedMeanwhile`)이다(A-761). 다른 작업이 끝나지 않아 15초 안에 시작하지 못한 때도 같다.

## 가져올 주소의 허용 범위 (R-46-3, 보안 점검 M-12)
명세(시험 `ImportSourcePolicyTest`와 `ImportSourceRestrictionTest`가 이 표를 고정한다). 판정은 `ImportSourcePolicy.isAllowed(url)`이고 설정 `yona.import-allow-local-sources`가 켜져 있으면 판정하지 않는다(시험, 사내 미러).

| 입력 | 결과 |
|---|---|
| 스킴이 `http`, `https`, `ssh`, `git`이 아닌 주소(`file:`, `ftp:`, 경로) | 거절 |
| `사용자@호스트:경로`(scp 형식) | 호스트를 같은 규칙으로 판정 |
| 호스트가 없거나 주소로 읽을 수 없음 | 거절 |
| 호스트를 풀어서 나온 주소 **하나라도** 공인 주소가 아님 | 거절 |
| 호스트가 이름이라 풀 수 없음 | 허용(복제 단계에서 `project.import.error.wrong.url`로 실패한다) |
| 호스트가 모두 공인 주소 | 허용 |

"공인 주소"는 CIMD 문서를 가져올 때 쓰는 `oauth2server.cimd.AddressPolicy.isPublic`과 같은 규칙이다. RFC 6890의 특수 용도 주소를 모두 거절한다: `0.0.0.0/8`, `10/8`, `100.64/10`(공유 주소 공간), `127/8`, `169.254/16`, `172.16/12`, `192.168/16`, 문서용, 예약, 멀티캐스트, IPv6의 `::1`, `fc00::/7`, `fe80::/10`, `ff00::/8`, IPv4 매핑과 NAT64는 안쪽 IPv4 주소로 판정한다. 이전 판정(루프백, 링크 로컬, Java의 `isSiteLocalAddress`)은 `100.64/10`과 `fc00::/7`을 통과시켰다.

**리디렉션(A-716)**: 공인 주소의 서버가 `302`로 내부 주소를 가리켜도 따라가지 않는다. Git은 연결을 만들 때마다 주소를 다시 보고(`GuardedHttpConnections`), Mercurial은 hg4j의 주소 정책이 모든 연결에 적용된다. 이 서버가 풀지 못하는 이름은 프록시가 있어도 거절한다. 프록시로만 외부에 나가고 DNS가 외부 이름을 풀지 못하는 망은 `yona.import-trust-proxy-dns=true`를 켜며, 이때 내부 주소로 가는 연결은 프록시가 막아야 한다(Git에만 적용된다). **남는 한계**: 검사한 뒤 연결하면서 이름을 다시 풀므로 그 사이에 답이 바뀌는 DNS 재바인딩은 막지 못한다. 서버에서 내부망으로 나가는 연결을 방화벽으로 막는 것이 완전한 방어이다. 주소에 적은 사용자 이름과 비밀번호는 저장소 설정에 남기지 않는다.

## 만들기

저장소를 모든 브랜치와 함께 bare로 임시 위치에 복제한 뒤 프로젝트를 저장하며 제자리로 옮긴다. 복제하는 동안에는 데이터베이스 연결을 쥐지 않고, 같은 이름을 동시에 가져오면 나중 요청은 이름 중복으로 거절한다(A-699). 사이트 관리자(1번)는 SITEMANAGER, 소유자가 사용자이면 만든 사람은 MANAGER이다. 소유자가 조직이면 조직에 연결하고 만든 사람에게 역할을 주지 않는다. 구독과 방문 기록은 남기지 않는다. 결함은 R-46, 차이는 A-83을 본다. 복제가 `yona.import-timeout`(기본 2시간)을 넘으면 그만두고 받던 것을 지운다.
