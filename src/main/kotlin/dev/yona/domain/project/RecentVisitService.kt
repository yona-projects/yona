package dev.yona.domain.project

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import dev.yona.domain.user.User
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.TransientDataAccessException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.request.RequestAttributes
import org.springframework.web.context.request.RequestContextHolder

/**
 * 사용자가 최근 방문한 프로젝트를 기록한다. v1.6 `User.visits(Project)`와 `RecentProject.addNew`에 해당한다.
 *
 * v1.6의 `User`는 마지막으로 방문한 프로젝트 번호(`lastVisitedProjectId`)를 메모리의 사용자 캐시에 들고 있다가
 * 같은 프로젝트를 연달아 방문하면 기록을 건너뛴다. v2는 요청마다 사용자를 새로 읽으므로 같은 규모(2000명)의
 * 메모리 캐시에 사용자별 마지막 방문 번호를 보관한다. 서버를 다시 시작하면 비워지는 점도 v1.6과 같다.
 */
@Service
@Transactional
class RecentVisitService(private val recentProjects: RecentProjectRepository, private val transactionManager: PlatformTransactionManager) {

    private val log = LoggerFactory.getLogger(javaClass)

    private val lastVisited: Cache<Long, Long> = Caffeine.newBuilder().maximumSize(MAX_TRACKED_USERS).build()

    /**
     * [user]가 [project]를 방문했음을 기록한다. 익명이거나 직전에 방문한 프로젝트와 같으면 아무것도 하지 않는다.
     *
     * 웹 요청에서 부르면 **요청 처리가 끝난 뒤** 같은 스레드에서 기록한다. 요청의 트랜잭션이 쥔 연결을 돌려준 다음이라 요청 하나가 연결을 두 개 쥐지 않는다.
     * 두 개를 쥐면 연결 풀의 크기만큼 동시에 화면을 열 때 서로 기다리며 연결 제한 시간(30초)까지 멈춘다. 기록에 실패해도 요청은 실패하지 않는다.
     *
     * 웹 요청이 아니고 호출한 트랜잭션이 읽기 전용이면 별도의 쓰기 트랜잭션에서 기록한다. 화면 컨트롤러 일부는 `@Transactional(readOnly = true)`인데,
     * 그 트랜잭션 안에서 쓰면 MariaDB와 PostgreSQL이 거부해(`Cannot execute statement in a READ ONLY transaction`) 처음 방문하는 화면이
     * 500이 된다. H2는 읽기 전용을 강제하지 않아 드러나지 않는다. v1.6도 이 기록을 요청과 따로 비동기로 실행했다.
     * 읽기 전용이 아니면 요청 트랜잭션에 합류한다(방금 만든 프로젝트처럼 아직 커밋되지 않은 행도 참조할 수 있다).
     */
    fun visits(user: User?, project: Project) {
        val userId = user?.id ?: return
        val projectId = requireNotNull(project.id)
        if (lastVisited.getIfPresent(userId) == projectId) return
        lastVisited.put(userId, projectId)
        val request = RequestContextHolder.getRequestAttributes()
        if (request != null) {
            project.owner // 지연 로딩 대리 객체이면 세션이 열려 있을 때 읽어 둔다
            request.registerDestructionCallback("${javaClass.name}.$userId.$projectId", { recordQuietly(user, project) }, RequestAttributes.SCOPE_REQUEST)
        } else if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            TransactionTemplate(transactionManager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }.executeWithoutResult { record(user, project) }
        } else {
            record(user, project)
        }
    }

    /** 요청이 끝난 뒤의 기록이다. 같은 사용자의 다른 요청과 겹쳐 실패하면 그쪽이 이미 기록한 것이므로 넘어간다. */
    private fun recordQuietly(user: User, project: Project) {
        try {
            TransactionTemplate(transactionManager).executeWithoutResult { record(user, project) }
        } catch (e: Exception) {
            if (e is DataIntegrityViolationException || e is TransientDataAccessException) log.debug("최근 방문 기록이 다른 요청과 겹쳤다: 프로젝트 {}", project.id, e)
            else log.warn("최근 방문을 기록하지 못했다: 프로젝트 {}", project.id, e)
        }
    }

    /**
     * 이슈나 게시글을 본 뒤 "마지막 방문 번호"를 그 이슈 또는 게시글의 번호(`id`)로 바꾼다.
     *
     * v1.6 `User.visits(Issue)`, `User.visits(Posting)`은 `lastVisitedProjectId`에 이슈나 게시글의 `id`를 대입한다.
     * 이름과 달리 프로젝트 번호 자리에 다른 번호가 들어가는 결함이며, 그 뒤 같은 프로젝트를 다시 열면 직전 방문과 다르다고 보고
     * 최근 방문 프로젝트에 다시 기록한다 ([refactoring-backlog.md] R-88). 익명이면 아무것도 하지 않는다.
     */
    fun markIssueOrPostingVisited(user: User?, id: Long) {
        val userId = user?.id ?: return
        lastVisited.put(userId, id)
    }

    /**
     * 최근 방문한 프로젝트에 기록한다. 같은 프로젝트의 이전 기록은 지우고, 사용자당 [MAX_RECENT_PROJECTS]개를 넘으면
     * 가장 오래된 것부터 지운다 (v1.6 `RecentProject.addVisitHistory`).
     *
     * v1.6은 이 작업을 비동기로 실행했다. v2는 요청 처리가 끝난 뒤 같은 스레드에서 실행한다([decisions.md] A-15, A-676).
     * 동시에 지우는 요청이 있어도 실패하지 않게 행 수를 확인하지 않는 삭제문을 쓴다.
     */
    fun record(user: User, project: Project) {
        val userId = requireNotNull(user.id)
        recentProjects.findByUserIdAndProjectId(userId, requireNotNull(project.id)).let { recentProjects.deleteAllInBatch(it) }
        recentProjects.save(RecentProject(userId = userId, owner = project.owner, project = project, projectName = project.name))
        val all = recentProjects.findByUserIdOrderByIdDesc(userId)
        recentProjects.deleteAllInBatch(all.drop(MAX_RECENT_PROJECTS))
    }

    companion object {
        /** 사용자당 보관하는 최근 방문 프로젝트의 최대 개수이다 (v1.6 `RecentProject.MAX_RECENT_LIST_PER_USER`). */
        const val MAX_RECENT_PROJECTS = 30

        /** 마지막 방문 번호를 기억하는 최대 사용자 수이다 (v1.6 `CacheStore.yonaUsers`의 크기). */
        private const val MAX_TRACKED_USERS = 2000L
    }
}
