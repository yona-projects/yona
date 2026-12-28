---
title: LDAP 인증
type: web
sources: [app/utils/LdapService.java, app/models/support/LdapUser.java, app/controllers/UserApp.java:154-345,1144-1226, app/utils/BasicAuthAction.java:90-111, conf/application.conf.default:366-396]
updated: 2026-12-29
---

# LDAP 인증

코드: `domain/ldap/Ldap.kt`(`LdapUser`, `LdapDirectory`, `LdapQueries`, `SpringLdapDirectory`, `DynamicLdapDirectory`), `LdapSettings`(화면에서 저장한 설정), `LdapAuthService`(로컬 사용자와 맞추기), `security/LocalAuthenticator`와 `YonaPasswordAuthenticationProvider`(로그인 판정에 연결), `web/user/PasswordLoginFilter`(로그인 요청). 처음에는 JNDI로 만들었고(D-24, A-96) 지금은 스프링 시큐리티 LDAP을 쓴다(X-43, D-132, D-133). 결함은 R-60이다.

## 설정

**관리자 화면이 우선한다(D-82, 2026-11-03).** 사이트 관리의 "SSO" 화면의 LDAP 탭에서 설정하고(테이블 `ldap_settings`, 한 행), 화면에서 한 번도 저장하지 않았으면 아래 설정 파일 값을 그대로 쓴다(v1.6에서 올라온 사이트가 끊기지 않게). 저장하면 그 뒤로는 화면 값이 이기고 파일 값은 쓰이지 않는다. 연결 확인(저장한 설정으로 접속)과 감사 기록(`site.sso_changed`, `details.protocol`이 `ldap`)이 있다. 사용자의 비밀번호는 저장하지 않는다. 조회용 계정(D-133, 선택)을 적으면 그 비밀번호만 암호화해 저장하고 화면에 다시 보이지 않는다. 이 변경은 v1.6의 설정 파일 계약을 바꾸는 것이므로 [differences-from-v16.md](../architecture/differences-from-v16.md)에 적었다.

### 설정 파일 (`yona.ldap.*`, 화면에서 저장하기 전의 값)
| 키 | v1.6 | 기본 |
|---|---|---|
| `enabled` | `application.use.ldap.login.supoort`(오타가 실제 키) | `false` |
| `host`, `port` | `ldap.host`, `ldap.port` | `ldap.forumsys.com`, `389` |
| `base-dn` | `ldap.baseDN` | `ou=scientists,dc=example,dc=com` |
| `distinguished-name-postfix` | `ldap.distinguishedNamePostfix` | `OU=user,DC=abc,DC=com` |
| `login-property`, `display-name-property`, `user-name-property`, `email-property` | `ldap.loginProperty` 등 | `sAMAccountName`, `displayName`, `CN`, `mail` |
| `use-email-base-login`, `fallback-to-local-login`, `english-name-attribute-name` | `ldap.options.*` | `false`, `false`, `givenName` |
| `bind-dn`, `bind-password` | 없음(D-133) | 빈 값(익명으로 찾는다) |
| `protocol` | 없음 | 비우면 `yona.protocol`을 쓴다(R-60-1) |
| `yona.protocol` | 최상위 `protocol` | `ldap` (R-60) |

## 인증
1. 조회용 계정(`bind-dn`)이 있으면 그 계정으로, 없으면 익명으로 `baseDn` 아래에서 `(속성=이름)`을 검색해 사용자의 DN을 찾는다(D-133). 이름에 `@`가 있으면 이메일 속성, 아니면 로그인 속성이다. 둘 이상이면 실패이다.
2. 찾은 DN과 입력한 비밀번호로 바인드하고 그 연결로 사용자의 속성을 읽는다.
3. 조회용 계정이 없고 익명 검색이 막혔거나 사용자를 찾지 못했으면 v1.6 방식으로 되돌아간다. 이름에 `@`가 있으면 그대로, 없으면 `<userNameProperty>=<이름>,<postfix>`를 주체로 바인드한 뒤 그 연결로 같은 검색을 하고, 결과가 정확히 하나일 때만 사용자로 본다. 조회용 계정이 있으면 되돌아가지 않는다.
4. 연결, 읽기, 검색의 제한 시간은 각각 5초이고, 검색 조건과 DN에 넣는 입력은 이스케이프한다(R-60-2, R-60-10).
5. 속성: 표시 이름, 이메일, 로그인 이름, `department`, (설정하면) 영문 이름.

