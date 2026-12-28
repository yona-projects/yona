package dev.yona.repository

import org.eclipse.jgit.internal.storage.file.FileRepository
import org.eclipse.jgit.errors.RepositoryNotFoundException
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.RefRename
import org.eclipse.jgit.lib.RefUpdate
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.lib.RepositoryBuilder
import java.io.File

/**
 * 참조를 쓸 때 이름을 검사하는 Git 저장소이다(A-709). Yona가 여는 Git 저장소는 모두 이것이다.
 *
 * JGit은 참조 이름을 저장소 디렉터리 아래의 파일 경로로 쓰면서 검사하지 않는다. 그래서 `refs/heads/../../../../남/저장소.git/refs/heads/main`은 다른 프로젝트의
 * 저장소를 고치거나 지우고, `refs/heads/./main`은 보호 규칙에는 다른 이름으로 보이면서 `main`을 바꾼다. 쓰는 곳마다 검사하면 빠지는 곳이 생기므로 여기서 막는다.
 * 만들기, 갱신, 삭제, 기본 브랜치 연결이 모두 [updateRef]를 거친다. 푸시(`ReceivePack`)는 JGit이 스스로 검사한다.
 *
 * 읽기([exactRef])는 JGit이 재정의를 허락하지 않아 막지 못한다. 외부에서 받은 이름으로 읽는 곳은 [isBranch]나 [isTag]로 먼저 확인한다.
 */
class SafeGitRepository private constructor(builder: RepositoryBuilder) : FileRepository(builder) {

    override fun updateRef(refName: String, detach: Boolean): RefUpdate = super.updateRef(checked(refName), detach)

    override fun renameRef(fromRef: String, toRef: String): RefRename = super.renameRef(checked(fromRef), checked(toRef))

    companion object {

        /** [directory]의 bare 저장소를 연다. [mustExist]인데 저장소가 없으면 [RepositoryNotFoundException]이다. */
        fun open(directory: File, mustExist: Boolean, bare: Boolean = false): Repository {
            val builder = RepositoryBuilder().setGitDir(directory)
            if (bare) builder.setBare()
            val repository = SafeGitRepository(builder.setup())
            if (mustExist && !repository.objectDatabase.exists()) {
                repository.close()
                throw RepositoryNotFoundException(directory)
            }
            return repository
        }

        /** [name]이 올바른 브랜치의 전체 이름(`refs/heads/…`)이면 `true`이다. */
        fun isBranch(name: String): Boolean = name.startsWith(Constants.R_HEADS) && Repository.isValidRefName(name)

        /** [name]이 올바른 태그의 전체 이름(`refs/tags/…`)이면 `true`이다. */
        fun isTag(name: String): Boolean = name.startsWith(Constants.R_TAGS) && Repository.isValidRefName(name)

        private fun checked(name: String): String {
            require(name == Constants.HEAD || (name.startsWith(Constants.R_REFS) && Repository.isValidRefName(name))) { "올바른 참조 이름이 아닙니다: $name" }
            return name
        }
    }
}
