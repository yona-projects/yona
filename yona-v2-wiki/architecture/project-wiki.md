---
title: 프로젝트 위키 (X-17)
updated: 2026-12-29
type: architecture
sources:
  - decisions.md
---

# 프로젝트 위키

결정은 [decisions.md](../decisions.md) D-60, 구현 판단은 A-311, A-312이다. v1.6에는 위키가 없으며 D-28의 추가 개발 항목이다. 범위는 Forgejo 수준, 화면은 GitHub 위키 모양이다.

## 저장

- 위키는 프로젝트마다 하나씩 있는 별도 bare git 저장소이다. DB 테이블과 컬럼을 더하지 않는다(v1.6 DB 불변). 프로젝트의 VCS가 Subversion이나 Mercurial이어도 위키는 항상 git이다.
- 위치는 코드 저장소 옆의 `<데이터>/repo/git/<소유자>/<이름>.wiki.git`, clone 주소는 `/<소유자>/<이름>.wiki.git`이다(Forgejo 방식). 코드는 `WikiRepositories`.
- 저장소는 첫 페이지를 저장할 때 만든다. 프로젝트 이름 변경, 소유자 이전, 조직 이름 변경에는 코드 저장소와 함께 옮기고(`RepositoryService.moveRepository`), 프로젝트를 지울 때만 지운다(`deleteWiki`). 포크는 위키를 복사하지 않는다.
- 프로젝트 이름은 `.wiki`로 끝날 수 없다(`ProjectNameRules`). 이 규칙 이전에 만든 `<이름>.wiki` 프로젝트가 같은 소유자에 있으면 `<이름>`의 위키는 쓸 수 없다(`WikiService.available`).
- 위키 백업은 사이트 데이터 내보내기와 별개이며 저장소 디렉터리 단위이다.

## 페이지

- 페이지는 저장소 최상위의 `<이름>.md`이다. 제목의 공백은 파일 이름에서 `-`이다. 공백 표기와 하이픈 표기는 같은 페이지이다.
- 제목 규칙: 비어 있지 않고 200자 이하, `\ / : * ? " < > |`와 제어 문자 금지, 점만으로 된 제목 금지, `_`로 시작할 수 없다(`_Sidebar`, `_Footer` 제외). 새로 만드는 이름은 UTF-8로 240바이트(한글 80자)까지이다.
- 하위 경로는 1차에서 지원하지 않는다. push로 들어온 하위 폴더와 `.md`가 아닌 파일은 목록에서 숨긴다.
- `_Sidebar`, `_Footer`는 목록에서 빼고 따로 읽는다.

## 서비스 (`dev.yona.domain.wiki.WikiService`)

| 메서드 | 동작 |
|---|---|
| `pages`, `search` | 제목순 목록, 제목 부분 일치(대소문자 무시) |
| `page(title, revision?)` | 한 건과 마지막 커밋. 없으면 `null` |
| `create`, `update`, `delete` | 커밋 한 개. 이름 바꾸기는 `update`의 `newTitle`로 같은 커밋에 담는다. `update`에 `baseRevision`(읽은 커밋)을 주면 그 뒤에 페이지가 바뀌었을 때 덮어쓰지 않고 거절한다 |
| `history(title, page, size)` | 페이지 파일의 커밋, 최신순. 이름을 바꾼 페이지는 바꾸기 전 이름의 커밋까지 따라간다(`git log --follow`, D-61) |
| `diff(title, commitId)`, `compare(title, revA, revB)` | 통합 diff 글. 바꾸기 전 커밋도 새 이름으로 보고, 이름을 바꾼 커밋과 그 사이를 비교하면 이름 바꾸기로 보인다 |
| `sidebar`, `footer` | 특수 페이지 내용 |

기본 커밋 메시지는 `Create <이름>`, `Update <이름>`, `Rename <옛 이름> to <새 이름>`, `Delete <이름>`이다. 저장하는 사이에 다른 커밋이 들어오거나 `baseRevision` 뒤에 그 페이지가 바뀌었으면 `WikiConflictException`이다. 권한은 서비스가 아니라 웹과 REST 계층이 확인한다.

## REST (`ExternalWikiApiController`, W3)

