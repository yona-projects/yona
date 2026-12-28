---
title: 첨부 파일 (저장, 내려받기)
type: web
sources: [app/models/Attachment.java, app/controllers/AttachmentApp.java:131-172, app/utils/FileUtil.java:105-135, app/utils/HttpUtil.java:64-70, app/models/resource/Resource.java:110-168]
updated: 2026-12-29
---

# 첨부 파일

## 저장 (`AttachmentService`)

- 파일 내용은 SHA-256 해시를 이름으로 `<데이터 디렉터리>/uploads/<해시>`에 **한 벌만** 둔다. 이름, 컨테이너(종류와 번호), 크기, 파일 종류, 올린 사람, 만든 시각은 `attachment` 행에 둔다.
- 올린 파일은 업로드 디렉터리로 **옮겨진다**(원본은 남지 않는다). 이름 변경이 안 되면 복사 후 삭제한다.
- 이름, 해시, 컨테이너가 모두 같은 첨부가 이미 있으면 새로 만들지 않고 기존 첨부를 돌려준다(`created = false`). 내용이 같고 이름이나 컨테이너가 다르면 행은 따로 만들고 파일은 하나다.
- 이름이 없으면 `현재시각(밀리초).확장자`로 만든다. 확장자는 감지한 종류에서 얻는다.
- 삭제하면 행을 지우고, **같은 해시를 쓰는 첨부가 더 없을 때** 파일도 지운다. 파일은 트랜잭션이 커밋된 뒤에 지운다(A-701). `deleteAll`은 컨테이너의 첨부를 모두 지운다.
- v1.6의 컨테이너별 목록 캐시(`AttachmentCache`)는 두지 않는다(동작은 같고 조회만 매번 DB에서 한다).

### 파일 종류 감지

이름과 내용을 보고 감지한다. v1.6이 쓰던 Tika 1.2의 종류 표와 판정 규칙(`V16MimeDetector`)을 쓴다. 큰 파일은 앞의 16MB까지만 본다(A-702). 텍스트이면 `; charset=<인코딩>`을 덧붙이고, 오그 오디오인데 확장자가 `.ogv`이면 `video/ogg`로 고친다. v1.6은 Tika가 앞 65536바이트를 읽은 뒤의 스트림 나머지로 문자셋을 감지하므로 **그 이하의 텍스트 파일은 항상 UTF-8**이 되었다. v2는 파일 내용으로 감지한다(R-17).

## 내려받기 (`GET /files/:id`, `GET /files/:id/`)

| 상황 | 응답 |
|---|---|
| 첨부가 없음 | `404` `The file does not exist.` (text/plain) |
| 읽을 권한이 없음 | `403` `You have no permission to get the file.` |
| `If-None-Match`가 ETag와 같음 | `304`, `ETag`, `Cache-Control: private, max-age=3600` |
| 저장소에 파일이 없음 | `500` `The file does not exist` |
| 그 밖 | `200`, 파일 내용 전체, `Content-Type`=저장된 종류, `Content-Disposition`, `ETag` |

