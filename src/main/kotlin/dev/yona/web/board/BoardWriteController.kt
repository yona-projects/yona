package dev.yona.web.board

import dev.yona.web.AjaxRequests
import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.board.Posting
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.board.PostingService
import dev.yona.domain.board.PostForm
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.domain.user.User
import dev.yona.io.LineEnding
import dev.yona.repository.OnlineCommit
import dev.yona.repository.ProjectReadmeService
import dev.yona.repository.RepositoryFileReader
import dev.yona.security.CurrentUserProvider
import dev.yona.web.PostAttachments
import dev.yona.web.RedirectSupport
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.IsAllowed
import dev.yona.web.access.IsCreatable
import dev.yona.web.access.NullProjectCheck
import dev.yona.web.error.ErrorViews
import dev.yona.web.project.ProjectViewFactory
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.util.UriUtils

/**
 * 게시글 작성 폼, 작성, 수정 폼, 수정, 삭제이다. v1.6 `BoardApp`(`app/controllers/BoardApp.java:132-340`)과
 * `AbstractPostingApp.editPosting`, `delete`에 해당한다.
 *
 * 작성 폼은 게시글 말고도 저장소 파일 편집에 쓰인다. 쿼리 문자열 `readme`, `issueTemplate`, `path`(와 `branch`, `edit`)가 있으면
 * 각각 README, 이슈 템플릿, 지정한 파일의 내용으로 채워지고, 저장하면 글이 아니라 저장소에 커밋된다(온라인 커밋).
 */
