---
title: 데이터 내보내기와 가져오기
type: subsystem
sources: [app/data/DataService.java, app/data/DefaultExchanger.java, app/data/exchangers 아래 47개 클래스(v2는 추가 항목의 테이블을 더함, D-34 D-35 D-36 D-37 등), app/controllers/SiteApp.java:352-382, docs/ko/spec/export-and-import.md]
updated: 2026-12-31
---

# 데이터 내보내기와 가져오기

코드: `domain/site/DataTables`(88개 테이블 명세: v1.6의 47개와 추가 항목의 테이블 27개, 사용자 데이터와 감사 기록 테이블 14개, 아래 "추가 항목의 테이블" 절과 [데이터 교정 스크립트와 알려진 한계](../architecture/data-fix-and-known-limits.md)의 R-56-2 절), `DataService`, `web/site/SiteDataController`.

## 파일 모양

최상위 JSON 객체에 테이블 이름(대문자, 사용자 테이블은 `N4USER`)마다 행의 배열이 있고, 시퀀스가 있는 테이블은 그 뒤에 `<이름>_SEQ`(다음 번호)가 이어진다. 필드는 테이블 이름 순서(문자열 비교)이다. 조인 테이블 9개(`COMMENT_THREAD_N4USER`, `ISSUE_COMMENT_VOTER`, `ISSUE_ISSUE_LABEL`, `ISSUE_VOTER`, `NOTIFICATION_EVENT_N4USER`, `PROJECT_LABEL`, `PULL_REQUEST_REVIEWERS`, `USER_ENROLLED_ORGANIZATION`, `USER_ENROLLED_PROJECT`)에는 시퀀스가 없다. v2가 더한 테이블 가운데 번호 열이 없거나 한 행만 두는 12개(`API_TOKEN_SCOPE`, `SITE_SETTING` 등)도 같다.

- 행의 키는 소문자 컬럼 이름이고 컬럼 순서는 `DataTables`의 목록과 같다. `ATTACHMENT.container_type`은 v1.6이 키를 `content_type`으로 썼다. v2는 `container_type`으로 쓰고 가져올 때 옛 `content_type` 키도 읽는다(R-56-8, A-372).
- 값: 정수와 `int`는 숫자, 문자열과 긴 문자열은 문자열, 시각은 에폭 밀리초(`ATTACHMENT.created_date`는 날짜의 밀리초), 불린은 `true/false`(DB NULL은 그 열의 "키가 없을 때의 값"이고, 정해 두지 않은 열은 `false`). DB NULL은 JSON `null`이다. `ATTACHMENT.container_id`와 `PROJECT_TRANSFER.sender_id`는 DB는 정수이지만 JSON은 문자열이다.
- 엔티티에 있어도 v1.6 Exchanger가 다루지 않는 컬럼과 테이블(즐겨찾기, 웹훅, 소셜 로그인 정보, 사용자 설정, 인증 요청 등)은 v1.6 파일에 없다. v2는 그 컬럼과 즐겨찾기, 웹훅, 최근 방문, 사용자 설정 등 14개 테이블을 더해 내보낸다(R-56-2, A-375).

## 내보내기

한 연결로 테이블마다 `select`해 행을 바로 쓴다(`order by` 없음). H2, PostgreSQL, MariaDB, MySQL에서는 읽기 전용 반복 읽기 트랜잭션 하나로 읽어 테이블 사이가 같은 시점이 되고, MSSQL과 Cubrid는 기본 격리로 읽는다(R-56-5. v1.6은 격리가 없다). 시퀀스 값은 MariaDB와 MySQL은 `AUTO_INCREMENT`, 그 밖의 DB는 가장 큰 번호에 1을 더한 값이다(A-92). 공개하지 않은 임시 저장 리뷰는 내보내지 않는다(X-26). 쓰는 동안 오류가 나면 응답을 중단한다. REST(`GET /-_-api/v1/admin/export`)도 같다(보내기 전이면 500, 2026-12-29부터, A-764).

## 가져오기

화면은 파일을 이어 올리기(TUS)로 올린 뒤 `POST /sites/import/tus`로 가져온다(X-53, D-144). `POST /sites/import`에 파일을 바로 보내도 된다.

