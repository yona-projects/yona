package dev.yona.repository

import dev.yona.domain.project.Project
import dev.yona.repository.svn.SvnRepositories
import org.eclipse.jgit.lib.Repository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * 프로젝트의 저장소를 만들고 지우고 여는 진입점이다. v1.6 `playRepository.RepositoryService`에 해당한다.
 *
 * 프로젝트의 `vcs` 값(`GIT`, `Subversion`)으로 저장소 종류를 고른다. 종류별 구현은 [VcsBackends]가 맡는다(Git은 JGit, Subversion은
 * SVNKit, D-13). 포크와 가져오기는 구현이 지원할 때만 된다. 저장소 열기([openGitRepository])는 Git 전용이다.
 */
@Service
class RepositoryService @Autowired constructor(
    private val backends: VcsBackends,
    private val git: GitRepositories,
    private val wiki: WikiRepositories,
    private val lfs: dev.yona.domain.lfs.LfsStorage
) {

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    /** 단위 시험용이다. Git과 Subversion 구현으로 등록부를 만든다. */
    constructor(git: GitRepositories, svn: SvnRepositories, wiki: WikiRepositories, lfs: dev.yona.domain.lfs.LfsStorage) :
        this(
            VcsBackends.of(lifecycles = listOf(GitLifecycle(git), dev.yona.repository.svn.SvnLifecycle(svn))),
            git, wiki, lfs
        )

    /**
     * 프로젝트의 저장소를 새로 만든다. 같은 위치에 이미 있으면 먼저 지운다 (v1.6 `createRepository`). 트랜잭션 안에서 부르면
     * 그 트랜잭션이 취소될 때 만든 저장소도 지운다.
     *
     * @throws UnsupportedOperationException 지원하지 않는 VCS일 때
     */
    fun createRepository(project: Project) {
        deleteRepository(project)
        deleteIfRolledBack(project)
        backends.lifecycle(project.vcs).create(owner(project), name(project))
    }

    /**
     * 지금 트랜잭션이 취소되면 [project]의 자리에 만든 저장소를 지우게 한다. 만들다 실패한 때뿐 아니라, 만든 뒤 커밋하며 감사 기록이나 제약에서 실패해도 디스크에 남지 않는다.
     * 부르는 쪽이 나중에 [project]의 종류를 되돌리기도 하므로 지울 저장소는 부른 때의 값으로 정한다. 트랜잭션이 없으면 아무 일도 하지 않는다.
     */
    private fun deleteIfRolledBack(project: Project) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return
        val lifecycle = backends.lifecycle(project.vcs); val owner = owner(project); val name = name(project)
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            // 이름 잠금([dev.yona.domain.project.ProjectNameLocks])을 풀기 전에 지운다
            override fun getOrder(): Int = 0
            override fun afterCompletion(status: Int) {
                if (status != TransactionSynchronization.STATUS_ROLLED_BACK) return
                try { lifecycle.delete(owner, name) } catch (e: Exception) { log.error("Could not delete the repository of {}/{} after its creation was rolled back", owner, name, e) }
            }
        })
    }

    /** 프로젝트의 저장소 디렉터리를 지운다. 없으면 아무 일도 하지 않는다. */
    fun deleteRepository(project: Project) = backends.lifecycle(project.vcs).delete(owner(project), name(project))

    /**
     * 프로젝트 저장소 디렉터리를 다른 소유자나 이름의 위치로 옮긴다. 옮기지 못하면 `false`이다
     * (v1.6 `PlayRepository.move`).
     *
     * 위키 저장소와 LFS 객체도 따라간다. 도중에 하나라도 옮기지 못하면 이미 옮긴 것을 되돌린다. 호출한 트랜잭션이 되돌려질 때도 원래 위치로 되돌린다. 그러지 않으면
     * 데이터베이스는 옛 이름인데 디렉터리는 새 이름에 있어 저장소가 빈 것처럼 보인다(A-698).
     */
    fun moveRepository(project: Project, newOwner: String, newName: String): Boolean {
        val oldOwner = owner(project)
        val oldName = name(project)
        val lifecycle = backends.lifecycle(project.vcs)
        // 위키 저장소는 프로젝트의 VCS와 무관하게 항상 따라간다 (X-17, D-60). LFS 객체도 따라간다(X-8, D-79).
        // 원래 없던 것은 옮긴 것이 아니다. 되돌릴 때 함께 옮기면 새 위치에 이미 있던 다른 프로젝트의 디렉터리를 가져온다
        val moves = listOf<Pair<Boolean, (String, String, String, String) -> Boolean>>(
            lifecycle.exists(oldOwner, oldName) to lifecycle::move, wiki.directoryOf(oldOwner, oldName).isDirectory to wiki::move, lfs.directoryOf(oldOwner, oldName).isDirectory to lfs::move
        )
        val done = mutableListOf<(String, String, String, String) -> Boolean>()
        val undo = {
            for (move in done.asReversed()) {
                val restored = runCatching { move(newOwner, newName, oldOwner, oldName) }.getOrDefault(false)
                if (!restored) log.error("Could not move a repository back from {}/{} to {}/{}", newOwner, newName, oldOwner, oldName)
            }
        }
        for ((present, move) in moves) {
            val moved = try {
                move(oldOwner, oldName, newOwner, newName)
            } catch (e: java.io.IOException) {
                log.warn("Could not move a repository from {}/{} to {}/{}", oldOwner, oldName, newOwner, newName, e)
                false
            }
            if (!moved) {
                undo()
                return false
            }
            if (present) done += move
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                // 이름 잠금([dev.yona.domain.project.ProjectNameLocks])을 풀기 전에 되돌린다
                override fun getOrder(): Int = 0
                override fun afterCompletion(status: Int) {
                    if (status == TransactionSynchronization.STATUS_ROLLED_BACK) undo()
                }
            })
        }
        return true
    }

    /**
     * 프로젝트의 LFS 객체를 지운다. 없으면 아무 일도 하지 않는다. 프로젝트를 지울 때만 부른다(위키와 같다). 포크가 빌려 쓰던 객체는 그 전에
     * [dev.yona.domain.lfs.LfsService.adoptForForks]로 포크가 가져가 있어야 한다.
     */
    fun deleteLfs(project: Project) = lfs.delete(project)

    /** 프로젝트의 위키 저장소를 만든다. 이미 있으면 아무 일도 하지 않는다. 프로젝트의 VCS와 무관하게 git이다 (X-17, D-60). */
    fun createWiki(project: Project) = wiki.create(owner(project), name(project))

    /**
     * 프로젝트의 위키 저장소를 지운다. 없으면 아무 일도 하지 않는다. 프로젝트를 지울 때만 부른다. [deleteRepository]는 VCS를
     * 바꾸거나 가져오기에 실패했을 때도 쓰이므로 위키까지 지우지 않는다.
     */
    fun deleteWiki(project: Project) = wiki.delete(owner(project), name(project))

    /**
     * Git 프로젝트의 저장소를 연다. 호출한 쪽이 닫아야 한다. Git이 아니면 [UnsupportedOperationException]이다.
     *
     * JGit 타입을 그대로 돌려주므로 **Git 전용 하위 시스템**(온라인 커밋, 푸시 뒤 처리, 풀 리퀘스트 병합, Git 서빙, diff, 자동 링크)만 쓴다.
     * 종류와 무관한 읽기(이력, 코드, README, 브랜치와 태그)는 [VcsBackends]의 읽기 구현을 거친다. 이 이름은 Git 의존이 남은 자리를
     * 찾기 쉽게 하려는 것이고, 남은 호출 지점은 공통화 3~4단계와 풀 리퀘스트 단계(X-7 8단계)에서 계약으로 바뀐다.
     */
    fun openGitRepository(project: Project): Repository {
        if (project.vcs != VCS_GIT) throw unsupported(project)
        return git.open(owner(project), name(project))
    }

    /** Git 스마트 HTTP용으로 저장소를 연다(Git 전용, [openGitRepository] 참고). 디렉터리가 없어도 예외가 없다 ([GitRepositories.openForHttp]). */
    fun openGitRepositoryForHttp(project: Project): Repository {
        if (project.vcs != VCS_GIT) throw unsupported(project)
        return git.openForHttp(owner(project), name(project))
    }

    /**
     * [original]의 저장소를 [fork]의 위치로 복제한다 (v1.6 `GitRepository.cloneLocalRepository`). 포크를 지원하는 종류(Git, Mercurial)이고 두
     * 프로젝트의 종류가 같아야 한다. 트랜잭션 안에서 부르면 그 트랜잭션이 취소될 때 복제한 저장소도 지운다.
     *
     * @throws UnsupportedOperationException 포크를 지원하지 않는 종류(Subversion)이거나 두 종류가 다를 때
     */
    fun cloneRepository(original: Project, fork: Project) {
        if (!dev.yona.domain.vcs.VcsCapabilities.supports(original.vcs, dev.yona.domain.vcs.VcsCapability.FORK)) throw unsupported(original)
        if (fork.vcs != original.vcs) throw unsupported(fork)
        // 같은 이름의 프로젝트가 없는데 디렉터리가 남아 있으면 이전에 실패한 흔적이므로 지우고 시작한다([createRepository]와 같다)
        deleteRepository(fork)
        deleteIfRolledBack(fork)
        backends.lifecycle(fork.vcs).cloneLocal(owner(original), name(original), owner(fork), name(fork))
    }

    /** 다른 Git 저장소를 [project]의 저장소로 복제해 가져온다 (v1.6 `GitRepository.cloneRepository`). */
    fun importRepository(project: Project, url: String, authId: String?, authPw: String?) {
        backends.lifecycle(project.vcs).cloneRemote(owner(project), name(project), url, authId, authPw)
    }

    /** 가져오는 동안 [project]의 저장소를 둘 임시 프로젝트이다. 데이터베이스에는 저장하지 않는다. 다 가져온 뒤 [moveRepository]로 제자리에 옮긴다. */
    fun importing(project: Project): Project = Project(owner = IMPORTING, name = java.util.UUID.randomUUID().toString(), vcs = project.vcs)

    /** 프로젝트 저장소 디렉터리를 새 이름으로 옮긴다. 옮기지 못하면 `false`이다 (v1.6 `PlayRepository.renameTo`). */
    fun renameRepository(project: Project, newName: String): Boolean = moveRepository(project, owner(project), newName)

    /** 저장소의 브랜치, 태그, 원격 참조 이름이다. Subversion은 `HEAD` 하나이다 (v1.6 `getRefNames`). */
    fun refNames(project: Project): List<String> = backends.lifecycle(project.vcs).refNames(owner(project), name(project))

    /** 저장소의 기본 브랜치를 [target]으로 바꾼다 (v1.6 `setDefaultBranch`). */
    fun setDefaultBranch(project: Project, target: String) = backends.lifecycle(project.vcs).setDefaultBranch(owner(project), name(project), target)

    /**
     * 프로젝트 저장소의 기본 브랜치 이름이다. 예: `refs/heads/master`. 저장소를 열 수 없으면 `HEAD`이다
     * (v1.6 `Project.defaultBranch`).
     */
    fun defaultBranch(project: Project): String = try {
        backends.lifecycle(project.vcs).defaultBranch(owner(project), name(project))
    } catch (e: Exception) {
        "HEAD"
    }

    private fun owner(project: Project) = requireNotNull(project.owner) { "프로젝트의 소유자가 없습니다." }

    private fun name(project: Project) = requireNotNull(project.name) { "프로젝트의 이름이 없습니다." }

    private fun unsupported(project: Project) =
        UnsupportedOperationException("지원하지 않는 VCS입니다: ${project.vcs}")

    companion object {
        /** `project.vcs`의 Git 값이다 (v1.6 `RepositoryService.VCS_GIT`). */
        const val VCS_GIT = "GIT"

        /** `project.vcs`의 Subversion 값이다 (v1.6 `RepositoryService.VCS_SUBVERSION`). */
        const val VCS_SUBVERSION = "Subversion"

        /** 가져오는 중인 저장소를 두는 소유자 자리이다. 점으로 시작해 사용자나 조직의 이름과 겹치지 않는다. */
        private const val IMPORTING = ".importing"
    }
}
