---
title: 보안 위협 전수 점검 2026-12-18
type: review
sources: src/main/kotlin/dev/yona 전역
updated: 2026-12-29
---

# 보안 위협 전수 점검 (2026-12-18)

2026-11-17 점검(`security-review-2026-11.md`)은 표본 기반이었다. 이번에는 코드 영역을 다섯으로 나누어 읽기 전용으로 전수 점검했다. 아래는 점검원 5명의 보고를 종합하고, 높음 항목을 사람이 코드로 다시 확인한 결과이다. 선생님 지시(D-152)로 높음 8건과 중간 5건(M-1, M-3, M-4, M-6, M-8)을 고쳤다. 나머지 중간 항목도 이어서 고치거나 보류로 정했다(A-657~A-668). 항목별 v1.6 판정과 남은 것은 `decisions.md` A-644~A-668에 있다. 2절부터 7절까지는 점검한 날의 기록이고, 지금 상태는 8절에 있다.

범위: 인증과 세션, 접근 제어(웹 두 영역), 주입과 XSS, 저장소 서버와 설정, 의존성.
방법: 정적 읽기. 실행으로 재현한 항목은 없다. "재확인"은 보고된 코드를 직접 읽어 확인했다는 뜻이다.

## 1. 의존성

| 대상 | 결과 |
|---|---|
| 서버 의존성 277개(OSV 조회) | 알려진 취약점 3건: `commons-lang` 2.6(CVE-2025-48924), OpenTelemetry 1.62(CVE-2026-118259), `eddsa` 0.3.0(CVE-2020-36843). 모두 11월 점검에서 수용 또는 보류로 기록한 항목이다. |
| 번들 JS 16개 | 알려진 취약점 없음 |
| `npm audit`(js-bundle, sass) | 0건 |

## 2. 높음

| # | 항목 | 위치 | 확인 |
|---|---|---|---|
| H-1 | 첨부 파일과 저장소 파일이 같은 출처에서 `text/html`, SVG로 인라인 제공된다(저장형 XSS). `XSRF-TOKEN` 쿠키가 HttpOnly가 아니어서 CSRF 방어도 무력화된다. 위키 첨부만 SVG 제외와 `nosniff`를 적용했고 일반 첨부, 코드 브라우저 `/files/{rev}/**`, `/image/**`에는 없다. CSP도 없다. | `AttachmentController.kt`, `CodeBrowserController.kt`, `SecurityConfig.kt` | 재확인 |
| H-2 | 자동 링크가 정화 뒤에 이슈 제목을 이스케이프하지 않고 HTML로 넣는다. 제목에 `<img onerror>`를 넣은 이슈를 `#번호`로 언급하면 그 글을 보는 모든 사용자에게 실행된다. 본문, 댓글, 위키, README, 알림 메일이 같은 경로이다. | `AutoLinkRenderer.kt`, `ProjectMarkdownRenderer.kt` | 재확인 |
| H-3 | 즐겨찾기 토글이 이슈와 프로젝트를 번호로 찾기만 하고 읽기 권한을 보지 않는다. 번호를 순서대로 토글한 뒤 목록을 읽으면 비공개 이슈 제목과 프로젝트 이름이 나온다. | `FavoriteService.kt` | 재확인 |
| H-4 | 이슈 수정 POST가 입력 오류일 때 `UPDATE` 검사 전에 400 화면을 그리며, 화면에 저장된 제목과 본문이 실린다. 게시글 수정은 A-459로 고쳤으나 이슈는 빠졌다. | `IssueEditController.kt` | 재확인 |
| H-5 | 부모 이슈가 같은 프로젝트인지 확인하지 않아, 다른 프로젝트(비공개)의 이슈와 형제 이슈 제목이 자기 이슈 화면에 나온다. | `IssueService.kt`, `IssueViewAssembler.kt` | 재확인 |
| H-6 | "코드 접근을 구성원으로 제한"한 프로젝트를 비구성원이 포크해 코드 전체를 가져간다. 비공개 프로젝트의 구성원이 `PUBLIC`으로 포크하면 코드가 공개된다. | `ForkController.kt`, `ExternalForkApiController.kt` | 재확인(검사 어노테이션 없음) |
| H-7 | 초기 `admin` 계정이 고정 해시이다. `yona.secret`을 미리 주면 최초 설정 화면이 뜨지 않아 기본 비밀번호가 남는다. v1.6 승계. | `InitialDataLoader.kt`, `SiteSecretInterceptor.kt` | 보고 2건 일치 |
| H-8 | 비밀번호 재설정 메일의 링크가 `application.hostname`이 비어 있으면 요청의 `Host` 헤더로 만들어진다. 앞단이 Host를 고정하지 않으면 토큰이 공격자 서버로 간다. 가입 메일은 `signupMailOrigin()`으로 피했으나 재설정 메일은 그렇지 않다. | `SiteUrls.kt`, `SystemMails.kt` | 재확인 |

