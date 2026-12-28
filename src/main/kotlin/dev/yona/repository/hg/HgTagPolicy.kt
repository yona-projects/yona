package dev.yona.repository.hg

import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.domain.vcs.VcsType
import dev.yona.repository.PushPolicy
import org.springframework.stereotype.Component

/**
 * Mercurial의 태그를 바꾸는 요청에 브랜치 보호 규칙을 적용한다(A-712). Mercurial의 태그는 `.hgtags`를 고친 커밋이라, 만들거나 지우면 `default`의 끝에 커밋이 하나 쌓인다
 * ([HgTagWriter]). 같은 커밋을 푸시하면 걸리는 규칙을 화면과 API에서도 따른다. Git의 태그는 커밋을 만들지 않으므로 해당하지 않는다.
 */
@Component
class HgTagPolicy(private val repositories: HgRepositories, private val policy: PushPolicy) {

    /** [user]가 [project]의 태그를 바꾸는 것을 `default`의 보호 규칙이 막으면 `true`이다. */
    fun blocks(project: Project, user: User): Boolean {
        if (VcsType.of(project.vcs) != VcsType.MERCURIAL) return false
        val moved = repositories.open(requireNotNull(project.owner), requireNotNull(project.name)).use { hg ->
            val base = HgRevisions.head(hg) ?: return false
            if (HgChangesets.read(hg, base)?.branch != HgRepositories.DEFAULT_BRANCH) return false
            HgMovedRefs.default(hg, base)
        }
        return policy.evaluateOnlineCommit(project, user, "hg", moved, TAGS_FILE) != null
    }

    private companion object {
        const val TAGS_FILE = ".hgtags"
    }
}
