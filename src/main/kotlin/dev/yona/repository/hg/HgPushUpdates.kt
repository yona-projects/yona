package dev.yona.repository.hg

import dev.yona.domain.vcs.RefUpdate
import dev.yona.domain.vcs.RefUpdateType
import io.github.search5.hg4j.api.Hg

/**
 * Mercurial 푸시를 저장소 종류와 무관한 [RefUpdate]로 바꾸는 도우미이다(X-7 6단계, D-86).
 *
 * Git의 푸시는 ref마다 옛 번호와 새 번호가 한 묶음으로 오지만 Mercurial의 푸시는 두 가지가 따로 온다: 체인지셋이 도착하는 **체인지그룹**과, 이름표(bookmark)를
 * 옮기는 **pushkey**이다. 브랜치는 이름표로 보이므로(D-86 1번) 둘을 이렇게 합친다.
 *
 * - 이름표의 생성, 이동, 삭제는 `refs/heads/<이름표>`의 [RefUpdate]이다. 옛 값이 조상이 아닌 곳으로의 이동은 강제 갱신이다.
 * - draft topic의 새 머리는 `refs/heads/topic/<브랜치>/<topic>`에 올린다([HgTopics]).
 * - 이름표가 가리키지 않는 새 머리는 그 머리의 이름 붙은 브랜치(named branch, 기본 `default`) 이름으로 `refs/heads/<브랜치>`에 올린다. 옛 번호는 이번
 *   푸시가 가져온 가장 오래된 체인지셋의 첫째 부모이고, 부모가 없으면(저장소의 첫 체인지셋) 영 번호이다.
 */
object HgPushUpdates {

    /** 이름표 [name]이 [old]에서 [new]로 옮겨진 것의 [RefUpdate]이다. 값이 빈 문자열이면 만들거나 지운 것이고 영 번호로 바뀐다. */
    fun bookmark(hg: Hg, name: String, old: String, new: String): RefUpdate =
        RefUpdate(refOf(name), old.ifEmpty { RefUpdate.NULL_ID }, new.ifEmpty { RefUpdate.NULL_ID }, bookmarkType(hg, old, new))

    /**
     * 이름표 [name]의 ref 이름이다. 예약 이름표(`yona/…`, 풀 리퀘스트의 숨은 참조)는 Git의 `refs/yona/…`처럼 취급해 [dev.yona.repository.PushPolicy]가
     * 예약된 이름으로 거부하게 한다. 나머지는 `refs/heads/<이름표>`이다.
     */
    fun refOf(name: String): String =
        if (name.startsWith(HgRepositories.RESERVED_BOOKMARK_PREFIX)) "refs/$name" else "refs/heads/$name"

    /** 이름표의 이동 종류이다. 새 값이 옛 값의 후손이 아니면 강제 갱신이다. 옛 값을 이 저장소에서 찾지 못해도 강제 갱신으로 본다. */
    fun bookmarkType(hg: Hg, old: String, new: String): RefUpdateType = when {
        old.isEmpty() -> RefUpdateType.CREATE
        new.isEmpty() -> RefUpdateType.DELETE
        else -> if (HgChangesets.isAncestor(hg, old, new)) RefUpdateType.UPDATE else RefUpdateType.FORCE_UPDATE
    }

    /**
     * 한 번의 푸시를 [RefUpdate] 목록으로 합친다.
     *
     * @param nodes 체인지그룹으로 새로 들어온 체인지셋의 40자 노드(적용된 순서)
     * @param moves 같은 푸시의 이름표 이동([bookmark]의 결과)
     * @param topicsBefore push 전의 topic 브랜치 머리([HgTopics.branches]). 저장소를 바꾼 트랜잭션이 없었으면 `null`이며 topic을 견주지 않는다
     * @return 이름표 이동 다음에, 이름표가 가리키지 않는 새 머리마다 하나씩이고, 마지막은 바뀐 topic 브랜치이다
     */
    fun of(hg: Hg, nodes: List<String>, moves: List<RefUpdate>, topicsBefore: Map<String, String>? = null): List<RefUpdate> {
        val pushed = HgChangesets.readAll(hg, nodes)
        val pointed = moves.map { it.new }.toSet()
        val parents = pushed.values.flatMap { it.parents }.toSet()
        val updates = moves.toMutableList()
        // `nodes`는 적용 순서(오래된 것부터)이므로 머리도 그 순서로 올린다
        for (head in nodes.distinct().mapNotNull { pushed[it] }.filter { it.node !in parents }) {
            // topic 브랜치는 부모 관계가 아니라 push 전후의 머리로 견준다([topics])
            if (head.node in pointed || head.draftTopic != null) continue
            // 새 머리에서 이번에 올라온 부모만 따라 내려가 가장 오래된 것의 첫 부모가 옛 머리이다
            val reached = LinkedHashSet<String>()
            val queue = ArrayDeque(listOf(head.node))
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                if (reached.add(node)) pushed.getValue(node).parents.filter { it in pushed }.forEach { queue.add(it) }
            }
            val oldest = nodes.first { it in reached }
            val old = pushed.getValue(oldest).parents.firstOrNull()
            updates += RefUpdate(
                "refs/heads/${head.branch}", old ?: RefUpdate.NULL_ID, head.node, if (old == null) RefUpdateType.CREATE else RefUpdateType.UPDATE
            )
        }
        return updates + topicsBefore?.let { topics(hg, it) }.orEmpty()
    }

    /**
     * 머리가 바뀐 topic 브랜치의 갱신이다. amend나 rebase로 다시 쓴 머리는 옛 머리의 후손이 아니므로 강제 갱신이고, 옛 머리는 가려져 있다. 목록에서 사라진
     * topic(publish된 것)은 알리지 않는다. 삭제로 알리면 그 topic의 풀 리퀘스트가 지워진다.
     */
    private fun topics(hg: Hg, before: Map<String, String>): List<RefUpdate> = HgTopics.branches(hg).mapNotNull { (name, new) ->
        val old = before[name]
        when {
            old == new -> null
            old == null -> RefUpdate("refs/heads/$name", RefUpdate.NULL_ID, new, RefUpdateType.CREATE)
            HgChangesets.isAncestor(hg.includingSecretAndHidden(), old, new) -> RefUpdate("refs/heads/$name", old, new, RefUpdateType.UPDATE)
            else -> RefUpdate("refs/heads/$name", old, new, RefUpdateType.FORCE_UPDATE)
        }
    }
}
