package dev.yona.domain.project

import dev.yona.domain.enumeration.ResourceType
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * 프로젝트를 지운다. v1.6 `Project.delete()`(`app/models/Project.java:695-740`)와 `deletePullRequests`,
 * `deleteCommentThreads`, `deleteOriginal`에 해당한다.
 *
 * v1.6은 Ebean의 연쇄 삭제로 딸린 데이터를 지웠다. v2는 JPA 연관을 따라가지 않고 외래 키 순서대로 일괄 삭제문을 실행한다.
 * 한 트랜잭션이므로 중간에 실패하면 모두 취소된다.
 *
 * 지우는 것: 프로젝트가 보내고 받은 풀 리퀘스트(와 포크의 풀 리퀘스트), 그 코멘트 스레드와 이벤트, 프로젝트의 코멘트 스레드,
 * 이슈(코멘트, 이벤트, 라벨 연결, 투표, 공유, 즐겨찾기, 최근 본 기록), 게시글(코멘트), 웹훅(스레드), 담당자, 이슈 라벨과 분류, 마일스톤,
 * 구성원, 메뉴 설정, 푸시된 브랜치, 이전 요청, 알림 설정, 가입 신청, 즐겨찾기, 최근 방문, 제목 머리말, 코드 코멘트, 프로젝트 라벨 연결.
 * 포크는 지우지 않고 원본 연결만 끊는다. 다른 프로젝트 이슈의 부모 연결은 끊긴다(외래 키의 `SET NULL`).
 *
 * 이슈, 게시글, 댓글의 첨부와 알림 이벤트는 v1.6 `issue.delete()`, `posting.delete()`처럼 함께 지운다. 프로젝트 로고(R-18), 풀 리퀘스트, 리뷰 댓글, 커밋 댓글, 마일스톤의 첨부와
 * 알림 이벤트, 그리고 모든 글의 멘션도 지운다. v1.6은 남겨 두어 원본 파일과 행이 주인 없이 쌓였다. 구독 기록은 v1.6 `ResourcePersistAdapter`처럼 지운다.
 * 이 기록들은 외래 키가 아니라 종류와 번호로 이어지므로 대상의 번호를 먼저 모은다. 대상마다 질의하면 댓글이 많은 프로젝트에서 요청이 시간 초과되므로 [MAX_IDS]개씩 묶는다.
 */
