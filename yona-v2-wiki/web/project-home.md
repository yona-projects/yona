---
title: 프로젝트 홈 (GET /:user/:project, PUT /:user/:project)
type: web
sources: [app/controllers/ProjectApp.java:85-150, app/models/History.java, app/views/project/partial_history.scala.html, app/views/project/partial_dashboard*.scala.html, app/views/project/home.scala.html, app/views/project/partial_readme.scala.html, app/views/milestone/partial_status.scala.html, app/views/common/markdown.scala.html, app/controllers/MarkdownApp.java, app/models/Milestone.java:92-279, app/models/Project.java:330-383, app/models/User.java:856-862, app/utils/Markdown.java:352-376]
updated: 2026-12-31
---

# 프로젝트 홈

## 접근

- `GET /:user/:project`: 읽기 권한(`@IsAllowed(READ)`)이 필요하다. 익명도 공개 프로젝트는 열 수 있다(익명 접근을 끈 사이트는 로그인 화면으로 보낸다).
- 소유자와 이름은 대소문자를 구별하지 않고 찾는다.
- `tabId` 쿼리로 탭을 고른다(`readme`(기본), `history`, `dashboard`). 값이 비어 있으면 `readme`이다.
- 로그인한 사용자가 열면 최근 방문 프로젝트에 기록한다([../domain/recent-visits.md](../domain/recent-visits.md)).

## 문서 제목

모델의 `title`은 `이름 - Home |:| 설명`이다. v1.6 레이아웃이 `" |:| "`로 쪼개 **첫 조각만 `<title>`에** 쓰므로 문서 제목은 `이름 - Home`이고, 마지막 조각 `설명 - 소유자/이름`이 `og:description`, `twitter:description`이 된다. 설명이 없으면 프로젝트 이름을 쓴다(v1.6은 `null` 문자열이었다).

## 화면 구성

| 영역 | 내용 |
|---|---|
| 설명 | 설명이 있으면 마크다운으로 렌더링(프로젝트 문맥 없음), 비어 있으면 안내 문구(`project.description.placeholder`). 수정 권한자에게만 수정 버튼이 있다. 입력란(255자까지)에는 현재 설명이 들어간다 |
| 복제 주소 | 코드 메뉴가 켜져 있고 코드를 볼 수 있을 때만(D-170). 로그인했으면 `사용자@`가 들어간 주소(Subversion은 넣지 않는다). SSH 접근을 켠 사이트에서는 HTTP와 SSH를 고르는 단추가 있다 |
| 탭 | README / 이력 / 대시보드 링크. 활성 탭에 `active` |
| README | 저장소 `HEAD`의 `README.md`, 없으면 `readme.md`. Subversion은 이어서 `trunk` 아래도 찾는다. 없으면 안내 문구와, 커밋을 만들 수 있는 사용자에게 `/:user/:project/postform?readme=true` 링크(Subversion은 안내 `project.svn.readme`만). 있으면 파일 이름 헤더, 렌더링한 본문, 커밋을 만들 수 있는 사용자에게 편집 링크(Subversion은 없다) |
| 새 이슈, 포크 | 이슈 메뉴가 켜져 있으면 새 이슈, 코드 메뉴가 켜져 있고 포크를 지원하는 저장소 종류이며 코드를 볼 수 있으면 포크(I-313) |
| 마일스톤 요약 | 마일스톤 메뉴가 켜져 있고 열린 마일스톤이 있으면 마감일이 가장 이른 것 하나 |
| 구성원 | 사이트 관리자 역할을 뺀 구성원, 이름 오름차순. 보는 사람의 언어가 영어이면 영문 이름 |
| 구성원 추가 링크 | 프로젝트 `UPDATE` 권한자(관리자). 구성원 화면을 열 수 있는 사람과 같다(v1.6은 라벨 `UPDATE` 권한자인 구성원) |
| 탈퇴 | `LEAVE` 권한이 있고 역할을 가진 구성원(소유자 제외)에게 버튼과 확인 대화상자. 호출 주소는 `/:user/:project/member/:id/delete` |

### README 선택 규칙

1. 저장소에서 README 파일을 읽을 수 없으면 README는 "없음"이다.
2. 있으면, 코드 메뉴가 꺼져 있고 README 게시글(`posting.readme = true`)이 있으면 **게시글 본문**을, 아니면 **파일 내용**을 보여 준다. (README 파일이 없으면 게시글이 있어도 안내 문구가 나온다. v1.6과 같다.)
3. 파일 내용은 상대 경로 이미지와 링크를 저장소 주소로 바꾼 뒤 프로젝트 문맥 파이프라인(이슈 링크, 자동 링크 포함)으로 렌더링한다([markdown.md](markdown.md)). v1.6의 결함 가운데 문서 맨 앞의 링크를 놓치는 것(R-14), 다른 프로젝트 이슈의 문구가 두 번 붙는 것(R-15), 권한에 따라 다른 결과가 캐시로 공유되는 것(R-16)은 고쳤다.