1. 첫 토큰이 객체가 아니면 아무것도 하지 않는다.
2. 외래 키 검사를 끈다(H2 `SET REFERENTIAL_INTEGRITY FALSE`, PostgreSQL `session_replication_role = replica`(슈퍼유저 권한), MariaDB와 MySQL `FOREIGN_KEY_CHECKS = 0`와 `utf8mb4`, MSSQL `nocheck constraint all`). Cubrid는 끄는 방법이 없어 외래 키를 떼어 두었다가 다시 붙인다. 끝나면 되돌린다.
3. 파일의 필드를 차례로 읽는다. 테이블 이름(대소문자 무시)이면 그 테이블을 `delete from`으로 비우고 행을 100개씩(`yona.data-batch-size`) 배치로 넣는다. 테이블 단위 트랜잭션이며, 비우기는 바로 확정하므로 오류가 나면 넣던 행만 되돌려 그 테이블은 빈 채로 남고, 로그를 남기고 다음 테이블을 계속한다. 파일이 도중에 깨졌으면 거기서 멈추고 남은 테이블은 그대로 둔다. 파일에 없는 테이블은 그대로이다. 모르는 필드는 건너뛴다.
4. `<이름>_SEQ`이면 다음 번호를 복원한다(H2 `alter column restart with`, PostgreSQL `setval`, MariaDB와 MySQL과 Cubrid `auto_increment`, MSSQL `DBCC CHECKIDENT`). 파일의 값이 가져온 가장 큰 번호보다 작으면 그다음 번호로 맞춘다. 번호를 애플리케이션이 정하는 `AUDIT_LOG`와 `AUDIT_CHAIN_HEAD`는 파일에 `_SEQ`가 있어도 복원하지 않는다.

값 바인딩(JSON `null`일 때): 정수는 DB가 NULL을 허용하는 컬럼이면 SQL NULL, 아니면 `0`(v1.6은 교환기가 NULL 허용으로 표시한 28개 컬럼만 NULL이었다, R-56-6, A-372), 문자열과 긴 문자열은 NULL(문자열이 아닌 값도 NULL), 불린은 `false`, 시각은 JSON이 숫자가 아니면(`null`) NULL이고 숫자 `0`은 에폭 0으로 가져온다(v1.6은 `0`도 NULL이었다). 옛 가져오기가 남긴 0은 [데이터 교정 스크립트](../architecture/data-fix-and-known-limits.md)로 되돌린다. 테이블 값이 배열이 아니면 비우지 않고 건너뛴다(R-84, A-370). 일부 테이블이 실패하면 가져오기 화면으로 돌아가 `site.data.import.failed`와 실패한 테이블 이름을, 도중에 깨졌으면 `site.data.import.aborted`를 안내한다(R-56-4, A-372). 모두 가져왔으면 `/`로 이동한다(v1.6은 실패해도 `/`로 이동했다). 행에 키가 없으면 그 테이블이 실패한다. 추가 항목이 더한 컬럼처럼 `DataColumn`에 없을 때의 값을 정한 컬럼은 그 값을 쓴다. 내보내기와 가져오기는 감사 기록(`site.data_exported`, `site.data_imported`)에 남는다.

기존 데이터를 교체하므로 가져오기 전에 반드시 내보내기로 백업한다. Git 저장소와 첨부 파일 본문은 다루지 않는다.

## 추가 항목의 테이블 (88개 중 27개)

v1.6 파일에는 없는 테이블이라 **없는 파일을 가져와도 된다.** 파일에 이 테이블이 없을 때의 동작은 테이블 종류에 따라 다르다. 사용자, 프로젝트, 조직 번호를 가리키는 테이블은 파일에 그 부모 테이블이 있는데 이 테이블이 없으면(번호가 바뀌어 엉뚱하게 붙을 수 있으므로) 남아 있던 행을 비우고, 어느 경우든 없는 부모를 가리키는 행은 지운다(`DataService`의 `clean…`). **사이트 설정 테이블은 파일에 없으면 지금 설정을 그대로 둔다.**

| 항목 | 테이블 |
|---|---|
| X-14, X-12, X-27 풀 리퀘스트 | `PULL_REQUEST_ASSIGNEE`, `PULL_REQUEST_ISSUE_LABEL`, `PULL_REQUEST_REVIEW`, `PULL_REQUEST_REVIEW_REQUEST` |
| X-34 규칙 묶음 | `RULESET` |
| X-5 토큰 | `API_TOKEN`, `API_TOKEN_SCOPE` |
| X-4, X-3 키 | `GPG_KEY`, `SSH_KEY`, `DEPLOY_KEY` |
| X-2 2단계 인증 | `TWO_FACTOR_CREDENTIAL`, `TWO_FACTOR_BACKUP_CODE`, `KNOWN_DEVICE`, `SITE_SETTING` |
| X-1 OAuth 앱 | `OAUTH_CLIENT`, `OAUTH_AUTHORIZATION`, `OAUTH_CONSENT` |
| X-39 조직 OAuth 앱 정책(2026-11-03에 더함) | `ORGANIZATION_OAUTH_POLICY`, `ORGANIZATION_OAUTH_APPROVAL` |
| X-8 Git LFS 잠금(2026-11-03에 더함) | `LFS_LOCK`(객체 파일은 데이터 폴더 `repo/lfs`에 있어 이 파일에 들어가지 않는다) |
| X-16, D-82 사내 로그인 설정(2026-11-03에 더함) | `LDAP_SETTINGS`, `OIDC_SSO_SETTINGS`, `SAML2_SSO_SETTINGS`(각각 한 행) |
| X-44 조직 팀(2026-12-31에 더함). 조직은 있고 팀이 없는 파일을 가져오면 비우고, 없는 것을 가리키는 행은 지운다 | `TEAM`, `TEAM_PROJECT`, `TEAM_USER`, `PULL_REQUEST_REVIEW_TEAM_REQUEST` |

