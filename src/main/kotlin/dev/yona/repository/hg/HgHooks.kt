package dev.yona.repository.hg

import io.github.search5.hg4j.NodeId
import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.hooks.HgHookAbortException
import io.github.search5.hg4j.hooks.HgHooks as ServerHooks
import io.github.search5.hg4j.hooks.PushkeyContext
import io.github.search5.hg4j.server.Decision
import io.github.search5.hg4j.server.HgServerPolicy
import io.github.search5.hg4j.server.PublishSummary
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.domain.vcs.RefUpdate
import dev.yona.domain.vcs.RefUpdateType
import dev.yona.repository.PushEvents
import dev.yona.repository.PushPolicy
import dev.yona.repository.PushRejection
import org.springframework.stereotype.Component

/**
 * Mercurial 푸시의 검사와 뒤처리를 저장소 종류와 무관한 [PushPolicy], [PushEvents]에 연결하는 어댑터이다(X-7 6단계, D-86). Git의 [dev.yona.repository.GitHooks]에
 * 해당한다. hg4j 서버의 훅을 받아 [HgPushUpdates]로 [RefUpdate]로 바꿔 넘길 뿐 판단은 하지 않는다.
 *
 * - **푸시 전**: 이름표(bookmark) 변경(`prepushkey`)마다 보호 규칙을 따진다. 기본 브랜치 `default`는 이름 붙은 브랜치라 체인지셋이 도착하는 것이 곧 갱신이므로,
 *   확정하기 전(`pretxnchangegroup`)에 `default`의 보호 규칙도 따진다(D-147). 이름표를 단 푸시라도 커밋이 `default`에 쌓이면 걸린다. 거부 사유는 훅이 [io.github.search5.hg4j.errors.HgHookAbortException]을 던져 클라이언트 화면에 보이고
 *   감사 기록(`hg.push_rejected`)에도 남는다.
 * - **topic**(D-148, [HgTopics]): 서버는 non-publishing이라 topic 커밋은 draft로 남고 `default`의 보호 규칙에 걸리지 않는다. public으로 바꾸는
 *   요청([publishing])에서 따진다. topic 브랜치의 이름(`topic/…`)에 건 규칙은 그 topic의 push에 적용한다. topic 없는 커밋은 푸시 뒤에 public으로 바꾼다.
 * - **푸시 뒤**: 요청 하나 동안의 체인지그룹(`changegroup`)과 이름표 이동(`pushkey`)을 모았다가 요청이 끝난 뒤 한 번에 [PushEvents.afterPush]로 넘긴다.
 */
@Component
class HgHooks(private val policy: PushPolicy, private val events: PushEvents, private val signed: HgSignedCommits, private val repositories: HgRepositories) {

