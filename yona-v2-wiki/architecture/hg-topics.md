---
title: Mercurial topic 지원(D-148)
type: architecture
sources:
  - src/test/resources/hg/yona_test_topic.py
  - architecture/hg4j-1.2-upgrade.md
updated: 2026-12-29
---

# Mercurial topic 지원(D-148)

topic은 hg-evolve의 가벼운 기능 브랜치이다. changeset extra의 `topic` 값이며 changeset이 draft인 동안에만 뜻이 있다. v1.6에는 Mercurial이 없으므로 이 문서는 v2의 추가 기능을 설명한다.

## 흐름

```
hg topic login-form; hg commit; hg push          → draft로 저장, 브랜치 topic/default/login-form
풀 리퀘스트 topic/default/login-form → default   → 미리보기 병합은 secret
병합                                             → 병합 커밋과 topic 커밋이 public, topic은 목록에서 빠짐
```

## 코드

| 위치 | 하는 일 |
|---|---|
| `HgRepositories` | 서버를 non-publishing으로 연다. marker 교환을 켠다. 받은 내용을 확정하기 전의 훅 두 개(`yona-receive`, `yona-close`)를 연결한다 |
| `HgTopics` | draft topic을 읽고, topic을 뺀 브랜치 끝을 계산하고, topic 없는 커밋을 public으로 바꾼다 |
| `HgHooks` | wire의 `topicSupport`, `evolutionExchange`를 켠다. 도착할 때는 public이 될 커밋을, public으로 바꾸는 요청(`PublishPolicy`)에서는 topic 커밋을 `default` 보호 규칙으로 따진다. `topic/…` 이름에 건 규칙은 그 topic의 push에 적용한다 |
| `HgPushUpdates` | topic의 새 머리를 `refs/heads/topic/<브랜치>/<topic>`의 갱신으로 알린다 |
| `HgPullRefs`, `HgPullRequestBackend` | 풀 리퀘스트가 가져온 커밋과 미리보기 병합을 처음부터 secret으로 만든다. 병합하면 `HgPullRefs.publish`가 public으로, topic으로 병합하면 `HgPullRefs.expose`가 draft로 올린다 |

## topic으로 병합(D-150)

Git의 브랜치처럼 topic도 풀 리퀘스트의 받는 브랜치가 될 수 있다. 보내는 쪽은 topic, 이름표, `default` 어느 것이든 된다.

| 방식 | 결과 |
|---|---|
| 병합 커밋 | 받는 topic을 적은 병합 커밋이 draft로 남는다. `default`는 움직이지 않는다 |
| 스쿼시 | 받는 topic을 적은 커밋 하나가 draft로 남는다 |
| 리베이스 | 커밋을 받는 머리 위에 다시 적용하고 새 커밋마다 받는 topic을 적는다(hg4j의 graft 명령 `addExtra`). draft로 남고 `default`는 움직이지 않는다. 원래 topic의 커밋은 그대로이다 |

- 병합 커밋 방식은, 받는 저장소에 아직 public이 아닌 가져올 커밋 가운데 topic이 없는 것이 있으면 막는다. 그 커밋이 `default`에 올라가 보호 규칙을 우회하기 때문이다. 포크의 topic 없는 커밋이 그렇다. 스쿼시와 리베이스는 된다. 두 방식은 원래 커밋을 올리지 않고 topic을 적은 새 커밋을 만든다.
- 받는 topic이 `default`에 병합되어 사라지면 풀 리퀘스트는 남고 병합이 막힌다. 받는 브랜치를 바꾸면 된다.
- 병합한 뒤에도 보내는 topic은 draft인 동안 목록에 남는다.
- 화면 편집과 온라인 커밋은 지금처럼 topic에 할 수 없다.

## 실수 publish 거절

topic 없는 커밋의 첫 부모가 draft topic이면 push를 거절한다(`HgHooks`의 `yona-close` 훅, hg의 `pretxnclose` 자리). topic을 `default`에 병합한 커밋(첫 부모가 `default`)과 `hg push --publish`, `hg phase -p` 뒤의 push는 받는다.

## 다시 쓴(amend, rebase) 옛 커밋

amend, rebase, 스쿼시를 하면 옛 changeset은 obsolescence marker로 가려진다. 본문, 이슈 기록, 리뷰 댓글에 남은 옛 커밋 번호가 계속 열리도록 다음과 같이 한다(D-149).

| 옛 커밋 번호의 상태 | 커밋 화면과 코드 보기, 비교 | 본문의 자동 링크 |
|---|---|---|
| 다른 커밋으로 다시 썼다(REWRITTEN, SPLIT, DIVERGED) | 열린다. 커밋 화면에 "다시 쓴 커밋" 안내와 새 커밋 링크를 보인다 | 건다 |
| 버렸다(PRUNED) | 404 | 걸지 않는다 |
| 후속이 모두 secret이거나 옛 커밋이 secret이다 | 404 | 걸지 않는다 |

- 읽기 경로만 바꾼다(`HgRewrites.readable`). 브랜치 생성, 태그, 온라인 커밋, 병합은 가려진 커밋을 지금처럼 거절한다.
- 16진 커밋 번호(7자 이상)만 가려진 커밋을 가리킬 수 있다. 이름과 로컬 리비전 번호는 아니다.
- 커밋 목록, 브랜치 목록, clone과 pull에는 나타나지 않는다.
- 권한은 코드 읽기 권한 그대로이다. 그러므로 비밀 값을 amend로 지워도, 옛 커밋 번호를 아는 구성원은 그 내용을 볼 수 있다. Git에서 강제 push 뒤에 객체가 남아 있는 동안과 같다. 완전히 없애려면 prune하거나 서버에서 저장소를 정리해야 한다.

## 시험

실제 `topic`, `evolve` 확장 시험은 확장을 로딩할 수 있을 때만 돈다. Ubuntu의 `mercurial-evolve` 11.1.9는 Mercurial 7.2와 맞지 않으므로 `pip install --no-deps --target <폴더> hg-evolve==12.0.0` 후 `YONA_TEST_HG_EVOLVE=<폴더>`를 준다. 그 밖의 topic 시험은 시험 전용 확장(`src/test/resources/hg/yona_test_topic.py`)을 쓴다.

## 남은 한계

- 스쿼시와 리베이스 병합 뒤에는 원래 topic이 남는다.
- topic 브랜치에서는 화면 편집을 할 수 없다.
- push한 쪽의 로컬 저장소에는 다음 pull까지 커밋이 draft로 보인다.
- 관련: [hg4j 1.2.0 전환](hg4j-1.2-upgrade.md)
