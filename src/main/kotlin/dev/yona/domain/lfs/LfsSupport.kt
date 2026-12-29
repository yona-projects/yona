package dev.yona.domain.lfs

import dev.yona.domain.project.Project

/**
 * 프로젝트가 Git LFS를 지원하는지를 한 곳에서 정한다(`decisions.md` D-79 15번). Git 저장소만 지원한다. Mercurial의 큰 파일은 저장소 안에 두므로 이 목록에 더하지 않는다(D-90).
 * Subversion은 지원하지 않는다.
 */
object LfsSupport {

    /** [project]의 저장소 종류가 LFS를 지원하면 `true`이다. */
    fun supports(project: Project): Boolean = dev.yona.domain.vcs.VcsCapabilities.supports(project.vcs, dev.yona.domain.vcs.VcsCapability.LFS)
}
