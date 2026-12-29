---
title: 마일스톤
type: web
sources: [app/controllers/MilestoneApp.java, app/models/Milestone.java, app/views/milestone/list.scala.html, app/views/milestone/create.scala.html, app/views/milestone/edit.scala.html, app/views/milestone/view.scala.html]
updated: 2026-12-29
---

# 마일스톤

구현은 `MilestoneController`, `MilestoneService`, `MilestoneStatusService`(진행 현황), 화면은 `milestone/{list,create,edit,view}.html`이다. 테스트 `MilestoneTest` 44건.

## 권한

| 요청 | 필요 권한 |
|---|---|
| 목록, 보기 | 프로젝트 읽기 |
| 만들기 폼, 만들기 | 프로젝트 안에서 마일스톤을 만들 권한(구성원). 폼은 로그인을 요구한다 |
| 수정 폼, 수정, 열기, 닫기 | 마일스톤 수정 권한(프로젝트 구성원). 폼은 로그인을 요구한다 |
| 삭제 | 마일스톤 삭제 권한(구성원) |

프로젝트 설정에서 마일스톤 메뉴를 끄면 위 주소가 모두 404이다(v1.6은 메뉴만 숨겼다).

## 목록 (`GET milestones?state=&orderBy=&orderDir=`)

- 문서 제목은 `프로젝트이름 - milestone - 소유자/프로젝트`(v1.6가 제목 키를 번역하지 않고 그대로 붙인다).
- 탭 `open`(기본), `closed`, `all`. 알 수 없는 값은 열림이다.
- 정렬은 `dueDate`(기본), `completionRate`, `title`. 마감일이 없는 마일스톤은 오름차순에서 먼저, 내림차순에서 나중이다(v1.6이 쓰던 MariaDB와 같다). 완료율은 메모리에서 정렬하며 같은 값은 번호 순이다. 알 수 없는 정렬 항목은 마감일이다(A-37).
- 항목: 이름 링크, `닫힌 이슈 / 전체 이슈`, 상태 표시(`all` 탭만), 마감일과 남은 기간(`N days left`/`N days past`/`Today`, 닫힌 마일스톤은 기간 없음), 지난 마감일은 `over`, 완료율(이슈가 있을 때만), 진행 막대, 열린 이슈와 닫힌 이슈 링크(번호 순, 담당자와 라벨 표시).
- 마일스톤이 둘 이상이면 정렬 링크(마감일, 완료율)와 검색 상자가 보인다. `title` 정렬은 주소로만 쓴다.

## 만들기와 수정

폼 입력은 `title`(필수, 입력란은 250자까지, 서버는 255자까지), `contents`, `state`(`OPEN`/`CLOSED`만 받고 그 밖은 `error.invalid`), `dueDate`(`yyyy-MM-dd`, 엄격 해석). 마감일은 그날의 마지막 초(23:59:59)로 저장한다.

- 검증 실패는 `200`으로 폼을 다시 보여 준다. 제목이 비면 `error.required`, 255자를 넘으면 `error.maxLength`, 같은 프로젝트에 같은 제목이 있으면 `milestone.title.duplicated`(수정은 제목을 바꾼 경우만 검사), 마감일 형식이 틀리면 `milestone.error.duedateFormat` 안내.
- 오류로 폼을 다시 보여 줄 때 만들기는 고른 상태를 지킨다(보내지 않았으면 열림. v1.6은 늘 열림으로 되돌렸다). 수정은 네 값 모두 보낸 값으로 보여 주고, 제목을 비워 보냈을 때만 저장된 제목을 보여 준다(v1.6 템플릿은 제목과 내용을 고치기 전의 값으로 되돌려 입력이 사라졌다).
- 수정에서 `contents`가 오지 않으면(폼 본문이 한도를 넘어 값이 사라진 경우) `413`과 `error.tooLargeText.*` 화면을 보여 준다([editor-components.md](editor-components.md)의 본문 크기 한도).
- 성공하면 `303`으로 보기 화면.
- 임시 첨부: 만들기와 수정 모두 멀티파트 폼이고, 그 폼에서 올린 첨부(`temporaryUploadFiles`)만 마일스톤으로 옮긴다. v1.6은 만들기 폼이 멀티파트가 아니라 옮겨지지 않았고, 수정은 사용자의 임시 첨부를 모두 옮겼다(R-23).

## 삭제, 열기, 닫기

- 삭제: 속한 이슈의 마일스톤을 비우고 첨부를 지운 뒤 지운다. 경로의 프로젝트와 마일스톤의 프로젝트가 다르면 보기, 수정, 열기, 닫기와 같이 `404`이다(v1.6은 삭제만 `500`). `X-Requested-With: XMLHttpRequest`이면 `204`와 목록 주소의 `Location`, 아니면 `303` 목록.
- 열기, 닫기: 상태만 바꾸고 `303` 보기 화면.

## 보기 (`GET milestone/:id`)

제목 링크, 마감일과 남은 기간(열린 마일스톤만), 상태 배지(`badge-issue-open|closed`), 진행 막대, 내용(마크다운), 첨부 목록(`data-attachments` JSON), 삭제/수정/열기·닫기 버튼(권한에 따라), 삭제 확인 대화상자. 내용이 없으면 내용과 첨부 목록을 그리지 않는다. 제목, 진행 막대, 이슈 영역은 왼쪽 본문에 있고 설명과 버튼은 오른쪽 열(`.milestone-info`)에 있으며, 목록으로 가는 것은 버튼이 아니라 "← 목록" 링크이다(A-520, A-521, A-528, A-530). 로그인한 사용자는 최근 방문 프로젝트에 기록된다.

### 이슈 영역 (`#issues`)

열림/닫힘/전체 탭(`?state=open|closed|all#issues`, 개수는 아래 목록과 같게 하위 이슈를 포함한 값(A-730)), 일괄 변경 막대(이슈를 골라야 나타나고, 고르는 상자는 구성원에게만 있다), 이슈 검색 상자(`data-toggle="item-search"`, 입력한 글로 `data-item="issue-item"` 항목을 `data-value`로 거른다. `esm/ui/ItemSearch.js`가 처리하며 v1.6의 `jquery.search.js`를 정리에서 잘못 지웠던 것을 복원했다, A-457), 이슈 목록이다. 목록은 마일스톤에 속한 모든 이슈(하위 이슈, 초안 포함)를 번호 내림차순으로 보여 주고 다른 사람의 초안은 뺀다. 이슈 줄은 [issue-list.md](issue-list.md)와 같다.
