---
title: 도움말, 통계, UI 견본
type: web
sources: [app/controllers/HelpApp.java, app/views/help/toc.scala.html, app/views/help/UIKit.scala.html, app/controllers/StatisticsApp.java, app/views/project/statistics.scala.html, app/controllers/Application.java:132-134]
updated: 2026-12-29
---

# 도움말, 통계

코드: `web/help/HelpController`, `StatisticsController`. 템플릿은 `help/toc`, `project/statistics`. UI 견본(`/_UIKit`)은 없앴다(아래).

## 도움말 (`GET /_help`)

- `@AnonymousCheck`(사이트가 익명 접근을 막으면 로그인 폼). 제목은 `title.help`(영어 `Help`)이고 `siteLayout`의 `HELP` 메뉴이다.
- `ul.qas`에 질문 여섯 개(`li.qa`)가 있다. 질문과 답변은 언어와 관계없이 한국어이고 `app.name`(`Yona`)만 메시지에서 온다. 질문을 누르면 `.open` 클래스가 토글되어 답변이 펼쳐진다.
  1. Yona를 설치하고 싶어요(설치 안내 링크), 2. 프로젝트를 새로 생성하고 싶어요, 3. 내가 참여하는 프로젝트들은 어디서 볼수 있나요(링크 `/`, 자기 정보 페이지), 4. 프로젝트 탈퇴는 어떻게 하나요(자기 정보 페이지), 5. 게시판에서는 어떠한 것들을 할수 있나요(여섯 항목 목록), 6. Yona의 버그를 발견했어요(이슈트래커 링크).
- v1.6의 `/info` 링크는 전용 라우트가 없어 사용자 페이지 `/:user`로 해석되어 404였다. v2는 로그인한 사용자이면 자기 사용자 페이지, 아니면 첫 화면으로 잇는다(R-51-1).

## 프로젝트 통계 (`GET /:user/:project/statistics`)

- `@AnonymousCheck`와 `@DefaultProjectCheck`(프로젝트가 없거나 읽을 수 없으면 403, 이전 이름으로 접근해도 v1.6의 `findByOwnerAndProjectName`이 이전 이름까지 찾아 그냥 열린다(A-13)).
- 프로젝트 레이아웃 안에 `<h1>Under Construction</h1>` 한 줄뿐이다. 프로젝트 메뉴도 그리지 않는다. 제목은 `Statistics - <소유자>/<이름>`이다. v1.6은 `statistics` 키가 메시지 파일에 없어 키 이름이 그대로 나왔고 v2는 키를 더했다(R-51-3).
- 이 화면으로 가는 링크는 어디에도 없다.

## UI 견본 (`GET /_UIKit`): 없앴다

v1.6의 개발자용 독립 HTML 문서(`<title>Yobi UI</title>`)이다. 로그인 검사가 없어 누구나 열 수 있어서 선생님이 페이지를 없애기로 하셨다(R-51-4, A-357). `UiKitController`와 `help/uikit` 템플릿을 지웠고 지금은 404이다. 라우트 대조 시험(`RouteParityTest`, `RouteCoverageTest`)에는 의도해서 없앤 v1.6 주소로 적었다.

## 옮기지 않은 것

`GET /restricted`는 소셜 로그인으로 만들어지는 세션이 있어야 열리는 데모 페이지이다(A-88). 개인 소셜 로그인을 제거하면서(X-48, D-127) 이 주소도 없다.