@Controller
@AnonymousCheck
class BoardWriteController(
    private val readmePosts: dev.yona.domain.board.ReadmePosts,
    private val projectService: ProjectService,
    private val postings: PostingRepository,
    private val postingService: PostingService,
    private val accessControl: AccessControl,
    private val currentUserProvider: CurrentUserProvider,
    private val readmeService: ProjectReadmeService,
    private val fileReader: RepositoryFileReader,
    private val onlineCommit: OnlineCommit,
    private val hgOnlineCommit: dev.yona.repository.hg.HgOnlineCommit,
    private val pushPolicy: dev.yona.repository.PushPolicy,
    private val pushEvents: dev.yona.repository.PushEvents,
    private val backends: dev.yona.repository.VcsBackends,
    private val repositories: dev.yona.repository.RepositoryService,
    private val editableBranches: dev.yona.repository.EditableBranches,
    private val postAttachments: PostAttachments,
    private val views: ProjectViewFactory
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // --- 작성 ---

    @GetMapping("/{user}/{project}/postform")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @IsCreatable(ResourceType.BOARD_POST)
    @Transactional(readOnly = true)
    fun newPostForm(@PathVariable("user") owner: String, @PathVariable("project") name: String, request: HttpServletRequest): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user
        if (request.getParameter("issueTemplate") != null && !supportsRootFiles(project)) return ErrorViews.badRequest("error.badrequest", views.of(project), "BOARD")
        var prepared = ""
        // 저장할 때 그사이의 변경을 알아보려고 내용보다 먼저 기준 커밋을 읽어 폼에 담는다
        var base: String? = null
        // README와 파일의 편집 화면은 저장할 수 있는 사람에게만 연다. 저장할 때와 같은 권한(mayCommit)이다
        if ((request.getParameter("readme") != null || request.getParameter("path") != null) && !mayCommit(viewer, project)) return ErrorViews.forbidden("error.forbidden", views.of(project))
        if (request.getParameter("readme") != null || request.getParameter("issueTemplate") != null) base = baseCommit(project, null)
        // v1.6 projectHasReadme는 README.md/readme.md만 확인하고, 읽을 때는 네 가지 이름 중 처음 찾은 파일을 읽는다
        if (request.getParameter("readme") != null && readmeService.fileName(project) != null) prepared = readmeService.readFirstFound(project).orEmpty()
        // 이슈 템플릿은 프로젝트 프로젝트 관리자와 사이트 관리자만 편집한다(A-565, R-167)
        if (request.getParameter("issueTemplate") != null && !accessControl.canChangeIssueTemplate(viewer, project)) return ErrorViews.forbidden("error.forbidden", views.of(project))
        if (request.getParameter("issueTemplate") != null) prepared = fileReader.readText(project, "ISSUE_TEMPLATE.md")?.ifBlank { null }.orEmpty()
        val view = { createView(project, viewer, "post.new", prepared, emptyMap(), request).addObject("baseCommit", base.orEmpty()) }
        if (request.getParameter("path") == null) return view()
        val branch = editableBranches.nameOf(project, request.getParameter("branch").orEmpty())
        base = baseCommit(project, branch)
        prepared = readTextFile(project, branch, request.getParameter("path")).orEmpty()
        // `HEAD`로 열었어도 폼에는 브랜치 이름을 담는다. 편집하는 동안 기본 브랜치가 바뀌어도 읽은 브랜치에 저장한다
        return view().addObject("branch", branch)
    }

    @PostMapping("/{user}/{project}/posts")
    @IsCreatable(ResourceType.BOARD_POST)
    @Transactional
    fun newPost(@PathVariable("user") owner: String, @PathVariable("project") name: String, request: HttpServletRequest, response: HttpServletResponse): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user ?: return ErrorViews.forbidden()
        val errors = validate(request)
        // 오류 화면에 제출한 제목과 본문을 되돌려 준다. v1.6은 본문을 비우고(`preparedPostBody`는 오류 때 "") 제목도 비워서 오류가 난 사용자가 긴 글을 잃었다(board-F5)
        if (errors.isNotEmpty()) return createView(project, viewer, "error.validation", request.getParameter("body").orEmpty(), errors, request, request.getParameter("title")).also { it.status = HttpStatus.BAD_REQUEST }
        val body = request.getParameter("body") ?: return ErrorViews.requestTextEntityTooLarge()
        val title = request.getParameter("title")
        val form = PostForm(title, body, checked(request, "notice") && allowedToNotice(viewer, project), checked(request, "readme"))
        if (request.getParameter("issueTemplate") == "true" && !supportsRootFiles(project)) return ErrorViews.badRequest("error.badrequest", views.of(project), "BOARD")
        if (request.getParameter("issueTemplate") == "true" && !accessControl.canChangeIssueTemplate(viewer, project)) return ErrorViews.forbidden("error.forbidden", views.of(project))

        val path = filePath(request)
        // 파일 편집을 커밋할 수 없으면 거절한다. v1.6은 직접 구성원이 아니면 파일 내용을 일반 글로 올려 소스가 게시판에 공개되었다
        if ((form.readme || path != null) && !mayCommit(viewer, project)) return ErrorViews.forbidden("error.forbidden", views.of(project))
        // 커밋하지 못하면 아무것도 저장하지 않고, 쓴 내용을 되돌려 주며 이유를 알린다
        val rejected = { failure: CommitFailure -> createView(project, viewer, "error.validation", body, failure.errors, request, title).also { it.status = failure.status } }

        if (form.readme) {
            val existing = postings.findFirstByProjectIdAndReadmeTrue(requireNotNull(project.id))
            if (existing != null) return edit(project, existing, viewer, request, response, rejected)
            commitRootFile(project, viewer, "README.md", form, request)?.let { return rejected(it) }
        }
        if (request.getParameter("issueTemplate") == "true") {
            commitRootFile(project, viewer, "ISSUE_TEMPLATE.md", form, request)?.let { return rejected(it) }
            return RedirectSupport.see(request, response, dev.yona.util.UrlPaths.projectPath(project.owner, project.name))
        }
        if (path != null) {
            if (path.isEmpty() || path.endsWith("/")) return rejected(CommitFailure.NO_FILE_NAME)
            val branch = editableBranches.nameOf(project, request.getParameter("branch").orEmpty())
            commitTextFile(project, viewer, branch, path, LineEnding.change(body, request.getParameter("lineEnding")), title, submittedBase(request))?.let { return rejected(it) }
            return RedirectSupport.see(request, response, "${dev.yona.util.UrlPaths.projectPath(project.owner, project.name)}/code/${UriUtils.encodePathSegment(branch, Charsets.UTF_8)}/${dev.yona.util.UrlPaths.encodeEach(path)}")
        }

        // 공지는 공지 권한이 있는 사용자만 지정한다. v1.6 `newPost`는 폼 값을 권한 검사 없이 저장했다(화면에서만 숨겼다). 보안 보강이다(A-459)
        val posting = postingService.create(project, viewer, form)
        val flash = postAttachments.attach(request, viewer, ResourceType.BOARD_POST, requireNotNull(posting.id))
        return RedirectSupport.see(request, response, if (form.readme) dev.yona.util.UrlPaths.projectPath(project.owner, project.name) else "${dev.yona.util.UrlPaths.projectPath(project.owner, project.name)}/post/${posting.number}", flash)
    }

    // --- 수정 ---

    @GetMapping("/{user}/{project}/post/{number:[0-9]+}/editform")
    @NullProjectCheck
    @Transactional(readOnly = true)
    fun editPostForm(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable("number") number: Long): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user
        val posting = postings.findByProjectIdAndNumber(requireNotNull(project.id), number)
            ?: return ErrorViews.notFound("error.notfound", views.of(project), ResourceType.BOARD_POST.resource)
        if (!accessControl.isAllowed(viewer, posting.asResource(), Operation.READ)) return ErrorViews.forbidden("error.forbidden", views.of(project))
        val base = if (mayCommit(viewer, project)) baseCommit(project, null) else null
        val body = readmePosts.body(posting)
        return editView(project, viewer, posting, "post.modify", emptyMap(), allowedToNotice(viewer, project), body.orEmpty(), posting.title.orEmpty()).addObject("baseCommit", base.orEmpty())
    }

    @PostMapping("/{user}/{project}/post/{number:[0-9]+}/edit")
    @NullProjectCheck
    @Transactional
    fun editPost(
        @PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable("number") number: Long,
        request: HttpServletRequest, response: HttpServletResponse
    ): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user
        val posting = postings.findByProjectIdAndNumber(requireNotNull(project.id), number)
            ?: return ErrorViews.notFound("error.notfound", views.of(project), ResourceType.BOARD_POST.resource)
        // 읽을 수 없는 글은 입력 검사 전에 막는다. 검사 뒤에 막으면 오류 화면에 저장된 제목과 본문이 실린다(v1.6은 검사 뒤였다. 보안 보강, A-459)
        if (!accessControl.isAllowed(viewer, posting.asResource(), Operation.READ)) return ErrorViews.forbidden("error.forbidden", views.of(project))
        val errors = validate(request)
        if (errors.isNotEmpty()) {
            val noticeAllowed = accessControl.isProjectResourceCreatable(viewer, project, ResourceType.BOARD_NOTICE)
            // 제출한 값을 되돌려 준다(v1.6은 저장된 제목과 본문으로 되돌려 입력을 잃었다, board-F5)
            return editView(project, viewer, posting, "error.validation", errors, noticeAllowed, request.getParameter("body") ?: posting.body.orEmpty(), request.getParameter("title") ?: posting.title.orEmpty()).addObject("baseCommit", submittedBase(request).orEmpty()).also { it.status = HttpStatus.BAD_REQUEST }
        }
        if (viewer == null || !accessControl.isAllowed(viewer, posting.asResource(), Operation.UPDATE)) return ErrorViews.forbidden("error.forbidden", views.of(project))
        return edit(project, posting, viewer, request, response) { failure ->
            editView(project, viewer, posting, "error.validation", failure.errors, allowedToNotice(viewer, project), request.getParameter("body").orEmpty(), request.getParameter("title").orEmpty())
                // 고른 값을 유지한다. 저장된 값으로 되돌리면 다시 저장할 때 README를 커밋하지 않는데도 알 수 없다
                .addObject("readme", checked(request, "readme")).addObject("notice", checked(request, "notice")).addObject("baseCommit", submittedBase(request).orEmpty()).also { it.status = failure.status }
        }
    }

    /**
     * 폼 값으로 [posting]을 고친다. 새 글 작성에서 README 글이 이미 있을 때도 이 처리를 쓴다 (v1.6 `BoardApp.editPost`).
     * README를 커밋하지 못하면 글도 고치지 않고 [rejected]가 그리는 화면을 돌려준다.
     */
    private fun edit(project: Project, posting: Posting, viewer: User, request: HttpServletRequest, response: HttpServletResponse, rejected: (CommitFailure) -> Any): Any {
        if (!readmePosts.canEdit(viewer, posting)) return ErrorViews.forbidden("error.forbidden", views.of(project))
        val body = request.getParameter("body") ?: return ErrorViews.requestTextEntityTooLarge()
        // 공지 권한이 없으면 보낸 값을 무시하고 지금 값을 유지한다(A-459)
        val notice = if (allowedToNotice(viewer, project)) checked(request, "notice") else posting.notice == true
        val form = PostForm(request.getParameter("title"), body, notice, checked(request, "readme"))
        // 커밋하면 저장소의 README가 바뀌므로 먼저 읽는다
        val oldBody = shownBefore(posting, body); val shownAsReadme = posting.readme == true
        val other = postingService.otherReadme(project, requireNotNull(posting.number))?.let { it to readmePosts.body(it) }
        if (form.readme) {
            if (!mayCommit(viewer, project)) return ErrorViews.forbidden("error.forbidden", views.of(project))
            commitRootFile(project, viewer, "README.md", form, request)?.let { return rejected(it) }
            other?.let { (post, shown) -> postingService.unmarkReadme(post, shown) }
        }
        postingService.update(posting, viewer, form, request.getParameter("notificationMail") == "yes", notifyMentioned = shownAsReadme, oldBody = oldBody)
        val flash = postAttachments.attach(request, viewer, ResourceType.BOARD_POST, requireNotNull(posting.id))
        return RedirectSupport.see(request, response, "${dev.yona.util.UrlPaths.projectPath(project.owner, project.name)}/post/${posting.number}", flash)
    }

    /** 고치기 전에 보이던 본문이다. 폼은 줄바꿈을 `\r\n`으로 보내므로, 저장소의 README는 보낸 [body]의 줄바꿈에 맞춰야 바뀌지 않은 줄이 바뀐 것으로 나오지 않는다. */
    private fun shownBefore(posting: Posting, body: String): String {
        val shown = readmePosts.body(posting).orEmpty()
        return if (readmePosts.showsRepositoryFile(posting) && "\r\n" in body) shown.replace("\r\n", "\n").replace("\n", "\r\n") else shown
    }

    // --- 삭제 ---

    @DeleteMapping("/{user}/{project}/post/{number:[0-9]+}/delete")
    @IsAllowed(value = Operation.DELETE, resourceType = ResourceType.BOARD_POST)
    @Transactional
    fun deletePost(
        @PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable("number") number: Long,
        request: HttpServletRequest, response: HttpServletResponse
    ): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val posting = postings.findByProjectIdAndNumber(requireNotNull(project.id), number) ?: return ErrorViews.notFound()
        val viewer = currentUserProvider.get().user ?: return ErrorViews.forbidden()
        if (!accessControl.isAllowed(viewer, posting.asResource(), Operation.DELETE)) return ErrorViews.forbidden("error.forbidden", views.of(project))
        postingService.delete(posting, viewer)
        val location = "${dev.yona.util.UrlPaths.projectPath(project.owner, project.name)}/posts"
        if (AjaxRequests.isXhr(request)) return ResponseEntity.status(HttpStatus.NO_CONTENT).header(HttpHeaders.LOCATION, location).build<Void>()
        return RedirectSupport.see(request, response, location)
    }

    // --- 도우미 ---

    /** 저장소의 최상위 파일(README, 이슈 템플릿)을 읽고 커밋하는 종류인지이다. Subversion은 아니다. 이슈 템플릿은 저장소에만 있으므로 이런 종류에서는 편집할 수 없다. */
    private fun supportsRootFiles(project: Project) = dev.yona.domain.vcs.VcsCapabilities.supports(project.vcs, dev.yona.domain.vcs.VcsCapability.README_POSTING)

    private fun isMercurial(project: Project) = dev.yona.domain.vcs.VcsType.MERCURIAL.columnValue == project.vcs

    private fun readTextFile(project: Project, branch: String, path: String): String? =
        if (isMercurial(project)) hgOnlineCommit.readTextFile(project, branch, path) else onlineCommit.readTextFile(project, branch, path)

    /**
     * 지금 [branch](`null`이면 기본 브랜치)를 편집하기 시작할 때의 커밋이다. 저장할 때 폼이 되돌려 준다. 최상위 파일을 커밋하지 않는 종류(Subversion)이거나 읽지
     * 못하면 `null`이고, 그러면 저장할 때 그사이의 변경을 확인하지 않는다.
     */
    private fun baseCommit(project: Project, branch: String?): String? {
        if (!dev.yona.domain.vcs.VcsCapabilities.supports(project.vcs, dev.yona.domain.vcs.VcsCapability.README_POSTING)) return null
        return try {
            if (isMercurial(project)) hgOnlineCommit.baseOf(project, branch) else onlineCommit.baseOf(project, branch)
        } catch (e: Exception) {
            log.warn("편집 기준 커밋을 읽지 못했다: {} {}", project.name, branch, e)
            null
        }
    }

    /**
     * 파일 편집 폼이 보낸 경로이다. 일반 글이면 `null`이다. 저장소 최상위에 새 파일을 만드는 화면은 이름을 적기 전까지 경로가 비어 있으므로, 경로가 비어도 브랜치가
     * 있으면 파일 편집이다. 일반 글의 폼은 둘 다 비워 보낸다.
     */
    private fun filePath(request: HttpServletRequest): String? = request.getParameter("path")?.takeIf { it.isNotEmpty() || !request.getParameter("branch").isNullOrEmpty() }

    /** 폼이 되돌려 준 기준 커밋이다. 이 값을 보내지 않는 옛 요청이면 `null`이다. */
    private fun submittedBase(request: HttpServletRequest): String? = request.getParameter("baseCommit")?.takeIf { it.isNotEmpty() }

    /** 웹에서 커밋하지 못한 까닭이다. 화면은 [messageKey]의 문구를 보이고 [status]로 답한다. */
    private enum class CommitFailure(val messageKey: String, val status: HttpStatus) {
        /** 브랜치 보호 규칙이나 이슈 템플릿 규칙이 막았다. */
        PROTECTED("post.commit.protected", HttpStatus.FORBIDDEN),

        /** 새 파일의 이름을 적지 않았다. */
        NO_FILE_NAME("post.commit.noFileName", HttpStatus.BAD_REQUEST),

        /** 그사이 브랜치가 바뀌었거나 저장소에 쓰지 못했다. */
        FAILED("post.commit.failed", HttpStatus.CONFLICT);

        val errors: Map<String, List<String>> get() = mapOf("commit" to listOf(messageKey))
    }

    /** 저장소에 커밋할 수 있는지이다. 공개 프로젝트의 비구성원은 글은 써도 커밋은 못 한다. v1.6은 README에서 이것을 보지 않았다(R-167, A-690). */
    private fun mayCommit(viewer: User?, project: Project): Boolean = accessControl.isProjectResourceCreatable(viewer, project, ResourceType.COMMIT)

    private fun commitTextFile(project: Project, viewer: User, branch: String, path: String, text: String, message: String, base: String?): CommitFailure? =
        commit(project, viewer, "refs/heads/$branch", path) {
            if (isMercurial(project)) hgOnlineCommit.commitTextFile(project, viewer, branch, path, text, message, base)
            else onlineCommit.commitTextFile(project, viewer, branch, path, text, message, base).name
        }

    /**
     * [ref]의 [path]를 [action]으로 커밋한다. [action]은 새 커밋의 번호를 돌려준다. 푸시와 같은 규칙([dev.yona.repository.PushPolicy])을 먼저 따지고(A-691), 커밋한 뒤에는 푸시와 같은
     * 뒤처리([dev.yona.repository.PushEvents])를 한다(D-160). 커밋했으면 `null`이다.
     */
    private fun commit(project: Project, viewer: User, ref: String, path: String, action: () -> String): CommitFailure? {
        val moved: List<dev.yona.domain.vcs.MovedRef>
        val vcsTag = if (isMercurial(project)) "hg" else "git"
        val committed = try {
            moved = if (isMercurial(project)) hgOnlineCommit.movedRefs(project, ref)
            else listOf(dev.yona.domain.vcs.MovedRef(ref, if (onlineCommit.branchExists(project, ref)) dev.yona.domain.vcs.RefUpdateType.UPDATE else dev.yona.domain.vcs.RefUpdateType.CREATE))
            if (moved.any { pushPolicy.evaluateOnlineCommit(project, viewer, vcsTag, it, path) != null }) return CommitFailure.PROTECTED
            action()
        } catch (e: dev.yona.repository.ConcurrentEditException) {
            log.info("Online commit conflicted: {} {} ({})", project.name, path, e.message)
            return CommitFailure.FAILED
        } catch (e: Exception) {
            log.error("Online commit failed: {} {}", project.name, path, e)
            return CommitFailure.FAILED
        }
        try {
            // 커밋이 실제로 이은 부모를 옛 끝으로 쓴다. 미리 읽은 끝을 쓰면 그사이 들어온 푸시의 커밋까지 이 사람의 것으로 알린다
            val parent = backends.commits(project.vcs).parentOf(project, committed)?.id
            pushEvents.afterPush(project, viewer, vcsTag, moved.map {
                dev.yona.domain.vcs.RefUpdate(it.ref, parent?.takeUnless { _ -> it.type == dev.yona.domain.vcs.RefUpdateType.CREATE } ?: dev.yona.domain.vcs.RefUpdate.NULL_ID, committed, it.type)
            })
        } catch (e: Exception) {
            // 이미 커밋했으므로 뒤처리를 못 해도 저장은 성공이다
            log.warn("Follow-up of an online commit failed: {} {}", project.name, path, e)
        }
        return null
    }

    private fun validate(request: HttpServletRequest): Map<String, List<String>> {
        val title = request.getParameter("title")
        return when {
            title.isNullOrEmpty() -> mapOf("title" to listOf("error.required"))
            title.length > MAX_TITLE -> mapOf("title" to listOf("error.maxLength"))
            else -> emptyMap()
        }
    }

    /** 체크박스 값이다. 켜 둔 상자는 `on`(또는 `true`)로 온다. */
    private fun checked(request: HttpServletRequest, name: String): Boolean = request.getParameter(name)?.lowercase() in setOf("on", "true", "yes", "1")

    /**
     * 저장소 `HEAD` 최상위 파일을 커밋한다 (v1.6 `commitReadmeFile`, `commitIssueTemplateFile`). 커밋했으면 `null`이다.
     * v1.6은 실패를 로그에만 남겨 저장된 것처럼 보였다(A-692). 최상위 파일을 지원하지 않는 종류(Subversion)는 커밋 없이 글만 저장한다.
     */
    private fun commitRootFile(project: Project, viewer: User, fileName: String, form: PostForm, request: HttpServletRequest): CommitFailure? {
        if (!dev.yona.domain.vcs.VcsCapabilities.supports(project.vcs, dev.yona.domain.vcs.VcsCapability.README_POSTING)) return null
        return commit(project, viewer, repositories.defaultBranch(project), fileName) {
            if (isMercurial(project)) hgOnlineCommit.commitRootFile(project, viewer, fileName, form.body, form.title.orEmpty(), submittedBase(request))
            else onlineCommit.commitRootFile(project, viewer, fileName, form.body, form.title.orEmpty(), submittedBase(request)).name
        }
    }

    /**
     * 공지를 올릴 수 있는지이다. 화면이 공지 선택을 보이는 조건과 같은 [AccessControl.isProjectResourceCreatable]를 쓴다.
     *
     * v1.6은 글쓰기 화면은 이 조건(조직 관리자와 그룹 구성원 포함)으로 선택을 보이고, 저장과 수정은 `ProjectUser.isAllowedToNotice`
     * (프로젝트 직접 구성원만)로 판단해 조직 관리자가 공지를 켜도 조용히 무시되었다(board-F4). 보이는 선택이 동작하도록 하나로 맞췄다.
     */
    private fun allowedToNotice(viewer: User?, project: Project): Boolean =
        accessControl.isProjectResourceCreatable(viewer, project, ResourceType.BOARD_NOTICE)

    private fun createView(project: Project, viewer: User?, title: String, prepared: String, errors: Map<String, List<String>>, request: HttpServletRequest?, submittedTitle: String? = null): ModelAndView {
        // 폼은 쓰지 않는 숨은 값도 빈 글자로 보낸다. 오류로 다시 그릴 때(POST)는 빈 값을 없는 것으로 봐야 일반 글이 파일 편집이나 이슈 템플릿 화면으로 바뀌지 않는다
        val query = { key: String -> request?.getParameter(key)?.takeIf { it.isNotEmpty() || request.method == "GET" } }
        val readme = request?.getParameter("readme") != null
        val issueTemplate = query("issueTemplate")
        val path = if (request?.method == "POST") filePath(request) else query("path")
        return ModelAndView("board/create")
            .addObject("title", title)
            .addObject("projectView", views.of(project))
            .addObject("errors", errors)
            .addObject("titleValue", if (submittedTitle != null) submittedTitle else if (readme) "Update README.md" else if (issueTemplate != null) "ISSUE_TEMPLATE.md: Project Issue Template" else "")
            .addObject("issueTemplate", issueTemplate.orEmpty())
            .addObject("hasIssueTemplate", issueTemplate != null)
            .addObject("branch", query("branch").orEmpty())
            .addObject("path", path.orEmpty())
            .addObject("baseCommit", request?.let { submittedBase(it) }.orEmpty())
            .addObject("hasPath", path != null)
            // 파일 이름까지 정해진 경로로 다시 그릴 때는 이름 칸을 보이지 않는다. 보이면 적은 이름이 경로 뒤에 한 번 더 붙는다
            .addObject("isEdit", query("edit") != null || (request?.method == "POST" && !path.isNullOrEmpty() && !path.endsWith("/")))
            .addObject("readmeRequested", readme)
            .addObject("preparedBody", prepared)
            // 브라우저는 본문을 CRLF로 보내므로, 다시 그릴 때는 본문으로 다시 판정하지 않고 처음 읽은 파일의 줄바꿈을 유지한다
            .addObject("lineEnding", request?.takeIf { it.method == "POST" }?.getParameter("lineEnding")?.takeIf { name -> LineEnding.EndingType.entries.any { it.name == name } } ?: LineEnding.find(prepared).name)
            .addObject("allowedToNotice", accessControl.isProjectResourceCreatable(viewer, project, ResourceType.BOARD_NOTICE))
            .addObject("canCommit", accessControl.isProjectResourceCreatable(viewer, project, ResourceType.COMMIT))
            .addObject("isGit", dev.yona.domain.vcs.VcsCapabilities.supports(project.vcs, dev.yona.domain.vcs.VcsCapability.README_POSTING))
    }

    private fun editView(project: Project, viewer: User?, posting: Posting, title: String, errors: Map<String, List<String>>, allowedToNotice: Boolean, body: String, titleValue: String): ModelAndView =
        ModelAndView("board/edit")
            .addObject("title", title)
            .addObject("projectView", views.of(project))
            .addObject("errors", errors)
            .addObject("number", posting.number)
            .addObject("postId", posting.id)
            .addObject("titleValue", titleValue)
            .addObject("bodyValue", body)
            .addObject("notice", posting.notice == true)
            .addObject("readme", posting.readme == true)
            .addObject("allowedToNotice", allowedToNotice)
            .addObject("canCommit", accessControl.isProjectResourceCreatable(viewer, project, ResourceType.COMMIT))
            .addObject("isGit", dev.yona.domain.vcs.VcsCapabilities.supports(project.vcs, dev.yona.domain.vcs.VcsCapability.README_POSTING))
            .addObject("canUpdate", readmePosts.canEdit(viewer, posting))
            .addObject("authoredByViewer", viewer != null && posting.authorLoginId == viewer.loginId)

    private companion object {
        const val MAX_TITLE = 255
    }
}
