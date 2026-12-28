---
title: 프로젝트 삭제
type: web
sources: [app/controllers/ProjectApp.java:331-356, app/views/project/delete.scala.html, app/models/Project.java:695-790, app/models/PullRequest.java:831-849, app/models/CommentThread.java:236-240]
updated: 2026-12-29
---

# 프로젝트 삭제

## 화면

프로젝트를 고칠 수 있는 사용자(`UPDATE` 권한, 관리자와 조직 관리자)만 본다. 삭제 요청에는 `DELETE` 권한이 필요하다. 프로젝트 설정의 "위험 구역"(`GET /:user/:project/setting/danger`, `project/danger.html`)에 있고 `GET deleteform`은 이곳으로 옮겨 간다(A-535). 경고 문구와 삭제 단추가 있고, 단추가 여는 확인 창에 `주인/이름`을 그대로 입력해야 지울 수 있다(A-538). 스크립트 `project.Delete`가 삭제 주소(`/:user/:project/delete`)를 받는다.

## 삭제 (`DELETE /:user/:project/delete`)

1. 이름을 잠그고, 그 사이 다른 요청이 이름, 주인, 저장소 종류를 바꾸거나 먼저 지웠으면 아무것도 바꾸지 않고 `400`(안내 `project.changedMeanwhile`), 외부 REST는 `409`로 거절한다(A-761). 다른 작업이 끝나지 않아 15초 안에 시작하지 못한 때도 같다.
2. `ProjectDeletionService`가 프로젝트와 딸린 데이터(모든 사용자의 즐겨찾기 포함)를 한 트랜잭션에서 지운다.
3. 커밋한 뒤 저장소, 위키, LFS 디렉터리를 지운다. 지우지 못하면 로그만 남긴다.
4. `X-Requested-With: XMLHttpRequest`이면 `204`와 `Location: /`, 아니면 `303` `/`.

프로젝트가 이미 없으면 `303` `/`.

### 삭제 범위 (`ProjectDeletionService`)

Ebean 연쇄 삭제 대신 외래 키 순서대로 일괄 삭제문을 실행한다.

1. 이 프로젝트와 **포크**(원본 연결이 이 프로젝트인 프로젝트)가 보내거나 받은 풀 리퀘스트: 담당자와 라벨 연결, 리뷰 판정과 리뷰 요청, 그 풀 리퀘스트를 가리키는 이슈 이벤트(`ISSUE_REFERRED_FROM_PULL_REQUEST`, 보낸 사람이 기여자), 코멘트 스레드와 리뷰 코멘트, 커밋, 이벤트, 리뷰어. 포크는 지우지 않고 원본 연결만 끊으며, 빌려 쓰던 LFS 객체는 포크로 옮긴다.
2. 프로젝트의 코멘트 스레드(리뷰 코멘트, 코드 작성자 연결 포함)
3. 이슈와 코멘트(투표 포함), 이슈 이벤트, 라벨 연결, 투표, 공유, 즐겨찾기, 최근 본 기록. 다른 프로젝트 이슈의 부모 연결은 외래 키 규칙으로 끊긴다.
4. 게시글과 코멘트, 라벨 연결
5. 웹훅과 웹훅 스레드, 담당자, 이슈 라벨과 분류, 마일스톤
6. 프로젝트 라벨 연결, 구성원, 메뉴 설정, 푸시된 브랜치, 이전 요청, 알림 설정, 가입 신청, 즐겨찾기, 최근 방문, 방문 기록, 제목 머리말, 코드 코멘트, 규칙 묶음, 배포 키, LFS 잠금
7. 프로젝트

DB가 자동으로 지워 주는(`CASCADE`) 테이블도 명시적으로 지워 DB 종류와 무관하게 같은 결과를 낸다. `ProjectDeletionService.DELETED_TABLES`는 v1.6 외래 키 그래프에서 프로젝트로부터 닿는 모든 테이블을 담아야 하며 테스트가 이를 구조적으로 확인한다.

### 외래 키로 이어지지 않는 기록

첨부, 구독과 구독 해제, 멘션, 알림 이벤트(수신자와 메일 대기열 포함)는 종류와 번호로 이어지므로 대상의 번호를 모아 함께 지운다(`removeRelated`). 대상은 프로젝트(로고 포함), 풀 리퀘스트, 코멘트 스레드와 리뷰 코멘트, 이슈와 코멘트, 게시글과 코멘트, 마일스톤, 커밋 코멘트이다. v1.6은 이슈, 게시글, 댓글의 첨부와 알림 이벤트(`issue.delete()`, `posting.delete()`), 구독 기록만 지우고 프로젝트 로고 같은 나머지는 남겨 주인 없는 파일과 행이 쌓였다(R-18).

## 검증

`ProjectDeletionServiceTest`(전체 삭제, 다른 프로젝트 보존, 포크, 부모 이슈, 테이블 목록 구조 확인 등), `ProjectDeleteTest`.
