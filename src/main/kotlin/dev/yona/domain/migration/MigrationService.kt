package dev.yona.domain.migration

import dev.yona.access.MembershipReader
import dev.yona.security.SessionPermissions
import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostingComment
import dev.yona.domain.board.PostingCommentRepository
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.comment.IssueComment
import dev.yona.domain.comment.IssueCommentRepository
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.State
import dev.yona.domain.issue.AssigneeRepository
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueLabelRepository
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.Milestone
import dev.yona.domain.issue.MilestoneRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.web.AttachmentListing
import jakarta.persistence.EntityManager
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date

/** 컨테이너 번호별 첨부 목록이다. */
private typealias Files = Map<Long, List<Map<String, String>>>

/**
 * 이전(Migration) 화면이 쓰는 데이터를 만든다. v1.6 `MigrationApp`(`app/controllers/MigrationApp.java:93-450`)에 해당한다.
 *
 * Yona의 프로젝트, 마일스톤, 이슈, 게시글을 GitHub로 옮기려고 브라우저의 스크립트가 받아 가는 JSON이다. 본문은 앞에 원 작성자 안내를 붙이고
 * 첨부 목록을 뒤에 붙인다. 응답의 키와 시각 모양은 GitHub API와 맞춘 v1.6 그대로이다(게시글도 `issue` 키를 쓴다).
 *
 * 내보낼 수 있는 사용자는 출발 프로젝트 목록과 같은 기준이다(D-23): 그 프로젝트의 매니저, 소속 조직의 관리자, 사이트 매니저.
 */
