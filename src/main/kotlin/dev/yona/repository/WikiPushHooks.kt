package dev.yona.repository

import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.transport.PreReceiveHook
import org.eclipse.jgit.transport.ReceiveCommand
import org.eclipse.jgit.transport.ReceivePack

/**
 * 위키 저장소로 들어오는 푸시의 처리이다(X-17 W7, D-60). HTTP와 SSH가 같이 쓴다. 코드 저장소와 달리 브랜치 규칙, 풀 리퀘스트, 웹훅이 없다. 기본 브랜치를 지우면
 * 위키가 비어 버리므로 그것만 거부하고(A-313), 푸시한 뒤 기본 브랜치를 맞춘다([DefaultBranchAdoption]).
 */
object WikiPushHooks {

    /** [receive]에 위키의 푸시 전후 처리를 건다. */
    fun attachTo(receive: ReceivePack) {
        receive.preReceiveHook = keepDefaultBranch
        receive.postReceiveHook = DefaultBranchAdoption.hook
    }

    private val keepDefaultBranch = PreReceiveHook { receive, commands ->
        val default = receive.repository.exactRef(Constants.HEAD)?.target?.name
        commands.filter { it.type == ReceiveCommand.Type.DELETE && it.refName == default && it.result == ReceiveCommand.Result.NOT_ATTEMPTED }
            .forEach { it.setResult(ReceiveCommand.Result.REJECTED_OTHER_REASON, "the default branch of a wiki cannot be deleted") }
    }
}
