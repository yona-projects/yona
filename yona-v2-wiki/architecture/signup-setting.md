---
title: 회원 가입 허용 설정 명세
type: spec
sources: [../decisions.md, enterprise-sso.md, differences-from-v16.md]
updated: 2026-12-27
---

# 회원 가입 허용 설정 명세 (D-157)

사이트 관리자가 방문자의 회원 가입을 켜고 끄는 설정이다. v1.6에는 없는 추가 항목이며, 결정 배경과 선택지는 `decisions.md` D-157에 있다.

## 1. 용어

| 용어 | 뜻 |
|---|---|
| 가입 허용 | 관리자가 저장한 설정 값(`signupEnabled`) |
| 가입 가능 | 지금 실제로 가입할 수 있는지(`signupOpen`). 화면과 서버는 모두 이 값으로 판단한다 |

## 2. 판단 규칙

| 가입 허용 | SSO 전용 모드 | 가입 가능 |
|---|---|---|
| 켬(기본) | 끔 | 예 |
| 켬 | 켬 | 아니요 |
| 끔 | 끔 | 아니요 |
| 끔 | 켬 | 아니요 |

SSO 전용 모드를 켜도 저장된 "가입 허용" 값은 바뀌지 않는다. 모드를 끄면 저장된 값이 다시 적용된다.

## 3. 저장

- 테이블은 기존 `site_setting`이다. 스키마를 바꾸지 않는다.
- 키는 `security.signup-enabled`이고 값은 `true` 또는 `false`이다.
- 행이 없으면 허용으로 본다. 업그레이드한 서버는 저장하기 전까지 v1.6과 같이 동작한다. `true`가 아닌 값은 끔으로 본다.
- 서버를 다시 시작하지 않아도 다음 요청부터 적용된다.
- 화면은 이 값과 SSO 전용 모드를 질의 한 번으로 함께 읽는다(`signInPolicy`). 로그인 창이 방문자의 모든 화면에 들어가므로 따로 읽으면 화면마다 질의가 는다. `QueryCountTest`가 상한을 지킨다.

## 4. 관리 화면

- 위치는 사이트 관리의 "보안"(`GET /sites/security`)이고, 2단계 인증과 OAuth 앱 영역 사이에 있다.
- 체크박스 하나("회원 가입 허용")와 저장 단추가 있으며, 이 영역만 저장한다.
- SSO 전용 모드가 켜져 있으면 설정과 상관없이 가입을 막는다는 안내를 보인다.

| 항목 | 내용 |
|---|---|
| 요청 | `POST /sites/security/signup` |
| 입력 | `enabled`. `true`이면 켜고, 없거나 다른 값이면 끈다 |
| 성공 | `/sites/security`로 돌아가 "보안 설정을 저장했습니다."를 보인다 |
| 권한 | 사이트 관리자만 바꾼다. 아니면 `403`이고 값은 그대로이다 |

## 5. 가입할 수 없을 때의 동작

### 5-1. 화면

다음 가입 단추와 링크를 그리지 않는다. 옆에 있던 구분선도 함께 없앤다. 로그인 단추와 비밀번호 재설정은 그대로이다.

| 위치 | 템플릿 |
|---|---|
| 상단 바 오른쪽 | `common/usermenu.html` |
| 첫 화면의 소개 영역 | `index/partial-intro.html` |
| 로그인 창 | `common/login-dialog.html` |

### 5-2. 서버

| 요청 | 가입 가능 | 가입 불가 |
|---|---|---|
| `GET /users/signupform` | 가입 화면(`200`) | `403`과 안내 화면 |
| `POST /users/signup` | 가입 처리 | `403`과 안내 화면. 입력을 검사하기 전에 거절하며 계정과 로그인 세션을 만들지 않는다 |

- 안내 문구는 `user.signup.closed`("이 사이트는 회원 가입을 받지 않습니다. 계정이 필요하면 사이트 관리자에게 문의하십시오.")이다.
- 로그인한 사용자가 가입 화면을 열면 이 설정과 상관없이 첫 화면으로 보낸다.

## 6. 영향이 없는 것

- 관리자 API로 만드는 계정
- LDAP나 SSO로 처음 로그인할 때 자동으로 생기는 계정. 자동 생성은 각 로그인 방식의 설정과 규칙을 따른다(SSO 전용 모드에서는 LDAP 로그인 자체가 막힌다)
- 이미 있는 계정의 로그인, 승인 대기, 이메일 인증(`GET /verify/{loginId}/{verificationCode}`)
- 아이디와 이메일의 사용 여부 확인(`GET /user/isUsed`, `GET /user/isEmailExist`)
- 비로그인 접근(`yona.allows-anonymous-access`)과 프로젝트의 공개 범위

가입 승인제와 허용 이메일 도메인은 가입할 수 있을 때 v1.6과 같이 적용된다.

## 7. 감사 기록

값이 바뀔 때만 `site.signup_enabled_changed`를 남긴다. 대상 종류는 `site`이고 상세에 이전 값(`from`)과 새 값(`to`)을 적는다. 거절한 가입 요청은 감사 기록에 남기지 않는다.

## 8. 메시지

영어, 한국어, 일본어, 러시아어, 우즈베크어 번들에 같은 키를 둔다: `site.security.signup`, `.description`, `.enabled`, `.enabled.help`, `.ssoOnly`, `user.signup.closed`. SSO 전용 모드의 설명(`site.sso.only.help`)에도 가입을 막는다고 적는다.

## 9. 구현과 시험

| 구분 | 위치 |
|---|---|
| 설정 읽기와 쓰기, 가입 가능 판단 | `domain/site/SiteSettingService` |
| 화면에 넘기는 값(`ssoLogin.signupOpen`) | `sso/SsoLoginOptions` |
| 관리 화면 | `web/site/SiteSecurityController`, `templates/site/security.html` |
| 가입 거절 | `web/user/SignupController` |

`SiteSignupSettingTest`가 다음을 검증한다.

1. 기본값은 허용이고 단추 세 곳과 가입이 동작한다.
2. 끄면 단추가 모두 사라지고, 가입 화면과 가입 요청이 `403`이며, 계정과 로그인이 생기지 않는다.
3. SSO 전용 모드에서는 허용으로 두어도 2와 같다.
4. 관리자만 바꿀 수 있고, 바꾸면 감사 기록이 한 건 남는다.