@Service
@Transactional(readOnly = true)
class MigrationService(
    private val readmePosts: dev.yona.domain.board.ReadmePosts,
    private val projects: ProjectRepository,
    private val projectUsers: ProjectUserRepository,
    private val permissions: SessionPermissions,
    private val memberships: MembershipReader,
    private val siteAdmins: SiteAdminRepository,
    private val assignees: AssigneeRepository,
    private val issues: IssueRepository,
    private val issueComments: IssueCommentRepository,
    private val postings: PostingRepository,
    private val postingComments: PostingCommentRepository,
    private val milestones: MilestoneRepository,
    private val labels: IssueLabelRepository,
    private val attachments: AttachmentListing,
    private val entityManager: EntityManager
) {

    private val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")

    private fun time(date: Date): String = LocalDateTime.ofInstant(date.toInstant(), ZoneId.systemDefault()).format(formatter)

    /** 만든 시각을 `created_at`에 담는다. v1.6의 이슈 API로 만든 이슈처럼 시각이 없는 항목은(D-83) 고친 시각을 쓰고, 그것도 없으면 키를 뺀다. */
    private fun MutableMap<String, Any?>.putCreatedAt(created: Date?, updated: Date? = null) {
        (created ?: updated)?.let { this["created_at"] = time(it) }
    }

    /** [viewer]가 내보낼 수 있는 이슈의 번호이다(번호 순). 초안은 내보내는 사람이 쓴 것만 담고 남의 초안은 뺀다(D-163). 본문은 읽지 않는다. */
    private fun exportableIssueIds(project: Project, viewer: User): List<Long> =
        issues.findExportableIds(requireNotNull(project.id), requireNotNull(viewer.id))

    /** 사용자가 이 프로젝트의 설정을 바꿀 수 있는지(매니저이거나 사이트 매니저) 확인한다 (v1.6 `ProjectUser.isAllowedToSettings`). */
    private fun isAllowedToSettings(user: User, project: Project): Boolean {
        val userId = requireNotNull(user.id)
        return siteAdmins.existsByAdminId(userId) || permissions.projectManagerNow(userId, project.id)
    }

    /** 사용자가 이 프로젝트를 내보낼 수 있는지 확인한다(D-23). */
    fun canExport(user: User, project: Project): Boolean {
        if (isAllowedToSettings(user, project)) return true
        val organizationId = project.organization?.id ?: return false
        return permissions.organizationRole(user.id, organizationId, RoleType.ORG_ADMIN)
    }

    /**
     * 출발 프로젝트 목록이다. 내가 `ORG_ADMIN`인 조직의 모든 프로젝트와, 내가 구성원인 프로젝트 중 설정을 바꿀 수 있는 것을 합쳐
     * 소유자와 이름 순으로 정렬한다. 사이트 매니저도 자신이 들어가 있는 프로젝트(새 프로젝트에 자동으로 등록되는 사이트 관리자 역할 포함)만 담긴다.
     */
    fun sourceProjects(user: User): List<Map<String, Any?>> {
        val userId = requireNotNull(user.id)
        val found = LinkedHashMap<Long, Project>()
        permissions.administeredOrganizations(userId).forEach { organization ->
            projects.findByOrganizationId(requireNotNull(organization.id)).forEach { found.putIfAbsent(requireNotNull(it.id), it) }
        }
        memberships.reachableProjects(userId).filter { isAllowedToSettings(user, it) }.forEach { found.putIfAbsent(requireNotNull(it.id), it) }
        return found.values.sortedWith(compareBy<Project> { it.owner }.thenBy { it.name }).map { project ->
            linkedMapOf(
                "owner" to project.owner, "projectName" to project.name, "private" to project.isPrivate(),
                "members" to projectUsers.findMembers(requireNotNull(project.id), RoleType.SITEMANAGER.id).size, "full_name" to "${project.owner}/${project.name}"
            )
        }
    }

    /** 프로젝트 요약이다: 담당자 목록과 구성원, 이슈, 게시글, 마일스톤 수. 이슈 수에는 [viewer]가 볼 수 없는 초안을 넣지 않는다. */
    fun summary(project: Project, viewer: User): Map<String, Any?> {
        val projectId = requireNotNull(project.id)
        return linkedMapOf(
            "owner" to project.owner, "projectName" to project.name, "full_name" to "${project.owner}/${project.name}",
            "assignees" to assignees.findByProjectIdOrderByIdAsc(projectId).map { a ->
                linkedMapOf("name" to a.user?.name, "login" to a.user?.loginId, "email" to a.user?.email)
            },
            "memberCount" to projectUsers.findMembers(projectId, RoleType.SITEMANAGER.id).size,
            "issueCount" to exportableIssueIds(project, viewer).size,
            "postCount" to postings.countByProjectId(projectId),
            "milestoneCount" to milestones.countByProjectId(projectId)
        )
    }

    /** 라벨을 번호를 키로 담는다(분류 이름, 라벨 이름 순). */
    fun labels(project: Project): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        labels.findByProjectIdOrderByCategoryNameAscNameAsc(requireNotNull(project.id)).forEach { label ->
            map[label.id.toString()] = linkedMapOf("id" to label.id, "name" to label.name, "categoryId" to label.category?.id, "categoryName" to label.category?.name)
        }
        return linkedMapOf("labels" to map)
    }

    /** 이슈와 라벨의 짝이다. [viewer]가 볼 수 없는 초안의 짝은 뺀다. */
    fun issueLabelPairs(project: Project, viewer: User): Map<String, Any?> {
        val exportable = exportableIssueIds(project, viewer).toHashSet()
        val rows = entityManager.createNativeQuery(
            "select i.id, iil.issue_label_id from issue i, issue_issue_label iil where i.project_id = :project and i.id = iil.issue_id order by i.id, iil.issue_label_id"
        ).setParameter("project", project.id).resultList
        return linkedMapOf("issueLabelPairs" to rows.mapNotNull { row ->
            val columns = row as Array<*>
            val issueId = (columns[0] as Number).toLong()
            if (issueId in exportable) linkedMapOf("issueId" to issueId, "issueLabelId" to (columns[1] as Number).toLong()) else null
        })
    }

    /** 마일스톤이다. 마감일이 있으면 `due_on`을 더한다. */
    fun milestones(project: Project): Map<String, Any?> = linkedMapOf(
        "milestones" to milestones.findByProjectId(requireNotNull(project.id), Sort.by("id")).map { linkedMapOf("milestone" to milestoneNode(it)) }
    )

    private fun milestoneNode(m: Milestone): Map<String, Any?> {
        val node = linkedMapOf<String, Any?>("id" to m.id, "title" to m.title, "state" to m.state?.state, "description" to m.contents)
        m.dueDate?.let { node["due_on"] = time(it) }
        return node
    }

    /**
     * 이슈와 댓글이다. [viewer]가 볼 수 없는 초안은 뺀다. 이슈를 [CHUNK]개씩 나눠 댓글과 첨부를 묶어서 읽으므로 조회 수가 이슈와 댓글의 수에 비례하지 않는다.
     *
     * @param withWikiCommit 상대 링크와 첨부를 위키 커밋 경로로 바꾼다
     */
    fun issues(project: Project, viewer: User, withWikiCommit: Boolean): Map<String, Any?> = linkedMapOf(
        "issues" to exportableIssueIds(project, viewer).chunked(CHUNK).flatMap { ids ->
            val found = issues.findAllById(ids).sortedBy { it.id }
            val comments = issueComments.findByIssueIdInOrderByCreatedDateAscIdAsc(ids)
            val files = attachments.fileListsMarkingUnreadable(ResourceType.ISSUE_POST, ids)
            val commentFiles = attachments.fileListsMarkingUnreadable(ResourceType.ISSUE_COMMENT, comments.mapNotNull { it.id })
            val commentsByIssue = comments.groupBy { it.issue?.id }
            found.map { issue -> issueNode(project, issue, commentsByIssue[issue.id].orEmpty(), files, commentFiles, withWikiCommit) }
        }
    )

    /** 게시글과 댓글이다. GitHub API와 맞추려고 게시글도 `issue` 키에 담는다. */
    fun posts(project: Project, withWikiCommit: Boolean): Map<String, Any?> = linkedMapOf(
        "issues" to postings.findByProjectIdOrderByIdAsc(requireNotNull(project.id)).chunked(CHUNK).flatMap { found ->
            val ids = found.mapNotNull { it.id }
            val comments = postingComments.findByPostingIdInOrderByCreatedDateAscIdAsc(ids)
            val files = attachments.fileListsMarkingUnreadable(ResourceType.BOARD_POST, ids)
            val commentFiles = attachments.fileListsMarkingUnreadable(ResourceType.NONISSUE_COMMENT, comments.mapNotNull { it.id })
            val commentsByPosting = comments.groupBy { it.posting?.id }
            found.map { post -> postNode(project, post, commentsByPosting[post.id].orEmpty(), files, commentFiles, withWikiCommit) }
        }
    )

    private fun issueNode(project: Project, issue: Issue, issueComments: List<IssueComment>, files: Files, commentFiles: Files, wiki: Boolean): Map<String, Any?> {
        val link = "/${project.owner}/${project.name}/issue/${issue.number}"
        val node = linkedMapOf<String, Any?>("id" to issue.id, "title" to issue.title)
        node["body"] = body(issue.body, issue.authorLoginId, issue.authorName, "이슈", link, files[issue.id].orEmpty(), wiki)
        node.putCreatedAt(issue.createdDate, issue.updatedDate)
        issue.assignee?.let { node["assignee"] = it.user?.loginId }
        issue.milestone?.let { node["milestone"] = it.title; node["milestoneId"] = it.id }
        node["closed"] = issue.state == State.CLOSED
        val comments = issueComments.map { c ->
            linkedMapOf<String, Any?>().apply {
                putCreatedAt(c.createdDate)
                this["body"] = body(c.contents, c.authorLoginId, c.authorName, "코멘트", "$link#comment-${c.id}", commentFiles[c.id].orEmpty(), wiki)
            }
        }
        return linkedMapOf("issue" to node, "comments" to comments)
    }

    private fun postNode(project: Project, post: Posting, postingComments: List<PostingComment>, files: Files, commentFiles: Files, wiki: Boolean): Map<String, Any?> {
        val link = "/${project.owner}/${project.name}/post/${post.number}"
        val node = linkedMapOf<String, Any?>("title" to post.title)
        node["body"] = body(readmePosts.body(post), post.authorLoginId, post.authorName, "게시글", link, files[post.id].orEmpty(), wiki)
        node.putCreatedAt(post.createdDate, post.updatedDate)
        val comments = postingComments.map { c ->
            linkedMapOf<String, Any?>().apply {
                putCreatedAt(c.createdDate)
                this["body"] = body(c.contents, c.authorLoginId, c.authorName, "코멘트", "$link#comment-${c.id}", commentFiles[c.id].orEmpty(), wiki)
            }
        }
        return linkedMapOf("issue" to node, "comments" to comments)
    }

    /** 본문이다: 원 작성자 안내, 본문(상대 링크 변환), 첨부 목록 순이다. */
    private fun body(text: String?, authorLoginId: String?, authorName: String?, type: String, link: String, files: List<Map<String, String>>, wiki: Boolean): String {
        val converted = if (wiki) relativeLinksToWikiCommitPath(text.orEmpty()) else relativeLinksToAbsolutePath(text.orEmpty())
        val sb = StringBuilder(String.format("@%s (%s) 님이 작성한 [%s](%s)입니다. \n\\---\n\n%s", authorLoginId, authorName, type, link, converted))
        // v1.6은 읽을 수 없는 첨부가 하나라도 있으면 목록 전체를 붙이지 않았다(R-58-6). 읽을 수 없는 첨부만 "읽을 수 없음"으로 표시하고 나머지는 붙인다
        if (files.isNotEmpty()) {
            sb.append("\n\n--- attachments ---")
            files.forEach { file ->
                if (file["unreadable"] == "true") { sb.append("\n(읽을 수 없는 첨부)"); return@forEach }
                if (wiki) sb.append(String.format("\n[%s](../wiki/files/%s/%s)", file["name"], file["id"], file["name"]!!.replace("#", "%23")))
                // v1.6은 `/` + `/files/번호`를 이어 붙여 `//files/번호`(프로토콜 상대 주소)가 되었다(R-58-7). 첨부 주소는 이미 `/files/번호`이다
                else sb.append(String.format("\n[%s](%s)", file["name"], file["url"]))
            }
        }
        return sb.toString()
    }

    /** 상대 링크를 서버 주소(`/`)를 붙인 경로로 바꾼다. 서버 주소가 `/`라 결과는 같다 (v1.6 `relativeLinksToAbsolutePath`). */
    private fun relativeLinksToAbsolutePath(text: String): String =
        text.replace(IMG_SRC, "$1/$2$3").replace(MARKDOWN_LINK, "[$1](/$2)")

    /** 상대 이미지 주소는 그대로 두고 마크다운 상대 링크를 위키 파일 경로로 바꾼다 (v1.6 `relativeLinksToWikiCommitPath`). */
    private fun relativeLinksToWikiCommitPath(text: String): String =
        text.replace(IMG_SRC, "$1/$2$3").replace(MARKDOWN_LINK, "[$1](../wiki/$2/$1)")

    private companion object {
        /** 댓글과 첨부를 묶어 읽는 이슈와 글의 개수이다. */
        const val CHUNK = 200

        val IMG_SRC = Regex("""(<img src=["'])/(?<link>.*)(["']>)""")
        val MARKDOWN_LINK = Regex("""\[(?<text>[^\]]*)\]\(/(?<link>[^)]*)\)""")
    }
}
