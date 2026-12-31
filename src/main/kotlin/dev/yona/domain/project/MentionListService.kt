package dev.yona.domain.project

import dev.yona.access.asResource
import dev.yona.domain.comment.IssueComment
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 편집기의 `@` 멘션 후보를 모은다. v1.6 `ProjectApp.mentionList`와 그 보조 메서드들
 * (`app/controllers/ProjectApp.java:383-497, 832-930`)에 해당한다.
 */
@Service
class MentionListService(
    private val entityManager: EntityManager,
    private val memberships: dev.yona.access.MembershipReader,
    private val users: UserRepository,
    private val userLookup: dev.yona.domain.user.UserLookup,
    private val issues: IssueRepository,
    private val postings: PostingRepository,
    private val originals: dev.yona.access.OriginalProjects,
    private val siteAdmins: dev.yona.domain.user.SiteAdminRepository
) {

    /**
     * 사용자 후보를 순서대로 최대 [USER_COUNT_PER_PAGE]명 모은다.
     *
     * 검색어가 없거나 비공개, 보호 프로젝트이면 (1) 글의 댓글 작성자(최근 순)와 글쓴이 (2) 프로젝트 구성원 (3) 조직 구성원
     * (4) 프로젝트에 글을 썼거나 구독한 사람 (5) 이슈 공유자 순이고, 공개 프로젝트에서 검색어가 있으면 활성 사용자를 검색한다.
     * 마지막에 [viewer]를 한 번 빼고 다시 맨 뒤에 둔다.
     *
     * v1.6은 비공개와 보호 프로젝트에서 검색어를 무시하고 관련된 사람 전원을 돌려주었다. 지금은 이 사람들도 [query]로 거르고 공개 프로젝트의 검색과 같은 수로 자른다. 편집기는 글자를 칠
     * 때마다 검색어로 다시 묻고 열 명만 보이므로 앞에서 잘린 사람도 검색하면 나온다.
     *
     * @param number 글 번호. 글에 속한 후보가 필요 없으면 `-1`
     * @param resourceType 글 종류 이름(`issue_post`, `board_post`). 그 밖은 글 후보가 없다
     * @param code 풀 리퀘스트를 쓰거나 고치는 화면이면 `true`이다. 코드를 볼 수 있는 사람만 돌려준다(I-610)
     */
    @Transactional(readOnly = true)
    fun users(project: Project, number: Long, resourceType: String, query: String, viewer: User?, code: Boolean = false): List<User> {
        if (query.isNotEmpty() && project.isPublic() && !(code && project.isCodeAccessibleMemberOnly == true)) return withViewerLast(searchActive(query), viewer)
        val ids = linkedSetOf<Long>()
        collectAuthorAndCommenters(project, number, resourceType, viewer).forEach { ids += requireNotNull(it.id) }
        ids += memberships.projectReaderIds(requireNotNull(project.id), withSiteManagers = true)
        project.organization?.let { ids += memberships.organizationMemberIds(requireNotNull(it.id), adminsOnly = project.isPrivate()) }
        ids += authorAndWatcherIds(project, viewer)
        val sharers = sharerIds(project, number, resourceType, viewer).toSet()
        ids += sharers
        viewer?.id?.let { ids -= it }
        // 비공개나 그룹 공개 프로젝트에서는 글을 볼 수 있는 사람만 부를 수 있다. 공유받은 이슈이면 공유받은 사람도 본다
        readerIds(project, code)?.let {
            ids.retainAll(it + sharers)
            if (query.isNotEmpty()) ids += it // 구성원이 아닌 사이트 관리자도 볼 수 있으므로 검색하면 나온다(I-649)
            viewer?.id?.let { me -> ids -= me }
        }
        return withViewerLast(firstMatching(ids, query), viewer)
    }

    /** [number]번 글이나 [code]이면 풀 리퀘스트와 커밋을 볼 수 있는 사람의 번호이다. 누구나 볼 수 있으면 `null`이다. 부를 수 있는 팀을 고를 때 쓴다. */
    @Transactional(readOnly = true)
    fun readers(project: Project, code: Boolean, number: Long, resourceType: String, viewer: User?): Set<Long>? =
        readerIds(project, code)?.let { if (code) it else it + sharerIds(project, number, resourceType, viewer) }

    /** [ordered]에서 [viewer]를 뺀 앞의 [USER_COUNT_PER_PAGE]명 뒤에 [viewer]를 둔다. */
    private fun withViewerLast(ordered: List<User>, viewer: User?): List<User> =
        ordered.filter { it.id != viewer?.id }.take(USER_COUNT_PER_PAGE) + listOfNotNull(viewer)

    /** [ids]의 순서대로 [query]에 맞는 활성 사용자를 [USER_COUNT_PER_PAGE]명까지 읽는다. [query]가 비었으면 모두 맞는 것으로 본다. */
    private fun firstMatching(ids: Collection<Long>, query: String): List<User> =
        ids.distinct().chunked(IN_LIMIT).asSequence().flatMap { part ->
            val found = entityManager.createQuery("select u from User u where u.id in (:ids) and u.state = :state" + if (query.isEmpty()) "" else " and $MATCHES", User::class.java)
                .setParameter("ids", part).setParameter("state", UserState.ACTIVE).also { if (query.isNotEmpty()) it.setParameter("q", dev.yona.util.LikeEscape.escape(query)) }.resultList.associateBy { it.id }
            part.asSequence().mapNotNull { found[it] }
        }.take(USER_COUNT_PER_PAGE).toList()


    private fun userIds(jpql: String, id: Long?): List<Long> =
        entityManager.createQuery(jpql, java.lang.Long::class.java).setParameter("id", id).resultList.mapNotNull { it?.toLong() }

    /**
     * 커밋 diff 화면(코드 리뷰 댓글)의 사용자 후보이다. 검색어가 없으면 (1) 커밋 작성자(이메일로 찾은 사용자와 이메일 앞부분을 로그인 ID로 쓰는 사용자)
     * (2) 이 커밋에 코드 리뷰 댓글을 단 사용자(최근에 단 사람이 앞으로) (3) 프로젝트 구성원 (4) 조직 구성원 순이고, 검색어가 있으면 활성 사용자를 검색한다.
     * 마지막에 [viewer]를 한 번 빼고 다시 맨 뒤에 둔다 (v1.6 `ProjectApp.mentionListAtCommitDiff`).
     *
     * @param fromProject 커밋이 있는 프로젝트(풀 리퀘스트이면 보내는 프로젝트)
     */
    @Transactional(readOnly = true)
    fun usersAtCommitDiff(project: Project, fromProject: Project, commitAuthorEmail: String?, commitId: String, query: String, viewer: User?, svnAuthorLoginId: String? = null): List<User> {
        val ordered = mutableListOf<User>()
        fun add(user: User?) { if (user != null && ordered.none { it.id == user.id }) ordered += user }
        if (query.isEmpty()) {
            commitAuthorEmail?.let { email ->
                add(userLookup.findByEmail(email))
                if (email.contains("@")) add(users.findByLoginId(email.substring(0, email.lastIndexOf("@"))))
            }
            // Subversion 커밋의 작성자는 로그인 ID로 찾는다 (v1.6 `SvnCommit.getAuthor`).
            svnAuthorLoginId?.takeIf { it.isNotEmpty() }?.let { add(users.findByLoginId(it)) }
            val commenterLoginIds = if (dev.yona.domain.vcs.VcsCapabilities.supports(fromProject.vcs, dev.yona.domain.vcs.VcsCapability.AUTHOR_LOGIN_IDS)) {
                entityManager.createQuery("select c.authorLoginId from CommitComment c where c.commitId = :commitId and c.project.id = :projectId order by c.id", String::class.java)
                    .setParameter("commitId", commitId).setParameter("projectId", fromProject.id).resultList
            } else {
                entityManager.createQuery(
                    "select c.authorLoginId from ReviewComment c join c.thread t where t.commitId = :commitId and t.project.id = :projectId and t.pullRequest is null order by c.id", String::class.java
                ).setParameter("commitId", commitId).setParameter("projectId", fromProject.id).resultList
            }
            val byLoginId = users.lookupByLoginIds(commenterLoginIds)
            for (loginId in commenterLoginIds) {
                val author = byLoginId(loginId) ?: continue
                ordered.removeAll { it.id == author.id }
                ordered += author
            }
            // v1.6 `addCodeCommenters`는 커밋 작성자를 포함한 목록 전체를 뒤집는다(최근 코멘트 작성자가 먼저).
            ordered.reverse()
            insiders(project).forEach { add(it) }
        } else {
            searchCode(project, query).forEach { add(it) }
        }
        return withViewerLast(codeReadersAmong(project, ordered), viewer)
    }

    /**
     * 풀 리퀘스트 화면의 사용자 후보이다. 검색어가 없으면 (1) 리뷰 댓글을 단 사용자(최근에 단 사람이 뒤로) (2) 프로젝트 구성원 (3) 조직 구성원 (4) 선택한 커밋의
     * 작성자(`commit`이 있을 때) 순이고, 검색어가 있으면 활성 사용자를 검색한다. 풀 리퀘스트를 보낸 사람이 없으면 더하고, [viewer]를 한 번 빼고 다시 맨 뒤에 둔다
     * (v1.6 `ProjectApp.mentionListAtPullRequest`).
     */
    @Transactional(readOnly = true)
    fun usersAtPullRequest(project: Project, pullRequest: dev.yona.domain.pullrequest.PullRequest, commitAuthorEmail: String?, query: String, viewer: User?): List<User> {
        val ordered = mutableListOf<User>()
        fun add(user: User?) { if (user != null && ordered.none { it.id == user.id }) ordered += user }
        if (query.isEmpty()) {
            val comments = entityManager.createQuery(
                "select c from ReviewComment c join c.thread t where t.pullRequest.id = :id order by t.id, c.id", dev.yona.domain.comment.ReviewComment::class.java
            ).setParameter("id", pullRequest.id).resultList
            val byLoginId = users.lookupByLoginIds(comments.map { it.authorLoginId })
            for (comment in comments) {
                val author = byLoginId(comment.authorLoginId) ?: continue
                ordered.removeAll { it.id == author.id }
                ordered += author
            }
            // v1.6 `addCommentAuthors`는 스레드를 저장된 순서로 돌고 스레드 안의 댓글도 저장된 순서로 훑은 뒤, 마지막에 목록을 뒤집는다(최근에 리뷰한 사람이 먼저).
            ordered.reverse()
            insiders(project).forEach { add(it) }
            commitAuthorEmail?.let { email ->
                add(userLookup.findByEmail(email))
                if (email.contains("@")) add(users.findByLoginId(email.substring(0, email.lastIndexOf("@"))))
            }
        } else {
            searchCode(project, query).forEach { add(it) }
        }
        // 보낸 사람은 잘리지 않게 앞에서 자른 뒤에 더한다
        val shown = codeReadersAmong(project, ordered).filter { it.id != viewer?.id }.take(USER_COUNT_PER_PAGE)
        // 보는 사람은 맨 뒤에 따로 더하므로, 보낸 사람이 보는 사람 자신이면 자리를 비우지 않는다
        val contributor = pullRequest.contributor?.takeIf { sender -> sender.id != viewer?.id && shown.none { it.id == sender.id } && codeReadersAmong(project, listOf(sender)).isNotEmpty() }
        return withViewerLast(if (contributor == null) shown else shown.take(USER_COUNT_PER_PAGE - 1) + contributor, viewer)
    }

    /**
     * 최근 이슈를 [limit]개까지 돌려준다. [query]가 있으면 제목에 들어 있거나 번호가 그 문자열로 시작하는 이슈만이다. 포크이면 원본의 이슈를 찾되, [viewer]가 원본을 읽을 수
     * 없으면 포크의 이슈를 찾는다. 남의 초안은 넣지 않는다(A-711).
     */
    @Transactional(readOnly = true)
    fun issues(project: Project, query: String, limit: Int, viewer: User?): List<Issue> {
        val original = originals.visible(project, viewer)
        val projectId = requireNotNull((original ?: project).id)
        val visible = "(i.isDraft is null or i.isDraft = false or i.authorId = :viewer)"
        val jpql = if (query.isEmpty()) {
            "select i from Issue i where i.project.id = :project and $visible order by i.createdDate desc, i.id desc"
        } else {
            "select i from Issue i where i.project.id = :project and $visible and (lower(i.title) like lower(concat('%', :query, '%')) escape '\\' " +
                "or cast(i.number as string) like concat(:query, '%') escape '\\') order by i.createdDate desc, i.id desc"
        }
        val typed = entityManager.createQuery(jpql, Issue::class.java).setParameter("project", projectId).setParameter("viewer", viewer?.id ?: 0L)
        // 제목은 `LIKE`라 이스케이프하고, 번호 쪽 `LIKE`도 같은 값을 쓴다(R-96)
        if (query.isNotEmpty()) typed.setParameter("query", dev.yona.util.LikeEscape.escape(query))
        return typed.setMaxResults(limit).resultList
    }

    /** 글의 댓글 작성자를 최근에 쓴 사람부터, 그 뒤에 글쓴이를 모은다. */
    private fun collectAuthorAndCommenters(project: Project, number: Long, resourceType: String, viewer: User?): List<User> {
        val projectId = requireNotNull(project.id)
        val result = mutableListOf<User>()
        val postAuthorLoginId: String?
        val commentAuthors: List<String?>
        when (resourceType) {
            ResourceType.ISSUE_POST.resource -> {
                val issue = visibleIssue(projectId, number, viewer) ?: return result
                postAuthorLoginId = issue.authorLoginId
                commentAuthors = entityManager.createQuery(
                    "select c.authorLoginId from IssueComment c where c.issue.id = :id order by c.createdDate, c.id", String::class.java
                ).setParameter("id", issue.id).resultList
            }
            ResourceType.BOARD_POST.resource -> {
                val posting = postings.findByProjectIdAndNumber(projectId, number) ?: return result
                postAuthorLoginId = posting.authorLoginId
                commentAuthors = entityManager.createQuery(
                    "select c.authorLoginId from PostingComment c where c.posting.id = :id order by c.createdDate, c.id", String::class.java
                ).setParameter("id", posting.id).resultList
            }
            else -> return result
        }
        // 댓글을 쓴 순서대로 넣되 이미 있으면 뒤로 옮기고, 마지막에 뒤집어 최근 작성자가 먼저 오게 한다.
        val byLoginId = users.lookupByLoginIds(commentAuthors + postAuthorLoginId)
        val commenters = linkedSetOf<User>()
        for (loginId in commentAuthors) {
            val user = byLoginId(loginId) ?: continue
            commenters.remove(user)
            commenters += user
        }
        result += commenters.reversed()
        byLoginId(postAuthorLoginId)?.let { if (it !in result) result += it }
        return result
    }

    /** 프로젝트 구성원과 조직 구성원이다. 프로젝트 구성원이 앞이다. */
    private fun insiders(project: Project): List<User> =
        (memberships.projectReaders(requireNotNull(project.id)) + project.organization?.let { memberships.organizationMembers(requireNotNull(it.id)) }.orEmpty()).distinctBy { it.id }

    /** [people] 가운데 [project]의 풀 리퀘스트와 커밋을 볼 수 있는 활성 사용자이다. 볼 수 없는 사람은 멘션해도 알림을 받지 못한다(I-572). */
    private fun codeReadersAmong(project: Project, people: List<User>): List<User> =
        readerIds(project, code = true).let { readers -> people.filter { it.state == UserState.ACTIVE && (readers == null || it.id in readers) } }

    /**
     * [project]의 글이나, [code]이면 풀 리퀘스트와 커밋을 볼 수 있는 사용자의 번호이다. 로그인한 사람이면 누구나 볼 수 있으면 `null`이다. 답은 [dev.yona.access.AccessControl]과 같고, 후보마다 질의하지 않으려고
     * 한 번에 모은다.
     */
    private fun readerIds(project: Project, code: Boolean): Set<Long>? {
        val projectId = requireNotNull(project.id); val membersOnly = code && project.isCodeAccessibleMemberOnly == true
        if (project.isPublic() && !membersOnly) return null
        val inside = if (membersOnly) memberships.codeMemberIds(projectId) else memberships.projectReaderIds(projectId, withSiteManagers = true) + project.organization?.let { memberships.organizationMemberIds(requireNotNull(it.id), adminsOnly = project.isPrivate()) }.orEmpty()
        return inside.toHashSet().also { it += siteAdmins.findAllAdminIds() }
    }

    /** 풀 리퀘스트와 커밋의 화면에서 [query]로 찾은 사용자이다. 누구나 볼 수 있는 프로젝트가 아니면 볼 수 있는 사람 가운데에서만 찾는다. 구성원이 앞이고 사이트 관리자가 뒤이다. */
    private fun searchCode(project: Project, query: String): List<User> =
        readerIds(project, code = true)?.let { readers -> firstMatching(insiders(project).mapNotNull { it.id }.filter { it in readers } + readers, query) } ?: searchActive(query)


    /** 프로젝트에 이슈, 게시글, 풀 리퀘스트를 쓴 사람과 프로젝트를 구독한 사람의 번호이다. 번호가 작은 사람이 먼저이다. */
    private fun authorAndWatcherIds(project: Project, viewer: User?): List<Long> {
        val ids = sortedSetOf<Long>()
        ids += userIds("select distinct p.authorId from Posting p where p.project.id = :id", project.id)
        ids += userIds("select distinct r.contributor.id from PullRequest r where r.toProject.id = :id", project.id)
        // 남의 초안만 쓴 사람은 넣지 않는다
        ids += entityManager.createQuery("select distinct i.authorId from Issue i where i.project.id = :id and (i.isDraft is null or i.isDraft = false or i.authorId = :viewer)", java.lang.Long::class.java)
            .setParameter("id", project.id).setParameter("viewer", viewer?.id ?: -1L).resultList.mapNotNull { it?.toLong() }
        ids += entityManager.createQuery("select distinct w.user.id from Watch w where w.resourceType = :type and w.resourceId = :id", java.lang.Long::class.java)
            .setParameter("type", ResourceType.PROJECT).setParameter("id", project.id.toString()).resultList.mapNotNull { it?.toLong() }
        return ids.toList()
    }

    /** 남의 초안은 없는 이슈와 같게 본다. 후보의 순서로도 초안에 관련된 사람이 드러난다(A-711). */
    private fun visibleIssue(projectId: Long, number: Long, viewer: User?) =
        issues.findByProjectIdAndNumber(projectId, number)?.takeUnless { it.asResource().isHiddenDraftFrom(viewer) }

    private fun sharerIds(project: Project, number: Long, resourceType: String, viewer: User?): List<Long> {
        if (resourceType != ResourceType.ISSUE_POST.resource) return emptyList()
        val issue = visibleIssue(requireNotNull(project.id), number, viewer) ?: return emptyList()
        // 부모 이슈를 공유받은 사람도 하위 이슈를 본다
        return (userIds("select s.user.id from IssueSharer s where s.issue.id = :id order by s.id", issue.id) + issue.parent?.id?.let { userIds("select s.user.id from IssueSharer s where s.issue.id = :id order by s.id", it) }.orEmpty()).distinct()
    }

    /** 활성 사용자를 이름, 아이디, 영문 이름, 이메일에서 찾는다. 최근 가입 순으로 한 쪽(30명)만이다 (v1.6 `User.findUsers(0, query, ACTIVE)`). */
    private fun searchActive(query: String): List<User> =
        entityManager.createQuery(
            "select u from User u where u.id <> :manager and u.loginId <> 'anonymous' and u.state = :state and $MATCHES " +
                "order by u.createdDate desc, u.id desc", User::class.java
        ).setParameter("manager", SITE_MANAGER_ID).setParameter("state", UserState.ACTIVE).setParameter("q", dev.yona.util.LikeEscape.escape(query))
            .setMaxResults(USER_COUNT_PER_PAGE).resultList

    private companion object {
        const val SITE_MANAGER_ID = 1L

        /** 한 번에 주는 사용자 후보의 최대 수이다. 보는 사람 자신은 세지 않는다 (v1.6 `User.USER_COUNT_PER_PAGE`). */
        const val USER_COUNT_PER_PAGE = 30

        /** 사용자 `u`의 아이디, 이름, 영문 이름, 이메일 가운데 하나에 이스케이프한 검색어 `:q`가 든 조건이다. */
        const val MATCHES = "(lower(u.loginId) like lower(concat('%', :q, '%')) escape '\\' or lower(u.name) like lower(concat('%', :q, '%')) escape '\\' or " +
            "lower(u.englishName) like lower(concat('%', :q, '%')) escape '\\' or lower(u.email) like lower(concat('%', :q, '%')) escape '\\')"

        /** 한 질의에 넣는 번호의 최대 개수이다(A-704). */
        const val IN_LIMIT = 1000
    }
}
