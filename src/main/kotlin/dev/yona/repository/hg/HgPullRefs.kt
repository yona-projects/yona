package dev.yona.repository.hg

import io.github.search5.hg4j.NodeId
import io.github.search5.hg4j.Phase
import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.lfs.LfsMode
import io.github.search5.hg4j.RevisionSelector
import io.github.search5.hg4j.transport.BundleSpec
import org.springframework.stereotype.Component

/**
 * 풀 리퀘스트의 숨은 참조를 Mercurial 저장소에 두는 도구이다(X-7 8a, `decisions.md` D-87). Git은 받는 저장소 안에 `refs/yona/pull/<번호>/head`,
 * `merged`를 두지만 Mercurial에는 ref가 없다. 그래서 보내는 쪽 체인지셋을 받는 저장소로 가져와 **secret 단계**로 두고(hg4j가 secret과 그것을
 * 가리키는 이름표를 `clone`, `pull`에서 숨긴다) **예약 이름표** `yona/pull/<번호>/head`, `merged`로 가리킨다. 예약 이름표는 브랜치 목록에 나오지
 * 않고 푸시도 거부한다([HgRepositories.RESERVED_BOOKMARK_PREFIX]).
 *
 * 체인지셋은 번들로만 옮긴다(`pull`은 보내는 쪽의 이름표까지 받는 저장소에 반영하므로 쓰지 않는다, [transfer]). 풀 리퀘스트를 닫아도 secret 체인지셋은 지우지 않는다(이름표만 지운다). 병합하면 [publish]로 공개 단계로 올린다.
 */
@Component
class HgPullRefs(private val repositories: HgRepositories) {

    /** [number]번 풀 리퀘스트에서 보내는 쪽 머리를 가리키는 예약 이름표이다. */
    fun headRef(number: Long): String = "${HgRepositories.RESERVED_BOOKMARK_PREFIX}pull/$number/head"

    /** [number]번 풀 리퀘스트의 병합 결과를 가리키는 예약 이름표이다. */
    fun mergedRef(number: Long): String = "${HgRepositories.RESERVED_BOOKMARK_PREFIX}pull/$number/merged"

    /**
     * 보내는 저장소([fromOwner]/[fromName])의 체인지셋 [node]까지를 받는 저장소([toOwner]/[toName])로 가져오고, **이번에 새로 들어온** 체인지셋을
     * secret 단계로 바꾸고, 예약 이름표 [ref]가 [node]를 가리키게 한다(있으면 옮긴다. [ref]가 `null`이면 이름표를 두지 않는다, 병합 가능 여부만 볼 때). 받는 저장소에 이미 있던 체인지셋의 단계는 바꾸지 않는다.
     *
     * @return 가져온 체인지셋의 노드(40자)
     * @throws java.io.IOException 보내는 저장소를 읽거나 가져오지 못했을 때
     */
    fun fetch(toOwner: String, toName: String, fromOwner: String, fromName: String, node: String, ref: String?): String {
        repositories.open(toOwner, toName).use { hg ->
            if (!HgChangesets.exists(hg, node)) transfer(hg, fromOwner, fromName, node, repositories.directoryOf(toOwner, toName))
            if (ref != null) point(hg, ref, node)
        }
        return node
    }

    private fun transfer(target: Hg, fromOwner: String, fromName: String, node: String, targetDir: java.io.File) {
        val file = java.io.File.createTempFile("yona-pull-", ".hg")
        try {
            repositories.open(fromOwner, fromName).use { fork ->
                copyLfsBlobs(fork, fromOwner, fromName, node, targetDir, target)
                // 받는 저장소에 이미 있는 것은 담지 않는다. 받은 체인지셋은 처음부터 secret이라 `clone`, `pull`에 보이지 않는다
                file.delete()
                fork.bundle().setSpec(BundleSpec.parse("none-v3")).setOutput(file.toPath())
                    .setRevisions(listOf(RevisionSelector.Node(NodeId.fromHex(node)))).setDestinationPath(targetDir.toPath()).call()
            }
            target.unbundle().setSource(file.toPath()).setNewAsSecret(true).call()
        } finally {
            file.delete()
        }
    }