- **비밀 값**: `OIDC_SSO_SETTINGS.client_secret`, `SAML2_SSO_SETTINGS.sp_private_key`와 `sp_previous_private_key`, `TWO_FACTOR_CREDENTIAL.secret_encrypted`는 사이트 비밀 키(`yona.secret`)로 암호화되어 있다. **다른 사이트로 옮길 때는 비밀 키를 같게 해야 풀린다.** 다르면 SSO 설정은 가져오지만 클라이언트 비밀 값을 다시 입력하고 SP 키를 다시 만들어야 한다.
- **내보내지 않는 것**: `device_authorization`과 `device_authorization_scope`(잠깐 쓰는 값), `user_verification`(가입 인증 코드), `attempt_record`(연속 실패 횟수). SSO와 LDAP의 **연결 정보(`user_credential`, `linked_account`)는 v1.6처럼 내보내지 않는다.** 파일에 사용자 테이블이 있으면 번호의 주인이 달라지므로 `attempt_record`를 뺀 이 테이블들을 비운다. 감사 기록(`audit_log`, `audit_chain_head`, `audit_stream_cursor`)은 2026-11-05부터 내보낸다(A-375). 그래서 사이트를 옮기면 SSO 사용자는 다음 로그인 때 확인된 같은 이메일로 다시 연결된다.

## 실제 v1.6 내보내기 파일의 왕복 검증 (2026-11-16)

실제 v1.6 서버가 만든 내보내기 파일(`yona-diff-work/export-v1.6.json`, 85개 키, 30KB: 사용자 4, 프로젝트 5, 이슈 4, 이슈 댓글 3, 게시글 2, 알림 13, 라벨 154 등)을 지금의 v2(H2)에 가져온 뒤 다시 내보내 원본과 비교했다.

| 확인 | 결과 |
|---|---|
| 가져오기 | 오류 없이 끝남(303, 서버 로그에 오류 없음) |
| 테이블 | 원본의 85개 키가 모두 다시 나오고 **모든 테이블의 행 수가 같다**(손실 없음) |
| 값 | 같은 행의 값은 아래 네 가지를 빼고 모두 같다 |

값이 달라진 것은 모두 설명된다.
1. **v2가 새 컬럼을 채움**: `ISSUE.is_draft=false`, `weight=0`, `N4USER.is_guest=false`, `PROJECT`의 병합 방식 컬럼(병합 커밋만 허용), `PROJECT_MENU_SETTING.wiki=false`. v1.6 파일에 없던 컬럼의 기본값이다.
2. **v2가 더 많은 컬럼을 내보냄**: `ISSUE_COMMENT.parent_comment_id`, `POSTING.history/parent_id/updated_by_author_id`, `N4USER.english_name/token` 등. v1.6 교환기가 다루지 않던 컬럼이라 원본에는 키가 없고 값은 비어 있다(손실 아님, 키 차이).
3. **`*_SEQ` 값**: v1.6은 Ebean의 할당 단위(21, 41)를 썼고 v2는 가장 큰 번호에 1을 더한다(A-92). 번호가 겹치지 않으므로 문제가 없다.
4. **로그인의 부수 효과**: 로그인한 관리자의 비밀번호가 argon2id로 바뀌고 `lang`이 접속 언어로 바뀐다(v1.6도 로그인할 때 `user.lang`을 갱신한다, `UserApp.java:317`). 다른 사용자는 그대로이다.

가져온 v2의 화면은 이슈 목록, 이슈 상세, 게시글, 타임라인, 사용자 첫 화면이 200이고 이슈 목록에 댓글 수가 보인다. **저장소를 읽는 화면(`code`, `commits`, `settingform`, `newPullRequestForm`)은 500이다.** 가져오기가 Git 저장소를 옮기지 않아 `data/repo/git/<소유자>/<프로젝트>.git`이 없기 때문이다(서버 로그의 `repository not found`). 가져오기와 함께 `yona.data-dir`의 저장소 디렉터리를 같이 옮겨야 한다.

