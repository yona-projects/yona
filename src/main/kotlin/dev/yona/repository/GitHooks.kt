package dev.yona.repository

import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import org.eclipse.jgit.transport.PostReceiveHook
import org.eclipse.jgit.transport.PreReceiveHook
import org.eclipse.jgit.transport.ReceiveCommand
import org.eclipse.jgit.transport.ReceivePack
import org.springframework.stereotype.Component

/**
 * Git 푸시 전후의 훅을 JGit에 연결한다. v1.6 `RepositoryService.createPreReceiveHook`, `createPostReceiveHook`
 * (`app/playRepository/RepositoryService.java:253-270`)에 해당한다.
 *
 * 검사와 뒤처리의 본문은 저장소 종류와 무관한 [PushPolicy]와 [PushEvents]에 있다. 이 클래스는 JGit의 푸시 명령(`ReceiveCommand`)을
 * [dev.yona.domain.vcs.RefUpdate]로 바꿔 넘기고, 거부 결과를 명령에 적고, 서명 확인할 커밋을 JGit으로 구하는 일만 한다(Mercurial 도입을 위한 공통화 3단계, D-86).
 * 푸시 전에는 내부용 `refs/yona` 아래 ref와 규칙 묶음이 막는 푸시를 거부하고, 푸시 뒤에는 마지막 푸시 시각, 최근 푸시한 브랜치, 이슈 언급 이벤트,
 * 풀 리퀘스트 확인, 새 커밋 알림, 감사 기록을 처리한다.
 */
