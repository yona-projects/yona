---
title: 계정 설정과 첨부 올리기
type: web
sources: [app/controllers/UserApp.java:582-626, 877-1007, 1035-1142, app/views/user/edit*.scala.html, app/views/user/partial_edit_tabmenu.scala.html, app/controllers/AttachmentApp.java:60-130, 174-279, app/models/Attachment.java:440-484, app/models/Email.java]
updated: 2026-12-29
---

# 계정 설정

모두 로그인해야 한다(안내 `user.login.alert`와 함께 로그인 화면으로). 화면은 `siteLayout(로그인ID, USER)`이고 v1.6의 위쪽 탭 대신 왼쪽 사이드바(`user/partial-edit-tabmenu`)에 항목이 있다: 프로필, 비밀번호, 이메일, 연결된 계정, 알림, 토큰, SSH 키, GPG 키, 2단계 인증, 보안 기록, OAuth 앱(기능을 켠 사이트만). v1.6에 없던 항목은 [../ui-contract/user-security.md](../ui-contract/user-security.md)를 본다. 알 수 없는 항목의 주소는 `404`이다(R-162).

## 프로필 (`GET /user/editform`, `POST /user/edit`)

- 화면: 아이디(읽기 전용), 이름, 이메일(`type=email`), 아바타 영역(파일 선택, 자르기 대화상자), 최근 방문 목록 초기화 버튼. 아바타 폼은 이름과 이메일을 숨은 값으로 가진다. 스크립트 `user.Setting`이 아바타를 `/files`로 올린 뒤 `avatarId`를 담아 `POST /user/edit`로 저장한다.
- 저장: 이메일이 비었으면 `user.wrongEmail.alert`, 바꾸는 이메일을 다른 곳에서 쓰고 있으면 `user.email.duplicate`로 `400`(안내와 함께 편집 화면). 이메일 **형식**도 검사한다(v1.6 `@Constraints.Email`, 틀리면 같은 `user.wrongEmail.alert`와 `400`; 2026-10-27 정정). v1.6은 저장에 성공하면 서버 캐시(`CacheStore.yonaUsers`)를 고쳤지만 v2에는 그 캐시가 없다. 이름은 서식 태그만 남기고 정화한다. 성공하면 `303`으로 `/로그인ID?daysAgo=14&selected=projects`.
- 아바타: `avatarId`의 첨부가 이미지일 때만 바꾼다. 이전 아바타는 지운다. 1,024,000바이트를 넘으면 `user.avatar.fileSizeAlert`, 본인이 올린 첨부가 아니면 `user.avatar.uploadError`로 `400`이고 이름과 이메일도 저장하지 않는다(R-21. v1.6은 둘 다 그대로 옮겼다).
- **새 이메일은 확인 메일의 링크에서 확인을 누른 뒤에 대표 이메일이 된다**(D-165, v1.6은 바로 바꿨다). 저장하면 인증 전 보조 이메일로 추가하고 확인 메일을 보내며 안내 `user.email.changeRequested`를 보인다. 확인을 기다리는 주소를 다시 적으면 새 링크를 보내고 앞의 링크는 쓸 수 없다. 이미 인증한 자기 보조 이메일, 연결된 SSO가 확인한 주소, 대소문자만 다른 주소는 바로 바꾼다. 메일 서버가 없으면 `user.email.cannotConfirm`으로 `400`이고 아무것도 저장하지 않는다. 다른 주소로 다시 바꾸면 앞서 보낸 링크는 쓸 수 없다. 이메일 설정에서 확인 메일을 다시 보내도 링크를 열면 대표 이메일이 된다.
- 새 이메일이 다른 사용자의 인증 전 보조 이메일과 같으면 그 행을 지운다.

## 비밀번호 (`GET /user/editform/password`, `POST /user/resetPassword`)

