---
title: 인증 (로컬 로그인 판정과 패스워드 해시)
type: subsystem
sources: [app/controllers/UserApp.java:197-259, app/controllers/UserApp.java:1027-1032, app/controllers/UserApp.java:1144-1154, app/models/User.java:358-366, app/models/User.java:530-533, app/models/AuthInfo.java]
updated: 2026-12-29
---

# 인증

v1.6의 네 가지 인증 경로(로컬, LDAP, 소셜, 토큰/Basic) 가운데 **로컬 계정 판정**과 로그인 요청의 처리를 적는다. LDAP은 [../web/ldap.md](../web/ldap.md), SSO(OIDC, SAML 2)와 2단계 인증, 토큰 화면은 [../ui-contract/user-security.md](../ui-contract/user-security.md)를 본다. 소셜 로그인은 제거했다(X-48). v1.6 분석은 `~/yona-convert/yona-v1.6-wiki/subsystems/auth-ldap-social.md`를 본다.

## 구현된 구성요소

| 클래스 | 역할 | 대응하는 v1.6 코드 |
|---|---|---|
| `dev.yona.security.UserPasswordService` | 비밀번호를 만들고 확인하는 유일한 입구. 새 해시는 argon2id이고 v1.6 해시도 확인한다(D-131) | `UserApp.hashedPassword`, `User.resetPassword` |
| `dev.yona.security.LegacyPasswordHasher` | v1.6 해시: 솔트 포함 SHA-256 1024회 반복 + Base64. 솔트 생성(16바이트 난수 Base64) | `UserApp.hashedPassword`, `User.getHashedStringForPassword` |
| `dev.yona.domain.user.UserRepository` | 로그인 ID(대소문자 무시) 우선, 없으면 이메일로 조회 | `User.findByLoginKey` |
| `dev.yona.security.YonaPasswordAuthenticationProvider` | 계정 상태와 패스워드를 판정하는 Spring Security 제공자(D-129) | `UserApp.loginByFormRequest` |
| `dev.yona.security.LocalAuthenticator` | 위 제공자로 인증 관리자를 만들고 결과를 `LoginResult`로 옮긴다 | `UserApp.loginByFormRequest` |

## 패스워드 해시

새로 만드는 해시(가입, 비밀번호 변경과 재설정)는 argon2id이다(D-131). v1.6 해시를 가진 사용자가 비밀번호로 로그인에 성공하면 그 자리에서 argon2id로 바꿔 저장한다. 솔트 열은 그대로 두며 argon2id에는 쓰지 않는다. 아래는 v1.6 해시를 확인하는 `LegacyPasswordHasher`의 설명이다.

Shiro의 `Sha256Hash(평문, 솔트, 1024).toBase64()`와 비트 단위로 같다. Shiro 의존성 없이 `MessageDigest`로 구현했고, 테스트(`LegacyPasswordHasherTest`)에서 Shiro 1.13.0을 참조 구현으로 불러 여러 입력의 결과가 같음을 확인한다(Shiro는 테스트에서만 쓴다).

- 첫 반복은 `SHA-256(솔트 UTF-8 바이트 + 평문 UTF-8 바이트)`, 이후 반복은 직전 해시에 `SHA-256`을 다시 적용한다.
- 솔트는 문자열의 UTF-8 바이트다. v1.6 초기 데이터의 `[B@1032a4`도 문자열 그대로 솔트가 된다.
- 비교는 상수 시간(`MessageDigest.isEqual`)으로 한다. v1.6은 `StringUtils.equals`를 썼으므로 이 부분만 더 안전하다. 동작 결과는 같다.

## 로그인 판정 순서 (`YonaPasswordAuthenticationProvider`)

1. SSO 전용 모드이면 사이트 관리자가 아닌 ID는 `SsoOnly`(D-80).
2. 로그인 ID 또는 이메일로 계정을 찾는다. 없고 LDAP도 쓰지 않으면 `InvalidCredentials`.
3. 가입 승인제(`yona.signup.require-admin-confirm`, v1.6 `signup.require.admin.confirm`)이고 계정이 LOCKED이면 패스워드를 보기 전에 `Locked`.
4. 계정이 DELETED이면 `Deleted`.
5. 패스워드가 틀리면 `InvalidCredentials`. LDAP을 쓰면 패스워드는 LDAP이 판정하고, 실패하면서 안내를 남겼으면 `InvalidWithNotice`이다.
6. 패스워드가 맞아도 LOCKED이면 `LockedAfterAuthentication`.
7. 그 외 `Success`.

