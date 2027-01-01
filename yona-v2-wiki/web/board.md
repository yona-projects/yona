---
title: 게시판
type: web
sources: [app/controllers/BoardApp.java, app/controllers/AbstractPostingApp.java, app/controllers/api/BoardApi.java, app/views/board/*.scala.html, app/views/organization/group_board_list*.scala.html, app/playRepository/BareCommit.java, app/utils/GitUtil.java, app/utils/LineEnding.java]
updated: 2027-01-01
---

# 게시판

구현은 아래와 같다. 테스트는 `BoardListTest`, `BoardViewTest`, `BoardWriteTest`, `BoardCommentTest`, `OrganizationBoardTest`, `OnlineCommitTest`, `LineEndingTest`.

| 기능 | 구현 |
|---|---|
| 목록 `GET /:user/:project/posts` | `BoardListController`, `PostingSearchService`, `BoardListAssembler`, `board/list.html` |
| 보기 `GET /:user/:project/post/:number` | `BoardViewController`, `BoardViewAssembler`, `board/view.html`, `board/partial-comments.html` |
| 작성·수정·삭제 | `BoardWriteController`, `PostingService`, `board/create.html`, `board/edit.html` |
| 댓글 | `BoardCommentController`, `PostingCommentService` |
| JSON API | `BoardApiController` (라벨, 본문 갱신, 댓글 갱신), `IssueJson.ofPosting` |
| 조직 게시판 `GET /organizations/:name/boards` | `OrganizationBoardController`, `organization/board-list.html` |
| 온라인 커밋 | `OnlineCommit`(JGit), `HgOnlineCommit`(Mercurial), `LineEnding` |

## 목록

- 공지가 아닌 글을 15개씩, 기본 작성일 내림차순(`orderBy=id`는 `createdDate`)이다. 화면의 정렬 기준은 `updatedDate`, `createdDate`, `numOfComments`이다(주소로는 `number`, `title`도 받고 그 밖은 작성일). 검색어는 제목과 본문에서 대소문자 없이 찾고 `%`, `_`도 글자로 찾는다. 라벨은 하나라도 붙은 글을 찾는다. 공지는 쪽과 관계없이 위에 모두 보인다.
- 글이 하나도 없으면 안내, 둘 이상이면 정렬 막대. 정렬 링크는 검색어와 고른 라벨을 이어 받고 첫 쪽부터 다시 본다(R-28).
- 줄: 공지(`Notice`)/README 표시 또는 번호, 제목 머리말, 작성자(없으면 "No author"), 시각, 댓글 수, 라벨.

## 보기

- 머리(번호, 제목, 시각), 작성자, 본문(마크다운. 비면 빈 내용 표시), 변경 이력(익명은 로그인 링크, 아니면 대화상자), 체크리스트 갱신용 숨은 폼, 첨부, 구독 단추(구독 권한이 있을 때), 번역 단추(번역 API를 설정했고 로그인한 사용자만. 실패하면 알리고 다시 누를 수 있다), 편집(수정 권한이 없으면 "See text"), 삭제 대화상자, 댓글 목록과 입력, 오른쪽 창(쓰기 단추, 라벨 선택기 또는 라벨 목록). 편집과 삭제 아이콘은 본문 아래에만 있다(A-591).
- README 글은 저장소 `HEAD` 최상위의 첫 README(`README.md`, `readme.md`, `README.markdown`, `readme.markdown`)를 본문으로 보여 준다. 없으면 빈 본문. Git과 Mercurial 프로젝트에서만 그렇고 Subversion은 글의 본문을 보여 준다. 고치면 커밋하므로 커밋할 수 있는 사람만 고친다(`ReadmePosts`, A-790). 체크리스트와 외부 REST로는 본문을 바꿀 수 없고 `400`이다. 외부 REST의 조회, 옮기기, 이슈로 가져오기, 첫 댓글 메일의 이전 내용, 번역, 검색 결과의 발췌도 저장소의 내용이다(I-716, I-720). README 표시가 있는 동안 본문은 저장소의 파일이고, 표시가 풀리면 그때 보이던 내용을 글의 본문으로 저장한다(I-723). 본문은 `ReadmePosts`로만 읽으며 `ReadmeBodyTest`가 지킨다. 고칠 때의 이력과 새 멘션은 고치기 전의 저장소 내용과 견준다(I-719). 검색은 저장된 본문에서 찾고, 코드 메뉴를 끈 프로젝트의 홈은 v1.6처럼 저장된 본문을 보인다(A-791). 라벨과 제목은 바꾼다.
- `Accept: application/json`이면 `{title, type, author, authorName, created_at, body, attachments, comments}`를 돌려준다.
- 로그인한 사용자가 보면 최근 본 목록(`RecentIssue`의 `postingId`)에 남는다.

## 작성과 온라인 커밋

작성 폼은 글쓰기와 저장소 파일 편집에 함께 쓰인다.

- `?readme`: 저장소 README로 채우고 제목 `Update README.md`, "README로 만들기" 선택이 켜진다. 커밋 권한이 없으면 `403`이다.
- `?issueTemplate=true`: `ISSUE_TEMPLATE.md`로 채우고 첨부 업로더가 없다. 프로젝트 관리자와 사이트 관리자만 열고(A-565) Subversion 프로젝트는 `400`이다.
- `?path=…&branch=…[&edit]`: 커밋 권한이 있어야 한다(없으면 `403`). 지정한 파일의 내용으로 채우고 저장하면 그 경로에 커밋한다. 폼에 읽을 때의 커밋(`baseCommit`)을 담아 그사이의 변경을 알아본다.

저장(`POST /posts`) 순서: 제목 필수와 255자(`400`과 폼 다시 보기, 제출한 제목과 본문을 되돌려 준다. v1.6은 비웠다, board-F5. 255자 초과 문구는 `Maximum length is 255`이다), 본문이 없으면 `413`. `readme`가 켜져 있으면 README 글이 이미 있을 때 그 글을 수정하고, 없으면 `README.md`를 커밋한 뒤 글도 저장한다. `issueTemplate=true`이면 `ISSUE_TEMPLATE.md`를 커밋하고 글은 저장하지 않으며 프로젝트 홈으로 간다. `path`가 있으면 브랜치의 경로에 커밋(줄바꿈은 `lineEnding`에 맞춘다. v1.6은 DOS 변환이 동작하지 않았다, R-27)하고 코드 화면으로 간다. 커밋 권한이 없으면 `403`이다. 커밋하지 못하면 아무것도 저장하지 않고 폼을 다시 그린다: 보호 규칙이 막으면 `403`(`post.commit.protected`), 파일 이름이 없으면 `400`(`post.commit.noFileName`), 그사이 바뀌었거나 쓰지 못하면 `409`(`post.commit.failed`). 커밋한 뒤에는 푸시와 같은 뒤처리를 한다(D-160). 그 밖에는 글을 저장한다(공지는 공지 권한이 있을 때만, 번호는 프로젝트의 다음 번호, 제목 머리말과 멘션 기록, 새 글 활동 발행).

## 수정과 삭제

- 수정 폼은 읽을 수 있으면 열린다(저장 단추는 수정 권한이 있을 때. README 글이면 커밋 권한도 있어야 한다). 공지 선택은 구성원과 사이트 관리자에게, README 선택은 Git이나 Mercurial이고 커밋 권한이 있을 때, 알림 메일 선택은 작성자이고 README가 아닐 때 보인다.
- 수정(`POST /post/:n/edit`): 읽을 수 없는 글은 입력 검사보다 먼저 `403`(v1.6은 검사 뒤라 오류 화면에 저장된 제목과 본문이 실렸다, A-459), 제목 오류는 `400`(제출한 값을 되돌려 준다), 수정 권한이 없거나 README 글을 커밋할 수 없으면 `403`, 본문이 없으면 `413`. `readme`가 켜져 있으면 `README.md`를 커밋하고 다른 README 글의 표시를 푼다. 폼 값을 반영한다(공지 권한이 있으면 체크하지 않은 공지는 해제, 권한이 없으면 보낸 공지 값을 무시하고 지금 값을 유지한다. 새 글도 공지 권한이 없으면 공지로 저장하지 않는다. v1.6은 폼 값을 그대로 저장했다, A-459). 본문이 바뀌면 변경 이력을 앞에 쌓는다. 제목 머리말 개수를 새 제목으로 옮기고 멘션을 맞춘다. 알림 메일을 고르거나 작성자가 아니면 수정 활동을 발행한다.
- 삭제(`DELETE /post/:n/delete`): 댓글(첨부, 알림 이벤트 포함), 제목 머리말, 첨부, 알림 이벤트, 글과 댓글의 멘션 기록, 글의 최근 본 기록을 지운다. Ajax면 `204`와 목록 주소, 아니면 목록으로 `303`. v1.6은 멘션 기록과 최근 본 기록을 남겼다(R-24, A-764, A-768).

## 댓글

이슈 댓글과 같은 흐름이다(`web/issue-comments.md`): 등록과 수정은 한 주소(`POST …/comment`, `…/comment/:id`)이고 폼의 `id`로 구분한다. 빈 댓글은 `400`, 쓸 수 없으면 `403`, `id`의 댓글이 없거나 다른 글의 것이면 `404`. 이전 내용은 `Original posting`/`Previous comment`. 글의 수정 시각은 새 댓글에서만 바뀐다. 삭제(`DELETE …/comment/:id/delete`, 주소의 글에 속하지 않으면 `404`)는 첨부, 알림 이벤트, 멘션 기록을 지우고(v1.6은 멘션 기록을 남겼다, R-26) 한 줄 댓글을 일반 댓글로 남기며 글의 댓글 수를 맞춘다.

## JSON API

`POST /:user/:project/post/:n/label`(라벨 배열, 수정 권한 필요. 응답 `{id, labels}`. 다른 프로젝트의 라벨은 `400`), `PATCH /:user/:project/post/:n/content`(체크리스트 갱신. `409` 충돌), `PATCH /:user/:project/post/:n/comment/:id`(댓글 체크리스트 갱신. 권한을 충돌보다 먼저 본다). 응답 형식은 `web/issue-api.md`와 같다. 화면이 쓰는 주소이며, 토큰으로 쓰는 외부 REST는 `/-_-api/v1` 아래에 따로 있다(X-5).

## 조직 게시판

조직의 보이는 프로젝트(또는 `projectNames[]`로 고른 것)의 글을 한 쪽에 15개씩 최근 작성 순으로 모은다. 정렬 막대는 검색어와 고른 프로젝트를 이어 받는다(organization-F17). 공지를 따로 나누지 않고 모두 섞인다. 줄에는 프로젝트 이름 링크와 `#번호`가 있다. 조직이 없으면 `404`.
