---
title: 코드 브라우저
type: web
sources: [app/controllers/CodeApp.java, app/playRepository/GitRepository.java:185-640, app/playRepository/RepositoryService.java:76-125, app/views/code/view.scala.html, app/views/code/partial_view_folder.scala.html, app/views/code/partial_view_file.scala.html, app/views/code/nohead.scala.html, app/utils/TemplateHelper.scala:215-264, app/utils/TemplateHelper.scala:506-584]
updated: 2027-01-01
---

# 코드 브라우저

저장소의 폴더와 파일을 화면과 JSON으로 보여 준다. 구현: `CodeBrowserController`(웹), `CodePageAssembler`(화면 값), `CodeBrowserService`(저장소 읽기. 종류별 `CodeReader`가 맡는다), 템플릿 `code/view.html`, `code/nohead.html`. Git, Mercurial, Subversion을 지원하며 그 밖의 VCS는 `501`(`{vcs} is not supported!`)이다. Subversion은 [subversion.md](subversion.md)를 본다.

| 요청 | 동작 |
|---|---|
| `GET /:user/:project/code` | 읽기 권한. 저장소가 비었으면 처음 올리는 방법(`nohead`, 코드를 올릴 수 있는 사람에게는 `git clone` 안내 포함, D-170. 주소의 로그인 ID는 프로젝트 구성원과 쓰기나 관리 팀의 사람에게만 붙는다), 아니면 기본 브랜치의 `/code/<브랜치>`로 `303` |
| `GET …/code/:branch`, `…/code/:branch/*path` | 폴더 목록 또는 파일 보기. 위쪽 폴더(`recursiveData`)부터 차례로 그린다. 없는 경로나 브랜치는 프로젝트 안의 `404`(`code`) |
| `GET …/code/!`, `…/code/!/*path`, `…/code/:branch/!`, `…/code/:branch/!/*path` | 폴더나 파일의 메타데이터 JSON(코드 브라우저 JS가 폴더를 펼칠 때 쓴다). 없으면 빈 `404` |
| `GET …/code/:branch/download` | 브랜치를 zip으로(`Content-Disposition: attachment; filename=<프로젝트>-<브랜치>.zip`. 브랜치 이름의 `/`는 `-`로 바꾸고, ASCII가 아닌 이름은 `filename*=UTF-8''…`로 보낸다, A-147). 없는 브랜치는 `404` |
| `GET …/rawcode/:rev/*path` | 원본을 `text/plain`으로. 내용에서 문자 집합을 추정해 붙인다 |
| `GET …/image/:rev/*path` | 내용으로 감지한 이미지 종류로 |
| `GET …/files/:rev/*path` | 이름과 내용으로 감지한 종류 그대로 브라우저에서 연다(v1.6은 읽기 권한만 요구했다. v2는 다른 주소와 같이 코드 접근 제한도 본다, code-F3) |

코드를 구성원에게만 여는 프로젝트(`is_code_accessible_member_only`)는 비구성원에게 `403`이다(`@CodeAccessCheck`). 프로젝트에 직접 넣은 팀의 사람은 볼 수 있다. 브랜치와 태그를 지우거나 기본 브랜치를 바꾸는 요청도 같고(A-764), 읽기 팀으로만 코드를 보는 사람은 이 요청도 `403`이다(D-178). 설정 화면과 REST의 기본 브랜치도 같다(I-570). 프로젝트 홈의 README는 프로젝트의 소개라 v1.6처럼 그대로 보인다.

## 메타데이터 JSON

