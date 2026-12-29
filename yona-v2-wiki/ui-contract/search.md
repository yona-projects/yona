---
title: UI 계약 - 통합 검색 (search)
type: ui-contract
sources:
  - src/main/resources/templates/search/partial-search.html
  - src/main/resources/templates/search/partial-items.html
  - src/main/resources/templates/search/partial-milestones.html
  - src/main/resources/templates/search/partial-projects.html
  - src/main/resources/templates/search/partial-users.html
  - src/main/resources/templates/search/result-organization.html
  - src/main/resources/templates/search/result-project.html
  - src/main/resources/templates/search/result-site.html
  - src/main/kotlin/dev/yona/web/search/SearchController.kt
  - src/main/kotlin/dev/yona/web/search/SearchRowAssembler.kt
  - src/main/kotlin/dev/yona/web/search/SearchRows.kt
  - src/main/kotlin/dev/yona/domain/search/SearchService.kt
  - src/main/kotlin/dev/yona/domain/search/SearchSnippets.kt
updated: 2026-12-29
---

# UI 계약: 통합 검색 (`search/`)

> 실패 문구의 표는 요청이 서버의 처리기에 닿은 경우이다. 화면을 연 뒤 세션이 끝났거나 2단계 인증이 의무가 되어 요청이 로그인 화면이나 2단계 인증 설정 화면으로 넘어갔으면, 표의 상태별 문구 대신 그 까닭(`user.login.alert`, `twoFactor.enforced`)을 보인다. `error.failedTo`처럼 상태를 함께 적는 문구에는 상태 자리에 401이나 403과 그 까닭이 들어가고, `data-request-method` 단추는 새로 고친 화면에 서버의 안내가 보인다. 후보 검색과 주기 갱신은 알리지 않는다. 규칙은 [shell-scripts.md](shell-scripts.md) 3.1절과 3.2절에 있다(A-768).

