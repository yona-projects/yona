---
title: 웹훅 설정
type: web
sources: [app/controllers/ProjectApp.java:1262-1325, app/views/project/webhooks.scala.html, app/views/project/partial_webhooks_list.scala.html, app/models/Webhook.java:40-150]
updated: 2026-12-29
---

# 웹훅 설정

| 주소 | 설명 |
|---|---|
| `GET /:user/:project/webhooks` | 목록과 등록 화면으로 가는 단추(웹훅 만들기 권한이 있을 때만 단추). 프로젝트 수정 권한 |
| `GET /:user/:project/webhooks/new` | 등록 폼(A-545. v1.6은 목록 화면에 함께 있었다). 만들기 권한이 없으면 403 |
| `POST /:user/:project/webhooks` | 등록. 목록으로 303. 입력이 올바르지 않으면 등록 폼을 400으로 다시 그리고 항목마다 이유를 적는다. v1.6은 오류 JSON(`{"payloadUrl":["This field is required"]}`)을 문구로 담은 오류 화면이었다 |
| `DELETE /:user/:project/webhooks/:id` | 삭제. 없으면 404 (A-82) |

등록 값: `payloadUrl`(필수, 2000자 이하, `http`나 `https` 주소. 사이트 관리자가 내부 주소를 막았으면 내부 주소는 거절), `secret`(250자 이하, 없으면 빈 문자열), `webhookType`(`SIMPLE`, `DETAIL_SLACK`, `DETAIL_HANGOUT_CHAT`, `JSON`, 없으면 `SIMPLE`), `gitPush`(체크박스, 없으면 `false`).
목록에는 주소, 토큰(없으면 `NONE`), 형식, 푸시 포함 여부(읽기 전용)가 나온다. `JSON` 형식은 화면의 스크립트가 푸시 포함을 켜고 바꾸지 못하게 한다.