현재 비밀번호, 새 비밀번호, 확인 입력란과 "비밀번호 재설정 메일" 링크. 현재 비밀번호가 맞으면 소금은 그대로 두고 해시를 argon2id로 바꾼 뒤(D-131) **로그아웃시키고** 안내 `user.loginWithNewPassword`와 함께 `303` 로그인 화면으로 보낸다. 틀리면 `user.wrongPassword.alert`로 `400`(프로필 화면), 연달아 다섯 번 틀리면 15분 동안 `user.wrongPassword.tooMany`로 `429`이다. 확인 입력이 다르거나(usersec-F2) 새 비밀번호가 비밀번호 정책(`PasswordPolicy`, A-465)에 맞지 않아도 `400`이다. v1.6은 확인 입력을 서버에서 보지 않았고 빈 비밀번호도 받았다.

## 토큰 (`GET|POST /user/editform/token`)

v1.6은 사용자마다 토큰 하나를 만들어 보여 주고 `token_reset`으로 다시 만들었다. v2는 이름, 범위, 만료를 정해 여러 개를 만드는 개인용 API 토큰으로 바꿨다(X-5, D-36). `token_reset` 주소는 없다.

| 요청 | 동작 |
|---|---|
| `GET /user/editform/token` | 토큰 목록(이름, 접두사, 범위, 만든 시각, 마지막 사용, 만료) |
| `GET /user/editform/token/new`, `POST /user/token` | 만들기. 원문(`yona_pat_` + 40자)은 만든 응답에서 한 번만 보인다. 입력 오류는 `400` |
| `GET /user/editform/token/:id`, `POST /user/token/:id` | 이름과 범위 고치기 |
| `POST /user/token/:id/regenerate`, `POST /user/token/:id/delete` | 다시 만들기(옛 값은 바로 무효), 지우기. 없거나 남의 토큰은 `404` |

토큰은 해시로 저장하고, 외부 API(`/-_-api` 아래)와 Git, Mercurial, Subversion의 HTTP 인증에 쓴다. v1.6에서 옮긴 토큰(44자)도 그대로 쓸 수 있다.

## 방문 목록 (`POST /user/resetVisitedList`)

최근 방문 프로젝트 기록을 지우고 `303` `/user/editform`(안내 `userinfo.reset.visited.project.list.done`).

## 이메일 (`GET /user/editform/emails`와 보조 이메일 관리)

대표 이메일과 보조 이메일 목록(아바타는 Gravatar 40px). 각 줄에 삭제 버튼과, 인증된 이메일이면 "대표로 지정", 아니면 "확인 메일 보내기" 버튼.

| 요청 | 동작 |
|---|---|
| `POST /user/email` | 비었으면 `error.required`, 형식이 틀리면 `error.email`로 안내 후 `303` `/user/editform`. 로그인하지 않았으면 `403`(찾을 수 없음 화면). 다른 곳에서 쓰는 이메일(대표 이메일, 인증된 보조 이메일)이거나 내 보조 이메일이면 중복 안내. 아니면 인증 전 상태로 추가 |
| `DELETE /user/email/delete/:id` | 본인(또는 사이트 관리자)만. 지우고 `303` |
| `PUT /user/email/setAsMain/:id` | 본인만. 보조 이메일을 대표로 올리고, 이전 대표 이메일을 보조 이메일로 내린다. 이전 주소는 연결된 SSO가 확인한 것이면 인증됨, 아니면 인증 전이다. 인증 전 이메일은 올릴 수 없고(`403`, A-652), 다른 사용자가 대표 이메일로 쓰는 주소는 `user.email.duplicate`로 안내한다 |
| `POST /user/email/sendValidationEmail/:id` | 본인(또는 사이트 관리자)만. 숫자 50자 토큰을 만들고 확인 메일 요청을 이벤트로 알린다(`EmailValidationRequestedEvent`, A-30). 안내는 `user.email.validationSent`이고, 메일 서버가 없으면 보내지 않고 `user.email.cannotConfirm`이다 |
| `GET /user/email/confirm/:id/:token` | 어느 계정에 어떤 주소를 확인하는지와 확인 단추를 보인다. 아무것도 바꾸지 않는다(D-166, v1.6은 여는 것만으로 확인했다). 쓸 수 없는 링크이면 `403` |
| `POST /user/email/confirm/:id/:token` | 확인 단추이다. 토큰이 맞으면 인증 처리하고, 프로필에서 바꾼 이메일의 링크이면 대표 이메일로도 올리고(D-165), **그 이메일의 사용자로 로그인**시킨 뒤 `303` `/user/editform`. SSO 전용 모드에서 사이트 관리자가 아니면 확인만 하고 로그인 화면으로 보낸다(D-80). 틀리거나 없으면 `403`(찾을 수 없음 화면) |

