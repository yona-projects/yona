package dev.yona.support

import dev.yona.domain.project.Project
import dev.yona.repository.CodeReader
import dev.yona.repository.CommitReader
import dev.yona.repository.VcsBackends
import org.mockito.Mockito

/** [real]과 같되 커밋이나 파일을 저장소에서 읽은 횟수([reads])를 세는 저장소 묶음이다. */
class CountingBackends(real: VcsBackends, vcs: String) {

    /** 지금까지 저장소를 읽은 횟수이다. */
    var reads = 0
        private set

    /** 횟수를 세는 저장소 묶음이다. */
    val backends: VcsBackends = Mockito.spy(real).also { spy ->
        val commits = real.commits(vcs); val code = real.code(vcs)
        Mockito.doReturn(object : CommitReader by commits {
            override fun commit(project: Project, revision: String) = commits.commit(project, revision).also { reads++ }
        }).`when`(spy).commits(vcs)
        Mockito.doReturn(object : CodeReader by code {
            override fun rawFile(project: Project, revision: String, path: String) = code.rawFile(project, revision, path).also { reads++ }
            override fun fileId(project: Project, revision: String, path: String) = code.fileId(project, revision, path).also { reads++ }
        }).`when`(spy).code(vcs)
    }
}