2026-10-28의 화면 비교 보고서(`yona-diff-v2/report-xport1-pages1.md`: 같음 1,035, 다름 186, 가져오기 없는 기준 102)는 이전 빌드 기준이다. 새로 생긴 차이 119건 가운데 34건(v2가 500)은 위 저장소 부재이다. 나머지(댓글 수 표시 26건, 페이지 없음 4건, 기타 55건)는 그 보고서만으로는 원인을 가를 수 없고, 현재 빌드에서 댓글 수는 보인다. 현재 빌드로 같은 비교를 다시 하려면 저장소를 포함한 데이터 디렉터리를 같이 옮긴 상태에서 `tools/v16-diff/xport1.sh`를 돌려야 한다.

### 저장소를 채우고 다시 한 화면 비교 (2026-11-16)

10월 보고서의 남은 차이를 가르려고 `tools/v16-diff/xport2.sh`(v1.6의 `repo/git`, `repo/svn`을 가져온 v2의 데이터 디렉터리로 복사하고 깨끗한 기본 상태에서 시작)를 만들어 돌렸다. 도구가 요청 위조 방지(A-347) 이전에 만들어져 v2 서버는 `--yona.csrf-protection=false`로 띄웠다(v1.6에는 이 방어가 없다).

**화면 마크업은 v1.6과 비교할 수 없게 되었다.** 10월 이후 화면을 새로 만들어 같은 상태 코드의 HTML 차이가 985건(예: `importmap`, Bootstrap 5 CSS)이다. 그래서 **같은 빌드의 두 v2**를 맞대었다: 가져온 v2와 처음부터 v2에서 만든 같은 데이터(`data1` 스냅샷).

| 확인 | 결과 |
|---|---|
| 요청 1,221개의 v2 상태 코드 | 두 v2가 **모두 같다**(수정 전에는 `issue/3` 4건이 달랐다) |
| 이전에 500이던 `code`, `commits`, `settingform`, `newPullRequestForm` | 저장소를 채우자 v1.6과 같은 상태 코드이다 |
| v1.6 대비 diff 내용(요청 1,077개) | 1,073개는 두 v2에서 **똑같다.** 4개만 다르다 |

다른 4개는 가져오기의 알려진 한계이다. `GET /tester/proj1/webhooks`(2건)과 `GET /user/usermenuTabContentList`(2건)로, v1.6 내보내기 파일에 웹훅, 즐겨찾기, 최근 방문 테이블이 없어 가져온 v2에는 비어 있다(위 "엔티티에 있어도 v1.6 Exchanger가 다루지 않는 14개 테이블").

**이 과정에서 찾아 고친 것**
1. **초안 이슈가 공개됨**: v1.6 파일에는 `is_draft`가 없어 가져오면 모든 이슈가 초안이 아니게 되고, 초안(`state=7`)이 다른 사용자에게 보였다(v1.6은 403). 키가 없고 `state`가 초안이면 초안으로 가져오도록 고쳤다(`DataColumn.absentTrueWhenState`, A-612). 키가 있으면 그 값을 따른다.
2. **저장소 디렉터리가 없는 프로젝트의 읽기 화면이 500**: v1.6은 저장소를 열 때 존재를 요구하지 않아(`setMustExist` 없음) 디렉터리가 없으면 빈 저장소와 같게 동작한다(코드 화면은 "The repository is empty!" 200, 프로젝트 설정 200, 커밋 404, 풀 리퀘스트 보내기 400). 이슈 트래커로만 쓰는 프로젝트와 저장소를 옮기지 않은 이관에 필요하다. 읽기 클래스(`GitCodeReader`, `GitCommitReader`, `GitRefReader`, `GitTextReader`, `GitDiffReader`)와 `refNames`, `defaultBranch`가 `GitRepositories.openForRead`를 쓰도록 바꿨다. 쓰기 경로는 그대로 `open`이고, 읽기가 디렉터리를 만들지도 않는다. 실제 v1.6과 같은 주소 14개를 비교해 `branches`(저장소가 있어도 v1.6 500, v2 404) 하나만 다르다.

**이번 비교로 드러났지만 가져오기와 무관해 고치지 않은 것**: `GET /<소유자>/<프로젝트>/tags`는 저장소가 있어도 v1.6이 404이고 v2는 200이다. `GET .../branches`는 v1.6이 500, v2가 404이다(v1.6의 오류를 따르지 않는다).