- 폴더: `{"type": "folder", "data": {이름: {type, msg, avatar, userName, userLoginId, createdDate, author, commitId(7자), commitUrl}}}`. 항목마다 **마지막으로 바꾼 커밋**의 정보이다. 이름은 정렬된 순서이다.
- 폴더 하나만 담은 중간 폴더는 건너뛰어 `one/two`처럼 합친 경로로 나온다(folder jumping). 판단은 브랜치가 아니라 HEAD의 트리로 한다(v1.6 그대로).
- 항목이 없는 폴더는 `null`이다.
- 파일: `{"type": "file", msg, author, avatar, userName, userLoginId, createdDate, commitMessage, commiter, commitDate, commitId(브랜치 머리 커밋 전체), size, isBinary, data, mimeType}`. `data`는 텍스트이고 `yona.code-browser-max-file-size`(기본 1MB) 이하일 때만 있다. 문자 집합은 내용으로 추정한다.
- 작성자는 커밋 이메일로 사용자를 찾는다. 없으면 `userLoginId`는 빈 값, `userName`은 `user.notExists.name` 문구이다.

## 화면

- 탭(Files, Branches, Tags. 브랜치와 태그를 지원하지 않는 Subversion은 탭이 없다. 커밋 탭은 없애고 도구 줄의 `#commit-history-link`로 옮겼다, A-516), 브랜치 선택 상자(`#branches`, 값은 같은 경로의 다른 브랜치 주소. 바꾸면 고른 값의 주소로 이동한다. select2 4.x의 `change`에는 `val`이 없어 한때 이동하지 못했다, A-457), 이동 경로(`#breadcrumbs`), 내려받기, 커밋 이력, 로그인하고 브랜치를 볼 때는 새 파일(`postform?path=&branch=`) 단추.
- 폴더 목록은 폴더가 앞, 파일이 뒤이다. 아이콘 클래스는 폴더 `dynatree-ico-cf`, 파일 `dynatree-ico-c`.
- 파일 보기: 작성자, 시각, 리비전(7자), 커밋 메시지, 줄바꿈 종류, Raw와 Edit(로그인하고 브랜치를 볼 때), 브라우저로 열기, 변경 이력. 본문은 LFS 파일 안내, 이미지, 이진 파일 안내, 너무 큰 파일 안내, 마크다운 렌더링(`.md` 등), 코드(`#codeVal` 숨김 + `pre#showCode`, ace가 색을 입힌다)이다.
- 브랜치와 리비전을 주소에 넣을 때는 v1.6처럼 두 번 인코딩한다(`feature/x` → `feature%252Fx`). 서버는 한 번 디코딩해 받은 값을 `UrlPaths.decodeSegmentOrSelf`로 한 번 더 디코딩한다. 경로(`*path`)는 한 번만 디코딩한다. 그래서 `SecurityConfig`가 방화벽의 `%25`, `%2F` 거부를 푼다([decisions.md] A-69).

## 브랜치 목록, 기본 브랜치, 삭제

구현: `BranchController`(웹), `BranchService`(저장소), `code/branches.html`. 브랜치를 지원하는 종류(Git, Mercurial)에서만 동작한다(`@RequiresVcs(BRANCHES)`, 아니면 `400`).

| 요청 | 동작 |
|---|---|
| `GET /:user/:project/branches` | 기본 브랜치(HEAD가 가리키는 브랜치)를 맨 위에 두고 나머지는 머리 커밋이 최근인 순서. 열: 브랜치(링크, 기본 브랜치 표시), 최근 커밋(7자리 번호, 시각), 최근 풀 리퀘스트(없으면 "No pull request…"). 수정 권한이 있고 기본 브랜치를 바꿀 수 있는 종류(Git)이면 기본이 아닌 브랜치마다 "Set as default branch", 삭제 권한이 있고 삭제를 막는 규칙 묶음이 없으면 기본이 아닌 브랜치마다 삭제 단추(확인창이 뜬다, D-31) |
| `POST …/code/:branch/setAsDefault` | 수정 권한. `HEAD`를 브랜치로 바꾼다. 비동기 요청이면 `200`, 아니면 목록으로 `303`. 기본 브랜치를 바꿀 수 없는 종류(Mercurial, D-147)이거나 올바른 브랜치 이름이 아니면 `400` |
| `DELETE …/code/:branch/` | 삭제 권한. 브랜치를 강제로 지우고 목록으로 `303`. 없는 브랜치는 `404`, 규칙 묶음이 삭제를 막으면 `403`, 기본 브랜치이면 `400` |

