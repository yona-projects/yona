---
title: 데이터 교정 스크립트와 알려진 한계
type: architecture
sources:
  - tools/data-fix/restore-null-ids.sql
  - tools/data-fix/normalize-prev-commit-id.sql
  - decisions.md
updated: 2026-12-29
---

# 데이터 교정 스크립트와 알려진 한계

v1.6에서 온 동작을 의도적으로 그대로 두었거나 고친 결과, 운영 데이터에 남을 수 있는 흔적과 그 교정 방법, 그리고 고치지 않기로 정한 한계를 적는다. 판단은 [decisions.md](../decisions.md)의 A-372에 있다.

교정 스크립트는 저장소의 `tools/data-fix/`에 있다. 표준 SQL이며 PostgreSQL, MariaDB, MySQL, H2, MSSQL에서 실행된다. 먼저 백업하고 1단계(건수 확인)를 본 뒤 2단계의 UPDATE를 실행한다.

## R-56-6: 가져오기에서 NULL이 0이 된 컬럼

- **원인:** 데이터 가져오기(`DataService.bind`)는 NULL을 허용하는 정수 컬럼 가운데 교환기가 NULL 허용으로 표시한(`nullableLong`) 컬럼만 JSON null을 NULL로 넣었다. 표시가 빠진 컬럼은 0이 되었고, 시각은 JSON이 숫자가 아니거나 0이면 NULL이 되었다(에폭 0의 시각도 NULL).
- **수정(A-372):** DB 메타데이터가 NULL을 허용하는 정수 컬럼이면 JSON null을 NULL로 넣고, 시각은 JSON null(숫자가 아닌 값)일 때만 NULL로 넣는다. 에폭 0은 그대로 가져온다.
- **교정:** 이 수정 전에 가져온 데이터는 NULL이어야 할 외래 키가 0일 수 있다. [`tools/data-fix/restore-null-ids.sql`](../../tools/data-fix/restore-null-ids.sql)이 `*_id` 컬럼의 0을 NULL로 되돌린다. 번호가 아닌 정수 컬럼(`num_of_comments`, `number`, `state` 등)은 0이 정상 값일 수 있어 스크립트가 고치지 않고 목록만 적어 둔다.
- **시각:** 옛 가져오기가 에폭 0 시각을 NULL로 바꾼 것은 되돌릴 방법이 없다(원래 NULL이었는지 알 수 없다). 에폭 0(1970-01-01)의 시각은 실제 데이터에서 나오지 않는다.

## R-44-3: 코드 리뷰 스레드의 `prev_commit_id`

- **동작:** 커밋 화면에서 단 스레드는 `prev_commit_id`가 NULL이고, 풀 리퀘스트의 커밋 하나에 단 스레드는 빈 문자열이다. 둘 다 "비교할 이전 커밋이 없다"는 뜻이다(v1.6 그대로).
- **결정:** 유지한다(A-372). v2의 화면 코드는 둘 다 "비어 있음"으로 다룬다.
- **알려진 한계:** 알림 메일의 차이 조각은 NULL이면 커밋의 변경을, 빈 문자열이 아니면 두 커밋 사이의 변경을 만든다. 풀 리퀘스트의 커밋 하나에 단 스레드(빈 문자열)는 두 커밋 사이의 변경을 만들지 못해 알림에 댓글만 나올 수 있다.
- **보완:** 표현을 하나로 통일하려면 [`tools/data-fix/normalize-prev-commit-id.sql`](../../tools/data-fix/normalize-prev-commit-id.sql)을 쓴다. 코드는 두 표현을 모두 읽으므로 스크립트를 쓰지 않아도 동작한다.

## R-54-6: 대량 메일의 `mailto:` 길이 한도

- **동작:** 사이트 관리자의 대량 메일 화면은 받는 사람 주소를 `mailto:` 하나로 연다(v1.6 그대로).
- **결정:** 문서화만 한다(A-372). 브라우저와 메일 프로그램마다 `mailto:`의 길이 한도가 다르다(보통 수천 자). 받는 사람이 아주 많으면 메일 프로그램이 받지 못할 수 있다.
- **우회:** 프로젝트를 나누어 선택하거나 받는 사람을 숨은참조로 붙여 넣는다. 실제로 이런 규모는 드물다고 보아 고치지 않는다.

## R-56-7: 데이터 내보내기와 가져오기는 DB 정보만 다룬다

- **동작:** `/sites/export`와 `/sites/import`는 DB의 테이블만 다룬다. 첨부 파일의 본문(업로드 디렉터리), 저장소(`repo/git`, `repo/svn`, `repo/hg`, 위키 저장소), 설정 파일(`config/`)은 들어 있지 않다(v1.6 그대로).
- **결정:** 결함이 아니다(A-374). 파일들은 원래 개별 백업 대상이다. 데이터 화면에 이 안내(`site.data.warning4`)를 더했다.
- **옮길 때:** DB 파일과 함께 데이터 디렉터리(`yona.data-dir`) 전체를 따로 복사한다.

## R-56-2: 내보내기와 가져오기에 더한 테이블과 컬럼 (2026-11-05, A-375)

