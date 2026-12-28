package dev.yona.domain.project

import dev.yona.domain.board.PostingRepository
import dev.yona.repository.ProjectReadmeService
import dev.yona.repository.RepositoryService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/** 저장소의 종류를 바꾸려는 사이에 다른 요청이 먼저 바꿨거나 프로젝트의 이름이나 주인이 바뀌었다. 아무것도 바꾸지 않았다. */
class VcsAlreadyChangedException(owner: String?, name: String?) : RuntimeException("다른 요청이 먼저 바꾼 프로젝트입니다: $owner/$name")

/**
 * 프로젝트의 저장소 종류를 바꾼다. v1.6 `ProjectApp.changeVCS`와 `Project.changeVCS`에 해당한다.
 *
 * 순서: README 게시글 표시를 끄고(저장소에 README가 있을 때) -> 포크의 원본 연결을 끊고 -> 새 종류의 저장소를 만들고 -> 종류를 저장하고 -> 커밋한 뒤 기존
 * 저장소를 지운다. v1.6 `changeVCS`는 트랜잭션이 없고 기존 저장소를 먼저 지워서, 새 저장소 생성이 실패하면 저장한 README 표시 해제와 포크 분리가 남고
 * 기존 저장소도 돌아오지 않았다([refactoring-backlog.md] R-74). 지금은 변경을 트랜잭션으로 묶어 DB 변경이 함께 되돌아가고, 되돌릴 수 없는 저장소 삭제를
 * 커밋한 뒤로 미뤄 새 저장소 생성이나 커밋이 실패해도 기존 저장소가 남는다. 커밋하지 못하면 새로 만든 저장소를 지운다. 저장소 종류별 경로가 달라 새 저장소를 먼저 만들 수 있다.
 */
@Service
class ProjectVcsService(
    private val projects: ProjectRepository,
    private val postings: PostingRepository,
    private val postingService: dev.yona.domain.board.PostingService,
    private val readme: ProjectReadmeService,
    private val repositories: RepositoryService,
    private val audit: dev.yona.domain.audit.AuditRecorder,
    private val backends: dev.yona.repository.VcsBackends,
    private val lfs: dev.yona.domain.lfs.LfsService,
    private val nameLocks: ProjectNameLocks
) {

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    /** 저장소를 만들 수 있는 종류 전부이다. 화면은 이 전부를 보여 주고 지금 종류는 "현재"로 막는다. */
    fun types(): List<String> = backends.creatableTypes()

    /**
     * [project]의 저장소 종류로 바꿀 수 있는 종류이다: 저장소를 만들 수 있게 등록된 종류에서 지금 종류를 뺀 것이다. 둘뿐일 때는 하나이고
     * (v1.6처럼 번갈아 바꾼다), 종류가 셋 이상이면 화면이 고르게 한다(Mercurial 도입을 위한 공통화 4단계, D-86 6번).
     */
    fun targets(project: Project): List<String> = backends.creatableTypes().filter { it != project.vcs }

    /**
     * [project]의 저장소 종류를 [target]으로 바꾼다. [target]을 주지 않으면 v1.6처럼 번갈아 바꾼다([Project.nextVcs]): Git이면 Subversion, 아니면 Git이다(v1.6 `changeVCS`).
     *
     * @throws IllegalArgumentException [target]이 지금 종류이거나 [targets]에 없을 때. 아무것도 바꾸지 않는다
     * @throws VcsAlreadyChangedException [project]를 읽은 뒤에 다른 요청이 먼저 바꿨을 때. 겹친 요청이 서로의 저장소를 지우지 않도록 한 번에 하나씩 처리한다
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED) // 이름을 잠근 뒤 먼저 끝난 요청이 보여야 한다([ProjectNameLocks])
    fun change(project: Project, target: String? = null) {
        val chosen = if (target == null) project.nextVcs() else target.also { require(it in targets(project)) { "바꿀 수 없는 저장소 종류입니다: $it" } }
        val projectId = requireNotNull(project.id)
        nameLocks.holdUntilCompletion(requireNotNull(project.owner), requireNotNull(project.name))
        if (!projects.existsByIdAndOwnerAndNameAndVcs(projectId, project.owner, project.name, project.vcs)) throw VcsAlreadyChangedException(project.owner, project.name)
        if (readme.read(project) != null) {
            postings.findFirstByProjectIdAndReadmeTrue(projectId)?.let { postingService.unmarkReadmeOnVcsChange(it) }
        }

        // 포크가 이 프로젝트를 거쳐 빌려 쓰던 LFS 객체를 갖게 한 뒤 연결을 끊는다
        lfs.adoptForForks(project)
        projects.findByOriginalProjectId(projectId).forEach {
            it.originalProject = null
            projects.save(it)
        }

        val previous = project.vcs
        project.vcs = chosen
        // 커밋한 뒤에는 되돌릴 수 없으므로 지우지 못해도 로그만 남긴다. 지울 저장소는 종류와 위치로 찾는다
        val old = Project(owner = project.owner, name = project.name, vcs = previous)
        try {
            repositories.createRepository(project)
        } catch (e: Exception) {
            project.vcs = previous
            throw e
        }
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            // 이름 잠금을 풀기 전에 지운다. 푼 뒤에 지우면 그 사이 이 종류로 다시 바꾼 요청의 저장소를 지운다
            override fun getOrder(): Int = 0
            override fun afterCompletion(status: Int) = when (status) {
                TransactionSynchronization.STATUS_COMMITTED -> remove(old)
                // 새로 만든 저장소는 [RepositoryService.createRepository]가 지운다
                TransactionSynchronization.STATUS_ROLLED_BACK -> Unit
                else -> log.error("Unknown outcome of changing the repository type of {}/{} from {} to {}. Both repositories are kept", project.owner, project.name, previous, chosen)
            }
        })
        projects.save(project)
        audit.record(dev.yona.domain.audit.auditProject("project.vcs_changed", project, mapOf("from" to previous, "to" to project.vcs)))
    }

    private fun remove(target: Project) {
        try {
            repositories.deleteRepository(target)
        } catch (e: Exception) {
            log.error("Could not delete the {} repository of {}/{}", target.vcs, target.owner, target.name, e)
        }
    }
}