없거나 삭제된 계정도 비밀번호를 한 번 계산한 뒤 거절해 응답 시간으로 가입 여부가 드러나지 않게 한다. 연달아 틀려 잠겨 있으면 판정하기 전에 `TooManyAttempts`이다(아래 "로그인 제한").

이 판정은 화면과 독립이다. 결과를 안내 문구로 바꾸는 일은 `PasswordLoginFailureHandler`가 맡는다. 삭제된 계정은 계정이 있다는 것을 알리지 않도록 `user.login.invalid`로 안내한다(usersec-F11, v1.6은 `user.deleted`).

## 현재 사용자 식별과 로그인 엔드포인트

선생님께서 "Spring Security 필터 체인"을 선택하셨다(2026-10-22). v1.6처럼 인가는 URL이 아니라 컨트롤러(`AccessControl`)에서 판단하므로 `SecurityConfig`는 모든 URL을 허용하고, 사용자 식별, 비밀번호 로그인, 요청 위조 방지와 보안 헤더만 맡는다.

| 클래스 | 역할 | 대응하는 v1.6 코드 |
|---|---|---|
| `YonaAuthenticationFilter` | 화면 요청은 세션, 로그인 유지 쿠키 순으로, 외부 API(`/-_-api` 아래)는 토큰 헤더만으로 사용자를 찾아 보안 컨텍스트에 채운다 | `UserApp.currentUser`, `getUserFromToken`, `User.findUserIfTokenExist` |
| `YonaAuthentication`, `YonaPrincipal` | 세션에 저장되는 직렬화 가능한 최소 정보(`userId`, `loginId`, `name`, 비밀번호 해시 지문) | `addUserInfoToSession`의 세션 값 |
| `CurrentUserProvider`, `CurrentUser` | 요청마다 사용자 정보를 DB에서 읽어 한 번만 캐시. 익명이면 `user == null` | `UserApp.currentUser()`, `User.anonymous` |
| `PasswordLoginFilter`, `PasswordLoginSuccessHandler`, `PasswordLoginFailureHandler` | `POST /users/login`(폼, AJAX)의 판정과 응답(D-129) | `UserApp.login`, `loginByFormRequest`, `loginByAjaxRequest` |
| `LoginController` | 입력이 빠진 `POST /users/login`(400), `GET /users/logout` | `UserApp.login`, `loginByFormRequest`, `loginByAjaxRequest`, `logout` |
| `HttpPreference` | Accept 헤더로 JSON 선호 여부 판단 | `HttpUtil.getPreferType`, `isJSONPreferred` |
| `RedirectSupport` | `303 See Other` + 일회성(flash) 메시지 | Play `redirect(...)`, `flash(...)` |

### 동작 규칙