## 3. 중간

| # | 항목 | 위치 |
|---|---|---|
| M-1 | 인증하지 않은 보조 이메일을 대표 이메일로 바꿀 수 있고, SSO와 LDAP의 "이메일 기준 자동 연결"이 이를 따라 피해자 계정을 선점한다. SAML은 `emailVerified`를 항상 true로 넣는다. | `AccountService.kt`, `SsoAccountService.kt`, `SsoLoginHandlers.kt` |
| M-2 | 이메일 확인 링크가 사용 뒤에도, 만료 없이 유효하며 링크를 연 사람이 비밀번호 없이 로그인된다(2단계 인증 사용자 제외). v1.6 유래. | `AccountService.kt`, `AccountController.kt` |
| M-3 | 비밀번호 변경이나 재설정 뒤에도 열린 세션이 유지되고, 로그아웃해도 `yona.token` 쿠키가 30일간 유효하다. | `YonaAuthenticationFilter.kt`, `PasswordResetController.kt` |
| M-4 | 로그인 실패 횟수가 비원자 갱신이라 병렬 요청으로 5회 제한을 넘는다. IP 단위 제한이 없다. 2단계 인증 코드도 같은 저장소를 쓴다. | `AttemptRecord.kt`, `PasswordLoginFilter.kt` |
| M-5 | LDAP 폴백이 켜진 사이트에서 LDAP에서 해지된 사용자가 첫 로그인 때 저장된 로컬 비밀번호로 계속 로그인된다. | `LdapAuthService.kt` |
| M-6 | 가입에서 관리자 승인과 이메일 인증을 함께 켜면 `verify()`가 승인 없이 `ACTIVE`로 바꾼다. | `SignupService.kt` |
| M-7 | `/users` 검색이 Referer 문자열을 권한 검사로 쓰고 익명을 허용한다(R-50-6 유사). | `UserApiController.kt` |
| M-8 | 푸시 검사가 `refs/heads/` 밖의 ref를 통과시킨다. 태그로 먼저 푸시한 서명 없는 커밋이나 템플릿 변경을 브랜치로 다시 푸시하면 검사에서 빠진다. 태그 보호도 없다. | `PushPolicy.kt`, `GitHooks.kt` |
| M-9 | (철회) `/_init`은 이미 서버와 같은 컴퓨터에서 온 요청만 받고 프록시 헤더가 있으면 거절한다(A-366). 같은 컴퓨터의 프록시가 `X-Forwarded-For`를 붙이지 않는 설정은 코드 결함이 아니라 운영 안내 사항이다. | `RepositoryInitController.kt` |
| M-10 | 메일 발신자 인증이 위조된 `Authentication-Results` 헤더를 믿는다(R-61-10 잔여). authserv-id를 제한하지 않는다. | `SenderAuthentication.kt` |
| M-11 | `config/secret.properties`가 `rw-rw-r--`로 만들어지고 `.gitignore`에 `config/`, `data/`가 없다. LFS 토큰, 로그인 유지 쿠키 서명, 2단계 인증 암호화 키의 원천이다. SSH 내부 비밀과 소켓은 만든 뒤에 권한을 줄이는 경합이 있다. | `SiteSecret.kt`, `SshRelayTokens.kt`, `SshRelayServer.kt` |
| M-12 | 프로젝트 가져오기의 내부망 차단이 약하다(공유 주소 `100.64/10`, IPv6 `fc00::/7`, DNS 재바인딩, 리디렉션). `oauth2server/cimd/AddressPolicy.kt`를 재사용할 수 있다. | `ProjectImportService.kt` |
| M-13 | 외부 API 가져오기가 `author.email`, `createdAt`, `number`를 그대로 받아 일반 사용자가 관리자 명의의 글을 만든다. | `ExternalIssueApiController.kt` |
| M-14 | 외부 API의 내 이슈 목록에 프로젝트 가시성 필터가 없다(웹은 C135로 고침). | `ExternalUserApiController.kt` |
| M-15 | 초안 이슈가 `editform`, `timeline`, 외부 API, 통합 검색으로 노출된다. | `IssueEditController.kt`, `SearchService.kt` |
| M-16 | 자원 소모: 자동 링크 정규식 O(n²), 마크다운 엔진 전역 잠금, `multipart` 무제한, Git pack/LFS 상한과 청소 부재. | `AutoLinkRenderer.kt`, `MarkedEngine.kt`, `application.yml` |
| M-17 | 프로젝트 매니저가 `editMember`에 역할 3(SITEMANAGER)을 주어 목록에 보이지 않는 구성원을 만든다. | `ProjectMemberController.kt` |

