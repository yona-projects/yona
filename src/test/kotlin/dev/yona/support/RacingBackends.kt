package dev.yona.support

import dev.yona.domain.project.Project
import dev.yona.repository.CommitReader
import dev.yona.repository.VcsBackends
import org.mockito.Mockito

/** [real]과 같되, 커밋이 있는지 처음 확인하는 순간 [push]를 먼저 실행하는 저장소 묶음이다. 확인과 다음 동작 사이에 다른 푸시가 끝난 경우를 재현한다. */
fun racingBackends(real: VcsBackends, vcs: String, push: () -> Unit): VcsBackends {
    val commits = real.commits(vcs); var pushed = false
    val racing = object : CommitReader by commits {
        override fun commit(project: Project, revision: String) = commits.commit(project, revision).also { if (!pushed) { pushed = true; push() } }
    }
    return Mockito.spy(real).also { Mockito.doReturn(racing).`when`(it).commits(vcs) }
}