### 마일스톤 요약 ([../domain/milestone-status.md](../domain/milestone-status.md))

제목 링크 `/:user/:project/milestone/:id`, 마감일이 있으면 `Due Date <날짜> (<남은 기간>)`이고 지연이면 `over` 클래스, 진행 막대 `width: <완료율>%`, `<닫힌 수> / <열린 수 + 닫힌 수>`.

## 설명 수정 (`PUT /:user/:project`)

로그인해야 하고(안내 flash) 수정 권한이 있어야 한다. 요청 본문은 JSON `{"overview": "..."}`이고 응답은 `{"overview": "저장한 값"}`이다. 문자열이 아닌 값이면 `null`을 저장한다(v1.6 `textValue()`와 같다). 255자를 넘으면 저장하지 않고 본문 없는 `400`이다.

## 마크다운 미리보기 (`POST /markdown/:user/:project`)

본문 JSON `{"body": "...", "breaks": true}`를 받아 렌더링한 HTML 조각을 `text/html;charset=UTF-8`로 돌려준다. `breaks` 값은 v1.6에서도 쓰이지 않는다. 프로젝트가 없거나 읽을 수 없으면 프로젝트 문맥 없이 렌더링한다(v1.6은 이 경우의 동작이 정의되어 있지 않다, A-19).

## 이후 채운 부분

- **이력 탭, 대시보드 탭**: 동등성 점검(9d)에서 구현했다. 아래 "이력 탭", "대시보드 탭" 절을 본다.

## 이력 탭 (`tabId=history`) (동등성 점검 9a에서 추가)

`tabId`가 `history`이면 컨트롤러가 이력 목록을 만든다(`ProjectHistoryService`, v1.6 `ProjectApp.getProjectHistory`. v1.6은 대시보드 탭에서도 만들었다). 제목 키는 `project.history.recent`(이력), `project.dashboard`(대시보드)이다.

- 재료: 최근 커밋 10개(`getHistory(0, 10)`, 커밋이 하나도 없으면 비어 있다), 최근 만든 열린 이슈 10개(`createdDate` 내림차순. v1.6은 닫힌 이슈와 초안도 담았다), 최근 만든 게시글 10개, 최근 받은 풀 리퀘스트 10개(`toProject`, `created` 내림차순). 코드를 볼 수 없는 사람에게는 커밋과 풀 리퀘스트를 뺀다.
- 한 줄(`History`): 누가(who), 사용자 페이지 주소와 아바타, 시각(when), 종류(what: `commit`, `issue`, `post`, `pullrequest`), 짧은 제목(`#번호`, 커밋은 짧은 번호. Git은 7자리, Mercurial은 12자리), 내용(how: 제목, 커밋은 첫 줄), 주소(url). 주소는 `/소유자/프로젝트/commit/번호`, `issue/번호`, `post/번호`, `pullRequest/번호`이고 앞에 컨텍스트 경로가 붙는다. 소유자는 프로젝트의 실제 소유자이다(v1.6은 **요청 주소에 쓴 값**이었다).
- 사용자: 이슈, 게시글은 작성자 로그인 ID로, 풀 리퀘스트는 보낸 사람으로 사용자를 찾아 이름(who), `/로그인ID`, 아바타를 쓴다. 커밋은 작성자 이메일이 등록된 사용자이면 같게 쓰고, 아니면 who는 커밋 작성자 이름이고 주소는 `#`, 아바타는 기본 이미지(`images/default-avatar-64.png`)이다.
- 정렬: 모두 모아 시각 내림차순(같은 시각은 커밋, 이슈, 게시글, 풀 리퀘스트 순서를 유지한다).
- 화면(`partial_history`): `ul.activity-streams`의 `li.activity-stream`마다 아바타(32px, 사용자 페이지 링크), 머리글 `project.history.item`(HTML 메시지: `{0}` 사용자 링크(`a.actor`), `{1}` 종류 문구 `project.history.type.<what>`, `{2}` `span.whereis` 안에 짧은 제목 링크(`a.where`)와 내용 링크(`a.title`)), 시각(`agoOrDateString`, 툴팁은 날짜 문자열).

