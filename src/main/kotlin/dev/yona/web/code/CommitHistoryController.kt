package dev.yona.web.code

import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.markdown.AutoLinkRenderer
import dev.yona.domain.user.UserRepository
import dev.yona.repository.CommitHistoryService
import dev.yona.repository.CommitInfo
import dev.yona.repository.RepositoryService
import dev.yona.security.AvatarService
import dev.yona.util.SiteUrls
import dev.yona.util.UrlPaths
import dev.yona.web.TemplateHelper
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.CodeAccessCheck
import dev.yona.web.error.ErrorViews
import dev.yona.web.project.ProjectViewFactory
import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.util.HtmlUtils
import java.net.URLEncoder

/** 커밋 이력 한 줄의 화면 값이다. [messageHtml]은 첫 줄을 뺀 나머지 메시지이다(없으면 빈 값). */
data class HistoryRow(
    val id: String, val shortId: String, val showUrl: String, val shortMessageHtml: String, val moreHtml: String, val hasMore: Boolean, val browseUrl: String?,
    val commentCount: Int, val date: String, val authorHref: String?, val authorLoginId: String?, val authorName: String?, val avatarUrl: String?, val authorEmail: String?,
    val signature: SignatureBadge? = null
)

/**
 * 커밋 이력 화면이다. v1.6 `CodeHistoryApp.history`, `historyUntilHead`(`app/controllers/CodeHistoryApp.java:60-105`)와
 * `app/views/code/history.scala.html`에 해당한다.
 *
 * 한 쪽에 25개씩 보이고 최근 것이 위에 온다. 경로를 정하면 그 경로를 바꾼 커밋만 모으고, 브랜치 선택과 탭 대신 이동 경로와 "코드 보기" 단추가 나온다.
 * 저장소에 커밋이 없으면 처음 올리는 방법의 안내 없이 `404`이다(v1.6과 같다. 안내는 코드 화면이 한다). 커밋 메시지는 이스케이프한 뒤 자동 링크를 만든다([decisions.md] A-71).
 */
