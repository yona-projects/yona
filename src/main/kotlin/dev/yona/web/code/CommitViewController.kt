package dev.yona.web.code

import dev.yona.access.AccessControl
import dev.yona.access.ProjectResource
import dev.yona.domain.comment.CodeCommentThread
import dev.yona.domain.comment.NonRangedCodeCommentThread
import dev.yona.domain.comment.ReviewThreadService
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.ThreadState
import dev.yona.domain.notification.NotificationReceivers
import dev.yona.domain.project.ProjectService
import dev.yona.domain.user.UserRepository
import dev.yona.markdown.AutoLinkRenderer
import dev.yona.repository.CommitHistoryService
import dev.yona.repository.CommitInfo
import dev.yona.repository.diff.DiffService
import dev.yona.security.AvatarService
import dev.yona.security.CurrentUserProvider
import dev.yona.util.SiteUrls
import dev.yona.util.UrlPaths
import dev.yona.web.TemplateHelper
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.CodeAccessCheck
import dev.yona.web.error.ErrorViews
import dev.yona.web.project.ProjectViewFactory
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.util.HtmlUtils

/** 커밋 보기 오른쪽의 리뷰 카드 한 장이다. */
data class ReviewCard(val id: Long, val state: String, val content: String, val commentCount: Int, val avatarUrl: String, val ago: String, val agoTitle: String, val authorName: String? = null)

/**
 * Subversion 커밋 보기의 코멘트 한 건의 화면 값이다. [agoTitle]은 코멘트의 작성 시각이다(v1.6은 커밋의 시각을 보여 주었다, R-62-10).
 *
 * @property side 코멘트를 단 쪽(`A`, `B`). 없으면 빈 값
 * @property viaEmail 메일로 만든 코멘트이면 `true`
 * @property attachmentsJson 첨부 목록의 JSON(`{"attachments": [...]}`)
 */
data class SvnCommentView(
    val id: Long, val path: String, val side: String, val line: String, val authorLoginId: String, val authorName: String, val authorHref: String, val avatarUrl: String,
    val ago: String, val agoTitle: String, val bodyHtml: String, val viaEmail: Boolean, val attachmentsJson: String, val deletable: Boolean, val deleteUrl: String
)

/**
 * 커밋 보기와 두 커밋 비교 화면이다. v1.6 `CodeHistoryApp.show`(`app/controllers/CodeHistoryApp.java:107-157`), `CompareApp.compare`와
 * `app/views/code/diff.scala.html`, `compare.scala.html`에 해당한다.
 *
 * 커밋 보기는 커밋 정보, 첫 부모와 비교한 파일별 차이(코드 리뷰 스레드를 줄 사이에 끼워 넣음), 파일 단위 스레드, 댓글 입력, 리뷰 카드 목록, 구독 단추를
 * 보여 준다. 커밋 메시지는 이스케이프한 뒤 자동 링크를 만든다([decisions.md] A-71).
 */