@Service
@Transactional
class ProjectDeletionService(
    private val attachments: dev.yona.domain.misc.AttachmentService,
    private val projectService: ProjectService,
    private val audit: dev.yona.domain.audit.AuditRecorder,
    private val lfs: dev.yona.domain.lfs.LfsService,
    private val locks: dev.yona.domain.lfs.LfsLockService,
    private val repositories: dev.yona.repository.RepositoryService,
    private val nameLocks: ProjectNameLocks
) {

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    @PersistenceContext
    private lateinit var em: EntityManager

    /**
     * [project]와 딸린 데이터를 지우고, 커밋한 뒤에 저장소, 위키, LFS 디렉터리를 지운다. 프로젝트를 지우는 화면과 API가 모두 이것을 쓴다.
     *
     * 디렉터리를 먼저 지우면 커밋이 실패했을 때 프로젝트는 살아나고 저장소는 되살릴 수 없다. 커밋한 뒤에는 되돌릴 수 없으므로 디렉터리를 지우지 못해도 로그만 남긴다. 디렉터리를 지울 때까지 이름을
     * 잠가 그 사이 같은 이름으로 만든 프로젝트의 저장소를 지우지 않는다. 이름은 한 트랜잭션에서 한 번만 잠글 수 있으므로 한 트랜잭션에서 프로젝트 하나만 지운다.
     *
     * @throws ProjectChangedException [project]를 읽은 뒤에 다른 요청이 이름, 주인, 저장소 종류를 바꾸거나 먼저 지웠을 때, 또는 다른 작업이 끝나지 않아 시작하지 못했을 때
     */
    fun deleteWithDirectories(project: Project) {
        nameLocks.holdMoving(project)
        // 지운 뒤에는 엔티티를 쓸 수 없으므로 디렉터리를 찾는 데 필요한 값만 담아 둔다
        val target = Project(owner = project.owner, name = project.name, vcs = project.vcs)
        delete(project)
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() {
                for ((kind, remove) in listOf<Pair<String, (Project) -> Unit>>("repository" to repositories::deleteRepository, "wiki" to repositories::deleteWiki, "LFS objects" to repositories::deleteLfs)) {
                    try {
                        remove(target)
                    } catch (e: Exception) {
                        log.error("Could not delete the {} of the deleted project {}/{}", kind, target.owner, target.name, e)
                    }
                }
            }
        })
    }

    /** [project]와 딸린 데이터를 모두 지운다. 저장소 디렉터리는 지우지 않는다([deleteWithDirectories]). */
    fun delete(project: Project) {
        val projectId = requireNotNull(project.id)
        lock(projectId)
        // 지우기 전에 이름과 소속을 담아 남긴다(같은 트랜잭션이라 지우기가 실패하면 기록도 사라진다)
        audit.record(dev.yona.domain.audit.auditProject("project.deleted", project, mapOf("scope" to project.projectScope?.name, "vcs" to project.vcs)))
        // 이 프로젝트를 원본으로 둔 포크가 빌려 쓰던 LFS 객체를 포크로 옮겨 둔다(X-8, D-79 4번). 디렉터리는 저장소와 함께 [deleteWithDirectories]가 지운다
        lfs.adoptForForks(project)
        locks.deleteOfProject(project)
        projectService.forget(project)

        // 이 프로젝트와 포크(원본 연결이 이 프로젝트인 프로젝트)의 풀 리퀘스트를 지운다.
        val forkIds = ids("select p.id from Project p where p.originalProject.id = :id", projectId)
        deletePullRequests(listOf(projectId) + forkIds)
        // v1.6 `ResourcePersistAdapter.postDelete`는 프로젝트(`Project.delete`)와 풀 리퀘스트(`PullRequest.delete`)의 구독, 구독 해제 기록도 지운다.
        // 프로젝트 자체의 첨부(로고)는 v1.6이 지우지 않아 파일과 attachment 행이 고아로 남았다(R-18)
        removeRelated(ResourceType.PROJECT, listOf(projectId))
        if (forkIds.isNotEmpty()) update("update Project p set p.originalProject = null where p.originalProject.id = :id", projectId)

        // 임시 저장 리뷰(X-26, D-38)의 숨겨진 스레드와 댓글도 지워야 하므로 엔티티의 숨김 조건을 타지 않는 SQL로 찾는다
        deleteThreads(threadIds("project_id = :id", projectId))
        deleteIssues(projectId)
        deletePostings(projectId)

        removeRelated(ResourceType.MILESTONE, ids("select m.id from Milestone m where m.project.id = :id", projectId))
        removeRelated(ResourceType.COMMIT_COMMENT, ids("select c.id from CommitComment c where c.project.id = :id", projectId))
        // 커밋의 구독은 번호가 숫자가 아니라 `프로젝트번호:커밋`이다
        for (entity in listOf("Watch", "Unwatch")) {
            em.createQuery("delete from $entity r where r.resourceType = :type and r.resourceId like :prefix").setParameter("type", ResourceType.COMMIT).setParameter("prefix", "$projectId:%").executeUpdate()
        }
        // 웹훅
        native("delete from webhook_thread where webhook_id in (select id from webhook where project_id = :id)", projectId)
        native("delete from webhook where project_id = :id", projectId)

        // 담당자, 라벨과 분류, 마일스톤
        native("delete from assignee where project_id = :id", projectId)
        native("delete from issue_issue_label where issue_label_id in (select id from issue_label where project_id = :id)", projectId)
        native("delete from pull_request_issue_label where issue_label_id in (select id from issue_label where project_id = :id)", projectId)
        native("delete from posting_issue_label where issue_label_id in (select id from issue_label where project_id = :id)", projectId)
        native("delete from issue_label where project_id = :id", projectId)
        native("delete from issue_label_category where project_id = :id", projectId)
        native("delete from milestone where project_id = :id", projectId)

        // 프로젝트에 직접 딸린 것
        listOf(
            "project_label", "project_user", "project_menu_setting", "project_pushed_branch", "project_transfer",
            "user_project_notification", "user_enrolled_project", "favorite_project", "recent_project", "project_visitation",
            "title_head", "commit_comment", "ruleset", "deploy_key", "team_project"
        ).forEach { native("delete from $it where project_id = :id", projectId) }

        native("delete from project where id = :id", projectId)
        em.flush()
        em.clear()
    }

    /**
     * 지울 풀 리퀘스트와 프로젝트의 행을 잠근다. 잠그지 않으면 팀에 권한을 주거나 리뷰를 요청하는 다른 요청이 넣은 행을 보지 못한 채 지우다가 외래 키에 걸린다(I-272). 리뷰를 요청할 때처럼 풀 리퀘스트를 먼저
     * 잠그고, 권한을 줄 때처럼 감사 기록보다 앞에서 잠가 서로 기다리지 않게 한다.
     */
    private fun lock(projectId: Long) {
        em.flush()
        val projectIds = listOf(projectId) + ids("select p.id from Project p where p.originalProject.id = :id", projectId)
        val pullRequestIds = em.createQuery("select pr.id from PullRequest pr where pr.fromProject.id in :ids or pr.toProject.id in :ids order by pr.id", java.lang.Long::class.java).setParameter("ids", projectIds).resultList
        for (part in pullRequestIds.chunked(MAX_IDS)) em.createQuery("update PullRequest pr set pr.number = pr.number where pr.id in :ids").setParameter("ids", part).executeUpdate()
        em.createQuery("update Project p set p.name = p.name where p.id = :id").setParameter("id", projectId).executeUpdate()
    }

    /** [projectIds]가 보내거나 받은 풀 리퀘스트와 그에 딸린 것을 지운다 (v1.6 `deletePullRequests`, `PullRequest.delete`). */
    private fun deletePullRequests(projectIds: List<Long>) {
        val rows = em.createQuery(
            "select pr.id, pr.contributor.loginId from PullRequest pr where pr.fromProject.id in :ids or pr.toProject.id in :ids",
            Array<Any>::class.java
        ).setParameter("ids", projectIds).resultList
        if (rows.isEmpty()) return
        val allIds = rows.map { it[0] as Long }
        removeRelated(ResourceType.PULL_REQUEST, allIds)

        // 풀 리퀘스트를 가리키는 이슈 이벤트
        rows.groupBy({ it[1] as String? }, { it[0].toString() }).forEach { (loginId, values) ->
            for (chunk in values.chunked(MAX_IDS)) {
                em.createQuery(
                    "delete from IssueEvent e where e.eventType = :type and e.newValue in :values and e.senderLoginId = :login"
                ).setParameter("type", dev.yona.domain.enumeration.EventType.ISSUE_REFERRED_FROM_PULL_REQUEST)
                    .setParameter("values", chunk).setParameter("login", loginId).executeUpdate()
            }
        }

        for (prIds in allIds.chunked(MAX_IDS)) deletePullRequestRows(prIds)
    }

    private fun deletePullRequestRows(prIds: List<Long>) {
        deleteThreads(threadIds("pull_request_id in (:id)", prIds))
        em.createQuery("delete from PullRequestCommit c where c.pullRequest.id in :ids").setParameter("ids", prIds).executeUpdate()
        em.createQuery("delete from PullRequestEvent e where e.pullRequest.id in :ids").setParameter("ids", prIds).executeUpdate()
        em.createNativeQuery("delete from pull_request_reviewers where pull_request_id in (:ids)").setParameter("ids", prIds).executeUpdate()
        // 추가 항목(X-14)의 담당자와 라벨 연결
        em.createNativeQuery("delete from pull_request_assignee where pull_request_id in (:ids)").setParameter("ids", prIds).executeUpdate()
        em.createNativeQuery("delete from pull_request_issue_label where pull_request_id in (:ids)").setParameter("ids", prIds).executeUpdate()
        em.createNativeQuery("delete from pull_request_review_request where pull_request_id in (:ids)").setParameter("ids", prIds).executeUpdate()
        em.createNativeQuery("delete from pull_request_review_team_request where pull_request_id in (:ids)").setParameter("ids", prIds).executeUpdate()
        // 추가 항목(X-12)의 리뷰 판정
        em.createNativeQuery("delete from pull_request_review where pull_request_id in (:ids)").setParameter("ids", prIds).executeUpdate()
        em.createQuery("delete from PullRequest pr where pr.id in :ids").setParameter("ids", prIds).executeUpdate()
    }

    /** 코멘트 스레드와 그 리뷰 코멘트, 코드 작성자 연결을 지운다 (v1.6 `CommentThread.delete`). */
    private fun deleteThreads(all: List<Long>) = all.chunked(MAX_IDS).forEach { threadIds ->
        removeRelated(ResourceType.COMMENT_THREAD, threadIds)
        removeRelated(
            ResourceType.REVIEW_COMMENT, em.createNativeQuery("select id from review_comment where thread_id in (:ids)").setParameter("ids", threadIds).resultList.map { (it as Number).toLong() }
        )
        em.createNativeQuery("delete from comment_thread_n4user where comment_thread_id in (:ids)").setParameter("ids", threadIds).executeUpdate()
        // 엔티티의 숨김 조건(`pending_date is null`)이 붙으면 임시 행이 남으므로 SQL로 지운다
        em.createNativeQuery("delete from review_comment where thread_id in (:ids)").setParameter("ids", threadIds).executeUpdate()
        em.createNativeQuery("delete from comment_thread where id in (:ids)").setParameter("ids", threadIds).executeUpdate()
    }

    /** 조건에 맞는 스레드의 번호이다. 임시 저장 리뷰의 임시 스레드도 포함한다(엔티티 질의는 이를 숨긴다). */
    private fun threadIds(condition: String, value: Any): List<Long> =
        em.createNativeQuery("select id from comment_thread where $condition").setParameter("id", value).resultList.map { (it as Number).toLong() }

    private fun deleteIssues(projectId: Long) {
        val issueIds = ids("select i.id from Issue i where i.project.id = :id", projectId)
        if (issueIds.isEmpty()) return
        // v1.6 `issue.delete()`는 댓글과 이슈의 첨부, 알림 이벤트를 지운다 (`Comment.delete`, `AbstractPosting.delete`).
        removeRelated(ResourceType.ISSUE_COMMENT, ids("select c.id from IssueComment c where c.issue.project.id = :id", projectId))
        removeRelated(ResourceType.ISSUE_POST, issueIds)
        issueIds.chunked(MAX_IDS).forEach { deleteIssueRows(it) }
        em.createQuery("delete from Issue i where i.project.id = :id").setParameter("id", projectId).executeUpdate()
    }

    private fun deleteIssueRows(issueIds: List<Long>) {
        em.createNativeQuery(
            "delete from issue_comment_voter where issue_comment_id in (select id from issue_comment where issue_id in (:ids))"
        ).setParameter("ids", issueIds).executeUpdate()
        em.createQuery("delete from IssueComment c where c.issue.id in :ids").setParameter("ids", issueIds).executeUpdate()
        em.createQuery("delete from IssueEvent e where e.issue.id in :ids").setParameter("ids", issueIds).executeUpdate()
        em.createNativeQuery("delete from issue_issue_label where issue_id in (:ids)").setParameter("ids", issueIds).executeUpdate()
        em.createNativeQuery("delete from issue_voter where issue_id in (:ids)").setParameter("ids", issueIds).executeUpdate()
        em.createQuery("delete from IssueSharer s where s.issue.id in :ids").setParameter("ids", issueIds).executeUpdate()
        em.createQuery("delete from FavoriteIssue f where f.issue.id in :ids").setParameter("ids", issueIds).executeUpdate()
        em.createQuery("delete from RecentIssue r where r.issue.id in :ids").setParameter("ids", issueIds).executeUpdate()
    }

    private fun deletePostings(projectId: Long) {
        // v1.6 `posting.delete()`도 댓글과 게시글의 첨부, 알림 이벤트를 지운다.
        removeRelated(ResourceType.NONISSUE_COMMENT, ids("select c.id from PostingComment c where c.projectId = :id", projectId))
        removeRelated(ResourceType.BOARD_POST, ids("select p.id from Posting p where p.project.id = :id", projectId))
        native("delete from posting_issue_label where posting_id in (select id from posting where project_id = :id)", projectId)
        native("delete from posting_comment where project_id = :id", projectId)
        native("delete from recent_issue where posting_id in (select id from posting where project_id = :id)", projectId)
        native("delete from posting where project_id = :id", projectId)
    }

    /**
     * [resourceIds]에 종류와 번호로 이어진 것을 지운다: 첨부(같은 해시가 남지 않으면 파일도), 구독과 구독 해제, 멘션, 알림 이벤트와 그 수신자와 메일 대기열
     * (v1.6 `Attachment.deleteAll`, `ResourcePersistAdapter.postDelete`, `NotificationEvent.deleteBy`).
     */
    private fun removeRelated(type: ResourceType, resourceIds: List<Long>) {
        attachments.deleteAll(type, resourceIds)
        for (keys in resourceIds.map { it.toString() }.chunked(MAX_IDS)) {
            for (entity in listOf("Watch", "Unwatch", "Mention")) {
                em.createQuery("delete from $entity r where r.resourceType = :type and r.resourceId in :keys").setParameter("type", type).setParameter("keys", keys).executeUpdate()
            }
            val events = em.createQuery("select e.id from NotificationEvent e where e.resourceType = :type and e.resourceId in :keys", Long::class.javaObjectType)
                .setParameter("type", type).setParameter("keys", keys).resultList
            for (chunk in events.chunked(MAX_IDS)) {
                for (table in listOf("notification_event_n4user", "notification_mail")) {
                    em.createNativeQuery("delete from $table where notification_event_id in (:ids)").setParameter("ids", chunk).executeUpdate()
                }
                em.createQuery("delete from NotificationEvent e where e.id in :ids").setParameter("ids", chunk).executeUpdate()
            }
        }
    }

    private fun ids(jpql: String, projectId: Long): List<Long> =
        em.createQuery(jpql, Long::class.javaObjectType).setParameter("id", projectId).resultList

    private fun update(jpql: String, projectId: Long) {
        em.createQuery(jpql).setParameter("id", projectId).executeUpdate()
    }

    private fun native(sql: String, projectId: Long) {
        em.createNativeQuery(sql).setParameter("id", projectId).executeUpdate()
    }

    companion object {
        /** 한 질의에 넣는 번호의 최대 개수이다. SQL Server는 한 문장의 매개변수가 2,100개를 넘으면 거절한다(A-704). */
        private const val MAX_IDS = 1000

        /**
         * 이 서비스가 직접 지우는 테이블이다. v1.6 외래 키 그래프에서 프로젝트로부터 닿는 모든 테이블이 여기에 있어야 하며
         * 테스트가 이를 확인한다. 새 테이블이 프로젝트를 참조하게 되면 목록과 [delete]를 함께 고친다.
         */
        val DELETED_TABLES: Set<String> = setOf(
            "assignee", "ruleset", "deploy_key", "comment_thread", "comment_thread_n4user", "commit_comment", "favorite_issue", "favorite_project", "issue",
            "issue_comment", "issue_comment_voter", "issue_event", "issue_issue_label", "issue_label", "issue_label_category",
            "issue_sharer", "issue_voter", "milestone", "posting", "posting_comment", "posting_issue_label", "project_label",
            "project_menu_setting", "project_pushed_branch", "project_transfer", "project_user", "project_visitation", "pull_request",
            "pull_request_assignee", "pull_request_commit", "pull_request_event", "pull_request_issue_label", "pull_request_review", "pull_request_review_request", "pull_request_review_team_request", "pull_request_reviewers", "recent_issue", "recent_project", "review_comment",
            "team_project", "title_head", "user_enrolled_project", "user_project_notification", "webhook", "webhook_thread"
        )
    }
}