경로는 `/-_-api/v1/owners/{owner}/projects/{project}/wiki/...`(D-51)이다. 범위는 `repo`나 공개 프로젝트의 `public_repo`이고 읽기는 `read:repo`로도 된다(`ApiScopeRules`). 프로젝트가 없거나 읽을 수 없으면 403이고, 위키가 꺼져 있으면 404이다. 읽기는 프로젝트를 읽을 수 있으면 되고(코드 접근을 구성원으로 제한한 프로젝트의 제한은 받지 않는다), 쓰기는 `ResourceType.WIKI_PAGE`의 `UPDATE`, 곧 프로젝트 구성원이다.

| 메서드와 경로 | 동작 | 상태 |
|---|---|---|
| `GET wiki/pages?q=` | 목록과 제목 검색 | 200 |
| `GET wiki/pages/{name}?revision=` | 한 건과 마지막 커밋 | 200, 404 |
| `POST wiki/pages` `{title, content?, message?}` | 만들기 | 201, 400, 409 |
| `PATCH wiki/pages/{name}` `{title?, content?, message?, revision?}` | 본문 고치기와 이름 바꾸기(한 커밋). `title`과 `content` 가운데 하나는 있어야 한다. `revision`(읽은 `lastCommit.id`) 뒤에 바뀌었으면 409 | 200, 400, 404, 409 |
| `DELETE wiki/pages/{name}?message=` | 지우기 | 204, 404, 409 |
| `GET wiki/pages/{name}/history?page=&size=` | 이력(최신순, 기본 30, 최대 100, 이름 바꾸기를 따라간다) | 200 |
| `GET wiki/pages/{name}/diff?commit=` 또는 `?from=&to=` | 통합 diff 글, 두 리비전 비교 | 200, 400, 404 |

CLI의 옛 경로(`/api/v1/.../wiki`, `PUT`과 `newTitle`)와 다른 점은 W5에서 CLI를 이 계약에 맞춰 없앴다. 시험은 `ExternalWikiApiTest`, 문서 구조는 `OpenApiDocumentTest`가 본다.

## 화면 (`WikiViewController`, W4)

GitHub 위키 모양이다. 읽기는 프로젝트를 읽을 수 있으면 되고 쓰기는 구성원이다. 위키를 켠 프로젝트의 메뉴에 `Wiki` 항목이 있다(처음에는 항상 있었고 D-61로 켜기와 끄기가 생겼다, 아래 "켜기와 끄기"). 표의 단추 이름은 영어 화면의 것이다.

| 주소 | 화면 |
|---|---|
| `GET /{o}/{p}/wiki` | `Home` 페이지, 없으면 안내(구성원에게 "첫 페이지 만들기") |
| `GET /{o}/{p}/wiki/{이름}` | 페이지 보기(`Edit`, `New Page`, `Revisions`, 마지막 편집자와 시각). 없으면 404 |
| `GET /wiki/_new`, `POST /wiki` | 새 페이지 폼과 만들기 |
| `GET /wiki/{이름}/_edit`, `POST /wiki/{이름}/_edit` | 고치기 폼과 저장(제목을 바꾸면 이름 바꾸기). 폼을 연 뒤 페이지가 바뀌었으면 409로 폼을 다시 보인다. 폼 아래에 `Delete Page` |
| `POST /wiki/{이름}/_delete` | 지우기 |
| `GET /wiki/{이름}/_history` | `Revisions`: 최신순 30개씩(`?number=`), 두 리비전을 골라 `Compare Revisions` |
| `GET /wiki/{이름}/_compare?commit=` 또는 `?from=&to=` | 통합 diff 화면 |

- 오른쪽 사이드바는 위에서부터 `Clone this wiki locally` 상자, `Pages` 목록(거르기 상자는 브라우저에서 걸러 내고 15개를 넘으면 "더 보기"), `_Sidebar` 내용이다(A-532). 본문 아래에 `_Footer` 내용이 있다.
- 입력 오류(제목 규칙, 같은 이름, 동시 수정, 위키 사용 불가)는 폼을 다시 보여 주고 입력을 보존한다(400 또는 409). 권한이 없으면 403이다.
- 화면 글은 `wiki.*`, `menu.wiki` 키이고 5개 언어 번들에 모두 있다(`MessageParityTest`의 추가 키 목록). 스타일은 `scss/_wiki.scss`이다.
- 시험은 `WikiViewTest`. 확인 도구(`e2e`)에는 `wiki-*` 화면 8개와 위키 고정 데이터(`seedWiki`)를 올렸다.
- 제외한 것: 전체 페이지 목록 화면(Forgejo의 `_pages`). 위키 링크와 첨부는 D-61에서 더했다(아래).