## 대시보드 탭 (`tabId=dashboard`)

`partial_dashboard`가 그린다. 비율의 분모는 하위 이슈를 포함한 열린 이슈 수이다. v1.6은 하위 이슈를 뺀 수였다. 비율은 v1.6처럼 정수 부분만 쓴다(`getPercent(수, 분모)` = `(수 / 분모 * 100)`의 정수 부분, 분모가 0이면 `0`).

- **이슈 메뉴가 켜져 있을 때 왼쪽**: "담당자별 열린 이슈"(`project.dashboard.openIssuesByAssignee`), "마일스톤별 열린 이슈"(`project.dashboard.openIssuesByMilestone`).
  - 담당자별: 열린 이슈(하위 이슈 포함)가 0이면 `issue.is.empty`와 새 이슈 링크(`issue.menu.new`, 새 창)를 보인다. 아니면 프로젝트의 담당자(`project.assignees`)마다 열린 이슈 수(하위 이슈 포함, 이슈의 담당자 기준)가 0보다 크면 한 줄(아바타 20px, 이름, `@로그인ID`, 수, 비율 막대 `text-bg-warning`, 비율이 0이면 `empty`, 링크는 이슈 목록 `?state=open&assigneeId=사용자번호`)을 보이고, 마지막에 항상 "담당자 없음" 줄(`issue.noAssignee`, 담당자가 없는 열린 이슈 수, 링크 `assigneeId=-1`)을 보인다.
  - 마일스톤별: 열린 마일스톤(`findOpenMilestones`, 마감일 오름차순)이 없으면 `milestone.is.empty`와 새 마일스톤 링크(`milestone.menu.new`. 만들 수 있는 사람에게만, D-170)이다. 있으면 마일스톤마다 열린 이슈 수가 0보다 크면 한 줄(제목 링크 `?state=open&milestoneId=번호`, 수, 완료율 막대 `bg-success`, 툴팁 `완료율%`)을 보이고, 마지막에 "마일스톤 없음" 줄(`issue.noMilestone`, 마일스톤이 없는 열린 이슈 수, 링크 `milestoneId=-1`, 막대 없음)을 보인다.
- **풀 리퀘스트 메뉴가 켜져 있고 풀 리퀘스트를 지원하는 저장소 종류이며 코드를 볼 수 있을 때 왼쪽 아래**(이슈 메뉴도 켜져 있으면 앞에 구분선): "풀 리퀘스트"(`project.dashboard.pullRequests`). 최근 받은 열린 풀 리퀘스트 10개를 한 줄씩(보낸 사람 아바타 링크 `pullRequests?contributorId=번호`, 제목 링크, 라벨과 담당자 아바타, 만든 시각)과 "더 보기"(`project.dashboard.more`, 열린 풀 리퀘스트 수가 인자이고 HTML 메시지) 링크를 보인다. 없으면 `pullRequest.is.empty`와 새 풀 리퀘스트 링크이다. 링크는 로그인한 게스트에게는 없다(I-313).
- **이슈 메뉴가 켜져 있을 때 오른쪽**: "라벨별 열린 이슈"(`project.dashboard.openIssuesByLabel`). 프로젝트의 이슈 라벨 스타일 시트(`issue/labels.css`)를 불러오고, 분류별로 `dl.overview-label`에 분류 이름(`dt`)과 라벨마다 한 줄(라벨 링크 `?state=open&labelIds=번호`, 열린 이슈 수)을 보인다. v1.6은 분류 순서가 해시 순서이다(A-102는 이름순).
- 이슈 목록 링크는 `/소유자/프로젝트/issues?state=open&키=값`이다(`makeIssuesLink`).

### v1.6 동작과 지금(R-68)

1. v1.6은 담당자 수와 라벨 수가 하위 이슈를 포함하지만 비율의 분모는 하위 이슈를 뺀 수라 100%를 넘을 수 있었다. v2는 분모도 하위 이슈를 포함한다.
2. 마일스톤 이름 줄은 열린 이슈가 있는 마일스톤만 나오고, 완료율은 마일스톤의 전체 이슈(닫힘 포함) 대비 닫힌 이슈 비율이다.
3. `tabId`가 `readme`, `history`, `dashboard`가 아니면 v1.6은 `MatchError`(500)이다(손으로 만든 주소, v2는 내용 없는 탭 화면이다).
4. v1.6은 이력 주소의 소유자가 요청 주소에 쓴 대소문자 그대로였다. v2는 프로젝트의 실제 소유자를 쓴다.

