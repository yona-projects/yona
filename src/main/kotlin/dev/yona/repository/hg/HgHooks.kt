package dev.yona.repository.hg

import io.github.search5.hg4j.BranchName
import io.github.search5.hg4j.NodeId
import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.hooks.HgHookAbortException
import io.github.search5.hg4j.hooks.HgHooks as ServerHooks
import io.github.search5.hg4j.hooks.PushkeyContext
import io.github.search5.hg4j.server.HgServerPolicy
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.domain.vcs.RefUpdate
import dev.yona.domain.vcs.RefUpdateType
import dev.yona.repository.PushEvents
import dev.yona.repository.PushPolicy
import org.springframework.stereotype.Component

/**
 * Mercurial 푸시의 검사와 뒤처리를 저장소 종류와 무관한 [PushPolicy], [PushEvents]에 연결하는 어댑터이다(X-7 6단계, D-86). Git의 [dev.yona.repository.GitHooks]에
 * 해당한다. hg4j 서버의 훅을 받아 [HgPushUpdates]로 [RefUpdate]로 바꿔 넘길 뿐 판단은 하지 않는다.
 *
 * - **푸시 전**: 이름표(bookmark) 변경(`prepushkey`)마다 보호 규칙을 따진다. 기본 브랜치 `default`는 이름 붙은 브랜치라 체인지셋이 도착하는 것이 곧 갱신이므로,
 *   확정하기 전(`pretxnchangegroup`)에 `default`의 보호 규칙도 따진다(D-147). 이름표를 단 푸시라도 커밋이 `default`에 쌓이면 걸린다. 거부 사유는 훅이 [io.github.search5.hg4j.errors.HgHookAbortException]을 던져 클라이언트 화면에 보이고
 *   감사 기록(`hg.push_rejected`)에도 남는다.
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

        /** 이 푸시에 쓸 서버 정책이다. 보호 규칙은 이름표(`bookmarks`) pushkey와 `default`에 쌓이는 체인지셋에 적용한다. */
        fun policy(): HgServerPolicy = HgServerPolicy.builder().hooks(
            ServerHooks.builder()
                .named(HgRepositories.RECEIVE_HOOK) { context -> receivable(context.repository()) }
                .onPrePushkey { context -> allowed(context) }
                .onPostPushkey { context -> if (isBookmark(context)) moves += update(context) }
                .onPostChangegroup { context -> nodes += context.nodes().map(NodeId::toHex) }
                .build()
        ).build()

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

        /** 이름표와 무관하게 이번에 들어온 체인지셋이 이슈 템플릿을 바꾸면 권한이 있는 사람만 받는다. */
        private fun checkIssueTemplate(view: Hg, nodes: List<String>) {
            val update = RefUpdate(HgPushUpdates.refOf(HgRepositories.DEFAULT_BRANCH), RefUpdate.NULL_ID, nodes.last(), RefUpdateType.UPDATE)
            val rejection = policy.issueTemplate(project, sender, VCS_TAG, update) { HgTemplateChanges.any(view, nodes, PushPolicy.ISSUE_TEMPLATE) }
            if (rejection != null) throw HgHookAbortException(rejection.message)
        }

        /**
         * `default`에 쌓이는 새 머리마다 보호 규칙을 따진다. 확정된 `default` 머리의 후손이면 갱신이고, 아니면(옛 커밋에서 갈라진 머리) 강제 갱신이다.
         */
        private fun checkDefaultBranch(view: Hg, committed: Hg, nodes: List<String>) {
            val added = HgChangesets.readAll(view, nodes)
            val onDefault = nodes.mapNotNull { added[it] }.filter { it.branch == HgRepositories.DEFAULT_BRANCH }
            if (onDefault.isEmpty()) return
            val parents = onDefault.flatMap { it.parents }.toSet()
            val oldHeads = committed.branches().setBranch(BranchName(HgRepositories.DEFAULT_BRANCH)).call().map { it.node.toHex() }
            val updates = onDefault.filter { it.node !in parents }.map { head ->
                val old = oldHeads.firstOrNull { HgChangesets.isAncestor(view, it, head.node) }
                val type = when {
                    oldHeads.isEmpty() -> RefUpdateType.CREATE
                    old == null -> RefUpdateType.FORCE_UPDATE
                    else -> RefUpdateType.UPDATE
                }
                RefUpdate(HgPushUpdates.refOf(HgRepositories.DEFAULT_BRANCH), old ?: oldHeads.firstOrNull() ?: RefUpdate.NULL_ID, head.node, type)
            }
            val rejections = policy.evaluate(project, sender, VCS_TAG, updates) { signed.unverified(view, it) }
            if (rejections.isNotEmpty()) throw HgHookAbortException(rejections.first().message)
        }

        /** [view]의 모든 머리에서 확정된 저장소에 있는 체인지셋까지 거슬러 내려가며 이번에 들어온 것을 오래된 것부터 모은다. */
        private fun incoming(view: Hg, committed: Hg): List<String> {
            val all = view.includingSecret()
            val heads = all.branches().setIncludeClosed(true).call().flatMap { branch ->
                all.branches().setBranch(branch.branch).setIncludeClosed(true).call().map { it.node.toHex() }
            }
            val found = LinkedHashSet<String>()
            var frontier = heads
            while (frontier.isNotEmpty()) {
                val known = HgChangesets.readAll(committed, frontier)
                val fresh = frontier.filter { it !in known && found.add(it) }
                frontier = HgChangesets.readAll(view, fresh).values.flatMap { it.parents }.filter { it !in found }.distinct()
            }
            return found.toList().asReversed()
        }

        private fun isBookmark(context: PushkeyContext) = context.namespace() == "bookmarks"

        private fun update(context: PushkeyContext): RefUpdate =
            HgPushUpdates.bookmark(context.repository(), context.key(), context.oldValue(), context.newValue())

        private fun allowed(context: PushkeyContext): Boolean {
            if (!isBookmark(context)) return true
            val update = update(context)
            val rejections = policy.evaluate(project, sender, VCS_TAG, listOf(update)) { signed.unverified(context.repository(), it) }
            if (rejections.isNotEmpty()) throw HgHookAbortException(rejections.first().message)
            return true
        }

        /** 푸시가 반영된 뒤의 처리를 한다. 받은 체인지셋도 이름표 이동도 없으면 아무것도 하지 않는다. */
        fun finish(hg: Hg) {
            val updates = HgPushUpdates.of(hg, nodes, moves)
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
    }
}