- 폼 로그인 성공: `redirectUrl`이 이 사이트 안의 경로이면 `303`으로 이동, 없거나 밖을 가리키면 `/`(R-06). 2단계 인증을 켠 사용자는 코드 입력 화면으로 보낸다(D-69). 실패는 `/users/loginform?redirectUrl=<원래 값>`으로 돌아가며 flash `warning`에 메시지 키(`user.login.invalid`, `user.locked`, `user.login.tooMany`, `sso.error.ssoOnly`)를 담는다.
- 패스워드가 맞아도 LOCKED인 경우는 flash `warning=user.locked`와 `success=user.logout.success`를 남기고 Referer로 돌려보낸다(`LoginResult.LockedAfterAuthentication`). Referer가 없으면 `/`이다(R-03). 로그아웃도 같다.
- AJAX(`Accept`가 JSON 우선): 성공 `200 {}`(Content-Type은 v1.6처럼 `text/plain`. 2단계 인증을 켠 사용자는 `{"twoFactor":true,"securityKey":...}`), 입력 누락 `400`, 잠김 `403`, 삭제와 인증 실패 `403`(`user.login.invalid`), 연속 실패로 잠김 `429`, SSO 전용 `403`. 본문은 `{"message":"<메시지 키>"}`.
- `rememberMe=true`이면 쿠키 `yona.token=<로그인ID>:<만료 시각>:<서명>`(30일, `HttpOnly`, `SameSite=Lax`). v1.6은 `yobi.token`에 해시된 패스워드를 담았다(R-05). 요청에 이 쿠키만 있어도 사용자가 복원되며 세션에도 기록된다. 잘못된 값이거나 로그아웃으로 폐기했거나 계정이 잠기거나 삭제되었으면 쿠키를 지운다. 2단계 인증을 켠 사용자는 알려진 기기일 때만 복원된다.
- API 토큰: `Authorization: token <값>`, `Authorization: Bearer <값>`, `Yona-Token`. `/-_-api` 아래에서만 받고 이 경로는 세션과 쿠키를 보지 않는다(X-5, D-36). 세션에는 기록하지 않는다. 같은 주소에서 연달아 틀리면 `429`이다.
- 로그인 응답에는 `Cache-Control: no-cache, no-store, must-revalidate`, `Pragma: no-cache`, `Expires: 0`을 붙인다.
- 로그인 직후 사용자의 `lang`을 요청 로캘로 갱신한다.

### Spring Security 설정에서 v1.6과 달라지는 점

- CSRF 보호를 켠다(`yona.csrf-protection`, 기본 `true`, R-02). v1.6에는 없던 보호이다. 상태를 바꾸는 요청은 쿠키 `XSRF-TOKEN`과 같은 값을 헤더 `X-XSRF-TOKEN`이나 인자 `_csrf`로 보내야 하며, 검사할 요청은 `YonaCsrfMatcher`가 고른다.
- `X-Frame-Options: SAMEORIGIN`. OAuth 승인 화면(`/oauth2/consent`)만 `DENY`이다.
- 캐시 방지 헤더를 전역으로 켜지 않는다. `/assets/`까지 캐시되지 않기 때문이다.
- 로그아웃 시 세션을 무효화하지 않고 인증 정보만 지운다. 일회성 메시지(flash)가 세션에 저장되기 때문이다. Play는 flash를 세션과 별도 쿠키에 저장했다.

### 이후 구현된 부분

- 입력 누락 시 400과 함께 로그인 화면을 다시 그리는 동작: [../web/layout-and-login-page.md](../web/layout-and-login-page.md).
- LDAP 인증: [../web/ldap.md](../web/ldap.md). 소셜 로그인은 만들었다가 제거했다(X-48, [../web/social-login.md](../web/social-login.md)). HTTP Basic 인증(Git, Mercurial, SVN)은 `BasicCredentials`와 `BasicAuthResolver`가 공유하며 비밀번호 칸에는 개인용 API 토큰만 받는다(D-70).
- Play의 언어 결정 규칙: `Accept-Language`는 구현했고 `PLAY_LANG` 쿠키는 v1.6 앱이 만들지 않아 필요 없다.

## 설정 키 대응

| v1.6 키 | v2 키 | 기본값 |
|---|---|---|
| `signup.require.admin.confirm` | `yona.signup.require-admin-confirm` | false |

v1.6의 구버전 키 `signup.require.confirm`은 `yona.signup.require-confirm`이며 위 키를 설정하지 않았을 때만 쓴다.

## v1.6 결함을 그대로 재현한 부분

- 솔트나 패스워드가 비어 있는 계정으로 로그인하면 `IllegalArgumentException("Bad password or passwordSalt!")`이 발생한다(v1.6은 HTTP 500). [refactoring-backlog.md](../refactoring-backlog.md)에 올렸다.

## 초기 관리자 계정과 비밀번호

`initial-data.yml`의 관리자 해시(`5v4TVj...`)의 평문은 **`admin00`**이다. 처음에는 평문을 알 수 없다고 잘못 판단했다(`admin`, `1234`, `yona` 등만 대입해 보았다). 선생님께서 v1.6 저장소 이력에서 찾아보라고 하셔서 확인했다.

