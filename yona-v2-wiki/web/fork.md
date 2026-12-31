---
title: 포크
type: web
sources: [app/controllers/PullRequestApp.java:72-153, app/views/git/fork.scala.html, app/views/git/clone.scala.html, app/models/Project.java:604-616, app/models/Project.java:786-816, app/playRepository/GitRepository.java:170-180, app/playRepository/GitRepository.java:1739-1775]
updated: 2027-01-01
---

# 포크

## 주소

| 주소 | 설명 |
|---|---|
| `GET /:user/:project/newFork?forkOwner=` | 포크 폼. 로그인 필요, 포크 만들기 권한과 코드 접근 필요. 포크를 지원하는 종류(Git, Mercurial)가 아니면 `400` |
| `POST /:user/:project/fork` | 같은 이름이 있으면 `project.name.duplicate` 경고와 함께 폼으로 303, 없으면 복제 안내 화면 |
| `POST /:user/:project/clone` | 복제 실행. `{"status":"success"\|"failed","url":...}` |

## 동작

- 포크가 놓일 소유자는 `forkOwner`가 사용자가 관리하는 조직이면 그 조직, 아니면 사용자 자신이다. 폼의 소유자 선택지는 사용자 자신과 관리하는 조직이다.
- 이름 제안은 소유자에게 같은 이름이 있으면 `이름-1`, `이름-2`로 번호를 붙인다. 이미 포크한 프로젝트가 있으면 안내하고 링크를 건다.
- 복제 안내 화면은 3초 뒤 `POST /clone`을 부르고 결과의 주소로 이동한다. 실패하면 `fork.failed` 대화상자를 먼저 보여 준다(2단계 인증이 의무가 되어 넘어갔으면 그 까닭을 보인다, A-768. 세션이 끝났으면 `@IsCreatable`이 먼저 `403`을 주어 `fork.failed`이다). 복제하기 직전에 받는 조직의 이름이 바뀐 때도 실패이고, 외부 REST는 `409`이다(A-761). 다른 작업이 끝나지 않아 15초 안에 시작하지 못한 때도 같다.
- 복제는 원본의 브랜치와 태그를 가져온 bare 복제본을 만들고 HEAD를 원본 브랜치로 맞춘다(`GitRepositories.cloneLocal`). v1.6의 하드 링크 복제 경로는 `NoWorkTreeException`으로 항상 실패해 `Git.cloneRepository()`로 되돌아갔으므로 같은 결과이다.
- 새 프로젝트는 원본의 설명, VCS, 메뉴 설정을 물려받고(위키 메뉴는 항상 켠다, D-61) `originalProject`를 원본으로 한다. 소유자가 조직이면 조직에 연결한다. 만든 사람은 MANAGER, 사이트 관리자(1번)는 SITEMANAGER 역할이다. 구독과 방문 기록은 남기지 않는다.
- 이름이 규칙에 맞지 않거나 공개 범위가 잘못되면 `/fork`는 `400` 오류 화면이고 `/clone`은 실패 응답이다. v1.6은 500이었다(입력 묶기 오류를 `get()`으로 읽다 예외, pullrequest-F17). 경로를 벗어나는 이름은 저장소가 만들어지기 전에 막힌다.
- 복제가 실패하면 프로젝트는 남기지 않고 만들던 저장소 디렉터리를 지운다.

차이는 A-73을 본다.

## 보안 점검 명세 (2026-12, 사후 작성)
결정: 2026-12-18 선생님이 점검의 높음 8건과 중간 항목을 TDD로 고치라고 하셨다(D-152). 항목마다 v1.6 원본을 먼저 읽어 정상 동작인지 결함인지 판정했고 근거는 `decisions.md`의 A-행에 있다. 이 절은 고친 뒤의 동작을 표로 고정한다.

### "코드 접근을 구성원으로 제한"과 포크 (H-6, A-648)
| 상황 | 결과 | 시험 |
|---|---|---|
| 코드를 구성원에게만 연 프로젝트를 코드를 볼 수 없는 사람이 포크한다(폼, 포크, 복제, 외부 포크 API) | 거절한다(웹 `403`, API `403`) | `ForkTest` `코드를 구성원에게만 연 프로젝트는 비구성원이 포크할 수 없다`, `ExternalForkApiTest` 같은 이름 |
| 원본보다 넓은 공개 범위로 포크한다(D-169) | 화면에 나오지 않는다. 직접 보내면 `POST /fork`는 `400`, `POST /clone`은 실패, REST는 `400`. v1.6은 비공개 프로젝트도 공개로 포크했다 | `ForkScopeTest` |
| 코드를 구성원에게만 연 프로젝트를 구성원이 포크한다(D-169) | 포크도 이 설정이 켜진다. v1.6은 꺼졌다 | `ForkScopeTest` |