## 로컬 사용자와 맞추기 (`LdapAuthService`)
- `use-email-base-login`이면 입력한 로그인 ID로 찾은 로컬 사용자의 LDAP 이메일(연결에 적어 둔 것)로 바꿔 인증하고, 없거나 거부되면 대표 이메일로 인증한다. 둘 다 없으면 입력한 값 그대로이다.
- 앞서 남긴 연결(`linked_account`의 `ldap`. LDAP 로그인 ID와 그때의 LDAP 이메일)이 모두 같은 계정, 이메일이 같은 계정, 이메일 없이 남긴 연결의 계정 차례로 로컬 사용자를 찾는다. 이메일로 찾았으면 연결을 남긴다. 그래서 대표 이메일을 바꾼 사용자도 같은 계정으로 로그인하고, 로그인 ID를 물려받은 다른 사람은 앞사람의 계정에 들어가지 않는다(이메일 없이 남긴 연결은 예외이다. A-759의 한계). 이메일이 적힌 연결이 있는데 LDAP이 이메일을 주지 않으면 거절하고 서버 로그에 경고를 남긴다. 있으면 이름(`이름 [부서]`)과 영문 이름을 고친다. 로컬 비밀번호는 바꾸지 않는다(v1.6은 입력한 비밀번호가 로컬과 다르면 바꿨다, R-60-8, A-372). 그래서 LDAP이 내려갔을 때의 폴백은 처음 만들 때 정해진 로컬 비밀번호만 받는다. 없으면 입력한 비밀번호로 새로 만든다. 로그인 ID는 LDAP 로그인 ID이고, 비었거나 이메일 기반 로그인이면 이메일 앞부분(겹치면 `-yona` 또는 숫자 이어 붙이기)이다. 가입 승인제나 이메일 인증으로 잠기면 안내 `user.signup.requested`를 남기고 로그인시키지 않는다.
- 연결하지 못하면(`CommunicationException`) 폴백이 켜져 있을 때 로컬 비밀번호로 다시 시도한다. 이메일 기반 로그인에서 두 이메일로 차례로 인증할 때는, 첫 번째에 LDAP이 거부하거나 없는 사용자라고 답했으면 두 번째에서 연결이 끊겨도 폴백하지 않는다(A-759). 인증에 실패하거나(`AuthenticationException`) LDAP에서 사용자를 찾지 못하면 안내 `user.login.invalid`를 남기고 폴백하지 않는다(보안 점검 M-5, A-665). v1.6은 이 두 경우에도 폴백해서 LDAP에서 해지되거나 비밀번호를 바꾼 사용자가 로컬에 남은 옛 비밀번호로 계속 로그인했다. 그 밖의 오류는 실패이다.

## 로컬 폴백의 명세 (M-5, A-665, 선생님 결정 2026-12-18, 사후 작성)
결정: 폴백은 LDAP 서버에 연결하지 못했을 때만 한다(선택지 1). LDAP 연동 계정을 구분하는 방식(열 추가, 별도 표)은 만들지 않는다. 시험은 `LdapAuthServiceTest`가 고정한다.

| LDAP 결과 | 폴백 설정이 켜져 있을 때 | 안내(flash) | 시험 |
|---|---|---|---|
| 인증 성공 | 로컬 사용자를 만들거나 맞춘다(폴백 아님) | 없음 | 처음 로그인하면..., 같은 이메일의 사용자가 있으면... |
| 연결하지 못함(`CommunicationException`) | 로컬 비밀번호로 확인한다(활성 계정만, 로그인 ID나 이메일) | 성공하면 없음 | `통신 오류이면 로컬 비밀번호로 다시 시도한다`, `로컬 폴백은 활성이 아닌 계정은...` |
| 첫 이메일에 LDAP이 답한 뒤 두 번째에서 연결하지 못함(이메일 기반 로그인) | **폴백하지 않는다**, 로그인 실패. 서버 로그에 연결 오류를 남긴다 | `user.login.invalid` | `LdapEmailLoginTest`의 `앞 이메일을 LDAP이 거부했으면...`, `앞 이메일의 사용자가 LDAP에 없다고...` |
| 인증 거부(`AuthenticationException`) | **폴백하지 않는다**, 로그인 실패 | `user.login.invalid` | `LDAP이 인증을 거부하면 로컬 비밀번호가 맞아도 폴백하지 않는다` |
| 바인드는 됐으나 사용자를 찾지 못함 | **폴백하지 않는다**, 로그인 실패 | `user.login.invalid` | `LDAP에서 사용자를 찾지 못해도 로컬 비밀번호로 폴백하지 않는다` |
| 그 밖의 이름 오류(`NamingException`) | 폴백하지 않는다 | 없음 | `그 밖의 이름 오류는 실패이고 폴백하지 않는다` |

폴백 설정이 꺼져 있으면 어느 경우에도 폴백하지 않는다. 설정 화면의 안내 문구(`site.sso.ldap.fallback`, `.help`)는 5개 언어 모두 "연결하지 못할 때만"으로 맞췄다.

**알려진 한계(선생님이 수용)**: LDAP 서버가 정상이면 LDAP에 없는 로컬 전용 계정(예: `admin`)은 로그인되지 않는다. 이런 사이트는 그 계정을 LDAP에도 두거나 LDAP 장애 때에만 로컬로 들어간다. 로컬 사용자 행에는 LDAP 연동 표시가 없다(v1.6 표와 같다). 연동 계정을 구분하는 방식은 필요해지면 별도 항목으로 다룬다.

## 로그인 판정과 Git 기본 인증
LDAP을 켜면 `YonaPasswordAuthenticationProvider`는 계정이 없어도 LDAP 인증을 시도한다(계정 잠김/삭제 확인은 계정이 있을 때만). 결과의 안내는 로그인 화면 이동에 함께 실린다. Git HTTP 기본 인증은 토큰만 받으므로(D-70) LDAP으로 확인하지 않는다. v1.6은 기본 인증의 비밀번호도 LDAP으로 확인했다.

## SSO 전용 모드
v1.6의 소셜 로그인 전용 모드(`UserApp.login`이 안내 `app.warn.support.social.login.only`와 함께 홈 화면을 200으로 그림)는 소셜 로그인과 함께 없앴다(X-48). 대신 SSO 전용 모드(D-80)를 켜면 LDAP을 쓰더라도 사이트 관리자만 비밀번호로 로그인할 수 있고, 그 밖의 ID는 비밀번호를 확인하기 전에 거절한다.