## 4. 낮음(요약)

- 관리자 임시 비밀번호가 16진수 6자이고 정책을 거치지 않는다(`PasswordResetController.kt`).
- 로그인 응답이 계정 존재와 잠금 상태를 시간 차와 문구로 드러낸다(`YonaPasswordAuthenticationProvider.kt`).
- `/lostPassword`에 횟수 제한이 없다.
- 세션 쿠키에 `Secure`가 없고 `forward-headers-strategy`가 없어 프록시 뒤에서 `TokenFailureLimiter`가 모든 사용자를 한 주소로 센다. 한 사람의 실패가 Git, SVN, LFS, API 전원을 15분간 429로 막는다.
- 2단계 인증 해제와 방식 삭제에 재인증이 없다(`TwoFactorSettingsController.kt`).
- CIMD 해석의 전역 분당 제한을 익명이 소진할 수 있다(`CimdClientResolver.kt`).
- CSP, HSTS, Referrer-Policy가 없다. 마크다운 정화가 `target`을 허용하면서 `rel`을 강제하지 않는다.
- 데이터 가져오기가 `owner`, `name`을 검증하지 않는다(관리자 한정). 이메일 도메인 제한이 가입에만 적용된다.
- `GET /unwatch`가 상태를 바꾼다. 마크다운 라우트에 `@AnonymousCheck`가 없다. 마이그레이션 JSON이 `allowMigration`을 보지 않는다.
- 코드 접근 제한이 리뷰 목록과 커밋 댓글에 빠졌다. `public_repo` 토큰이 비공개 프로젝트로 이슈를 옮긴다.
- 로그인 입력이 줄바꿈 이스케이프 없이 로그에 남는다. 이슈 JSON에 이메일이 실린다.
- Swagger UI 상시 노출, `docker-compose`의 개발용 포트와 `mailpit:latest`, CI가 `build/` 전체를 아티팩트로 올린다.
- 실행으로 확인이 필요한 의심: SVN DAV `%2e%2e` 경로 정규화(`SvnDavService.kt`).

이 가운데 그 뒤에 고친 것은 8절의 "낮음" 행에 있다.

## 5. 이미 고쳐진 것으로 확인한 기존 기록

R-02, R-05, R-06, R-60-2(LDAP 필터), R-107(일부), C013, C091~C093, C135, R-49-1, R-50-4, R-50-5, A-620의 `ra_svn` 한도. R-125는 코드가 고쳐져 있고 `v16-retained-defects.md` 0절의 서술만 낡았다.

## 6. 안전하다고 확인한 영역

Argon2id 저장과 v1.6 해시 승격, 로그인 유지 쿠키 HMAC, 로그인 성공 시 세션 ID 교체, TOTP 재사용 방지와 AES-GCM, OAuth 서버(PKCE, 동의, 리디렉션 정확 일치, 토큰 회전), API 토큰의 기본 거부 범위표, MCP 대상과 Origin 검사, SSH 공개키 전용과 명령 경로 검증, LFS oid 검증, SQL 전부 매개변수화, `th:utext` 전수(자동 링크 경로만 H-2), 열린 리디렉션 방어, `Content-Disposition` 인코딩, 압축 해제 코드 없음, XML/YAML/역직렬화 없음, CIMD의 SSRF 방어.

## 7. 권장 수정 순서

1. **한 번에 고칠 수 있는 확정 결함(TDD 가능)**: H-2, H-3, H-4, H-5, H-6, H-8, M-6, M-7, M-8, M-13~M-15, M-17.
2. **v1.6 동등성 결정이 필요한 항목(D-n 기록 필요)**: H-1(인라인 제공 범위), H-7, M-1, M-2, M-3, M-5. v1.6 결함을 고치는 일이므로 `v16-retained-defects.md` 정책과 `decisions.md`에 따라 선생님이 결정한다.
3. **운영 안내와 설정**: M-9, M-11, 프록시 설정(`forward-headers-strategy`, `Secure` 쿠키), `.gitignore`.
4. **보류**: OpenTelemetry 1.62 올리기, `commons-lang`, `eddsa`(기존 결정 유지).

