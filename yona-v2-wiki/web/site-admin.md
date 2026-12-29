---
title: 사이트 관리 (틀과 사용자 관리)
type: web
sources: [app/controllers/SiteApp.java:74-276, app/utils/SiteManagerAuthAction.java, app/views/site/siteMngLayout.scala.html, app/views/site/userList.scala.html, app/models/User.java:399-433, 694-720, app/models/Project.java:246-258, app/controllers/UserApp.java:1338-1362]
updated: 2026-12-29
---

# 사이트 관리

코드: `web/access/SiteManagerOnly`(애너테이션과 인터셉터), `domain/site/SiteUserService`, `web/site/SiteUserController`. 템플릿은 `layout/site-mng-layout`, `site/user-list`. 이 문서는 틀, 사용자 관리, 프로젝트·게시글·이슈 목록, 메일, 업데이트와 진단, 데이터 화면을 다룬다. v1.6에 없던 감사 로그, 보안, SSO, OAuth 앱, Git LFS 화면은 [../ui-contract/site-settings.md](../ui-contract/site-settings.md)와 [../ui-contract/site.md](../ui-contract/site.md)에 있다. 데이터 내보내기와 가져오기는 [../subsystems/data-exchange.md](../subsystems/data-exchange.md)에 있다. 코드는 `domain/site/SiteContentService`, `web/site/SiteContentController`와 템플릿 `site/project-list`, `post-list`, `issue-list`가 더해졌다.

## 접근

`@SiteManagerOnly`(v1.6 `@With(SiteManagerAuthAction)`)가 붙은 요청은 사이트 관리자가 아니면 `error.auth.unauthorized.waringMessage`를 담은 403 화면이다. 이 검사가 로그인 검사(`@AnonymousCheck`)보다 먼저라 익명도 로그인 폼이 아니라 403을 받는다(v1.6의 `@With` 순서와 같다). v1.6에 있던 액션 안의 재검사(세션 `loginId`로 다시 묻기)는 만들지 않았다(A-89).

## 틀 (`siteMngLayout`)

사이트 레이아웃(`SITE_SETTING` 메뉴) 안에 제목줄(`site.sidebar`)과 왼쪽 사이드바(`ShellNav.siteAdmin`의 14항목: 사용자, 프로젝트, 이슈, 게시글, 메일 보내기, 대량 메일, 업데이트(알림 배지), 진단, 데이터, 감사 로그, 보안, SSO, OAuth 앱, Git LFS)가 있다. 활성 항목은 현재 요청 경로와 같거나 그 상위인 항목이다. v1.6은 여덟 항목이었고 데이터 화면이 사이드바에 없었다.

## 사용자 목록 (`GET /sites/userList`)

- 쿼리: `pageNum`(1부터, 한 쪽 30명, 0 이하는 첫 쪽이다. 없는 사용자 조작이 `pageNum=0`으로 되돌려 보내는데 한때 500이었다, A-457), `query`, `state`(`ACTIVE` 기본, `LOCKED`, `DELETED`, `GUEST`, `SITE_ADMIN`. 모르는 값은 400, A-89).
- 항상 기본 관리자(사용자 번호 1)와 익명 사용자(로그인 ID가 빈 행)를 뺀다. `GUEST`는 게스트 표시가 있는 사용자(상태 무관), `SITE_ADMIN`은 사이트 관리자로 등록되고 삭제되지 않은 사용자(v1.6은 관리자 행 번호 1을 뺐다), 그 밖에는 그 상태이다.
- `query`는 로그인 ID, 이름, 영문 이름, 이메일에서 대소문자 구분 없이 찾는다. 정렬은 가입 최근 순이다.
- 화면: 제목, 검색 폼(숨은 `state`), 탭 다섯 개(사이트 관리자 탭에는 기본 관리자와 삭제된 사용자를 뺀 관리자 수 배지), 목록(아바타, 이름, `@ID`, 이메일, 가입 시각(`socialDate`)), 쪽 번호. 삭제된 탭에는 조작 버튼 대신 상태가 바뀐 시각이 있다.
- 줄의 버튼: 게스트 전환, 잠금 전환, 비밀번호 초기화(확인 모달), 관리자 권한 전환, 삭제(확인 모달). 2단계 인증을 켠 사용자에게는 해제, SSO로 연결된 사용자에게는 연결 해제 버튼이 더 있다. 조작 주소의 쿼리는 v1.6 역방향 라우터와 같게 `loginId`, `state`, 있으면 `query` 순이다.

## 조작

