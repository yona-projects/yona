package dev.yona.repository.hg

import dev.yona.domain.vcs.VcsType
import dev.yona.repository.RepositoryLifecycle
import org.springframework.stereotype.Component

/**
 * Mercurial 저장소의 수명을 [HgRepositories]에 맡기는 [RepositoryLifecycle] 구현이다. 기본 브랜치는 `default`로 고정이라 바꾸기는 아무 일도 하지 않는다. 포크는 [HgRepositories.cloneLocal]이고 원격 가져오기는 [HgRepositories.cloneRemote]이다.
 */
@Component
class HgLifecycle(private val hg: HgRepositories) : RepositoryLifecycle {

    override val type: VcsType get() = VcsType.MERCURIAL

    override fun create(owner: String, name: String) = hg.create(owner, name)

    override fun delete(owner: String, name: String) = hg.delete(owner, name)

    override fun exists(owner: String, name: String): Boolean = hg.directoryOf(owner, name).isDirectory

    override fun move(owner: String, name: String, newOwner: String, newName: String): Boolean = hg.move(owner, name, newOwner, newName)

    override fun refNames(owner: String, name: String): List<String> = hg.refNames(owner, name)

    override fun defaultBranch(owner: String, name: String): String = hg.defaultBranch(owner, name)

    /** Mercurial의 기본 브랜치는 `default`로 고정이라 아무 일도 하지 않는다. 화면과 API는 [dev.yona.domain.vcs.VcsCapability.DEFAULT_BRANCH]가 없어 부르지 않는다. */
    override fun setDefaultBranch(owner: String, name: String, target: String) = Unit

    override fun cloneLocal(owner: String, name: String, forkOwner: String, forkName: String) = hg.cloneLocal(owner, name, forkOwner, forkName)

    override fun cloneRemote(owner: String, name: String, url: String, authId: String?, authPw: String?) = hg.cloneRemote(owner, name, url, authId, authPw)
}