`(email, valid)` 조합이 유일하므로 다른 사용자가 같은 주소를 인증 전 상태로 갖고 있으면 그 행을 지우고 추가한다. v1.6은 DB 오류(500)가 났다.

### 이메일 확인 링크의 명세 (M-2, A-664, 선생님 결정 2026-12-18, 사후 작성)
결정: 링크를 한 번만 쓰게 하고 24시간 안에만 열리게 한다. 확인하면 로그인되는 v1.6 흐름과 2단계 인증 분기는 유지한다(권장안 수용). 2026-12-29부터는 링크를 열면 확인 화면이 나오고 단추를 눌러야 아래의 처리를 한다(D-166). 거절하는 경우는 화면을 열 때와 단추를 누를 때가 같다. 시험은 `EmailSettingsTest`가 고정한다.

| 상황 | 결과 | 시험 |
|---|---|---|
| 토큰이 맞고 발급 24시간 안이며 아직 인증 전 | 인증하고 그 사용자로 로그인, `303 /user/editform`(2단계 인증 사용자는 코드 확인 뒤) | `확인 단추를 누르면 인증되고 그 사용자로 로그인된다`, `...2단계 인증을 켰으면...` |
| 이미 인증된 이메일의 링크를 다시 연다 | `403`, 로그인하지 않는다 | `이미 쓴 인증 링크는 다시 열 수 없다` |
| 발급한 지 24시간이 지났다(23시간은 유효) | `403`, 이메일은 인증 전 그대로 | `발급한 지 24시간이 지난 인증 링크는 열 수 없다` |
| 토큰이 틀렸거나 이메일이 없다 | `403` | `토큰이 틀리거나 없는 이메일이면 403이다` |
| 확인 메일을 다시 요청한다 | 새 시각이 담긴 토큰으로 바뀐다(이전 링크는 더 쓰지 못한다) | `확인 메일을 다시 요청하면 새 시각이 담긴 토큰이...` |
| 이 변경 전이나 v1.6이 만든 토큰(v1.6의 토큰은 같은 50자리지만 앞자리가 시각이 아닌 난수이다) | 만료로 보아 `403`, 다시 요청해야 한다 | `v1_6이 만든 확인 토큰은 대표 이메일로 올리는 링크로 잘못 읽지 않는다` |

토큰 형식: 50자리 숫자이고 앞 10자리는 발급 시각(에폭 초), 뒤 40자리는 난수이다. 확인한 뒤 대표 이메일로도 올릴 링크(D-165)는 발급 시각에 5,000,000,000을 더해 적는다. 이메일 표에 발급 시각 열을 더할 수 없어(v1.6 표와 같아야 한다) 토큰 안에 담았다. 시계 오차는 미래 5분까지 허용한다. 유효 시간은 `AccountService.TOKEN_VALID`(24시간)이다.

## 사용자 검색 (`GET /users?query=`)

구성원 추가 입력란의 자동 완성이 쓴다. 로그인해야 하고(보안 점검 M-7, v1.6은 익명도 받았다) 게스트는 `403`이다. 요청의 `Referer` 경로(쿼리와 해시 제외)가 `members`로 끝나고 JSON을 받겠다고 한 요청에만 답하고 아니면 `406`. 검색어가 비면 `[]`. 로그인 ID나 이름에 검색어가 들어 있는(대소문자 무시) 삭제되지 않은 사용자를 최대 10명 돌려주고, 더 있으면 `Content-Range: items 10/전체`를 붙인다. 항목은 `{"info": "<img class='mention_image' ...><b class='mention_name'>이름</b><span class='mention_username'> @아이디</span>", "loginId": ...}`이다(이름과 아이디는 HTML 이스케이프한다). 프로젝트와 조직의 구성원 화면은 이 주소(`/users`)를 `sActionURL`로 받는다. 기본 로그인 페이지 지정(`POST /user/defultLoginPage`)은 홈 화면 문서([home-page.md](home-page.md))에 있다.

