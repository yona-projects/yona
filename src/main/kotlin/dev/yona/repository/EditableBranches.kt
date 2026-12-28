package dev.yona.repository

import dev.yona.domain.project.Project
import dev.yona.domain.vcs.VcsSupport
import dev.yona.domain.vcs.VcsType
import dev.yona.repository.hg.HgOnlineCommit
import dev.yona.repository.hg.HgTopics
import org.springframework.stereotype.Component

/**
 * 웹에서 파일을 고쳐 커밋을 올릴 수 있는 브랜치를 정한다. 코드 화면이 편집 링크를 보일지와, 편집 화면이 어느 브랜치에 저장할지를 같은 기준으로 판단한다.
 */
@Component
class EditableBranches(private val repositories: RepositoryService, private val git: OnlineCommit, private val hg: HgOnlineCommit) {

    /** [branch]가 `HEAD`이면 기본 브랜치의 이름(`refs/heads/` 없이)이고, 아니면 그대로이다. `HEAD`라는 브랜치는 없으므로 이름을 바꾸지 않으면 커밋할 곳을 찾지 못한다. */
    fun nameOf(project: Project, branch: String): String = if (branch == "HEAD") repositories.defaultBranch(project).removePrefix(HEADS) else branch

    /**
     * 코드 화면에서 보는 [revision]의 파일을 고치면 커밋할 브랜치의 이름이다. 태그나 커밋 번호처럼 브랜치가 아니거나, 리뷰 전인 Mercurial topic이거나, 온라인 편집을
     * 지원하지 않는 저장소 종류이면 `null`이다.
     */
    fun of(project: Project, revision: String): String? {
        if (!VcsSupport(project.vcs).onlineEditing || HgTopics.isTopicBranch(project.vcs, revision)) return null
        val name = nameOf(project, revision)
        val exists = try {
            if (VcsType.MERCURIAL.columnValue == project.vcs) hg.branchExists(project, HEADS + name) else git.branchExists(project, HEADS + name)
        } catch (e: IllegalArgumentException) {
            false
        }
        return name.takeIf { exists }
    }

    private companion object {
        const val HEADS = "refs/heads/"
    }
}