@Component
class GitHooks(
    private val policy: PushPolicy,
    private val events: PushEvents,
    private val gpgVerification: dev.yona.domain.gpgkey.GpgVerificationService
) {

    /**
     * 푸시 전 훅이다. 검사는 [PushPolicy.evaluate]가 하고, 거부한 명령에 이유를 적는다. 규칙 묶음이 바이패스를 허용하면 프로젝트 관리자와 사이트 관리자인
     * [sender]는 그 규칙 묶음을 우회한다. 풀 리퀘스트 병합처럼 서버가 직접 브랜치를 갱신하는 것은 이 검사를 거치지 않는다.
     */
    fun preReceive(project: Project, sender: User?): PreReceiveHook = PreReceiveHook { receivePack, commands ->
        // JGit은 같은 참조를 두 번 담은 푸시를 받는다. 이름으로 짝을 지으면 거부가 한쪽에만 적혀 나머지가 그대로 실행되므로, 정상 클라이언트가 보내지 않는 이런 명령은 모두 거부한다
        val (repeated, single) = commands.groupBy { it.refName }.values.partition { it.size > 1 }
        repeated.flatten().forEach { it.setResult(ReceiveCommand.Result.REJECTED_OTHER_REASON, "the same ref appears more than once in this push") }
        val byRef = single.flatten().associateBy { it.refName }
        val updates = GitRefUpdates.of(byRef.values)
        policy.evaluate(project, sender, VCS_TAG, updates, { update, file -> changesRootFile(receivePack.repository, byRef.getValue(update.ref), file) }) { update ->
            unverifiedCommits(project, receivePack.repository, byRef.getValue(update.ref))
        }.forEach { byRef.getValue(it.update.ref).setResult(ReceiveCommand.Result.REJECTED_OTHER_REASON, it.message) }
    }

    /**
     * 이번 푸시가 더하는 커밋 가운데 Verified 서명이 아닌 것의 (짧은 번호, 이유 코드) 목록이다. 새 커밋은 새 팁에서 거슬러 오르되 옛 팁이 가진 커밋은 뺀 것이다.
     *
     * 다른 브랜치가 가진 커밋은 그 브랜치도 서명을 요구할 때만 뺀다. 모두 빼면 서명 없는 커밋을 규칙이 없는 브랜치에 먼저 올린 뒤 옮겨 규칙을 피할 수 있다(A-715). 태그처럼 검사 없이 올릴 수
     * 있는 참조도 같은 까닭으로 빼지 않는다(보안 점검 M-8). 브랜치를 새로 만들 때는 기본 브랜치의 이력도 뺀다. 규칙을 켜기 전의 커밋까지 서명을 요구하면 새 브랜치를 만들 수 없다.
     */
    private fun unverifiedCommits(project: Project, repository: org.eclipse.jgit.lib.Repository, command: ReceiveCommand): List<Pair<String, String>> =
        org.eclipse.jgit.revwalk.RevWalk(repository).use { walk ->
            walk.markStart(walk.parseCommit(command.newId))
            val creating = command.oldId == org.eclipse.jgit.lib.ObjectId.zeroId()
            if (!creating) runCatching { walk.markUninteresting(walk.parseCommit(command.oldId)) }
            val default = repository.exactRef(org.eclipse.jgit.lib.Constants.HEAD)?.target?.name
            repository.refDatabase.getRefsByPrefix("refs/heads/").filter { it.objectId != null && it.name != command.refName }
                .filter { ref -> project.rulesetsFor(ref.name).any { it.requireSignedCommits == true } || (creating && ref.name == default) }
                .forEach { ref -> runCatching { walk.markUninteresting(walk.parseCommit(ref.objectId)) } }
            walk.mapNotNull { commit ->
                val signed = if (commit.rawGpgSignature != null) dev.yona.domain.gpgkey.GitSignatures.ofCommit(commit.rawBuffer) else null
                val result = gpgVerification.verifyCommit(signed, commit.committerIdent.emailAddress)
                if (result.verified) null else commit.abbreviate(SHORT_ID).name() to result.reason.code
            }
        }

    /**
     * 이번 푸시가 저장소 최상위 [file]을 바꾸는지이다. 새 커밋은 [unverifiedCommits]와 같은 방식으로 구한다. 커밋마다 첫 부모와 비교하고, 병합 커밋은 모든
     * 부모와 달라야 바꾼 것으로 본다(다른 브랜치의 변경을 병합하기만 한 것은 바꾼 것이 아니다).
     *
     * 새로 쓰지 않고 되돌리는 것도 바꾼 것이다. 한쪽 부모의 변경을 버린 병합 커밋(`merge -s ours`)과, 기본 브랜치를 그 변경이 없는 커밋으로 옮기는 강제
     * 푸시가 그렇다. 템플릿은 기본 브랜치의 것만 쓰므로 다른 브랜치의 강제 푸시는 따지지 않는다.
     */
    private fun changesRootFile(repository: org.eclipse.jgit.lib.Repository, command: ReceiveCommand, file: String): Boolean {
        val history = RootFileHistory(repository, file)
        val updating = command.oldId != org.eclipse.jgit.lib.ObjectId.zeroId()
        if (updating && repository.exactRef(org.eclipse.jgit.lib.Constants.HEAD)?.target?.name == command.refName && history.drops(listOf(command.newId), command.oldId)) return true
        return org.eclipse.jgit.revwalk.RevWalk(repository).use { walk ->
            walk.markStart(walk.parseCommit(command.newId))
            if (updating) runCatching { walk.markUninteresting(walk.parseCommit(command.oldId)) }
            repository.refDatabase.refs.forEach { ref ->
                val id = ref.objectId
                if (id != null && ref.name != command.refName && ref.name.startsWith("refs/heads/")) runCatching { walk.markUninteresting(walk.parseCommit(id)) }
            }
            walk.any { commit -> history.changed(walk, commit) || history.dropsInMerge(walk, commit) }
        }
    }

    /** 최상위 파일 [file]이 커밋에서 어떻게 달라졌는지 견준다. */
    private class RootFileHistory(private val repository: org.eclipse.jgit.lib.Repository, private val file: String) {

        private fun blobOf(commit: org.eclipse.jgit.revwalk.RevCommit): org.eclipse.jgit.lib.ObjectId? =
            org.eclipse.jgit.treewalk.TreeWalk.forPath(repository, file, commit.tree)?.use { if (it.isSubtree) null else it.getObjectId(0) }

        /** [commit]의 파일이 모든 부모와 다르면 `true`이다. 부모가 없으면 파일이 있을 때이다. */
        fun changed(walk: org.eclipse.jgit.revwalk.RevWalk, commit: org.eclipse.jgit.revwalk.RevCommit): Boolean {
            val own = blobOf(commit)
            val parents = commit.parents.map { walk.parseCommit(it.id) }
            return if (parents.isEmpty()) own != null else parents.all { blobOf(it) != own }
        }

        /** 병합 커밋 [commit]이 한쪽 부모의 파일을 골라, 다른 부모 쪽에서 바꾼 것을 버렸으면 `true`이다. */
        fun dropsInMerge(walk: org.eclipse.jgit.revwalk.RevWalk, commit: org.eclipse.jgit.revwalk.RevCommit): Boolean {
            if (commit.parentCount < 2) return false
            val own = blobOf(commit)
            val (kept, others) = commit.parents.map { walk.parseCommit(it.id) }.partition { blobOf(it) == own }
            return kept.isNotEmpty() && others.any { drops(kept, it) }
        }

        /** [kept]에는 없고 [dropped]에만 있는 커밋이 파일을 바꾸어 둘의 파일이 다르면 `true`이다. [dropped]를 버리고 [kept]를 고르면 그 변경이 사라진다. */
        fun drops(kept: List<org.eclipse.jgit.lib.AnyObjectId>, dropped: org.eclipse.jgit.lib.AnyObjectId): Boolean = org.eclipse.jgit.revwalk.RevWalk(repository).use { walk ->
            val lost = try { walk.parseCommit(dropped) } catch (e: org.eclipse.jgit.errors.MissingObjectException) { return false }
            val remaining = kept.map { walk.parseCommit(it) }
            if (remaining.any { blobOf(it) == blobOf(lost) }) return false
            walk.markStart(lost)
            remaining.forEach { walk.markUninteresting(it) }
            walk.any { changed(walk, it) }
        }
    }

    /** 푸시 뒤 훅이다. 기본 브랜치가 아직 없으면 올라온 브랜치로 정하고([DefaultBranchAdoption]), 나머지 뒤처리는 [PushEvents.afterPush]가 한다. */
    fun postReceive(project: Project, sender: User?): PostReceiveHook = PostReceiveHook { receivePack: ReceivePack, commands ->
        DefaultBranchAdoption.afterPush(receivePack.repository, commands)
        events.afterPush(project, sender, VCS_TAG, GitRefUpdates.of(commands))
    }

    private companion object {
        /** 지표와 감사에 쓰는 종류 이름이다. */
        const val VCS_TAG = "git"

        /** 서명 검사에서 거부 메시지에 쓰는 짧은 커밋 번호의 길이이다. */
        const val SHORT_ID = 7
    }
}
