package dev.yona.repository

import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.RefUpdate
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.transport.PostReceiveHook
import org.eclipse.jgit.transport.ReceiveCommand
import org.slf4j.LoggerFactory

/**
 * 저장소의 `HEAD`가 없는 브랜치를 가리킬 때 실제로 있는 브랜치를 기본 브랜치로 삼는다(A-683).
 *
 * 새 저장소의 `HEAD`는 설정 `yona.git-default-branch`(기본 `main`)를 가리키는데, 옮겨 온 프로젝트는 `master`처럼 다른 이름만 올리는 일이 많다. 그대로 두면
 * 코드 화면이 없는 브랜치로 이동하고 복제한 작업 폴더가 비므로, GitHub처럼 처음 올린 브랜치를 기본 브랜치로 삼는다. `HEAD`가 가리키는 브랜치가 있으면 아무것도 바꾸지 않는다.
 */
object DefaultBranchAdoption {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 여러 브랜치 가운데 먼저 고르는 이름이다. */
    private val PREFERRED = listOf("main", "master").map { Constants.R_HEADS + it }

    /**
     * 필요하면 기본 브랜치를 바꾸고 새 기본 브랜치의 참조 이름을 돌려준다. 바꾸지 않았으면 `null`이다.
     * 저장소에 있는 브랜치 가운데 `main`, `master`, [pushed]에 먼저 나온 브랜치, 이름순으로 첫 브랜치의 차례로 고른다.
     */
    fun adopt(repository: Repository, pushed: List<String>): String? {
        val head = repository.exactRef(Constants.HEAD) ?: return null
        if (!head.isSymbolic || head.objectId != null) return null
        val branches = repository.refDatabase.getRefsByPrefix(Constants.R_HEADS).map { it.name }.sorted()
        val target = (PREFERRED + pushed + branches).firstOrNull { it in branches } ?: return null
        val result = repository.updateRef(Constants.HEAD).link(target)
        if (result != RefUpdate.Result.NEW && result != RefUpdate.Result.FORCED) {
            log.warn("Could not point HEAD of {} to {}: {}", repository.directory, target, result)
            return null
        }
        return target
    }

    /** 푸시 뒤 훅이다. 실패해도 이미 받은 푸시를 실패로 만들지 않고 로그만 남긴다. */
    val hook = PostReceiveHook { receivePack, commands -> afterPush(receivePack.repository, commands) }

    /** 푸시에서 받아들인 브랜치로 [adopt]를 부른다. */
    fun afterPush(repository: Repository, commands: Collection<ReceiveCommand>) {
        try {
            adopt(repository, commands.filter { it.result == ReceiveCommand.Result.OK && it.type != ReceiveCommand.Type.DELETE }.map { it.refName })
        } catch (e: java.io.IOException) {
            log.warn("Could not check the default branch of {}", repository.directory, e)
        }
    }
}