@Controller
@AnonymousCheck
class CommitViewController(
    private val projectService: ProjectService,
    private val history: CommitHistoryService,
    private val diffs: DiffService,
    private val threads: ReviewThreadService,
    private val diffHtml: DiffHtmlRenderer,
    private val threadHtml: ThreadHtmlRenderer,
    private val threadViews: ThreadViewAssembler,
    private val autoLinks: AutoLinkRenderer,
    private val users: UserRepository,
    private val userLookup: dev.yona.domain.user.UserLookup,
    private val avatars: AvatarService,
    private val receivers: NotificationReceivers,
    private val accessControl: AccessControl,
    private val currentUserProvider: CurrentUserProvider,
    private val views: ProjectViewFactory,
    private val helper: TemplateHelper,
    private val siteUrls: SiteUrls,
    private val messages: org.springframework.context.MessageSource,
    private val svn: dev.yona.repository.svn.SvnRepositories,
    private val commitComments: dev.yona.domain.comment.CommitCommentRepository,
    private val markdown: dev.yona.markdown.ProjectMarkdownRenderer,
    private val attachmentListing: dev.yona.web.AttachmentListing,
    private val originalEmails: dev.yona.domain.notification.OriginalEmailRepository
,
    private val signatureBadges: SignatureBadges,
    private val hgCommits: dev.yona.repository.hg.HgCommitReader
) {

    private val json = tools.jackson.databind.json.JsonMapper.builder().build()

    @GetMapping("/{user}/{project}/commit/{id}")
    @CodeAccessCheck
    @Transactional(readOnly = true)
    fun show(
        @PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable id: String,
        @RequestParam(required = false) branch: String?, @RequestParam(required = false) path: String?
    ): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val revision = UrlPaths.decodeSegmentOrSelf(id)
        val commit = history.commit(project, revision) ?: return ErrorViews.notFound("error.notfound.commit")
        val parent = history.parentOf(project, revision)
        if (project.vcs == "Subversion") return showSvn(project, commit, parent, branch, path)
        val fileDiffs = diffs.commitDiff(project, revision) ?: return ErrorViews.notFound("error.notfound")
        val viewer = currentUserProvider.get().user
        val onCommit = threads.onCommit(project, commit.id)
        val codeThreads = onCommit.filterIsInstance<CodeCommentThread>()
        val base = siteUrls.path(UrlPaths.projectPath(owner, name))
        val resource = ProjectResource("${project.id}:${commit.id}", ResourceType.COMMIT, project)
        val creatable = accessControl.isProjectResourceCreatable(viewer, project, ResourceType.COMMIT_COMMENT)
        val selectedBranch = branch?.ifBlank { null } ?: "HEAD"
        val selectedPath = path.orEmpty()
        val author = userLookup.findByEmail(commit.authorEmail)
        val watching = viewer != null && viewer.id in receivers.commitWatchers(project, commit.id, commit.authorEmail, false).mapNotNull { it.id }

        val commitUrl = "$base/commit/${commit.id}"
        return ModelAndView("code/diff")
            .addObject("title", "${messages.getMessage("code.commits", null, "code.commits", LocaleContextHolder.getLocale())} @${commit.id}")
            .addObject("projectView", views.of(project))
            .addObject("commit", commitView(commit, author))
            .addObject("signature", signatureBadges.of(commit))
            .addObject("rewrittenTo", if (project.vcs == "Mercurial") hgCommits.rewrittenTo(project, commit.id).map { CommitLink("$base/commit/$it", it.take(HG_SHORT_ID)) } else emptyList())
            .addObject("shortMessageHtml", messageHtml(commit.shortMessage, project))
            .addObject("moreMessageHtml", moreMessageHtml(commit.message, project))
            .addObject("diffHtml", diffHtml.render(fileDiffs, codeThreads, project, project, threadHtml))
            .addObject("nonRangedHtml", threadHtml.renderAll(onCommit.filterIsInstance<NonRangedCodeCommentThread>().sortedBy { it.createdDate }))
            .addObject("canComment", creatable)
            .addObject("commentAction", "$commitUrl/comments")
            .addObject("cards", onCommit.map { card(it) })
            .addObject("openCount", onCommit.count { it.state == ThreadState.OPEN })
            .addObject("closedCount", onCommit.count { it.state == ThreadState.CLOSED })
            .addObject("watching", watching)
            .addObject("watchUrl", siteUrls.path("/watch?resource.type=${resource.type.resource}&resource.id=${resource.id}"))
            .addObject("unwatchUrl", siteUrls.path("/unwatch?resource.type=${resource.type.resource}&resource.id=${resource.id}"))
            .addObject("listUrl", "$base/commits/${UrlPaths.routeSegment(selectedBranch)}/" + UrlPaths.encodeEach(selectedPath))
            .addObject("mentionUrl", "$base/mentionListAtCommitDiff?commitId=${commit.id}")
            .addObject("filesUrl", "$base/code")
            .addObject("commitsUrl", "$base/commits")
            .addObject("branchesUrl", "$base/branches")
            .addObject("tagsUrl", "$base/tags")
            .addObject("parent", parent != null)
    }

    /**
     * Subversion 커밋 보기이다 (v1.6 `CodeHistoryApp.show`의 Subversion 분기와 `svnDiff.scala.html`). 패치는 화면의 스크립트(`code.SvnDiff`)가
     * 그리고, 커밋 코멘트와 구독 단추, 코멘트 입력란을 함께 보여 준다.
     */
    private fun showSvn(project: dev.yona.domain.project.Project, commit: CommitInfo, parent: CommitInfo?, branch: String?, path: String?): Any {
        val owner = project.owner.orEmpty()
        val name = project.name.orEmpty()
        val projectId = requireNotNull(project.id)
        val patch = svn.patch(owner, name, commit.id)
        val viewer = currentUserProvider.get().user
        val base = siteUrls.path(UrlPaths.projectPath(owner, name))
        val author = commit.authorName.takeIf { it.isNotEmpty() }?.let { users.findByLoginId(it) }
        val selectedBranch = branch?.ifBlank { null } ?: "HEAD"
        val selectedPath = path.orEmpty()
        val commitUrl = "$base/commit/${commit.id}"
        val resource = ProjectResource("$projectId:${commit.id}", ResourceType.COMMIT, project)
        val comments = commitComments.findByProjectIdAndCommitIdOrderByCreatedDateAscIdAsc(projectId, commit.id).map { c ->
            val commentId = requireNotNull(c.id)
            val writer = c.authorLoginId?.let { users.findByLoginId(it) }
            SvnCommentView(
                id = commentId, path = c.path.orEmpty(), side = c.side?.name.orEmpty(), line = c.line?.toString().orEmpty(), authorLoginId = c.authorLoginId.orEmpty(), authorName = c.authorName.orEmpty(),
                authorHref = siteUrls.path("/${c.authorLoginId}"), avatarUrl = writer?.let { avatars.avatarUrl(it) }.orEmpty(), ago = helper.agoOrDateString(c.createdDate),
                agoTitle = helper.dateString(c.createdDate), bodyHtml = markdown.render(c.contents.orEmpty(), project),
                viaEmail = originalEmails.findByResourceTypeAndResourceId(ResourceType.COMMIT_COMMENT, commentId.toString()).isNotEmpty(),
                attachmentsJson = json.writeValueAsString(attachmentListing.fileList(ResourceType.COMMIT_COMMENT, commentId)),
                deletable = accessControl.isAllowed(viewer, dev.yona.access.ProjectResource(commentId.toString(), ResourceType.COMMIT_COMMENT, project, container = resource, authorId = c.authorId), Operation.DELETE),
                deleteUrl = "$commitUrl/comments/$commentId/delete"
            )
        }
        val watching = viewer != null && viewer.id in receivers.svnCommitWatchers(project, commit.id, commit.authorName, false).mapNotNull { it.id }
        return ModelAndView("code/svn-diff")
            .addObject("title", "${messages.getMessage("code.commits", null, "code.commits", LocaleContextHolder.getLocale())} @${commit.id}")
            .addObject("projectView", views.of(project))
            .addObject("commit", linkedMapOf<String, Any?>(
                "id" to commit.id, "message" to commit.message, "authorHref" to author?.let { siteUrls.path("/${it.loginId}") }, "authorName" to (author?.name ?: commit.authorName.takeIf { it.isNotEmpty() }),
                "avatarUrl" to author?.let { avatars.avatarUrl(it) }, "known" to (author != null), "ago" to helper.agoOrDateString(commit.authorDate), "agoTitle" to helper.dateString(commit.authorDate)
            ))
            .addObject("patch", patch)
            .addObject("comments", comments)
            .addObject("canComment", accessControl.isProjectResourceCreatable(viewer, project, ResourceType.COMMIT_COMMENT))
            .addObject("commentAction", "$commitUrl/comments")
            .addObject("watching", watching)
            .addObject("watchUrl", siteUrls.path("/watch?resource.type=${resource.type.resource}&resource.id=${resource.id}"))
            .addObject("unwatchUrl", siteUrls.path("/unwatch?resource.type=${resource.type.resource}&resource.id=${resource.id}"))
            .addObject("listUrl", "$base/commits/${UrlPaths.routeSegment(selectedBranch)}/" + UrlPaths.encodeEach(selectedPath))
            .addObject("mentionUrl", "$base/mentionListAtCommitDiff?commitId=${commit.id}")
            .addObject("filesUrl", "$base/code")
            .addObject("commitsUrl", "$base/commits")
            .addObject("branches", svn.refNames().map { BranchOption("$base/commits/${UrlPaths.routeSegment(it)}/", it, it == selectedBranch) })
            .addObject("parentId", parent?.id.orEmpty())
    }

    /** 두 커밋 사이의 차이를 보여 준다. */
    @GetMapping("/{user}/{project}/compare/{revA}..{revB}")
    @CodeAccessCheck // v1.6은 코드 접근을 구성원에게만 연 프로젝트에서도 비교 화면이 열려 있었다(code-F3)
    @Transactional(readOnly = true)
    fun compare(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable revA: String, @PathVariable revB: String): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val commitA = history.commit(project, revA)
        val commitB = history.commit(project, revB)
        if (commitA == null || commitB == null) return ErrorViews.notFound("error.notfound.commit")
        if (project.vcs == "Subversion") {
            val patch = svn.patch(project.owner.orEmpty(), project.name.orEmpty(), commitA.id.toLong(), commitB.id.toLong())
            return ModelAndView("code/compare-svn")
                .addObject("title", "${commitA.id}..${commitB.id}")
                .addObject("projectView", views.of(project))
                .addObject("commitA", commitA.id).addObject("commitB", commitB.id)
                // A-570: 비교하는 두 쪽을 "r1 → r2"로 보인다(리비전은 이름이 따로 없다)
                .addObject("fromName", "r${commitA.id}").addObject("fromId", "").addObject("toName", "r${commitB.id}").addObject("toId", "")
                .addObject("backUrl", siteUrls.path("${UrlPaths.projectPath(owner, name)}/code")).addObject("stat", DiffStat.ofPatch(patch))
                .addObject("patch", patch)
                // v1.6은 이 값을 넘기지 않아 파일 머리의 리비전 링크가 `undefined/<리비전>/<경로>`였다(code-F2). 커밋 화면과 같은 코드 화면 기준 주소를 넘긴다.
                .addObject("filesUrl", siteUrls.path("${UrlPaths.projectPath(owner, name)}/code"))
                .addObject("tplFileUrl", siteUrls.path("${UrlPaths.projectPath(owner, name)}/code/") + "\$%7BcommitId%7D/\${path}")
                .addObject("tplRawUrl", siteUrls.path("${UrlPaths.projectPath(owner, name)}/rawcode/") + "\$%7BcommitId%7D/\${path}")
        }
        val length = dev.yona.domain.vcs.VcsType.of(project.vcs)?.shortIdLength ?: SHORT_ID
        val fileDiffs = diffs.diff(project, revA, revB)
        return ModelAndView("code/compare")
            .addObject("title", "${commitA.id}..${commitB.id}")
            .addObject("projectView", views.of(project))
            .addObject("range", "${commitA.id}..${commitB.id}")
            // A-570: 비교하는 두 쪽을 이름과 짧은 번호로 나눠 보인다. 이름이 커밋 번호 자체이면 번호를 되풀이하지 않는다
            .addObject("backUrl", siteUrls.path("${UrlPaths.projectPath(owner, name)}/code")).addObject("stat", DiffStat.of(fileDiffs))
            .addObject("fromName", rangeName(revA, length)).addObject("fromId", rangeId(revA, commitA.id, length))
            .addObject("toName", rangeName(revB, length)).addObject("toId", rangeId(revB, commitB.id, length))
            .addObject("empty", fileDiffs.isEmpty())
            .addObject("diffHtml", diffHtml.render(fileDiffs, emptyList(), project, project) { "" })
    }

    /** 비교 범위에 보이는 한쪽의 이름이다. 커밋 번호로 준 값은 짧게 줄이고 브랜치나 태그 이름은 그대로 둔다. */
    private fun rangeName(rev: String, length: Int): String = if (HEX_ID.matches(rev)) rev.take(length) else rev

    /** 이름이 브랜치나 태그일 때 곁들이는 짧은 커밋 번호이다. 이름이 번호 자체이면 빈 문자열이다. */
    private fun rangeId(rev: String, commitId: String, length: Int): String = if (HEX_ID.matches(rev)) "" else commitId.take(length)

    private fun messageHtml(message: String, project: dev.yona.domain.project.Project): String = autoLinks.render(HtmlUtils.htmlEscape(message), project, null)

    /** 첫 줄을 뺀 나머지이다. 자동 링크를 건 전체 메시지에서 첫 줄과 그 줄바꿈을 모두 지운다 (v1.6 `commitMsg.scala.html`). 한 줄뿐이면 빈 문자열이다. */
    private fun moreMessageHtml(message: String, project: dev.yona.domain.project.Project): String {
        val rendered = messageHtml(message, project)
        val lines = rendered.split("\n").dropLastWhile { it.isEmpty() }
        return if (lines.size > 1) rendered.replace(lines[0] + "\n", "") else ""
    }

    private fun commitView(commit: CommitInfo, author: dev.yona.domain.user.User?): Map<String, Any?> = linkedMapOf(
        "id" to commit.id, "authorHref" to author?.let { siteUrls.path("/${it.loginId}") }, "authorName" to (author?.name ?: commit.authorName),
        "avatarUrl" to (author?.let { avatars.avatarUrl(it) } ?: avatars.gravatarUrl(commit.authorEmail, 32)), "known" to (author != null), "hasEmail" to true,
        "ago" to helper.agoOrDateString(commit.authorDate), "agoTitle" to helper.dateString(commit.authorDate)
    )

    private fun card(thread: dev.yona.domain.comment.CommentThread): ReviewCard {
        val first = thread.reviewComments.minByOrNull { it.createdDate ?: java.util.Date(0) }
        val author = thread.authorLoginId?.let { users.findByLoginId(it) }
        return ReviewCard(
            id = requireNotNull(thread.id), state = (thread.state ?: ThreadState.OPEN).name.lowercase(), content = first?.contents.orEmpty(),
            commentCount = if (thread.reviewComments.size > 1) thread.reviewComments.size else 0, avatarUrl = author?.let { avatars.avatarUrl(it) }.orEmpty(),
            ago = helper.agoOrDateString(thread.createdDate), agoTitle = helper.dateString(thread.createdDate), authorName = thread.authorName
        )
    }

    private companion object {
        /** 커밋 번호처럼 보이는 값(16진수 7자 이상 40자 이하)이다. */
        val HEX_ID = Regex("[0-9a-fA-F]{7,40}")
        const val SHORT_ID = 7
    }
}