## CLI (`../yona-cli`, W5)

`yona wiki list`, `view`, `create`, `edit`, `delete`, `history`, `diff`, `compare`를 위 REST 계약(`/-_-api/v1/.../wiki/pages...`)에 맞췄다. 옛 계약(`/api/v1/.../wiki`, `PUT`과 `newTitle`, 슬래시 하위 경로)을 없앴다. `edit`은 `--new-title`만 주면 이름만 바뀌고(`PATCH`), `view`는 `--revision`을 받는다. 시험은 CLI 저장소의 `cmd/wiki_test.go`이다(서버 응답 모양을 흉내 낸다).

## git clone과 push (W7)

- 주소는 `/{소유자}/{이름}.wiki.git`(Forgejo 방식)이고 코드 저장소 주소처럼 `.git` 없는 `/{소유자}/{이름}.wiki`도 받는다. 같은 이름의 프로젝트가 있으면 코드 저장소가 우선이다(`GitHttpController.handle`이 먼저 프로젝트를 찾고 없을 때만 `handleWiki`).
- 복제는 프로젝트 읽기 권한(`WIKI_PAGE`의 `READ`), 푸시는 구성원(`UPDATE`)이다. 코드를 구성원에게만 여는 설정은 위키에 적용하지 않는다. 익명은 푸시에서 401, 구성원이 아니면 403이다. 토큰 범위는 코드 저장소와 같다(`repo`, 공개 프로젝트는 `public_repo`, 복제는 `read:repo`로도 된다). SSH를 켠 사이트에서는 `<이름>.wiki.git`을 SSH로도 복제하고 푸시한다(D-68).
- 프로젝트의 VCS가 Subversion이나 Mercurial이어도 위키는 git이다. 위키를 한 번도 쓰지 않았으면 복제는 빈 저장소(`info/refs`가 빈 광고)이고, 첫 푸시가 저장소를 만든다(`GitHttpService.rpcWiki`).
- 코드 저장소와 달리 푸시 전후 훅(브랜치 규칙, 풀 리퀘스트, 웹훅, 최근 방문 기록)이 없다. 기본 브랜치를 지우는 푸시는 거부하고, 푸시한 뒤 저장소의 기본 브랜치를 맞춘다(`WikiPushHooks`).
- push로 올라온 하위 폴더와 `.md`가 아닌 파일은 위키 화면과 REST에서 숨긴다(저장소에는 남는다).
- 화면의 오른쪽 사이드바에 `Clone this wiki locally` 상자(주소 입력과 복사 단추)가 있다(`RepositoryUrls.wikiUrlFor`). SSH를 켠 사이트에서는 HTTP와 SSH를 바꾸는 단추도 있다(`sshWikiUrlFor`).
- 시험은 `WikiGitHttpTest`(JGit으로 실제 복제와 푸시), `WikiSshCloneTest`(복제 상자의 SSH).

## 검증 (W6)

- 전체 시험 3,149건 통과(실패 0, 2026-11-01). D-61 보강(켜기와 끄기, 이력 따라가기, 위키 링크, 첨부) 뒤에는 3,199건이고 스키마 시험의 의도한 추가 컬럼 목록에 `project_menu_setting.wiki`를 올려 통과했다.
- 전 화면 순회 `wiki-menu`: 132/132 통과, 이전 기준(`theme-bs5`)과 비교해 새 문제 0, 고친 문제 0, 상태 변화 0, 사라진 화면 0, 새 화면 11(위키). 메뉴에 `Wiki` 탭이 모든 프로젝트 화면에 더해졌지만 깨진 곳은 없다.
- Playwright로 홈, 편집, 이력, 비교, 복제 주소 상자를 확인했다. 실제 서버에서 `seedWiki`(REST로 페이지 5개와 수정 이력)가 동작했다.
- 남은 한계: 하위 경로, 위키 변경 알림과 웹훅, 사이트 데이터 내보내기에 위키가 없다(저장소 디렉터리를 따로 백업한다).