| 요청 | 동작 | 응답 |
|---|---|---|
| `POST /sites/toggleAccountLock` | 활성이면 잠그고 잠긴 사용자는 활성으로 되돌린다. 자기 자신과 기본 관리자(안내 `site.userList.selfProtect`), 삭제된 사용자(안내 `site.userList.deletedLock`, R-52)는 바꾸지 않는다 | 같은 응답으로 목록(1쪽) 화면 200. 없는 사용자는 안내 `user.notExists.name`과 함께 `/sites/userList?pageNum=0`으로 303 |
| `POST /sites/toggleGuestMode` | 게스트 여부만 뒤집는다 | 위와 같다 |
| `POST /sites/resetTwoFactor`, `POST /sites/unlinkSso` | 2단계 인증 해제, SSO 연결 해제(v1.6에 없음, D-69, D-80) | 위와 같다 |
| `POST /sites/toggleSiteAdminRole/:loginId` | 관리자이면 권한을 거두고 아니면 부여한다. 자기 자신, 기본 관리자, 마지막 관리자의 권한은 거둘 수 없다(안내 `site.userList.adminProtect`와 빈 403. v1.6은 보호가 없었다, R-52) | `/sites/userList`로 303. 없는 사용자는 400 |
| `DELETE /sites/user/delete{id}` | 자기 자신이나 기본 관리자이면 안내 `site.userList.selfProtect`, 프로젝트의 유일한 매니저이면 `site.userList.deleteAlert`, 조직의 유일한 관리자이면 `organization.member.atLeastOneAdmin`과 빈 403. 아니면 프로젝트와 조직 구성원에서 모두 빼고 삭제 처리 | `/sites/userList`로 303. 없는 사용자는 404 |
| `POST /:user?action=resetPassword` | 사이트 관리자가 여섯 글자 임시 비밀번호를 만들어 JSON으로 알려 준다([signup-and-password.md](signup-and-password.md)) | JSON |

삭제 처리는 상태를 `DELETED`로 바꾸고 이름 앞에 `[DELETED]`, 이메일을 `deleted-<ID>@noreply.yona.io`, 비밀번호와 소금을 빈 값으로 하며 사용자 행은 남긴다. 알림 수신 기록과 가입 신청, 즐겨찾기, 구독, 이슈 공유, 보조 이메일, 사이트 관리자 등록, 토큰과 키(API 토큰, GPG, SSH), OAuth 앱과 승인, 2단계 인증, SSO 연결, LFS 잠금을 지우고 담당 이슈와 풀 리퀘스트의 담당자를 비운다.

## 프로젝트, 게시글, 이슈 목록

| 요청 | 규칙 |
|---|---|
| `GET /sites/projectList?filter=&pageNum=` | 한 쪽 25개. `filter`가 비면 만든 최근 순, 아니면 이름에 대소문자 구분 없이 포함된 프로젝트(정렬 없음, 번호 순). 소유자와 개요는 찾지 않는다. `pageNum`은 1부터이고 0은 첫 쪽, 음수는 400이다(v1.6은 0부터였다, R-53). 줄: 로고, `소유자/이름`, 개요, 만든 날짜(`yyyy-MM-dd`), 삭제 버튼(확인 모달에 이름을 입력해야 켜진다) |
| `DELETE /sites/project/delete/:id` | 프로젝트와 딸린 데이터를 지우고 `/sites/projectList`로 303. 저장소, 위키, LFS 디렉터리도 지운다(v1.6은 남겼다, R-53). 없는 프로젝트는 404(A-24) |
| `GET /sites/postList?pageNum=` | 모든 프로젝트의 게시글(공지, 비공개 포함)을 만든 최근 순으로 한 쪽 30개. 쪽 번호는 1부터. 줄: 프로젝트 로고와 링크, 글 제목, 작성자(없는 사용자는 `anonymous`), 시각, 댓글 수 |
| `GET /sites/issueList?pageNum=&state=` | 열림(기본)과 닫힘 탭. `state`는 대문자로 바꿔 읽고(`all`은 모든 상태, v1.6은 빈 목록. 모르는 값은 400) 초안은 뺀다. 한 쪽 30개, 만든 최근 순 |

## 메일 쓰기와 대량 메일

코드: `domain/site/SiteMailService`, `web/site/SiteMailController`. 템플릿은 `site/mail`, `site/mass-mail`. 대량 메일 화면은 `site.MassMail` 모듈(`esm/service/site.MassMail.js`)을 쓴다.

- `GET /sites/mail?errorMessage=&sended=`: 보내는 사람(사이트의 보내는 주소가 미리 채워짐), 받는 사람, 제목, 본문 폼. 메일 서버 설정(`spring.mail.host`, `username`, `password`) 중 빠진 것을 오류 안내로 나열한다(A-90). `errorMessage`는 오류 안내(있는 메시지 키일 때만), `sended=true`는 성공 안내이다.
- `POST /sites/mail`: 폼 `from`, `to`, `subject`, `body`를 UTF-8 일반 텍스트 한 통으로 보내고 **이동하지 않고** 같은 응답으로 메일 쓰기 화면을 성공 안내와 함께 그린다. 본문이 비었거나 주소가 올바르지 않으면 400이고, 보내지 못하면 실패 안내(`site.mail.failReason`)를 보인다(v1.6은 500이고 보내지 못해도 성공으로 보였다, R-54).
- `GET /sites/massmail`: 받는 사람 종류(전체, 프로젝트별)와 프로젝트 입력(`/projects` 자동 완성. 목록을 숨긴 사이트에서도 된다, A-764), 선택된 프로젝트 라벨, "메일 쓰기" 버튼이 있다. 서버는 메일을 보내지 않는다.
- `POST /sites/mailList`(JSON): `all=true`이면 활성 사용자의 이메일, 폼에 `all`이 있으나 `true`가 아니면 빈 목록, 그 밖에는 폼의 모든 값을 `소유자/이름`으로 보고 그 프로젝트들의 활성 구성원 이메일(사이트 관리자 역할 행은 뺌, 중복 없음). 폼이 비면 빈 목록, `Accept`가 JSON을 받지 않으면 406, 없는 프로젝트나 형식 오류는 400이다(v1.6은 500). 화면의 스크립트가 결과로 `mailto:` 주소를 만들어 메일 프로그램을 연다.