현재 스키마와 `DataTables`(내보내기와 가져오기 표)를 비교해 빠진 테이블 18개와 컬럼이 빠진 테이블을 찾았고, 선생님이 정하신 범위를 더했다. 표는 69개에서 83개가 되었고, 뒤에 `api_token_scope`(D-126)가 더해져 84개가 되었다. 지금의 수는 `DataTablesTest`에 있다.

**더한 테이블 14개**

| 구분 | 테이블 | 내용 |
|---|---|---|
| 사용자 편의 | `favorite_project`, `favorite_issue`, `favorite_organization` | 즐겨찾기 |
| | `recent_project`, `recent_issue` | 최근 방문한 프로젝트, 최근 본 이슈 |
| | `user_setting` | 로그인 후 첫 화면 설정 |
| 이슈와 글 | `issue_sharer`, `title_head`, `posting_issue_label` | 이슈 공유자, 제목 머리말 빈도, 글에 붙은 라벨 |
| 연동 | `webhook`, `webhook_thread` | 웹훅(비밀 값 포함)과 웹훅 스레드 |
| 감사 | `audit_log`, `audit_chain_head`, `audit_stream_cursor` | 감사 로그, 해시 체인 머리, 외부 전송 위치 |

**더한 컬럼**

| 테이블 | 컬럼 |
|---|---|
| `issue_comment` | `parent_comment_id` |
| `posting` | `parent_id`, `updated_by_author_id`, `history` |
| `posting_comment` | `parent_comment_id`, `project_id`(내보내지 않고 가져올 때 글의 프로젝트로 채운다) |
| `project` | `is_code_accessible_member_only`, `previous_name`, `previous_owner_login_id`, `previous_name_changed_time` |
| `attachment` | `owner_login_id` |
| `review_comment` | `edited_date` |

**넣지 않은 테이블(처음 4개, 지금 6개):** `linked_account`, `user_credential`(소셜 로그인 연결과 소셜 가입 자격), `user_verification`(이메일 인증 코드), `device_authorization`과 그 범위 행 `device_authorization_scope`(CLI 기기 로그인 진행 상태), `attempt_record`(로그인 시도 횟수와 잠금). `attempt_record`를 뺀 다섯은 사용자를 바꿔 가져오면 비운다. 남은 행이 번호가 바뀐 다른 사용자에게 붙지 않게 하려는 것이다. 임시 저장 리뷰의 `pending_date`도 공개되지 않은 값이라 내보내지 않는다(X-26). 스키마에 새 테이블이 생기고 표에 빠지면 `DataTablesTest`가 실패해 알려 준다.

**주의 사항**

- **웹훅의 `secret`은 평문으로 내보내기 파일에 들어간다.** 사용자의 비밀번호 해시와 `n4user.token`도 이미 들어 있으므로 내보내기 파일은 비밀 정보로 다룬다(접근을 제한하고 안전하게 보관한다).
- **감사 로그는 해시 체인이라 세 테이블(`audit_log`, `audit_chain_head`, `audit_stream_cursor`)을 함께 가져와야 검증이 이어진다.** 감사 로그가 많으면 파일이 크다.
- **옛(v1.6) 파일을 가져오면** 파일에 없는 새 테이블은 건드리지 않되, 부모 테이블(프로젝트, 이슈, 사용자 등)이 파일에 있으면 남아 있던 행은 번호가 바뀌어 엉뚱한 곳에 붙을 수 있어 비우고 없는 부모를 가리키는 행은 지운다.

## R-61-2: 한 메일을 여러 프로젝트 주소로 보내는 사용은 허용하지 않는다

- **동작:** 메일 수신(이메일로 이슈와 댓글 만들기)은 한 메일을 `yona+소유자/프로젝트A@...`와 `yona+소유자/프로젝트B@...`처럼 여러 프로젝트로 보내면 프로젝트마다 이슈를 만든다. 그런데 원본 메일 기록(`original_email`)은 메시지 ID당 한 행만 허용하므로(v1.6과 같은 유일 제약) 두 번째 프로젝트부터는 기록이 실패하고 오류 회신이 가며, 그 이슈로 오는 메일 답장은 이슈에 연결되지 않는다.
- **결정:** 이런 사용은 지원하지 않는다(A-375). 유일 제약을 바꾸지 않는다(DB 테이블은 v1.6과 같아야 한다).
- **권장 사용:** 프로젝트마다 메일을 따로 보낸다.

## R-57-4: 처음 정한 뒤에는 재시작이 필요하다

- **동작:** 서버를 처음 띄우면 기본 관리자 계정과 비밀 키를 정하는 화면이 나온다. 정하고 나면 새 비밀 키를 설정 파일에 쓰고, 서버를 다시 시작할 때까지 모든 요청이 재시작 안내 화면이다.
- **결정:** 결함이 아니다(A-375). 비밀 키는 서버가 시작할 때 읽어 쿠키 서명 등에 쓰므로 실행 중에 바꾸지 않는다. systemd나 Docker의 자동 재시작을 쓰면 체감이 거의 없다.
