---
title: 이슈 일괄 변경
type: web
sources: [app/controllers/IssueApp.java:389-560, app/models/IssueMassUpdate.java, public/javascripts/service/yobi.issue.View.js:170-250]
updated: 2026-12-29
---

# 이슈 일괄 변경

`POST /:user/:project/issues`이다. 이슈 목록의 일괄 변경 막대와 이슈 보기 오른쪽 창(상태, 담당자, 마일스톤, 라벨, 마감일)이 같은 주소를 쓴다. 구현은 `IssueMassUpdateController`와 `IssueMassUpdateService`이고 테스트는 `IssueMassUpdateTest` 26건이다.

## 요청

- `issues[0].id`, `issues[1].id`, ...: 대상 이슈(필수, 없으면 `400`). 하나라도 없거나 이 프로젝트의 이슈가 아니면 아무것도 바꾸지 않고 `404`이다.
- `state`(`OPEN`, `CLOSED`만. 그 밖의 값은 `400`), `assignee.id`(`-1`이면 담당자 비움), `milestone.id`(`-1`이면 마일스톤 비움), `dueDate`(`yyyy-MM-dd`)와 `isDueDateChanged=true`(비운 값이면 마감일 삭제), `attachingLabelIds`, `detachingLabelIds`(`이름`, `이름[]`, `이름[0]` 모두 받는다), `delete=true`.
- 보내지 않은 항목은 바꾸지 않는다.
- 하나만 고르는 분류의 라벨을 `attachingLabelIds`로 둘 이상 보내거나 `dueDate`의 형식이 틀리면 `400`이다. 오류는 모두 HTML 화면이다.
- 이슈 메뉴를 끈 프로젝트이면 `404`이다.

## 동작

1. 초안은 건너뛴다.
2. `delete`이면 삭제 권한이 있는 이슈를 지우고(이슈 보기의 삭제와 같은 처리이나 v1.6 `issue.delete()`만 부르므로 삭제 알림과 웹훅은 만들지 않는다, 2026-10-26 정정), 없으면 거부 건수에 넣는다. 다른 사람의 댓글이 있는 이슈는 지우지 않는다. 하나도 지우지 못했으면 `400`(`issue.massDelete.skipped`)이고 일부만 지웠으면 같은 안내를 남긴다.
3. 수정 권한이 없는 이슈는 거부 건수에 넣는다. 하나도 바꾸지 못했고 거부가 있으면 `403`.
4. 바뀐 항목마다 타임라인 이벤트와 `IssueChangedActivity`를 남긴다. 담당자, 상태, 마일스톤은 연달아 바꾼 중간 값을 합치고(되돌리면 둘 다 지운다), 라벨은 합치지 않는다. 하나만 고르는 분류의 라벨을 붙이면 이미 달린 같은 분류의 라벨을 뗀다. 다른 프로젝트의 라벨과 마일스톤은 무시한다. 마일스톤 이벤트 값은 번호이고 없음은 `-1`이다. 라벨 이벤트 값은 `분류 - 이름 색` 형식이다(여러 개면 구분자 없이 이어 붙인다).
5. 마감일은 그날의 마지막 초(23:59:59)로 맞춘다. 모든 이슈의 수정 시각을 갱신한다.

## 응답

- `Accept`가 JSON을 선호하면: 마감일을 바꿨을 때 `{"isOverDue":…,"dueDateMsg":…}`, 아니면 `{}`.
- 아니면 `Referer`로 `303`. `Referer`가 없거나 이 사이트의 주소가 아니면 이슈 목록으로 보낸다(issue-F23).