## 업데이트 확인과 진단

코드: `domain/site/UpdateCheckService`, `UpdateCheckScheduler`, `Semver`, `RemoteTags`(JGit `ls-remote`), `DiagnosticService`, `ConfigDiagnostic`, `PropertyDiagnostic`, `web/site/SiteMaintenanceController`. 템플릿은 `site/update`, `site/diagnostic`, 레이아웃(`layout/layout`)의 알림.

- 설정(`yona.update.*`): `check`(기본 켬), `init-delay`(5초), `interval`(6시간, 0 이하이면 백그라운드 확인 없음), `repository-url`(`https://github.com/yona-projects/yona`), `release-url-format`(`https://github.com/yona-projects/yona/releases/tag/v%s`).
- 확인: 저장소의 태그(브랜치 제외) 중 `v`로 시작하는 것을 버전으로 읽어 현재 버전보다 높은 가장 큰 버전을 고른다. 읽을 수 없는 태그는 경고만 남기고 건너뛴다. 현재 버전은 빌드 정보이다(A-91).
- `GET /sites/update`: `check`가 켜져 있으면 요청 안에서 확인한다. 새 버전이 있으면 안내와 내려받기 링크(릴리스 주소), 현재 버전, 새 버전이 없으면 "필요 없음", 읽지 못하면 오류 안내와 스택 트레이스를 보인다. 꺼져 있으면 현재 버전을 알리지 않고 확인을 꺼 두었다고 알린다(`site.update.checkOff`). 알림을 껐으면 다시 켜는 폼(`POST /sites/watchUpdate`)이 있다.
- 백그라운드: 서버를 시작하고 `init-delay` 뒤 `interval`마다 확인한다. `check`가 꺼져 있으면 시작하지 않는다(v1.6은 관계없이 돌았다, R-55).
- 알림: 새 버전이 있고 끄지 않았으며 사이트 관리자이면 모든 화면 위에 `p.center-txt`로 링크와 "숨기기" 버튼이 나온다. 버튼은 `POST /sites/unwatchUpdate`(빈 200)를 부르며 서버 전체에 적용되고 서버를 다시 시작해도 꺼져 있다. 사이드바 "업데이트" 항목에도 새 버전이 있으면 배지가 붙는다.
- `GET /sites/diagnostic`: 등록된 점검을 모두 실행해 문제를 모은다. 지금 있는 점검은 포트만 정하고 호스트 이름이 없는 설정, 같은 이름의 속성이 둘 이상인 경우, 메일 수신이다. 점검이 예외를 던지면 `Failed to diagnose: `와 스택 트레이스가 문제로 나온다.

## 데이터 화면, 아바타 도구

코드: `web/site/SiteDataController`. 템플릿 `site/data`. 데이터 화면은 사이드바의 데이터 항목이 연다(v1.6은 링크가 없었다).

- `GET /sites/data`: 경고 네 줄, 내보내기 링크, 올리기 폼이 있다. 화면은 파일을 TUS(`/sites/tus`)로 나눠 올린 뒤 `POST /sites/import/tus`를 부르고(D-144), TUS를 쓸 수 없을 때만 multipart `data`를 `POST /sites/import`로 보낸다.
- `GET /sites/export`: `yona-data-<yyyyMMddHHmm>.json`을 `application/x-download`로 스트리밍한다.
- `POST /sites/import`: 파일을 고르지 않았으면 `/sites/data`로, 모두 처리했으면 `/`로 303, 일부 테이블이 실패했거나 파일이 도중에 깨졌으면 안내와 함께 `/sites/data`로 303, 처음부터 JSON이 아니면 400이다.
- `GET /sites/noAvatarUsers`: 아바타 첨부가 없는 활성 사용자의 `{"users":[{loginId, name, email}]}`이다(기본 관리자와 익명 사용자도 활성이면 담긴다).
- `POST /sites/setAttachmentToUserAvatar`: 본문 `{"avatarFileId", "email"}`. 첨부가 이미지이고 사용자가 있을 때만 이전 아바타를 지우고 옮기며 그렇지 않아도 `{"status":200,"message":"OK"}`이다. JSON이 아니면 400 `{"message":"Expecting Json data"}`, 값이 빠졌으면 400, 없는 첨부이면 404이다. 이 둘을 부르는 화면은 없다(v1.6도 같다).
