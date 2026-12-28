package dev.yona.repository.hg

import io.github.search5.hg4j.HgUser
import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.NodeId
import io.github.search5.hg4j.errors.HgErrorKind
import io.github.search5.hg4j.errors.HgRejectedException
import io.github.search5.hg4j.write.BookmarkExpectation
import io.github.search5.hg4j.write.ParentSpec
import dev.yona.repository.TagAuthor
import dev.yona.repository.TagCreateError
import java.time.OffsetDateTime
import org.springframework.stereotype.Component

/**
 * Mercurial 저장소에 태그를 만들고 지운다(X-7 9단계 보완, `decisions.md` A-389). Mercurial의 태그는 `.hgtags` 파일의 한 줄이라 태그를 바꾸는 일은 곧 `.hgtags`를 고친
 * **체인지셋을 하나 만드는 일**이다. 서버 저장소에는 작업 파일이 없고 원본 `hg tag`도 작업 파일이 없는 저장소에서는 거절하므로(`abort: working directory is not at a branch
 * head`), 원본이 하는 방식 그대로 **임시 작업 사본에서** 태그 체인지셋을 만들어 서버 저장소로 가져온다.
 *
 * 1. 기본 위치(`HgRevisions.head`)의 노드를 부모로 삼아 임시 작업 사본을 만든다(서버 저장소를 가져온 뒤 그 노드로 갱신한다).
 * 2. hg4j `TagCommand`(커밋은 하지 않는다)로 `.hgtags`를 쓰고, 지정한 작성자와 메시지로 `CommitCommand`가 커밋한다. 쓰는 형식과 이름 검사는 hg4j가 원본 `hg tag`와
 *    같게 맡는다.
 * 3. 새 체인지셋을 서버 저장소로 가져오고, 기본 위치가 이름표였다면 그 이름표를 새 체인지셋으로 옮긴다(원본에서 활성 이름표 위에 커밋하면 이름표가 따라오는 것과 같다).
 *
 * 커밋을 `TagCommand`에 맡기지 않는 것은 그 커밋의 작성자가 `hg4j <hg4j@google.com>`로 고정되어 있어서이다(작성자는 태그를 다는 사용자여야 한다).
 */
@Component
class HgTagWriter(private val repositories: HgRepositories) {

    /**
     * 태그 [tag]를 [target]에 단다. [target]은 이름표, 태그, 커밋 번호(앞부분만 줘도 된다)이고 없으면 기본 위치의 끝이다. [message]가 있으면 태그 체인지셋의 설명으로 쓴다
     * (Mercurial에는 주석 태그가 없다). 성공하면 `null`, 아니면 오류이다.
     */
    fun create(owner: String, name: String, tag: String, target: String?, message: String?, author: TagAuthor): TagCreateError? {
        // 빈 이름은 hg4j `TagCommand`에서 태그 목록 모드이고, 앞뒤 공백은 hg4j가 지운 이름으로 만들므로(원본 `hg tag`와 같다) 요청한 이름과 달라진다. 둘 다 여기서 거절한다
        if (tag.isBlank() || tag != tag.trim()) return TagCreateError.INVALID_NAME
        return retryOnConcurrentChange {
            repositories.open(owner, name).use { hg ->
                val base = base(hg) ?: return@retryOnConcurrentChange TagCreateError.EMPTY_REPOSITORY
                if (tag in HgRevisions.tags(hg)) return@retryOnConcurrentChange TagCreateError.ALREADY_EXISTS
                val node = (if (target == null) base else resolveCommit(hg, target)) ?: return@retryOnConcurrentChange TagCreateError.NO_TARGET
                try {
                    commitTag(hg, owner, name, base, tag, node, message ?: "Added tag $tag for changeset ${node.take(SHORT_ID)}", author)
                    null
                } catch (e: HgRejectedException) {
                    when (e.kind()) {
                        HgErrorKind.TAGNAME -> TagCreateError.INVALID_NAME
                        HgErrorKind.TAGEXISTS -> TagCreateError.ALREADY_EXISTS
                        else -> throw e
                    }
                }
            }
        }
    }

    /** 태그를 지운다. 그런 태그가 없거나 커밋할 자리가 없으면 `false`이다. */
    fun delete(owner: String, name: String, tag: String, author: TagAuthor): Boolean = retryOnConcurrentChange {
        repositories.open(owner, name).use { hg ->
            if (tag !in HgRevisions.tags(hg)) return@retryOnConcurrentChange false
            val base = base(hg) ?: return@retryOnConcurrentChange false
            commitTag(hg, owner, name, base, tag, null, "Removed tag $tag", author)
            true
        }
    }

    private fun resolveCommit(hg: Hg, target: String): String? = HgRevisions.resolve(hg, target)?.takeIf { HgChangesets.exists(hg, it) }

    /**
     * 태그 커밋을 올릴 기본 위치이다. 커밋이 없거나 리뷰 전인 topic뿐이면 `null`이다. topic 위에 topic 없는 커밋을 만들어 공개하면 그 topic까지 public이
     * 된다(push와 같은 규칙, D-148).
     */
    private fun base(hg: Hg): String? = HgRevisions.head(hg)?.takeIf { HgChangesets.read(hg, it)?.draftTopic == null }

    /**
     * 태그를 더하거나([node]) 지우는([node]가 `null`) 커밋을 [base] 위에 만든다. 이름표는 옮기지 않는다.
     *
     * hg4j는 부모가 브랜치의 열린 머리가 아니면 거절하는데, `default`의 끝 위에 draft topic이 있어도 머리가 아닌 것으로 본다. 그래서 강제로 만들되 [base]가 아직
     * 기본 위치이고 같은 이름의 태그가 새로 생기지 않았는지는 확정하기 직전에 직접 확인한다.
     */
    private fun commitTag(hg: Hg, owner: String, name: String, base: String, tag: String, node: String?, message: String, author: TagAuthor) {
        val parent = NodeId.fromHex(base)
        val command = hg.tag().setNames(listOf(tag)).setParent(ParentSpec.Node(parent)).setExpectedParent(parent)
            .setUser(HgUser("${author.name} <${author.email}>")).setMessage(message).setDate(OffsetDateTime.now())
            .setForce(true).setHooks(repositories.committingIf(owner, name) { HgRevisions.head(it) == base && (node == null || tag !in HgRevisions.tags(it)) })
        if (node == null) command.setRemove(true) else command.setTarget(NodeId.fromHex(node))
        // 태그 커밋은 topic이 없으므로 바로 public이다(D-148)
        HgTopics.publish(hg, listOf(command.call().node().toHex()))
    }

    /** 읽은 뒤 저장소가 움직여 거절되면([HgErrorKind.CONCURRENT], [commitTag]의 확인은 [HgErrorKind.HOOK]) 처음부터 다시 읽어 시도한다. */
    private inline fun <T> retryOnConcurrentChange(action: () -> T): T {
        var attempt = 1
        while (true) {
            try {
                return action()
            } catch (e: HgRejectedException) {
                if ((e.kind() != HgErrorKind.CONCURRENT && e.kind() != HgErrorKind.HOOK) || attempt++ >= MAX_ATTEMPTS) throw e
            }
        }
    }

    private companion object {
        const val SHORT_ID = 12
        const val MAX_ATTEMPTS = 3
    }
}