## 알림 탭

`GET /user/editform/notifications`는 구독한 프로젝트마다 이벤트 종류별 알림 스위치를 보여 준다([../subsystems/notifications.md](../subsystems/notifications.md)). 읽기 권한을 잃은 프로젝트는 뺀다(A-673).

# 첨부 올리기와 정리 (`AttachmentController`)

- `POST /files` (필드 `filePath`): 로그인한 사용자가 올리면(토큰은 `POST /-_-api/v1/files`로만 받는다, D-36) 그 사용자의 임시 첨부(컨테이너 `USER`)로 저장한다. 파일 이름은 NFC로 정규화한다. 새로 만들면 `201`, 같은 첨부가 이미 있으면 `200`. 헤더 `Location: /files/id`, `Vary: Accept`, 본문은 JSON `{id, mimeType, name, url, size}`(모두 문자열)이고 JSON을 받을 수 없는 클라이언트에는 `Content-Type: text/html`로 알린다. 파일이 없으면 `400`, 익명이면 `403`, 최대 크기(`yona.max-file-size`)를 넘으면 `413`. 폼의 `authorEmail`(못 찾으면 `authorLoginId`)로 다른 사용자 명의로 올리는 것은 사이트 관리자만 되고 그 밖의 사용자가 보낸 값은 무시한다(A-460). 소유자 아이디는 명의가 아니라 요청한 로그인 사용자이다(v1.6 `findUploader`, A-31 철회, A-168). 필드는 `HashMap` 순서(`size, name, id, mimeType, url`)로 나가고, 파일 이름은 역슬래시 앞만 떼며 255자를 넘으면 확장자를 남기고 줄인다.
- `GET /files?containerType=&containerId=`: 컨테이너의 첨부 목록 JSON `{"attachments": [...]}`. 하나라도 읽을 수 없으면 `403`. 파라미터가 없으면 `{}`.
- `POST /files/:id` (멀티파트이면 `_method=delete` 필요): `DELETE` 권한이 있으면 지운다. 같은 해시를 쓰는 첨부가 남아 있으면 "원본 파일은 남아 있다" 문구, 아니면 "모두 지웠다" 문구. 없는 첨부 `404`, 권한 없음 `403`, `_method` 오류 `400`.
- **임시 첨부 정리**(`TemporaryFileCleaner`): 서버가 뜬 뒤 보관 기간(`yona.temporary-files-keep-up-time`, 기본 하루)이 지나면 처음 실행하고 같은 주기로 반복한다. `createdDate < (오늘 0시 - 보관 기간)`인 임시 첨부를 지운다. v1.6은 부등호가 반대(`>=`)라 **오래된 것이 아니라 최근 보관 기간 안에 올린** 임시 첨부를 지웠고 v2에서 고쳤다(R-20).

## 검증

`ProfileEditTest` 39건, `EmailSettingsTest` 29건, `AttachmentUploadTest` 26건, `UserApiTest` 10건.

## 보안 점검 명세 (2026-12, 사후 작성)
결정: 2026-12-18 선생님이 점검의 높음 8건과 중간 항목을 TDD로 고치라고 하셨다(D-152). 항목마다 v1.6 원본을 먼저 읽어 정상 동작인지 결함인지 판정했고 근거는 `decisions.md`의 A-행에 있다. 이 절은 고친 뒤의 동작을 표로 고정한다.

### 대표 이메일 바꾸기 (M-1, A-652, D-165)
프로필에서 바꾼 주소도 확인 메일을 거친다(D-165). 인증된 보조 이메일만 대표 이메일로 바꿀 수 있다. 인증 전이면 `403`이다(v1.6 화면은 인증된 이메일에만 버튼을 보였고 서버는 막지 않았다). 시험은 `EmailSettingsTest` `인증 전 이메일은 대표 이메일로 바꿀 수 없다`. 고치지 않은 것: 이메일 인증을 끈 사이트의 가입, SAML의 `emailVerified` 고정 `true`.