브랜치 이름은 참조 전체 이름(`refs/heads/master`)으로 주소에 넣고 두 번 인코딩한다. 포크한 프로젝트의 브랜치는 원본으로 보낸 풀 리퀘스트도 "최근 풀 리퀘스트"로 찾는다. 태그와 원격 참조도 목록에 나온다(v1.6 그대로).

## 커밋 이력

구현: `CommitHistoryController`(웹), `CommitHistoryService`(저장소), `code/history.html`.

| 요청 | 동작 |
|---|---|
| `GET /:user/:project/commits` | 기본 브랜치(`HEAD`)까지의 이력 |
| `GET …/commits/:branch/`, `…/commits/:branch/*path` | 브랜치까지의 이력. `*path`를 주면 그 경로를 바꾼 커밋만 |
| 쿼리 `page` | 0부터. 숫자가 아니거나 음수이면 `400` |

- 한 쪽에 25개이고 최근 것이 위이다. 열: 복사 단추와 7자리 번호(커밋 보기 링크), 메시지(첫 줄 + 나머지 접힘), 작성 시각, 작성자 아바타(알려진 사용자는 프로필 링크, 모르는 이메일은 Gravatar와 이메일 툴팁).
- 경로를 정하면 브랜치 선택과 파일 화면으로 돌아가는 링크(`.code-back-link`) 대신 이동 경로와 "코드 보기"(그 커밋 시점의 코드) 단추가 나온다. 커밋 보기 링크에 `?branch=…&path=…#경로-하이픈` 이 붙는다.
- 저장소에 커밋이 없거나 브랜치가 없으면 `404`(`error.notfound`)이다. 처음 올리는 방법은 코드 화면만 안내한다(v1.6과 같다).
- Newer, Older 링크와 `A`, `S` 단축키. 다음 쪽 링크는 읽은 마지막 커밋에 부모가 있을 때만 나온다.
- 커밋 메시지는 이스케이프한 뒤 `#번호`, `@SHA`, `@사용자` 같은 참조를 자동 링크로 바꾼다([decisions.md] A-71). 복사 단추의 Flash 대체 경로(ZeroClipboard)는 옮기지 않았다.

## v1.6과 다른 점과 재현한 결함

[decisions.md] A-67(폴더 메타데이터를 캐시하지 않음), A-68(없는 원본 파일은 `404`), A-69(방화벽 설정), A-70(이동 경로 이스케이프), A-71(커밋 메시지 이스케이프). 처음에 재현했던 [refactoring-backlog.md] R-38(폴더 이동 주소에 `#cb-…` 앵커가 붙지 않음), R-39(이진 파일 안내의 크기 표시가 비어 있음), R-40(커밋 이력의 마지막 쪽이 앞 쪽과 겹침)은 모두 고쳤다. R-38은 스크립트가 앵커를 폴더 경로로 읽게 했다(A-349).

## 테스트

`CodeBrowserServiceTest`(실제 저장소에 커밋을 만들어 폴더, 파일, 중간 폴더 건너뛰기, 이진, 큰 파일, 브랜치, 상위 폴더, 원본, zip), `CodeBrowserWebTest`, `BranchesTest`, `CommitHistoryTest`.

## 보안 점검 명세 (2026-12, 사후 작성)
결정: 2026-12-18 선생님이 점검의 높음 8건과 중간 항목을 TDD로 고치라고 하셨다(D-152). 항목마다 v1.6 원본을 먼저 읽어 정상 동작인지 결함인지 판정했고 근거는 `decisions.md`의 A-행에 있다. 이 절은 고친 뒤의 동작을 표로 고정한다.

### 저장소 파일 열기의 능동 콘텐츠 방어 (H-1, A-650)
`/{user}/{project}/files/{rev}/**`(파일 열기, 스트리밍)와 `/image/**`에 첨부와 같게 `nosniff`와 `Content-Security-Policy: sandbox`를 붙인다(PDF 제외). 시험은 `CodeBrowserWebTest` `저장소의 파일을 여는 주소는 스크립트가 실행되지 않도록...`.