    /**
     * 요청 하나의 푸시를 다루는 훅 묶음이다. 요청마다 새로 만들고, [attachTo]로 서버에 걸고, 서블릿이 끝난 뒤 [finish]를 부른다.
     */
    inner class Session(private val project: Project, private val sender: User?, private val pusher: User?) {
        private val nodes = mutableListOf<String>()
        private val moves = mutableListOf<RefUpdate>()

        /** push를 적용하기 전의 topic 브랜치 머리이다. 저장소를 바꾸는 요청에서만 채워진다. */
        private var topicsBefore: Map<String, String>? = null

        /** push를 적용하기 전의 이름 붙은 브랜치 머리이다. 이번에 체인지셋이 들어온 브랜치만 담는다. */
        private val headsBefore = mutableMapOf<String, List<String>>()

        /**
         * 이 요청이 draft에서 public으로 바꾸려는 `default` 갱신이다. 허용한 뒤에도 다른 검사가 요청 전체를 거절할 수 있으므로, [finish]가 정말 public이 된 것만
         * 알린다. 새 체인지셋 없이 phase만 바꾼 push를 뒤처리에 알리는 데 쓴다.
         */
        private val publishing = mutableListOf<RefUpdate>()

        /** 이 푸시에 쓸 서버 정책이다. 보호 규칙은 이름표(`bookmarks`) pushkey와 `default`에 쌓이는 체인지셋에 적용한다. */
        fun policy(): HgServerPolicy = HgServerPolicy.builder()
            // topic 클라이언트가 새 topic 머리를 `-f` 없이 올리고, amend와 rebase의 대체 관계(marker)를 주고받는다(D-148)
            .topicSupport(true)
            .evolutionExchange(true)
            .publishPolicy { summary, context -> publishing(context.repository(), summary) }
            .hooks(
            ServerHooks.builder()
                .named(HgRepositories.RECEIVE_HOOK) { context -> receivable(context.repository()) }
                .named(HgRepositories.CLOSE_HOOK) { context -> closable(context.repository(), PHASES_MOVED in context.env()) }
                .onPrePushkey { context -> allowed(context) }
                .onPostPushkey { context -> if (isBookmark(context)) moves += update(context) }
                .onPostChangegroup { context -> nodes += (context.revealedNodes() + context.nodes()).map(NodeId::toHex) }
                .build()
        ).build()

        /**
         * draft topic을 public으로 바꾸는 요청은 `default`에 커밋을 쌓는 것이므로 `default`의 보호 규칙을 따진다. topic 없는 커밋은 도착할 때 이미 따졌다.
         */
        private fun publishing(view: Hg, summary: PublishSummary): Decision {
            val moved = summary.branches().filter { it.branch() == HgRepositories.DEFAULT_BRANCH }.flatMap { it.moved() }.map { it.toHex() }
            val changesets = HgChangesets.readAll(view, moved)
            if (changesets.values.none { it.topic != null }) return Decision.allow()
            return repositories.open(requireNotNull(project.owner), requireNotNull(project.name)).use { committed ->
                val updates = defaultUpdates(view, committed, changesets.values)
                val rejection = evaluate(view, committed, updates).firstOrNull()
                if (rejection != null) {
                    Decision.reject(rejection.message)
                } else {
                    publishing += updates
                    Decision.allow()
                }
            }
        }

        /**
         * 들어온 체인지셋을 확정해도 되는지 따진다. [view]는 확정하기 전의 저장소라 들어온 체인지셋이 보이고, 새로 연 저장소에는 아직 보이지 않는 것이 이번에
         * 들어온 것이다. 막아야 하면 [HgHookAbortException]을 던진다.
         */
        private fun receivable(view: Hg): Boolean = repositories.open(requireNotNull(project.owner), requireNotNull(project.name)).use { committed ->
            val nodes = incoming(view, committed)
            if (nodes.isNotEmpty()) {
                checkIssueTemplate(view, nodes)
                checkDefaultBranch(view, committed, nodes)
            }
            true
        }

        /**
         * topic 없는 커밋의 첫 부모가 draft topic이면 거절한다. 그 커밋을 public으로 바꾸면 리뷰 전인 topic까지 public이 되는데, topic 확장이 없는
         * 클라이언트는 clone 직후 topic 커밋에 놓여 모르는 사이에 그렇게 올린다. topic을 `default`에 병합한 커밋은 첫 부모가 topic이 아니라 받는다.
         */
        private fun checkUnreviewedTopic(view: Hg, nodes: List<String>) {
            val added = HgChangesets.readAll(view, nodes).values.filter { it.topic == null }
            val firstParents = HgChangesets.readAll(view, added.mapNotNull { it.parents.firstOrNull() })
            for (changeset in added) {
                val parent = firstParents[changeset.parents.firstOrNull()] ?: continue
                val topic = parent.draftTopic ?: continue
                throw HgHookAbortException(
                    "this push would publish the unreviewed topic '$topic': ${changeset.node.take(SHORT_ID)} was committed on top of it. " +
                        "Move your work off the topic with 'hg rebase', or publish the topic on purpose with 'hg push --publish' first."
                )
            }
        }

        /**
         * 받은 내용을 모두 적용한 [view]를 확정해도 되는지 따진다. 같은 요청의 phase 변경(직접 publish)이 반영된 뒤라야 하는 검사를 둔다. [phasesMoved]는 이번 요청이
         * 있던 체인지셋의 phase를 바꾸었는지이다. 바꾸지 않았으면 숨은 체인지셋을 훑지 않는다.
         */
        private fun closable(view: Hg, phasesMoved: Boolean): Boolean = repositories.open(requireNotNull(project.owner), requireNotNull(project.name)).use { committed ->
            val drafts = HgTopics.drafts(committed)
            val topics = HgTopics.branches(committed, drafts)
            if (topicsBefore == null) topicsBefore = topics
            val arrived = incoming(view, committed)
            val revealed = if (phasesMoved) revealed(view, committed) else emptyList()
            for (branch in HgChangesets.readAll(view, arrived + revealed).values.map { it.branch }.distinct()) headsBefore.getOrPut(branch) { HgTopics.plainHeads(committed, branch, drafts) }
            checkUnreviewedTopic(view, arrived + revealed)
            if (revealed.isNotEmpty()) {
                // 새로 받은 체인지셋이 아니라 [receivable]이 불리지 않거나, 불려도 이 체인지셋을 새것으로 보지 않는다
                val all = (arrived + revealed).distinct()
                checkIssueTemplate(view, all)
                checkDefaultBranch(view, committed, all)
            }
            checkPublished(view, committed, drafts, revealed)
            checkTopics(view, topics, arrived + revealed)
            true
        }

        /**
         * topic 브랜치의 이름에 맞는 규칙을 따진다. [before]는 이번 요청 전의 머리이고 [nodes]는 이번에 들어온 체인지셋이다. `default`와 같이 옛 머리를 잇지 않는 새
         * 머리(amend나 rebase로 다시 쓴 것)는 강제 갱신이다. `default`의 규칙은 topic이 공개될 때 따지므로([checkPublished]) 여기서는 보지 않는다.
         */
        private fun checkTopics(view: Hg, before: Map<String, String>, nodes: List<String>) {
            val added = HgChangesets.readAll(view, nodes).values.filter { it.draftTopic != null }
            val parents = added.flatMap { it.parents }.toSet()
            val updates = added.filter { it.node !in parents }.map { head -> HgTopics.name(head).let { HgPushUpdates.head(view, it, head.node, listOfNotNull(before[it])) } }
            // amend로 바꾼 옛 머리는 가려져 있어 뺄 기준이 되지 못한다. 새로 만든 브랜치처럼 `default`에 없는 커밋을 모두 확인한다
            val rejection = policy.evaluate(project, sender, VCS_TAG, updates) { update ->
                signed.unverified(project, view, if (update.type == RefUpdateType.FORCE_UPDATE) update.copy(old = RefUpdate.NULL_ID) else update)
            }.firstOrNull()
            if (rejection != null) throw HgHookAbortException(rejection.message)
        }

        /**
         * 풀 리퀘스트가 미리 가져와 secret으로 둔 체인지셋 가운데 이번 요청으로 드러난 것이다(오래된 것부터). 같은 커밋을 push하면 hg4j가 새로 받지 않고 드러내기만 한다.
         */
        private fun revealed(view: Hg, committed: Hg): List<String> {
            val all = committed.includingSecret()
            val hidden = LinkedHashSet<String>()
            var frontier = all.branches().setIncludeClosed(true).call().flatMap { branch ->
                all.branches().setBranch(branch.branch).setIncludeClosed(true).call().map { it.node.toHex() }
            }
            while (frontier.isNotEmpty()) {
                val secret = HgChangesets.readAll(committed, frontier).values.filter { it.secret && hidden.add(it.node) }
                frontier = secret.flatMap { it.parents }.filter { it !in hidden }.distinct()
            }
            val still = HgChangesets.readAll(view, hidden).values.filter { it.secret }.mapTo(HashSet()) { it.node }
            return hidden.filter { it !in still }.asReversed()
        }

        /**
         * draft topic이 public이 되는 것을 확정하기 직전에 다시 따진다. [publishing]은 `hg push --publish`처럼 꾸러미로 온 요청에서만 불리고, `pushkey` 명령 하나로 phase만
         * 바꾸는 요청에서는 불리지 않는다.
         */
        private fun checkPublished(view: Hg, committed: Hg, drafts: List<HgChangeset>, revealed: List<String>) {
            // 풀 리퀘스트가 미리 가져와 secret이던 topic 커밋은 draft를 거치지 않고 바로 public이 될 수 있다
            val before = (drafts.filter { it.branch == HgRepositories.DEFAULT_BRANCH }.map { it.node } + revealed).distinct()
            if (before.isEmpty()) return
            val moved = HgChangesets.readAll(view, before).values.filter { !it.draft && !it.secret && it.branch == HgRepositories.DEFAULT_BRANCH }
            if (moved.isEmpty()) return
            val updates = defaultUpdates(view, committed, moved)
            val rejection = evaluate(view, committed, updates).firstOrNull()
            if (rejection != null) throw HgHookAbortException(rejection.message)
            publishing += updates.filter { it !in publishing }
        }

        /**
         * `default`를 움직이는 [updates]의 규칙을 따진다. 새 머리는 `default`의 끝이 되므로, 확정된 저장소([committed])의 끝에 있는 이슈 템플릿의 변경이 새 머리에 없으면 템플릿을 바꾼
         * 것으로 본다(A-565). 옛 커밋에서 갈라진 머리와, 머리가 여럿일 때 끝이 아닌 머리를 이은 것이 그렇다.
         */
        private fun evaluate(view: Hg, committed: Hg, updates: List<RefUpdate>): List<PushRejection> {
            val tip by lazy { HgTopics.plainHeads(committed, HgRepositories.DEFAULT_BRANCH).firstOrNull() }
            return policy.evaluate(
                project, sender, VCS_TAG, updates, { update, file -> tip?.let { HgTemplateChanges.drops(view, update.new, it, file) } == true }
            ) { signed.unverified(project, view, it) }
        }

        /** 이름표와 무관하게 이번에 들어온 체인지셋이 이슈 템플릿을 바꾸면 권한이 있는 사람만 받는다. */
        private fun checkIssueTemplate(view: Hg, nodes: List<String>) {
            val update = RefUpdate(HgPushUpdates.refOf(HgRepositories.DEFAULT_BRANCH), RefUpdate.NULL_ID, nodes.last(), RefUpdateType.UPDATE)
            val rejection = policy.issueTemplate(project, sender, VCS_TAG, update) { HgTemplateChanges.any(view, nodes, PushPolicy.ISSUE_TEMPLATE) }
            if (rejection != null) throw HgHookAbortException(rejection.message)
        }

        /**
         * 이 push가 끝나면 `default`에서 public이 되는 커밋의 보호 규칙을 따진다. topic 없는 들어온 커밋과, 그 조상 가운데 함께 public이 되는 topic
         * 커밋이다. topic 커밋만 올리는 push는 draft로 남으므로 걸리지 않는다. 이미 저장소에 있던 topic 없는 커밋은 draft로 적혀 있어도 올라간 것으로 본다.
         */
        private fun checkDefaultBranch(view: Hg, committed: Hg, nodes: List<String>) {
            val added = HgChangesets.readAll(view, nodes)
            val becoming = LinkedHashMap<String, HgChangeset>()
            var frontier = added.values.filter { it.topic == null }
            while (frontier.isNotEmpty()) {
                frontier.forEach { becoming[it.node] = it }
                val parents = frontier.flatMap { it.parents }.distinct().filter { it !in becoming }
                frontier = HgChangesets.readAll(view, parents).values.filter { it.node in added || it.draftTopic != null }
            }
            val updates = defaultUpdates(view, committed, becoming.values.filter { it.branch == HgRepositories.DEFAULT_BRANCH })
            val rejections = evaluate(view, committed, updates)
            if (rejections.isNotEmpty()) throw HgHookAbortException(rejections.first().message)
        }

        /**
         * `default`에 쌓이는 [changesets]의 새 머리마다 [RefUpdate]를 만든다. 확정된 `default` 머리의 후손이면 갱신이고, 아니면(옛 커밋에서 갈라진
         * 머리) 강제 갱신이다.
         */
        private fun defaultUpdates(view: Hg, committed: Hg, changesets: Collection<HgChangeset>): List<RefUpdate> {
            if (changesets.isEmpty()) return emptyList()
            val parents = changesets.flatMap { it.parents }.toSet()
            val oldHeads = HgTopics.plainHeads(committed, HgRepositories.DEFAULT_BRANCH)
            return changesets.filter { it.node !in parents }.map { HgPushUpdates.head(view, HgRepositories.DEFAULT_BRANCH, it.node, oldHeads) }
        }

        /**
         * 이번에 들어온 체인지셋을 오래된 것부터 모은다. 체인지셋은 저장소의 끝에만 붙으므로 [view]의 끝에서 확정된 저장소에 있는 것이 나올 때까지만 읽는다. 풀 리퀘스트가
         * 쌓아 둔 숨은 체인지셋의 수와 관계없다. 들어오자마자 가려진(obsolete) 것은 뺀다.
         */
        private fun incoming(view: Hg, committed: Hg): List<String> {
            val known = committed.includingSecretAndHidden()
            val added = HgRevisions.fromEnd(view).takeWhile { !HgChangesets.exists(known, it) }.toList().asReversed()
            val visible = HgChangesets.readAll(view, added)
            return added.filter { it in visible }
        }

        private fun isBookmark(context: PushkeyContext) = context.namespace() == "bookmarks"

        private fun update(context: PushkeyContext): RefUpdate =
            HgPushUpdates.bookmark(context.repository(), context.key(), context.oldValue(), context.newValue())

        private fun allowed(context: PushkeyContext): Boolean {
            if (!isBookmark(context)) return true
            // `default`나 `topic/…`이라는 이름표는 진짜 브랜치를 가려 그 브랜치의 규칙을 피하게 한다. 지우는 것은 받는다
            if (HgRevisions.shadowsBranch(context.key()) && context.newValue().isNotEmpty()) {
                throw HgHookAbortException("bookmark name '${context.key()}' is reserved: it would hide the branch or topic of the same name")
            }
            val update = update(context)
            val rejections = policy.evaluate(project, sender, VCS_TAG, listOf(update)) { signed.unverified(project, context.repository(), it) }
            if (rejections.isNotEmpty()) throw HgHookAbortException(rejections.first().message)
            return true
        }

        /** 푸시가 반영된 뒤의 처리를 한다. 받은 체인지셋도 이름표 이동도 없으면 아무것도 하지 않는다. */
        fun finish(hg: Hg) {
            // topic 없는 커밋은 public으로 바꾼다. 새 머리를 topic으로 볼지 브랜치로 볼지는 바꾼 뒤의 phase로 정한다
            HgTopics.publishPlain(hg, nodes)
            HgTopics.publishLeftovers(hg)
            val pushed = HgPushUpdates.of(hg, nodes, moves, headsBefore, topicsBefore)
            val public = HgChangesets.published(hg, publishing.map { it.new })
            // 새 체인지셋 없이 topic을 public으로만 바꾼 push도 `default`의 갱신으로 알린다
            val updates = pushed + publishing.filter { update -> update.new in public && pushed.none { it.ref == update.ref } }
            if (updates.isNotEmpty()) events.afterPush(project, pusher, VCS_TAG, updates)
        }
    }

    /**
     * [project]에 대한 푸시 하나를 다룰 훅 묶음을 만든다. [sender]는 보호 규칙의 바이패스를 판정하는 사용자이고(배포 키는 `null`), [pusher]는 푸시 뒤 작업을
     * 귀속할 사용자이다. 사용자가 푸시하면 둘이 같다.
     */
    fun session(project: Project, sender: User?, pusher: User? = sender): Session = Session(project, sender, pusher)

    private companion object {
        /** 지표와 감사에 쓰는 종류 이름이다. */
        const val VCS_TAG = "hg"

        /** 안내에 적는 노드의 길이이다. */
        const val SHORT_ID = 12

        /** 있던 체인지셋의 phase가 바뀐 트랜잭션의 훅에 hg4j가 넣어 주는 변수이다. */
        const val PHASES_MOVED = "HG_PHASES_MOVED"
    }
}