- Shiro를 적용한 커밋 `f4166b38c`(2012-09-06)가 `conf/initial-data.yml`의 `password: admin00`을 이 해시로 바꾸었다. 같은 커밋의 `hashedPassword`가 `Sha256Hash(평문, ByteSource.Util.bytes(솔트), 1024)`이므로 `LegacyPasswordHasher`와 같은 알고리즘이다.
- 솔트 `[B@1032a4`는 바이트 배열의 `toString()` 결과지만 문자열 그대로 솔트로 쓰인다. 따라서 문자열 솔트로 재현된다.
- 검증: `LegacyPasswordHasherTest`(해시 일치)와 `InitialDataLoaderTest`(`admin / admin00`으로 로그인 성공).

v1.6은 최초 기동 시 `application.secret`이 기본값이면 관리자 비밀번호를 바꾸는 화면으로 유도한다(`Global.java:249-411`). 이 흐름은 6e에서 구현했다([../web/welcome.md](../web/welcome.md)). 비밀 키를 미리 정한 서버는 관리자 비밀번호를 설정값이나 무작위 값으로 정한다([initial-data.md](initial-data.md)).

## 보안 점검 명세 (2026-12, 사후 작성)
결정: 2026-12-18 선생님이 점검의 높음 8건과 중간 항목을 TDD로 고치라고 하셨다(D-152). 항목마다 v1.6 원본을 먼저 읽어 정상 동작인지 결함인지 판정했고 근거는 `decisions.md`의 A-행에 있다. 이 절은 고친 뒤의 동작을 표로 고정한다.

### 세션 유지 (M-3, A-653)
| 상황 | 결과 | 시험 |
|---|---|---|
| 비밀번호를 바꾼다 | 열려 있던 다른 세션은 요청 때 비밀번호 해시 지문(`PasswordStamp`)이 달라 무효가 된다. 배포 직후 기존 세션은 지문이 없어 한 번 다시 로그인한다 | `RememberMeAuthenticationTest` `비밀번호를 바꾸면 이미 열려 있던 다른 세션도 무효가 된다` |
| 로그아웃한다 | 쓰던 로그인 유지 쿠키를 `attempt_record`(v2 추가 표)에 폐기로 남겨 다시 쓰지 못한다. 같은 초의 재로그인은 쿠키 값이 같아질 수 있다 | `로그아웃하면 쓰던 로그인 유지 쿠키는 서버에서도 폐기되어...` |

### 로그인 제한 (M-4, A-654, A-663)
시도를 비밀번호나 코드를 확인하기 **전에** 예약한다(`AttemptStore.reserve`, 행 잠금). 한도(5)를 넘는 시도는 확인 없이 거절하고 15분 잠근다. 2단계 코드, 기기 코드, 비밀번호 변경의 현재 비밀번호에도 적용하며, 이 셋은 5번째 오답에서 바로 잠근다(`settleFailure`). 비밀번호 로그인과 비밀번호 재설정 메일 요청(키 `password-reset:u<사용자 번호>`)은 여섯 번째 시도를 거절할 때부터 잠근다. 키 입력은 200자로 자른다. 새 키를 동시에 처음 만들 때는 새 행을 `persist`로 넣어 중복 키 오류를 `retrying`이 다시 시도한다(병합이 횟수를 덮어쓰던 경쟁 결함, A-663). 시험은 `AttemptLimiterStoreTest` 두 건과 로그인, 2단계, 기기 인증 시험이다. 마지막 시도로부터 15분이 지난 횟수는 잊는다. 한계: IP 단위 제한과 횟수 행의 청소는 하지 않는다. 로그아웃으로 폐기한 쿠키의 행은 만료되면 하루에 한 번 지운다(`RevokedCookiePurger`).

### 비밀 파일 권한 (M-11, A-658)
`config/secret.properties`와 SSH 중계 내부 비밀 값은 `PrivateFiles.write`로 쓴다. 임시 파일을 처음부터 `rw-------`로 만들어 쓴 뒤 옮기므로 쓰는 동안에도 다른 계정이 읽지 못하고, 느슨한 권한의 기존 파일은 교체되며 좁아진다. `.gitignore`에 `/config/`, `/data/`를 더했다. 시험은 `PrivateFilesTest`(2건).