- `ETag`는 `"<해시>-<inline|attachment>"`이다. `?action=download`이면 `attachment`, 아니면 `inline`이다.
- `Content-Disposition`의 파일 이름은 `:`, `\`, `/`, `{`, `?`를 `_`로 바꾸고 UTF-8 퍼센트 인코딩(공백은 `%20`)해 `filename*=UTF-8''...`로 쓴다.
- `RANGE` 요청 헤더가 있으면 `Accept-Ranges: bytes`만 붙이고 부분 응답(206)은 하지 않는다(v1.6 동작).

### 읽기 권한

첨부는 컨테이너를 따른다. 컨테이너가 프로젝트에 속하면 그 프로젝트의 규칙(`ATTACHMENT`는 컨테이너 의존 종류), 아니면 전역 규칙이다. 컨테이너가 사용자(`USER`)인 첨부는 임시 첨부로 올린 사용자만 읽을 수 있고, 아바타(`USER_AVATAR`)나 조직은 누구나 읽는다. 컨테이너의 프로젝트를 잃은 첨부는 오류이다.

`ResourceLookup`이 종류와 번호로 리소스를 찾는다. 이슈, 게시글, 이슈와 게시글의 댓글, 마일스톤, 사용자, 아바타, 프로젝트, 조직, 풀 리퀘스트, 리뷰 댓글과 스레드, 커밋과 커밋 댓글을 지원한다.

## 올리기, 목록, 삭제

`POST /files`(업로드), `GET /files`(목록), `POST /files/:id`(삭제), 임시 파일 정리 스케줄러는 [account.md](account.md)의 "첨부 올리기와 정리"에 있다.

## 보안 점검 명세 (2026-12, 사후 작성)
결정: 2026-12-18 선생님이 점검의 높음 8건과 중간 항목을 TDD로 고치라고 하셨다(D-152). 항목마다 v1.6 원본을 먼저 읽어 정상 동작인지 결함인지 판정했고 근거는 `decisions.md`의 A-행에 있다. 이 절은 고친 뒤의 동작을 표로 고정한다.

### 첨부 열기의 능동 콘텐츠 방어 (H-1, A-650)
`/files/{id}` 응답에 `X-Content-Type-Options: nosniff`와 `Content-Security-Policy: sandbox`를 붙인다(`ActiveContentGuard`). 형식과 `inline` 표시(이미지, 영상, PDF 보기)는 v1.6 그대로이다. PDF는 브라우저 뷰어가 `sandbox`에서 열리지 않아 `sandbox`를 붙이지 않는다. 시험은 `AttachmentControllerTest` `HTML 첨부는 같은 출처에서...`와 PDF 시험이다. 한계: 별도 출처 분리는 하지 않았다.

### 올리는 파일의 크기 상한 (M-16, 선생님 결정 2026-12-18, 명세를 먼저 쓰고 TDD)
결정: 설정한 첨부 최대 크기(`yona.max-file-size`, v1.6 `application.maxFileSize`, 기본 2147483454바이트)를 파일을 다 받은 뒤가 아니라 받기 전에 지킨다. Spring의 `multipart` 크기는 사이트 데이터 올리기(`/sites/import`)가 DB 전체 파일이라 무제한(`-1`)이므로, 컨트롤러가 크기를 검사하기 전에 요청 전체가 임시 파일로 저장되었다. 로그인한 사용자가 큰 파일을 보내면 디스크가 찼다.

| 요청 | 결과 | 시험 |
|---|---|---|
| `multipart/form-data`인 `POST`, `PUT`, `PATCH`의 `Content-Length`가 `maxFileSize + 1MiB`(폼 오버헤드)를 넘는다. 사이트 데이터 올리기 주소는 제외 | 본문을 읽지 않고 `413`, 본문 `The file is too large.` | `UploadSizeLimitFilterTest` |
| 한도 이하이다 | 그대로 처리한다(컨트롤러의 파일별 검사도 그대로이다) | 같은 클래스 |
| 사이트 데이터 올리기(`/sites/import`, `/-_-api/v1/admin/import`) | 한도를 적용하지 않는다(무제한, v1.6 동작) | 같은 클래스 |
| `Content-Length`가 없는 요청(`Transfer-Encoding: chunked`) | 읽은 양이 한도를 넘는 순간 읽기를 중단한다(`MaxUploadSizeExceededException`) | 같은 클래스 |
| `multipart`가 아닌 요청, `GET`, `HEAD` | 적용하지 않는다 | 같은 클래스 |

한계: 한도 이하의 올리기는 임시 파일로 저장되므로 한도(기본 2GB)까지의 디스크는 쓴다. 한도를 낮추려면 운영자가 `yona.max-file-size`를 설정한다. 사용자별 올리기 용량 한도는 만들지 않았다.