기존 설명은 [web/search.md](../web/search.md). 공통 규칙(CSRF, 접근 검사 순서, 반응형)은 [board.md](board.md#공통-규칙)를 본다. 검색 입력란(상단 바의 검색 상자와 범위 드롭다운)은 `common/navbar.html`(`shell` 담당)이 그리고, 여기서는 그 상자가 보내는 요청과 결과 화면을 다룬다.

## 영역 요약

| 템플릿 | URL (메서드) | 컨트롤러 (`web/search/SearchController.kt`) | 용도 |
|---|---|---|---|
| `search/result-site.html` | `/search` (GET) | `searchInAll` | 전체 범위 결과. 틀 `layout/site-layout('NONE')` |
| `search/result-organization.html` | `/organizations/{organizationName}/search` (GET) | `searchInAGroup` | 조직 범위. 틀 `layout/organization-layout`, `organization/header`, 그룹 사이드바 `organization/menu :: sidebar` |
| `search/result-project.html` | `/{user}/{project}/search` (GET) | `searchInAProject` | 프로젝트 범위. 틀 `layout/project-layout('NONE')`, 프로젝트 사이드바 `project/menu :: sidebar(..., 'NONE')` |
| `search/partial-search.html` | (조각 `search(sidebar)`) | 위 세 화면이 쓴다 | 탭 목록, 검색 폼, 결과 제목, 결과 영역, 키워드 강조 스크립트 |
| `search/partial-items.html` | (조각 `items`) | 이슈, 게시글, 이슈 댓글, 게시글 댓글, 코드 리뷰 결과 | 글 목록 모양 결과 |
| `search/partial-milestones.html` | (조각 `milestones`) | 마일스톤 결과 | |
| `search/partial-users.html` | (조각 `users`) | 사용자 결과 | |
| `search/partial-projects.html` | (조각 `projects`) | 프로젝트 결과(프로젝트 범위에는 없음) | |

세 `result-*` 화면의 `title`은 메시지 키 `title.search`를 `#{__${title}__}`로 푼 글자이다.

## 요청 계약

공통 쿼리: `keyword`(필수. 공백만이어도 유효), `searchType`(필수), `pageNum`(1부터, 선택).

| 규칙 | 결과 | 근거 |
|---|---|---|
| `keyword`가 비었거나 없음, `searchType`이 비었거나 없음 | 400 `ErrorViews.badRequest()` | `SearchController.kt` |
| `searchType`이 `auto, user, project, issue, post, milestone, issue_comment, post_comment, review` 가운데 하나가 아님(대소문자 구분) | 400 | `SearchService.kt` |
| 프로젝트 범위에서 `searchType=project` | 400 | `SearchController.kt` |
| 조직 범위에서 없는 조직 | 400(404가 아니다) | |
| 조직 범위에서 `yona.hide-project-listing`이 켜져 있고 보는 사람이 그 조직의 구성원도 관리자도 아님 | 400 | |
| `pageNum`이 숫자가 아니거나 1보다 작음 | 400 | |
| 프로젝트 범위에서 프로젝트를 읽을 수 없음 | `@IsAllowed(READ)`가 먼저 막아 403(익명은 로그인 화면). 프로젝트가 없어도 같다 | `ProjectCheckStage.kt` |

- 접근 검사 순서: `/search`와 조직 범위는 클래스의 `@AnonymousCheck`만 있어, 사이트가 익명 접근을 막았으면(`allows-anonymous-access=false`) 익명을 `/users/loginform?redirectUrl=<요청 경로>`로 보낸다(`AnonymousCheckStage.kt`, GET이면 질의 문자열도 `redirectUrl` 값에 `%3F`와 함께 실린다).
- 응답은 항상 HTML이다(JSON 분기 없음). 읽기 전용 트랜잭션.
- `searchType=auto`(상단 바 검색의 기본값, `common/navbar.html`)이면 건수가 있는 첫 종류로 정한다. 순서는 이슈, 사용자, 프로젝트, 게시글, 마일스톤, 이슈 댓글, 게시글 댓글, 코드 리뷰이고 모두 0이면 이슈(`SearchService.kt`). 그 밖의 종류는 건수가 0이어도 그대로 쓴다. `auto`로 들어온 요청은 화면이 주소의 `searchType`을 확정된 종류로 바꾼다(아래 4절).

## 화면: 결과 (`partial-search.html`)

### 1. 화면 개요

모델 `search(SearchView)`: `keyword`, `searchType`(확정된 종류), `counts`, `rows`, `totalPageCount`, `action`(폼이 보낼 주소), `projectScoped`(`web/search/SearchRows.kt`). `counts`는 종류별 건수를 모두 센다. 프로젝트 범위는 `projects`를 세지 않아 0(`SearchService.kt`). 쪽 크기는 20(`SearchService.kt`).

### 2. 레이아웃 계약

| 영역 | 내용 | 근거 |
|---|---|---|
| 머리 `.site-breadcrumb-outer` | 제목 `title.search`. 전체 범위에만 있다. 조직과 프로젝트 범위에서는 그 맥락의 사이드바가 왼쪽에 있고 제목은 본문(`.shell-main`) 맨 위 `h3`이다(D-141) | `partial-search.html` |
| 왼쪽 `col-lg-2` | 탭 목록 `.search-category-wrap`. 항목마다 이름과 건수 배지 `.num-badge`(천 단위 쉼표) | |
| 오른쪽 `col-lg-10` | 검색 폼(`.search-box-wrap`), 결과 제목, 결과 영역 `.search-result-wrap`(맨 앞에 주소 정리 스크립트) | |

- 탭: `이슈`, `사용자`, `프로젝트`(프로젝트 범위에서는 항목 없음, `th:unless="${search.projectScoped}"`), `게시판`, `마일스톤`, `이슈 댓글`, `게시판 댓글`, `코드 리뷰` 순서. 현재 탭은 `active` 클래스, 건수가 0인 탭은 `empty` 클래스(`th:class`의 두 값을 이어 붙임). 둘 다 CSS로만 구분되고 클릭은 막히지 않는다.
- 결과 제목은 `search.result.title(건수, 종류 이름)`을 `th:utext`로 그린다. 한국어 문구는 `{1}에서 <strong>{0}</strong> 건이 검색되었습니다`(`messages_ko_KR.properties`). 키워드는 제목에 들어가지 않는다.
- 결과 영역은 `th:switch`: `user` → `partial-users`, `project` → `partial-projects`, `milestone` → `partial-milestones`, 그 밖 → `partial-items`.
- 빈 결과: 목록 대신 `div.empty-result`에 문구 `search.result.empty`와 `search.result.empty.hint`를 보인다(각 조각의 끝, A-598). 쪽 막대는 없다.
- 반응형: 이 화면에 `hide-in-mobile` 같은 별도 클래스는 없다. `col-lg-2`/`col-lg-10`은 992px 미만에서 탭 목록 위, 결과 아래로 쌓인다.

### 3. 동작 요소 표

| 요소 | 종류 | 조건 | 동작 | 요청 | 응답과 이어지는 동작 | 권한 | 근거 |
|---|---|---|---|---|---|---|---|
| 탭 링크 `a[data-toggle=search-category][data-type]` | 링크(`href="#"`) | 항상(건수 0 포함) | 기본 이동을 막고 숨은 `searchType`을 그 탭의 종류로 바꾼 뒤 `#searchInnerForm`을 제출. `pageNum`은 보내지 않으므로 1쪽 | `GET {action}?searchType=<type>&keyword=<현재 입력값>` | 같은 화면을 새로 그림 | 범위 규칙 | `partial-search.html` |
| 키워드 `#searchKeyword[name=keyword]` | 입력란 | 항상 | 입력. Enter는 폼 제출 | `keyword` | | | |
| 숨은 `searchType` | 숨은 입력 | 항상 | 현재 종류 | | | | |
| `검색` 단추 | 제출 | 항상 | 폼 제출 | `GET {action}?searchType=&keyword=` | | | |
| 결과 제목 링크 | 링크 | 줄에 `titleUrl` | 글, 이슈 등으로 이동 | `GET <titleUrl>` | | 대상 화면 | `partial-items.html` |
| 발췌 영역 | 링크 | `snippetsUrl != null`(커밋에 달린 코드 리뷰 댓글) | 발췌 전체가 링크 | `GET <snippetsUrl>` | | | `partial-items.html` |
| 프로젝트 링크 `.project-link` | 링크 | `projectLabel != null`(전체와 조직 범위만) | 프로젝트로 | `GET /{owner}/{name}` | | | `partial-items.html` |
| 작성자 링크 | 링크 | `authorName != null` | 사용자 페이지. 툴팁은 로그인 ID | `GET /{loginId}` | 이름이 없으면 글자 `noAuthorText`(이슈 계열 `issue.noAuthor`, 게시글 댓글 `posting.noAuthor`) | | `partial-items.html` |
| 시각 | 글자 | 항상 | 툴팁은 전체 시각, 글자는 상대 시각 | | | | `partial-items.html` |
| 쪽 막대 `#pagination` | `esm/Pagination.js` | `rows`가 비어 있지 않을 때 | 이전, 다음 링크는 현재 URL에서 `pageNum`만 바꿈(`auto`로 들어왔으면 주소 정리 뒤의 확정된 종류가 실린다). 번호 입력 Enter도 이동 | `GET <현재 URL>&pageNum=N` | 키 `←`, `→`도 이 링크를 따라간다(`Pagination.js`) | | `partial-items.html` |
| 사용자 줄 | 링크 둘 | | 아바타와 `이름 (@loginId)` 링크 | `GET /{loginId}` | 기본 아바타가 아니면 32x32 `alt=이름` | | `partial-users.html` |
| 프로젝트 줄 | 링크 | | 아바타, `owner/name` 링크, 포크이고 보는 사람이 원본을 읽을 수 있으면 원본 프로젝트 링크 | `GET /{owner}/{name}` | 개요(`overview`), 생성 시각, 마지막 코드 갱신 시각(있을 때) | | `partial-projects.html` |
| 마일스톤 줄 | 링크 | | 제목 링크 | `GET {프로젝트}/milestone/{id}` | 마감일이 있으면 `기한 <strong>날짜</strong> (남은 기간)` | | `partial-milestones.html` |

### 4. 스크립트 동작

- 인라인 스크립트 둘(주소 정리 `partial-search.html`, 탭과 강조)과 각 결과 조각 안의 `yona.Pagination.update($("#pagination"), totalPageCount)`.
- 주소 정리(`searchType=auto` 쪽 이동): 결과 영역을 그리기 전에 실행한다. 현재 주소의 `searchType`이 `auto`이면 확정된 종류(`current`)로 바꾼 주소를 `history.replaceState`로 주소 표시줄에 넣는다(다른 쿼리와 해시는 그대로, 새 기록을 만들지 않는다). 쪽 링크가 현재 주소(`document.URL`)에서 만들어지므로 쪽을 넘겨도 같은 종류에 머문다. `auto`가 아니면 아무것도 하지 않는다. 같은 화면 안의 이 스크립트가 `Pagination.update`보다 먼저 실행된다.
- 키워드 강조: 문서가 준비되면 `.search-result-wrap .search-content-body, .search-result-wrap .title` 각각의 **글자(text)**를 읽어, `#searchKeyword` 값을 앞뒤 공백을 지우고 정규식 특수문자를 이스케이프한 뒤 대소문자 무시(`ig`)로 찾아 `<strong class="keyword">`로 감싼다. 조각마다 `&`, `<`, `>`, `"`를 HTML 인코딩해 `.html()`로 다시 넣는다. 키워드가 비면(공백만) 빈 문자열 정규식이 되어 `lastIndex`를 올리며 건너뛴다.
- 선택자는 `.search-result-wrap` 안으로 한정된다. 결과 영역 밖의 `.title` 요소(조직 머리의 드롭다운 등)는 처리를 받지 않는다.
- 로컬 저장소, 쿠키, 폴링은 쓰지 않는다. 지연 로딩 없음.

### 5. 단축키

`←`, `→`(`Pagination`이 등록, 입력란에 초점이 있으면 무시). 상단 검색 단축키 `ALT+S`는 `common` 담당이다. 이 화면의 키맵 모달은 없다.

### 6. 팝업, 툴팁

팝업 없음. 툴팁(`data-bs-toggle="tooltip"`): 결과의 작성자 링크(로그인 ID), 사용자 아바타(로그인 ID).

### 7. 요청과 응답

위 "요청 계약" 표. 성공은 200 HTML이다. 결과가 없어도 200.

### 8. 권한 행렬: 무엇이 검색되는가

가시성은 서버 쿼리가 정한다(`SearchService.kt`). 화면이 숨기는 것은 없다.

| 종류 | 비로그인 | 로그인 | 비고 |
|---|---|---|---|
| 이슈, 게시글, 마일스톤, 댓글, 코드 리뷰 | 공개 프로젝트의 것만(`hide-project-listing`이면 아무것도 없음). 코드 리뷰는 코드 접근을 구성원으로 제한한 프로젝트의 것을 뺀다 | 공개 프로젝트, 내가 구성원인 프로젝트, 내 조직의 비공개가 아닌 프로젝트(전체 범위). 조직 범위에서 조직 구성원이면 공개와 보호 프로젝트 | `hide-project-listing`이면 공개라는 이유만으로는 나오지 않는다(소속 조직의 공개 프로젝트는 나온다). 로그인한 사용자는 읽기 조건(`ReadConditions`)도 맞아야 하므로 게스트 계정은 구성원이 아닌 공개 프로젝트의 것을 찾지 못한다. 코드 접근을 제한한 프로젝트의 코드 리뷰는 구성원만 찾는다. 이슈 초안과 초안의 댓글은 누구에게도 나오지 않는다 |
| 사용자 | **전체 범위에서는 아무도 찾지 못한다** | 활성 사용자 전체 | 조직 범위는 그 조직 구성원만, 프로젝트 범위는 그 프로젝트 구성원만 |
| 프로젝트 | 공개 프로젝트(숨김 설정이면 없음) | 공개, 내 조직의 비공개가 아닌 프로젝트, 내가 구성원인 프로젝트. 숨김 설정이면 공개라는 이유만으로는 나오지 않는다 | 게스트 계정은 구성원이 아닌 공개 프로젝트를 찾지 못한다 |
| 내가 쓴 글, 내가 담당한 이슈 | 권한을 잃은 프로젝트에서는 찾지 않는다(R-50-5, 시험 고정) | | v1.6은 찾았다([search-F1](#발견-사항)) |

프로젝트 범위는 라우트에서 읽기 권한을 이미 확인하므로 프로젝트와 키워드만 보고, 코드 리뷰만 코드 접근 제한을 더 본다. 조직의 OAuth 앱 정책(X-39)이 막는 조직의 비공개, 보호 프로젝트는 외부 REST 검색(`ExternalSearchApiController`)의 결과에서 빠진다(`deniedOrganizations`). 이 화면은 앱의 토큰으로 부르지 않으므로 해당이 없다.

### 9. 빈 상태, 경계 값

- 쪽당 20개(`SearchService.PAGE_SIZE`). `pageNum`은 1부터.
- 키워드는 대소문자 무시 부분 일치(`lower(...) like`)이고 `%`, `_`, `\`는 글자 그대로이다(`LikeEscape.contains`). 찾는 필드: 이슈와 게시글은 제목, 본문. 마일스톤은 제목, 설명. 댓글은 내용. 사용자는 이름, 로그인 ID. 프로젝트는 개요, 이름.
- 정렬: 이슈, 게시글, 댓글, 코드 리뷰는 작성 시각 내림차순(같으면 id 내림차순). 마일스톤은 마감일 내림차순(없는 것은 맨 뒤). 사용자와 프로젝트는 이름 오름차순.
- 발췌: 키워드 앞뒤 40자를 한 조각으로 하고 겹치거나 이어지면 합친다(`SearchRowAssembler.THRESHOLD`, `SearchSnippets.kt`). 본문 전체보다 짧으면 조각 뒤에 `.....`가 붙는다(`partial-items.html`). 키워드가 본문에 없으면(제목에만 있을 때) 발췌 줄이 없다. 사용자 가입일은 `MMM dd, yyyy`(미국 로캘).
- 결과 줄 구성: 이슈, 게시글은 `#번호` + 제목 링크(`title` 클래스 포함). 댓글 계열은 `#번호` + `Re) 글제목` 링크(주소 뒤에 `#comment-{id}`, `title` 클래스 없음). 코드 리뷰는 풀 리퀘스트가 있으면 `#번호`와 `Re) 제목`, 커밋이면 제목 줄 없이 발췌 전체가 링크(`SearchRowAssembler.kt`).
- 시험: `SearchTest`(오류, 공백 키워드, AUTO, 탭 8개와 empty, 제목의 건수, 가시성, 발췌, 쪽, 사용자, 프로젝트, 마일스톤, 댓글, 코드 리뷰, 조직, 프로젝트 범위), `SearchHiddenListingTest`, `SearchMissingAuthorTest`(탈퇴한 작성자), `SearchSnippetsTest`와 `LikeWildcardTest`(도메인), `ExternalSearchApiTest`(API 쪽).

## 발견 사항

| 번호 | 내용 | 근거 |
|---|---|---|
| search-F1 **[수정함, 2026-12-28]** | 지금은 클래스 설명이 실제 동작과 같고 쓰지 않는 속성이 없다. 고치기 전: `SearchService`의 클래스 설명은 "내가 쓴 글과 담당한 이슈는 권한을 잃은 프로젝트에서도 찾는다"고 적었지만 코드와 시험은 찾지 않았다(R-50-5). `Spec.authorPath`와 `Spec.assignee`는 선언만 있고 쓰이지 않았다. 마지막의 `like 이스케이프` 설명 주석도 빈 자리를 가리켰다 | `SearchService.kt` |
| search-F2 **[검증: v1.6 결함 유지, 미수정(v1.6과 같아 지침대로 유지)]** | 조직 범위의 오류는 모두 400이다. 없는 조직도 404가 아니라 400(`ErrorViews.badRequest()`)이고 본문은 프로젝트 틀이 아닌 기본 오류 화면이다. 프로젝트 범위의 `keyword`, `searchType` 오류도 400 | `SearchController.kt` |
| search-F3 **[빈 안내 문구는 추가함, A-598]** | `search.result.title`에는 키워드가 들어가지 않고 건수와 종류 이름만 있다. 결과가 0건이면 제목은 "0 건이 검색되었습니다"이고, 지금은 `div.empty-result`에 안내 문구 두 줄이 있다(고치기 전에는 내용 없는 요소였다) | `partial-search.html`, `partial-items.html` |
| search-F4 **[검증: v2 신규 결함, 수정됨 A-460]** | 강조 스크립트의 `.title` 선택자가 결과 영역으로 한정되지 않아 결과 줄이 아닌 `.title` 요소(조직 범위의 `organization/header.html` `div.dropdown-menu.flat.right.title`)의 HTML이 글자로 바뀌어 안쪽 마크업이 사라졌다. (2026-11-11 수정: 선택자를 `.search-result-wrap .search-content-body, .search-result-wrap .title`로 한정했다) | `partial-search.html`, `organization/header.html` |
| search-F5 **[검증: v1.6 결함 유지, 미수정(v1.6과 같아 지침대로 유지)]** | 탭은 건수가 0이어도 클릭할 수 있고, 클릭하면 그 종류로 `searchType`을 보낸다(AUTO 해석을 거치지 않는다). 프로젝트 범위에서 `searchType=project`를 직접 보내면 400이다 | `partial-search.html`, `SearchController.kt` |
| search-F6 **[검증: v1.6 결함 유지, 수정함(A-462, 2026-11-11)]** | 쪽 이동의 `Pagination`은 `document.URL`을 기준으로 `pageNum`만 바꾸므로 AUTO로 들어온 첫 화면의 URL(`searchType=auto`)이 쪽 링크에도 남았고, 다른 요청 사이에 건수가 바뀌면 쪽을 넘길 때 종류가 바뀔 수 있었다(추측). (2026-11-11 수정: 화면이 주소의 `searchType=auto`를 확정된 종류로 `history.replaceState` 한다) | `partial-search.html`, `Pagination.js` |
| search-F7 **[검증: v1.6 결함 유지, 미수정(v1.6과 같아 지침대로 유지)]** | 사용자 결과 아바타 `img`는 기본 아바타일 때 크기 속성이 없다(`helper.isDefaultAvatar`) | `partial-users.html` |

## 범위 점검

| 템플릿 | 다룬 절 |
|---|---|
| `search/partial-search.html` | 결과 화면(1~9) |
| `search/partial-items.html` | 결과 화면 3, 9 |
| `search/partial-milestones.html` | 결과 화면 3, 9 |
| `search/partial-projects.html` | 결과 화면 3, 9 |
| `search/partial-users.html` | 결과 화면 3, 9 |
| `search/result-organization.html` | 영역 요약, 요청 계약 |
| `search/result-project.html` | 영역 요약, 요청 계약 |
| `search/result-site.html` | 영역 요약, 요청 계약 |

조사한 템플릿 8개 / 담당 8개. 따라간 코드: `SearchController`, `SearchRowAssembler`, `SearchRows`, `SearchService`, `SearchSnippets`, `Pagination.js`, `ShortcutKey.js`, `AnonymousCheckStage`, `ProjectCheckStage`.

## 갱신 기록 (2026-11-11 재조사)

- 다시 확인한 템플릿 8개: `search/partial-search.html`, `partial-items.html`, `partial-milestones.html`, `partial-projects.html`, `partial-users.html`, `result-organization.html`, `result-project.html`, `result-site.html`. 함께 `SearchController`(`SearchService`, `SearchRowAssembler`는 이 기간에 바뀌지 않았다)와 `Pagination.js`를 대조했다.
- 내용을 고친 행과 문장: 7(강조 선택자 한정, `searchType=auto` 주소 정리 스크립트 설명, 쪽 막대 행, 로그인 이동 때 질의 문자열, 발견 사항 search-F4, F6의 수정 표기).
- 줄 번호만 고친 곳: 8(`partial-search.html`, `ProjectCheckStage.kt`, `AnonymousCheckStage.kt`, `Pagination.js` 인용).
- 더한 행: 4절의 주소 정리 항목 1개. 없앤 행: 없음.
- 새 발견 사항: 없음.