/**
 * 비교 화면 맨 위 변경 요약에 보이는 값이다(추가 기능, decisions.md A-572).
 *
 * @property files 변경된 파일 수
 * @property added 추가된 줄 수 합계
 * @property deleted 삭제된 줄 수 합계
 */
data class DiffStat(val files: Int, val added: Int, val deleted: Int) {

    companion object {
        /**
         * 파일별 차이에서 센다. 추가하거나 지운 파일은 편집 목록이 없으므로 파일 전체의 줄을 센다. 바이너리나 크기 초과로 내용이 없는 파일은
         * 파일 수에만 들어간다.
         */
        fun of(diffs: List<dev.yona.repository.diff.FileDiff>): DiffStat = DiffStat(
            diffs.size,
            diffs.sumOf { d -> d.editList?.sumOf { it.endB - it.beginB } ?: wholeFile(d.changeType, dev.yona.domain.vcs.FileChangeType.ADD, d.b, d.isBinaryB) },
            diffs.sumOf { d -> d.editList?.sumOf { it.endA - it.beginA } ?: wholeFile(d.changeType, dev.yona.domain.vcs.FileChangeType.DELETE, d.a, d.isBinaryA) }
        )

        private fun wholeFile(actual: dev.yona.domain.vcs.FileChangeType?, expected: dev.yona.domain.vcs.FileChangeType, text: org.eclipse.jgit.diff.RawText?, binary: Boolean): Int =
            if (actual == expected && !binary) text?.size() ?: 0 else 0

        /**
         * Subversion이 만든 통합 diff 본문에서 센다. 파일 수는 `Index:` 줄 수이고, 추가와 삭제는 조각(`@@ -시작,줄 수 +시작,줄 수 @@`, 속성은 `##`)의 줄 수만큼을
         * 본문으로 읽어 센다. 조각 밖의 파일 머리(`+++`, `---`)와 `++`나 `--`로 시작하는 본문 줄이 섞이지 않는다.
         */
        fun ofPatch(patch: String?): DiffStat {
            var files = 0; var added = 0; var deleted = 0
            var oldLeft = 0; var newLeft = 0
            // 본문에 홀로 있는 CR은 줄 끝이 아니므로 LF로만 나눈다. 다르게 나누면 조각의 줄 수와 어긋난다
            for (line in patch.orEmpty().splitToSequence('\n')) {
                if (oldLeft > 0 || newLeft > 0) {
                    when (line.firstOrNull()) {
                        '+' -> { added++; newLeft-- }
                        '-' -> { deleted++; oldLeft-- }
                        '\\' -> Unit // `\ No newline at end of file`은 줄 수에 들지 않는다
                        else -> { oldLeft--; newLeft-- }
                    }
                    continue
                }
                if (line.startsWith("Index: ")) files++
                HUNK.find(line)?.let { oldLeft = it.groupValues[1].toIntOrNull() ?: 1; newLeft = it.groupValues[2].toIntOrNull() ?: 1 }
            }
            return DiffStat(files, added, deleted)
        }

        /** 조각의 머리이다. 줄 수를 생략하면 1이다. */
        private val HUNK = Regex("""^(?:@@|##) -\d+(?:,(\d+))? \+\d+(?:,(\d+))? (?:@@|##)""")
    }
}

/** 커밋 화면이 가리키는 다른 커밋의 주소와 짧은 번호이다. */
class CommitLink(val href: String, val shortId: String)

/** Mercurial의 짧은 커밋 번호 길이이다. */
private const val HG_SHORT_ID = 12
