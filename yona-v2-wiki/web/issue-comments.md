---
title: 이슈 댓글과 추천
type: web
sources: [app/controllers/IssueApp.java:955-1140, app/controllers/AbstractPostingApp.java:52-82, app/controllers/VoteApp.java, app/models/Comment.java, app/models/IssueComment.java]
updated: 2027-01-01
---

# 이슈 댓글과 추천

구현은 `IssueCommentController`(등록, 수정, 삭제), `IssueVoteController`(추천), `IssueCommentService`이다. 테스트 `IssueCommentTest`.

## 등록과 수정 (`POST issue/:number/comments`, `POST issue/:number/comments/:commentId`)

멀티파트 폼이다. 두 주소는 같은 처리이고 폼의 `id`가 있으면 그 댓글을 고친다(v1.6은 `updateComment`가 `newComment`를 그대로 부른다).

1. 그 이슈에 댓글을 쓸 권한이 없으면 `403`(누가 되는지는 [접근 제어](../subsystems/access-control.md)에 있다).
2. `contents`가 비어 있으면 `400`과 `post.comment.empty`.
3. `id`가 있는데 이 이슈의 댓글이 아니거나 그사이 지워졌으면 `404`. 있으면 댓글 수정 권한(작성자, 구성원)을 확인하고(없으면 `403`, v1.6은 이때 작성자를 가로채 저장했지만 v2는 막는다, A-24) 내용을 바꾼다. 작성자가 `notificationMail=yes`를 보냈거나 작성자가 아닌 사람이 고치면 수정 활동을 발행한다.
4. 새 댓글: `parentCommentId`가 있으면 한 줄 댓글(이 이슈의 댓글만 부모가 된다, A-673). 댓글의 프로젝트 번호는 이슈의 프로젝트이다. 멘션을 기록하고 이슈의 댓글 수(`numOfComments`)를 실제 수에 맞춘다. 메일 본문에 덧붙일 "이전 내용"을 만들어 활동에 싣는다(첫 댓글은 `Original issue`, 한 줄 댓글은 앞의 한 줄 댓글이나 부모 댓글, 그 밖은 바로 앞의 댓글. 형식 `--- 제목 from @아이디  시각 ---` 뒤에 내용).
5. `withStateTransition`(멀티파트, 비어 있지 않음)이고 이슈 수정 권한이 있으면 이슈를 다음 상태로 바꾼다(상태 이벤트 포함). 권한이 없으면 댓글만 저장한다(v1.6은 댓글을 쓸 수 있으면 남의 이슈도 닫았다). v1.6 `newComment`는 `Issue.toNextState`만 부르므로 하위 이슈를 다시 열어도 닫힌 부모 이슈는 열지 않는다(부모를 여는 곳은 `nextState` 액션뿐이다, 2026-10-26 정정). 아니면 이슈의 수정 시각만 갱신한다.
6. 임시 첨부(`temporaryUploadFiles`)를 댓글로 옮긴다. `303`으로 `이슈 주소#comment-번호`에 보낸다.

## 삭제 (`DELETE issue/:number/comment/:commentId/delete`)

댓글 삭제 권한(작성자, 프로젝트 관리자, 조직 관리자, 사이트 관리자. X-36, D-48)이 없으면 `403`, 댓글이 그 경로의 이슈에 속하지 않아도 없는 댓글처럼 `404`(읽을 수 있는 다른 프로젝트 경로로 비공개 댓글에 추천하던 것을 막았다, A-459), 없는 댓글은 `404`. 첨부와 알림 이벤트를 지우고 이 댓글에 달린 한 줄 댓글은 일반 댓글이 되며 이슈의 댓글 수를 맞춘다. Ajax이면 `204`와 이슈 주소의 `Location`, 아니면 `303`. 멘션 기록도 지운다(v1.6은 남겼다, R-26).

## 추천

로그인해야 하고 그 이슈를 읽을 수 있어야 한다(공유받은 비구성원도 된다). 남의 초안은 `404`이다. 이슈 추천 `POST issue/:number/vote`와 `unvote`는 `303`으로 이슈에, 댓글 추천 `POST issue/:number/comment/:id/vote`와 `unvote`는 `303`으로 댓글 주소에 보낸다. 없는 댓글이나 경로의 이슈에 속하지 않은 댓글은 `404`와 본문 `issue.comment.error.vote`(또는 `.unvote`), 추천하지 않은 댓글을 취소하면 `404`와 `issue.comment.error.have.not.voted`.

## 알림 연결 고리

`IssueCommentActivity(comment, previousContents, created, actor)`를 발행한다. 알림 서브시스템과 웹훅이 받는다.