## 위키 링크 (D-61, `WikiLinks`)

- 문법은 GitHub와 Forgejo와 같다: `[[페이지]]`, `[[글자|페이지]]`(공백 제목은 하이픈 이름으로 푼다), `[[https://...]]` 바깥 주소, 그림 `[[그림.png]]`와 `[[설명|그림.png]]`(상대 경로는 `uploads/` 아래로 본다). 없는 페이지로 가는 링크는 새 페이지 만들기(`_new?title=`)로 간다. 올바르지 않은 제목, 코드 블록, 인라인 코드 안은 바꾸지 않는다.
- 렌더링 뒤 상대 링크(`[글](Install-Guide)`)를 위키 주소로 바꾼다. 위키 첫 화면이 `/wiki`라서 그대로 두면 `/Install-Guide`로 풀리기 때문이다. `uploads/...`는 첨부 파일 주소(`_uploads`)로 바꾼다. 마크다운 원문은 clone한 위키에서도 읽히도록 상대 경로를 유지한다.
- 본문, `_Sidebar`, `_Footer`에 모두 적용한다. 시험은 `WikiLinksTest`, `WikiViewTest`.

## 첨부 파일 (D-61)

- 첨부 파일은 위키 저장소의 `uploads/<이름>`에 커밋 한 개로 저장한다(clone과 백업에 함께 간다). 이름은 경로와 금지 문자를 정리하고 같은 이름이 있으면 `-1`, `-2`를 붙여 덮어쓰지 않는다. 크기 한도는 25MB와 설정의 첨부 한도 중 작은 값이다(A-315). 한도를 넘으면 413, 쓸 수 없는 이름이면 400이다.
- 서비스: `WikiService.upload`, `file`. 웹: `POST /wiki/_upload`(JSON 응답에 본문에 끼울 `markdown`), `GET /wiki/_uploads/{이름}`(이미지는 `inline`, SVG와 그 밖은 `attachment`, `nosniff`). 편집 화면에 파일 선택이 있고 올리면 커서 자리에 마크다운 조각이 들어간다.
- REST: `POST wiki/files`(멀티파트 `file`, 질의 `message`, 201과 `{"file": {name, path, size, markdown}}`), `GET wiki/files/{이름}`(내용 그대로). 쓰기는 구성원, 읽기는 프로젝트를 읽을 수 있으면 된다. CLI: `yona wiki attach`, `yona wiki file`.
- 본문에는 `![그림](uploads/그림.png)`처럼 상대 경로를 적고 화면이 `_uploads` 주소로 바꾼다. `[[그림.png]]`도 같다. 그래서 clone한 위키를 로컬에서 열어도 그림이 보인다.
- 삭제와 목록 화면은 만들지 않았다. 파일은 git으로 지운다. 시험은 `WikiServiceTest`, `WikiViewTest`, `ExternalWikiApiTest`와 CLI 저장소에 있다.

## 켜기와 끄기 (D-61)

- 프로젝트 설정의 메뉴 체크 상자에 `Wiki`가 있다(`project_menu_setting.wiki`, v1.6에 없는 컬럼이라 Hibernate가 `false` 기본값으로 추가한다). **새 프로젝트는 켜짐(생성 화면의 기본 메뉴 설정 `yona.project-default-menus`에 `wiki`), 기존 프로젝트는 꺼짐**이다. 포크는 새 프로젝트로 보고 켠다. REST의 `menus`에도 `wiki`가 있다.
- 끄면 메뉴 항목, 화면 전부, REST 전부, git 복제와 푸시가 404이다(REST 메시지는 `wiki is disabled`). 위키 저장소는 지우지 않으며 다시 켜면 그대로 돌아온다.
- 사이트 데이터 내보내기는 `wiki` 컬럼을 담고, v1.6 파일처럼 키가 없으면 꺼짐으로 가져온다.
- 시험: `WikiToggleTest`, `WikiGitHttpTest`의 끈 위키.

## 단계

W1 저장소 계층(완료), W2 서비스(완료), W3 REST(완료), W4 화면(완료), W5 CLI(완료), W7 git clone과 push(완료), W6 검증과 문서(완료).