    private fun copyLfsBlobs(fork: Hg, fromOwner: String, fromName: String, node: String, targetDir: java.io.File, target: Hg) {
        val source = repositories.directoryOf(fromOwner, fromName)
        if (!HgLfsBlobs.objectsDir(source).isDirectory) return
        for (changeset in HgChangesets.history(fork, node)) {
            if (HgChangesets.exists(target, changeset.node)) continue
            fork.includingSecret().lfsFiles().setRevision(NodeId.fromHex(changeset.node)).setMode(LfsMode.CHANGED_BY).call()
                .forEach { file -> file.oid()?.let { HgLfsBlobs.copy(source, targetDir, it) } }
        }
    }

    /** 이름표를 [node]로 옮기거나 만든다(secret 대상 포함). */
    private fun point(hg: Hg, ref: String, node: String) {
        hg.includingSecret().bookmark().setName(ref).setTarget(NodeId.fromHex(node)).setForce(true).call()
    }

    /** 예약 이름표 [ref]가 가리키는 노드이다. 없으면 `null`이다. */
    fun resolve(owner: String, name: String, ref: String): String? =
        repositories.open(owner, name).use { hg -> HgRevisions.allBookmarks(hg)[ref] }

    /** 예약 이름표 [ref]를 [node]로 옮긴다(없으면 만든다). */
    fun point(owner: String, name: String, ref: String, node: String) {
        repositories.open(owner, name).use { hg -> point(hg, ref, node) }
    }

    /** 예약 이름표 [ref]를 지운다. 체인지셋은 지우지 않는다(D-87 2번). 없는 이름표를 지워도 오류가 없다. */
    fun delete(owner: String, name: String, ref: String) {
        repositories.open(owner, name).use { hg ->
            if (ref in HgRevisions.allBookmarks(hg)) hg.includingSecret().bookmark().setName(ref).setDelete(true).call()
        }
    }

    /**
     * 체인지셋 [node]를 secret으로 바꿔 `clone`, `pull`과 브랜치 끝에서 숨긴다. 자식이 없는 새 커밋(풀 리퀘스트의 미리보기 병합)에 쓴다. 병합하면
     * [publish]로 다시 올린다.
     */
    fun hide(owner: String, name: String, node: String) {
        repositories.open(owner, name).use { hg ->
            hg.includingSecret().phase().setRevisions(listOf(NodeId.fromHex(node))).setPhase(Phase.SECRET).setForce(true).call()
        }
    }

    /** secret인 체인지셋 [node]와 그 조상을 draft로 올려 `clone`, `pull`에 보이게 한다. topic으로 병합할 때 쓴다. public인 것은 그대로이다. */
    fun expose(owner: String, name: String, node: String) {
        repositories.open(owner, name).use { hg ->
            hg.includingSecret().phase().setRevisions(listOf(NodeId.fromHex(node))).setPhase(Phase.DRAFT).call()
        }
    }

    /**
     * 체인지셋 [node]와 그 조상을 공개 단계로 올려 `clone`, `pull`에 보이게 한다. 병합할 때 쓴다.
     *
     * @param unchanged 확정하기 직전에 저장소 잠금 안에서 부른다. 확정된 저장소를 받아 거짓을 돌려주면 공개하지 않고 [io.github.search5.hg4j.errors.HgErrorKind.HOOK]으로 거절한다
     */
    fun publish(owner: String, name: String, node: String, unchanged: ((Hg) -> Boolean)? = null) {
        repositories.open(owner, name).use { hg ->
            val command = hg.includingSecret().phase().setRevisions(listOf(NodeId.fromHex(node))).setPhase(Phase.PUBLIC)
            if (unchanged != null) command.setHooks(repositories.closingIf(owner, name, unchanged))
            command.call()
        }
    }
}