@Controller
@AnonymousCheck
class CommitHistoryController(
    private val projectService: ProjectService,
    private val history: CommitHistoryService,
    private val repositories: RepositoryService,
    private val autoLinks: AutoLinkRenderer,
    private val users: UserRepository,
    private val userLookup: dev.yona.domain.user.UserLookup,
    private val avatars: AvatarService,
    private val views: ProjectViewFactory,
    private val helper: TemplateHelper,
    private val siteUrls: SiteUrls,
    private val reviewThreads: dev.yona.domain.comment.ReviewThreadService,
    private val commitComments: dev.yona.domain.comment.CommitCommentRepository,
    private val signatureBadges: SignatureBadges
) {

    /** 기본 브랜치(`HEAD`)까지의 이력이다. */
    @GetMapping("/{user}/{project}/commits")
    @CodeAccessCheck
    @Transactional(readOnly = true)
    fun historyUntilHead(@PathVariable("user") owner: String, @PathVariable("project") name: String, @RequestParam(required = false) page: String?, request: HttpServletRequest): Any =
        show(owner, name, null, null, page, request)

    @GetMapping("/{user}/{project}/commits/{branch}", "/{user}/{project}/commits/{branch}/")
    @CodeAccessCheck
    @Transactional(readOnly = true)
    fun historyOfBranch(
        @PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable branch: String, @RequestParam(required = false) page: String?, request: HttpServletRequest
    ): Any = show(owner, name, UrlPaths.decodeSegmentOrSelf(branch), null, page, request)

    @GetMapping("/{user}/{project}/commits/{branch}/{*path}")
    @CodeAccessCheck
    @Transactional(readOnly = true)
    fun historyOfPath(
        @PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable branch: String, @PathVariable path: String,
        @RequestParam(required = false) page: String?, request: HttpServletRequest
    ): Any {
        val decoded = path.removePrefix("/")
        return show(owner, name, UrlPaths.decodeSegmentOrSelf(branch), decoded.ifEmpty { null }, page, request)
    }

    private fun show(owner: String, name: String, branch: String?, path: String?, pageText: String?, request: HttpServletRequest): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val page = if (pageText.isNullOrEmpty()) 0 else pageText.toIntOrNull()?.takeIf { it >= 0 } ?: return ErrorViews.badRequest("error.badrequest", views.of(project), "CODE")
        // 빈 저장소와 풀 수 없는 리비전은 모두 null이고 error.notfound 404이다 (v1.6 `CodeHistoryApp`: nohead 화면에는 도달하지 않는다)
        val commits = history.history(project, page, PAGE_SIZE, branch, path) ?: return ErrorViews.notFound("error.notfound")

        // v1.6 템플릿은 주소가 아니라 프로젝트 모델의 소유자와 이름으로 링크를 만든다(이름을 바꾸기 전 주소나 대소문자가 다른 주소로 열어도 같다)
        val base = siteUrls.path(UrlPaths.projectPath(project.owner, project.name))
        val branchSegment = branch?.let { UrlPaths.routeSegment(it) }
        val historyUrl = if (branchSegment != null) "$base/commits/$branchSegment/" else "$base/commits"
        // 커밋마다 따로 조회하지 않게 댓글 수와 작성자를 한 번에 읽는다. Subversion은 코멘트와 작성자를 다르게 찾는다([row])
        val subversion = dev.yona.domain.vcs.VcsSupport(project.vcs).authorLoginIds
        val threadCounts = if (subversion) emptyMap() else reviewThreads.counts(project, commits.map { it.id }, path)
        val authors = if (subversion) emptyMap() else userLookup.findAllByEmail(commits.map { it.authorEmail })
        val avatarUrls = avatars.avatarUrls(authors.values)
        val rows = commits.map { row(project, it, branch, path, base, threadCounts, authors, avatarUrls) }
        return ModelAndView("code/history")
            .addObject("title", "title.commitHistory")
            .addObject("projectView", views.of(project))
            .addObject("git", !dev.yona.domain.vcs.VcsSupport(project.vcs).numericRevisions)
            .addObject("rows", rows)
            .addObject("hasPath", path != null)
            .addObject("rootUrl", "$base/commits/${UrlPaths.routeSegment(branch.orEmpty())}/")
            .addObject("crumbs", breadcrumbs(base, branch, path))
            .addObject("branchGroups", CodePageAssembler.selectorRefs(repositories.refNames(project)).map { ref ->
                BranchOption("$base/commits/${UrlPaths.routeSegment(ref)}/", ref, branch != null && CodePageAssembler.branchItemName(ref) == CodePageAssembler.branchItemName(branch), CodePageAssembler.selectorGroup(ref))
            }.toGroups())
            // 역방향 라우트는 경로가 비면 끝에 `/`가 없다
            .addObject("filesTabUrl", "$base/code/${if (branchSegment != null) branchSegment else "HEAD"}")
            .addObject("commitsTabUrl", if (path != null && branchSegment != null) "$base/commits/$branchSegment/${UrlPaths.encodeEach(path)}" else historyUrl)
            .addObject("branchesTabUrl", "$base/branches")
            .addObject("tagsTabUrl", "$base/tags")
            .addObject("newerUrl", if (page > 0) pageUrl(historyUrl, path, branchSegment, page - 1) else null)
            .addObject("olderUrl", if (commits.isNotEmpty() && commits.last().parentCount > 0) pageUrl(historyUrl, path, branchSegment, page + 1) else null)
    }

    private fun pageUrl(historyUrl: String, path: String?, branchSegment: String?, page: Int): String =
        (if (path != null && branchSegment != null) historyUrl + UrlPaths.encodeEach(path) else historyUrl) + "?page=$page"

    private fun breadcrumbs(base: String, branch: String?, path: String?): List<Crumb> {
        if (path == null) return emptyList()
        val root = "$base/commits/${UrlPaths.routeSegment(branch.orEmpty())}/"
        var partial = ""
        return path.split("/").map { part ->
            partial = if (partial.isEmpty()) part else "$partial/$part"
            Crumb(root + UrlPaths.encodeEach(partial), part)
        }
    }

    private fun row(project: Project, commit: CommitInfo, branch: String?, path: String?, base: String, threadCounts: Map<String, Int>, authors: Map<String, dev.yona.domain.user.User>, avatarUrls: Map<Long, String>): HistoryRow {
        val showUrl = if (branch != null) {
            var url = "$base/commit/${UrlPaths.routeSegment(commit.id)}?branch=${URLEncoder.encode(branch, Charsets.UTF_8)}"
            if (path != null) url += "&path=${UrlPaths.encodeEach(path)}#" + UrlPaths.encode(path.replace("/", "-").replace(".", "-"))
            url
        } else "$base/commit/${UrlPaths.routeSegment(commit.id)}"
        val subversion = dev.yona.domain.vcs.VcsSupport(project.vcs).authorLoginIds
        // Subversion은 작성자의 로그인 ID로 사용자를 찾고 이메일이 없다 (v1.6 `SvnCommit.getAuthor`, `getAuthorEmail`).
        val user = if (subversion) commit.authorName.takeIf { it.isNotEmpty() }?.let { users.findByLoginId(it) } else authors[commit.authorEmail]
        // v1.6 commitMsg.scala.html: 자동 링크를 건 전체 메시지를 줄로 나눈다(Java split은 뒤쪽 빈 줄을 버린다). 두 줄 이상이면 첫 줄과 그 줄바꿈을 모두 지운 나머지를 숨은 본문으로 보인다.
        val rendered = autoLinks.render(HtmlUtils.htmlEscape(commit.message), project, null)
        val lines = rendered.split("\n").dropLastWhile { it.isEmpty() }
        val hasMore = lines.size > 1
        return HistoryRow(
            id = commit.id, shortId = commit.shortId, showUrl = showUrl, shortMessageHtml = HtmlUtils.htmlEscape(commit.shortMessage),
            moreHtml = if (hasMore) rendered.replace(lines[0] + "\n", "") else "", hasMore = hasMore,
            browseUrl = path?.let { "$base/code/${UrlPaths.routeSegment(commit.shortId)}/${UrlPaths.encodeEach(it)}" },
            commentCount = if (subversion) commentCount(project, commit.id, path) else threadCounts[commit.id] ?: 0, date = helper.agoOrDateString(commit.authorDate),
            authorHref = user?.let { siteUrls.path("/${it.loginId}") }, authorLoginId = user?.loginId, authorName = user?.name ?: commit.authorName.takeIf { it.isNotEmpty() },
            avatarUrl = if (user != null) avatarUrls[user.id] ?: avatars.avatarUrl(user) else if (subversion) null else avatars.gravatarUrl(commit.authorEmail, AVATAR_SIZE),
            authorEmail = if (subversion) null else commit.authorEmail, signature = signatureBadges.of(commit)
        )
    }

    /** Subversion 커밋의 코멘트 수이다. 경로를 정하면 그 경로의 것만 센다 (v1.6 `CommitComment.count`). */
    private fun commentCount(project: Project, commitId: String, path: String?): Int {
        val projectId = requireNotNull(project.id)
        return if (path != null) commitComments.countByProjectIdAndCommitIdAndPath(projectId, commitId, path) else commitComments.countByProjectIdAndCommitId(projectId, commitId)
    }

    private companion object {
        const val PAGE_SIZE = 25
        const val AVATAR_SIZE = 32
    }
}
