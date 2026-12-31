---
title: 프로젝트 이전과 저장소 종류 변경
type: web
sources: [app/controllers/ProjectApp.java:596-690, app/controllers/ProjectApp.java:714-790, app/views/project/transfer.scala.html, app/views/project/change_vcs.scala.html, app/models/ProjectTransfer.java, app/models/Project.java:658-670, app/models/Project.java:786-799, app/models/Project.java:891-897]
updated: 2027-01-01
---

# 프로젝트 이전

## 요청 (`PUT /:user/:project/transfer?owner=...`)

프로젝트를 지울 수 있는 사용자(`DELETE` 권한)만 쓴다. 화면은 프로젝트 설정의 "위험 구역"(`GET /:user/:project/setting/danger`, `project/danger.html`)에 있고 `GET transfer`는 이곳으로 옮겨 간다(A-535). 새 소유자 입력, 안내 5줄, 이전 단추가 있고, 단추가 여는 확인 창에 `주인/이름`을 그대로 입력해야 보낼 수 있다(A-538). 스크립트는 `project.Transfer`이다.

| 상황 | 응답 |
|---|---|
| `owner`가 사용자도 조직도 아님(없거나 비어도) | `400` |
| 이미 그 사용자의 프로젝트이거나 그 조직의 프로젝트 | `200`으로 위험 구역 화면을 다시 보여 주고 안내 `project.transfer.has.same.owner`가 같은 응답에서 보임 |
| 그 밖 | 이전 요청 저장, 이벤트 알림, flash `project.transfer.is.requested`, `303` 프로젝트 홈. `X-Requested-With: XMLHttpRequest`이면 `204`와 `Location` |

- 요청은 (프로젝트, 보낸 사람, 받는 곳)당 하나이다. 같은 요청을 다시 보내면 새로 만들지 않고 50자 영숫자 열쇠와 시각만 새로 정한다.
- 받는 곳이 조직이면 조직 이름이, 사용자이면 로그인 ID가 받는 곳이 된다. 받는 쪽 소유자에 같은 이름의 프로젝트나 팀이 있으면 새 이름에 `-1`, `-2`처럼 번호를 붙인다.
- v1.6은 이 때 받는 사람(사용자 또는 조직 관리자들)에게 수락 링크를 메일로 보낸다. v2는 `ProjectTransferRequestedEvent`를 발행하고 `SystemMailListener`가 받아 `SystemMails.projectTransfer`로 메일을 보낸다. 이메일이 없는 사람은 뺀다. 수락 주소는 `/project/transfer/{id}/{열쇠}`이다.

## 수락 (`GET /project/transfer/:id/:key`, 로그인 필요)

| 상황 | 응답 |
|---|---|
| 요청이 없거나, 이미 수락했거나, 요청 후 하루가 지남. 보낸 사람이 지금은 프로젝트를 이전할 권한이 없거나 잠기거나 삭제된 계정임 | `404` |
| 열쇠가 다름 | `400` |
| 받는 쪽이 아님(받는 사용자 본인, 또는 받는 조직의 관리자만 수락 가능) | `403` |
| 그 사이 다른 요청이 프로젝트의 이름, 주인, 저장소 종류나 받는 조직의 이름을 바꾸거나 지움. 또는 다른 작업이 끝나지 않아 15초 안에 시작하지 못함 | `400`, 안내 `project.changedMeanwhile`(A-761) |
| 성공 | `303` 새 주소의 프로젝트 홈 |

성공하면 순서대로 다음을 한다.
1. 받는 곳에서 겹치지 않는 새 이름을 정하고, 지금 이름과 새 이름을 잠근 뒤 프로젝트가 그대로인지 확인한다(A-761).
2. 기다리는 사이 열쇠가 바뀌었거나 요청이 지워졌으면 `404`이다. 아니면 그 프로젝트의 이전 요청을 모두 지운다. **처리한 요청 자신도 여기서 지워진다.** v1.6 `deleteExisting`은 같은 보낸 사람과 받는 곳의 것만 지워, 먼저 보낸 다른 링크로 새 소유자의 동의 없이 다시 이전할 수 있었다.
3. 저장소 디렉터리를 옮긴다. 실패하면 오류이고 DB 변경은 취소된다.
4. 이전 위치(소유자, 이름, 시각)를 기록한다(마지막 변경이 없거나 25시간 이상 지났을 때만).
5. 소유자, 이름을 바꾸고 조직은 받는 곳이 조직이면 그 조직, 사용자이면 없음으로 한다. 즐겨찾기한 행의 소유자와 이름도 함께 바꾼다. 조직이 바뀌면 옛 조직의 팀에 준 권한과 팀에 요청한 리뷰를 거둔다(X-44).
6. 보낸 사람이 등록된 관리자였으면 멤버로 낮추고(팀이나 조직 관리자 역할로만 관리하던 사람은 등록되지 않으므로, 받는 곳에서는 권한이 없다. A-788), 받는 곳이 사용자이면 그 사용자를 관리자로 한다(조직이면 아무도 관리자가 되지 않는다).

# 저장소 종류 변경

## 저장소 종류 변경 (`POST /:user/:project/changeVCS`)

프로젝트를 고칠 수 있는 사용자(관리자)만 쓴다. 화면은 프로젝트 설정의 "위험 구역"(`GET /:user/:project/setting/danger`, `project/danger.html`)에 있고, 코드 메뉴를 켠 프로젝트에만 보인다. v1.6의 화면 주소 `GET changeVCS`는 이곳으로 옮겨 간다(A-535). 지금 종류는 "현재"로 막혀 있다. 바꿀 종류를 라디오 단추로 고르고(처음에는 Git이면 Subversion, 아니면 Git), 단추를 누르면 여는 확인 창에 `주인/이름`을 그대로 입력해야 바꿀 수 있다(A-537, A-538).

변경은 README 게시글 표시를 끄고(저장소에 README 파일이 있을 때) -> 포크의 원본 연결을 끊고 -> 종류를 바꿔 새 저장소를 만들고 -> 커밋한 뒤 기존 저장소를 지운다. 포크가 빌려 쓰던 LFS 객체는 연결을 끊기 전에 포크로 옮긴다. 성공하면 `204`와 프로젝트 홈 `Location`, 실패하면 오류를 기록하고 본문 없는 `500`이다. 실패하면 DB 변경이 취소되고 기존 저장소는 그대로이며 새로 만든 저장소는 지운다(v1.6은 기존 저장소를 먼저 지워 돌아오지 않았다, R-74). 겹친 요청은 하나씩 처리하고, 그 사이 다른 요청이 먼저 바꿨으면 본문 없는 `400`이다(A-761). 다른 작업이 끝나지 않아 15초 안에 시작하지 못한 때도 같다.

저장소 종류는 Git, Subversion, Mercurial 사이에서 바꿀 수 있고 화면에서 고른다(D-86). `targetVcs`가 지금 종류이거나 모르는 종류이면 본문 없는 `400`이다. 대상을 주지 않은 요청은 v1.6처럼 번갈아 바꾼다([subversion.md](subversion.md)).

## 검증

`ProjectTransferTest`, `ProjectChangeVcsTest`, `ProjectVcsServiceTest`, `ProjectVcsConcurrencyTest`.
