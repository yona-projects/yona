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
| `HgRepositories` | 서버를 non-publishing으로 연다. marker 교환을 켠다 |
| `HgTopics` | draft topic을 읽고, topic을 뺀 브랜치 끝을 계산하고, topic 없는 커밋을 public으로 바꾼다 |
| `HgHooks` | wire의 `topicSupport`, `evolutionExchange`를 켠다. 도착할 때는 public이 될 커밋을, public으로 바꾸는 요청(`PublishPolicy`)에서는 topic 커밋을 `default` 보호 규칙으로 따진다 |
| `HgPushUpdates` | topic의 새 머리를 `refs/heads/topic/<브랜치>/<topic>`의 갱신으로 알린다 |
| `HgPullRefs.hide` | 풀 리퀘스트 미리보기 병합을 secret으로 바꾼다 |

## 실수 publish 거절

topic 없는 커밋의 첫 부모가 draft topic이면 push를 거절한다(`HgHooks`의 `pretxnclose`). topic을 `default`에 병합한 커밋(첫 부모가 `default`)과 `hg push --publish`, `hg phase -p` 뒤의 push는 받는다.

## 시험

실제 `topic`, `evolve` 확장 시험은 확장을 로딩할 수 있을 때만 돈다. Ubuntu의 `mercurial-evolve` 11.1.9는 Mercurial 7.2와 맞지 않으므로 `pip install --no-deps --target <폴더> hg-evolve==12.0.0` 후 `YONA_TEST_HG_EVOLVE=<폴더>`를 준다. 그 밖의 topic 시험은 시험 전용 확장(`src/test/resources/hg/yona_test_topic.py`)을 쓴다.

## 남은 한계

- 스쿼시와 리베이스 병합 뒤에는 원래 topic이 남는다.
- topic 브랜치에서는 화면 편집을 할 수 없다.
- push한 쪽의 로컬 저장소에는 다음 pull까지 커밋이 draft로 보인다.
- 관련: [hg4j 1.2.0 전환](hg4j-1.2-upgrade.md)