## 8. 수정 현황 (2026-12-18, D-152)

| 항목 | 상태 | 기록 |
|---|---|---|
| H-1 첨부와 저장소 파일 XSS | 고침(`sandbox`와 `nosniff`, PDF 제외) | A-650 |
| H-2 자동 링크 XSS | 고침 | A-644 |
| H-3 즐겨찾기 읽기 권한 | 고침 | A-645 |
| H-4 이슈 수정 입력 오류 화면 | 고침 | A-646 |
| H-5 다른 프로젝트의 부모 이슈 | 고침 | A-647 |
| H-6 포크와 코드 접근 제한 | 고침(공개 범위 선택은 v1.6 그대로) | A-648 |
| H-7 초기 `admin` 비밀번호 | 고침(비밀 키를 미리 준 배포만) | A-651 |
| H-8 재설정 메일의 Host | 고침 | A-649 |
| M-1 계정 선점 | 고침(인증된 이메일만 대표로. 프로필에서 바꾸는 길은 D-165로 막았다). 인증을 끈 가입과 SAML은 그대로 | A-652, D-165 |
| M-3 세션 유지 | 고침(세션 지문, 로그아웃 쿠키 폐기. 만료된 폐기 기록은 하루에 한 번 지운다) | A-653, A-734 |
| M-4 로그인 제한 | 고침(예약 방식, 2단계와 기기 코드 포함). IP 단위 제한은 없음 | A-654 |
| M-6 가입 승인 우회 | 고침 | A-655 |
| M-8 푸시 검사 | 고침(태그 경유). 서명을 요구하지 않는 브랜치를 거치는 길도 고침. 새 브랜치를 만들 때는 기본 브랜치의 이력을 검사하지 않는다(D-158) | A-656, A-715 |
| M-7 사용자 검색 | 고침(로그인 필요, 게스트 차단) | A-657 |
| M-11 비밀 파일 권한 | 고침(처음부터 `rw-------`) | A-658 |
| M-13 외부 API 가져오기 | 고침(다른 사람 명의와 번호는 관리 권한자만) | A-659 |
| M-14 외부 API 내 이슈 목록 | 고침(읽기 가능 프로젝트, 초안 제외, 쪽 크기 상한) | A-660 |
| M-15 초안 이슈 | 고침(작성자만, 검색 제외) | A-661 |
| M-17 숨은 구성원 | 고침(관리자와 멤버 역할만, 현재 구성원만) | A-662 |
| M-2 이메일 확인 링크 | 고침(한 번만, 24시간. 링크를 열면 확인 화면이 나오고 단추를 눌러야 확인되고 로그인된다) | A-664, D-166 |
| M-5 LDAP 폴백 | 고침(연결 실패 때만 폴백) | A-665 |
| M-10 메일 발신자 인증 | 코드 변경 없음. 서버 설정 안내를 `web/mailbox.md`에 적고 근본 해결은 로드맵 X-63(대기) | A-666 |
| M-12 프로젝트 가져오기 내부망 차단 | 고침(`100.64/10`, `fc00::/7` 등 RFC 6890 전체). 내부 주소로 넘기는 리디렉션도 막음. DNS 재바인딩은 남음 | A-667, A-716 |
| M-16 자원 소모 | 일부 고침: 자동 링크 정규식(경로 255자 상한), 업로드 크기 상한(`UploadSizeLimitFilter`). 렌더링 전역 잠금은 X-64, Git pack 크기 제한은 X-65(대기) | A-668 |
| M-4 보완 | 새 키 동시 생성 경쟁 고침 | A-663 |
| M-4 Cubrid | Cubrid에서만 행 잠금이 걸리지 않아 한도를 넘던 결함을 고침 | A-674 |
| 낮음 | 일부 고침: `/lostPassword` 횟수 제한(계정마다 5번, 15분), CIMD는 로그인한 요청에서만 처음 가져오고 사용자마다 분당 20번, 리뷰 목록의 코드 접근 제한, 마크다운 라우트의 익명 접근 검사, 없는 계정의 로그인 응답 시간. 프록시 뒤의 주소는 `server.forward-headers-strategy`로 정하며 배포 파일(`deploy/`)에 설정 자리가 있다 | A-733, A-734 |
| 그 밖의 낮음 | 미수정. M-16의 남은 것은 X-64, X-65 | 이 문서 4절 |
