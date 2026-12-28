package dev.yona.web.wiki

import dev.yona.access.AccessControl
import dev.yona.access.ProjectResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.domain.wiki.WikiConflictException
import dev.yona.domain.wiki.WikiException
import dev.yona.domain.wiki.WikiFileInvalidException
import dev.yona.domain.wiki.WikiFileTooLargeException
import dev.yona.domain.wiki.WikiLinks
import dev.yona.domain.wiki.WikiPageExistsException
import dev.yona.domain.wiki.WikiPageNotFoundException
import dev.yona.domain.wiki.WikiService
import dev.yona.domain.wiki.WikiTitleInvalidException
import dev.yona.domain.wiki.WikiUnavailableException
import dev.yona.markdown.ProjectMarkdownRenderer
import dev.yona.repository.CommitInfo
import dev.yona.security.CurrentUserProvider
import dev.yona.util.SiteUrls
import dev.yona.util.UrlPaths
import dev.yona.io.MediaTypes
import dev.yona.web.ContentDispositions
import dev.yona.web.RedirectSupport
import dev.yona.web.TemplateHelper
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.IsAllowed
import dev.yona.web.error.ErrorViews
import dev.yona.web.project.ProjectViewFactory
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseBody
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.servlet.ModelAndView

/** 사이드바 `Pages` 목록의 한 줄이다. */
data class WikiPageLink(val name: String, val title: String, val url: String, val active: Boolean)

/** 이력 화면의 리비전 한 줄이다. [compareUrl]은 그 커밋 하나의 변경을 보는 주소이다. */
data class WikiRevisionRow(val id: String, val shortId: String, val message: String, val author: String, val date: String, val dateTitle: String, val compareUrl: String)

/** 비교 화면의 diff 한 줄이다. [kind]는 `add`, `del`, `hunk`, `ctx` 중 하나이다. */
data class WikiDiffLine(val kind: String, val text: String)

/**
 * 프로젝트 위키 화면이다(로드맵 X-17 W4, `decisions.md` D-60). 화면은 GitHub 위키 모양이다: 오른쪽 `Pages` 사이드바와 거르기 상자, `Edit`/`New Page`,
 * 편집 메시지와 `Save Page`, `Revisions`에서 두 리비전을 골라 비교한다. v1.6에 없는 추가 화면이다.
 *
 * 읽기는 프로젝트를 읽을 수 있으면 되고 쓰기는 구성원이다(`ResourceType.WIKI_PAGE`의 `UPDATE`). 페이지 이름은 제목의 공백이 `-`인 값이며 주소의 한 구간이다.
 * 위키 첫 화면은 `Home` 페이지이고 없으면 안내이다.
 */
@Controller
@AnonymousCheck
class WikiViewController(
    private val projectService: ProjectService,
    private val wikiService: WikiService,
    private val views: ProjectViewFactory,
    private val accessControl: AccessControl,
    private val currentUserProvider: CurrentUserProvider,
    private val markdown: ProjectMarkdownRenderer,
    private val helper: TemplateHelper,
    private val siteUrls: SiteUrls,
    private val repositoryUrls: dev.yona.web.project.RepositoryUrls,
    private val messages: org.springframework.context.MessageSource
) {

    // --- 읽기 ---

    @GetMapping("/{user}/{project}/wiki")
    @IsAllowed(Operation.READ)
    @Transactional(readOnly = true)
    fun home(@PathVariable("user") owner: String, @PathVariable("project") name: String): Any {
        val project = wikiProject(owner, name) ?: return ErrorViews.notFound()
        val page = wikiService.page(project, HOME)
        return if (page != null) pageView(project, page) else shell(project, "wiki/empty", text("menu.wiki"), null).addObject("available", wikiService.available(project))
    }

    @GetMapping("/{user}/{project}/wiki/{page}")
    @IsAllowed(Operation.READ)
    @Transactional(readOnly = true)
    fun view(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable page: String): Any {
        val project = wikiProject(owner, name) ?: return ErrorViews.notFound()
        val found = wikiService.page(project, page) ?: return ErrorViews.notFound("wiki.page.notFound", views.of(project), null)
        return pageView(project, found)
    }

    @GetMapping("/{user}/{project}/wiki/{page}/_history")
    @IsAllowed(Operation.READ)
    @Transactional(readOnly = true)
    fun history(
        @PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable page: String,
        @RequestParam(defaultValue = "0") number: Int
    ): Any {
        val project = wikiProject(owner, name) ?: return ErrorViews.notFound()
        val pageName = wikiService.pageNameOrNull(page) ?: return ErrorViews.notFound("wiki.page.notFound", views.of(project), null)
        val current = number.coerceAtLeast(0)
        val commits = wikiService.history(project, pageName, current, HISTORY_SIZE, extra = 1)
        val base = wikiBase(project)
        return shell(project, "wiki/history", "${WikiService.titleOf(pageName)} - ${text("wiki.history.title")}", pageName)
            .addObject("pageTitle", WikiService.titleOf(pageName))
            .addObject("pageUrl", pageUrl(base, pageName))
            .addObject("compareAction", "${pageUrl(base, pageName)}/_compare")
            .addObject("revisions", commits.take(HISTORY_SIZE).map { row(it, base, pageName) })
            .addObject("olderUrl", if (commits.size > HISTORY_SIZE) "${pageUrl(base, pageName)}/_history?number=${current + 1}" else null)
            .addObject("newerUrl", if (current > 0) "${pageUrl(base, pageName)}/_history?number=${current - 1}" else null)
    }

    @GetMapping("/{user}/{project}/wiki/{page}/_compare")
    @IsAllowed(Operation.READ)
    @Transactional(readOnly = true)
    fun compare(
        @PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable page: String,
        @RequestParam(required = false) commit: String?, @RequestParam(required = false) from: String?, @RequestParam(required = false) to: String?
    ): Any {
        val project = wikiProject(owner, name) ?: return ErrorViews.notFound()
        val pageName = wikiService.pageNameOrNull(page) ?: return ErrorViews.notFound("wiki.page.notFound", views.of(project), null)
        val text = try {
            when {
                !commit.isNullOrBlank() -> wikiService.diff(project, pageName, commit)
                !from.isNullOrBlank() && !to.isNullOrBlank() -> wikiService.compare(project, pageName, from, to)
                else -> return ErrorViews.badRequest("wiki.compare.required", views.of(project), "WIKI")
            }
        } catch (e: WikiPageNotFoundException) {
            return ErrorViews.notFound("wiki.revision.notFound", views.of(project), null)
        }
        val base = wikiBase(project)
        return shell(project, "wiki/compare", "${WikiService.titleOf(pageName)} - ${text("wiki.compare.title")}", pageName)
            .addObject("pageTitle", WikiService.titleOf(pageName))
            .addObject("pageUrl", pageUrl(base, pageName))
            .addObject("historyUrl", "${pageUrl(base, pageName)}/_history")
            .addObject("lines", diffLines(text))
    }

    // --- 쓰기 ---

    @GetMapping("/{user}/{project}/wiki/_new")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @IsAllowed(Operation.READ)
    @Transactional(readOnly = true)
    fun newForm(@PathVariable("user") owner: String, @PathVariable("project") name: String, @RequestParam(required = false) title: String?): Any {
        val project = wikiProject(owner, name) ?: return ErrorViews.notFound()
        deny(project)?.let { return it }
        return form(project, null, title.orEmpty(), "", "", null, HttpStatus.OK)
    }

    @PostMapping("/{user}/{project}/wiki")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @IsAllowed(Operation.READ)
    @Transactional
    fun create(
        @PathVariable("user") owner: String, @PathVariable("project") name: String,
        @RequestParam(defaultValue = "") title: String, @RequestParam(defaultValue = "") content: String, @RequestParam(defaultValue = "") message: String,
        request: HttpServletRequest, response: HttpServletResponse
    ): Any {
        val project = wikiProject(owner, name) ?: return ErrorViews.notFound()
        deny(project)?.let { return it }
        return try {
            val created = wikiService.create(project, requireNotNull(currentUserProvider.get().user), title, content, message)
            RedirectSupport.see(request, response, pageUrl(wikiBase(project), created.name))
        } catch (e: WikiException) {
            failure(project, null, title, content, message, e)
        }
    }

    @GetMapping("/{user}/{project}/wiki/{page}/_edit")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @IsAllowed(Operation.READ)
    @Transactional(readOnly = true)
    fun editForm(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable page: String): Any {
        val project = wikiProject(owner, name) ?: return ErrorViews.notFound()
        deny(project)?.let { return it }
        val found = wikiService.page(project, page) ?: return ErrorViews.notFound("wiki.page.notFound", views.of(project), null)
        return form(project, found.name, found.title, found.content, "", null, HttpStatus.OK, found.lastCommit?.id)
    }

    /**
     * 페이지를 고친다. `revision`은 편집 화면이 열릴 때 읽은 커밋이다. 그 뒤에 페이지가 바뀌었으면 저장하지 않고 쓴 내용을 담은 편집 화면을 409로 돌려준다. 그 화면도 처음의 `revision`을
     * 그대로 가지므로 다시 저장해도 남의 수정을 덮어쓰지 않는다. `revision`이 없으면 확인하지 않는다.
     */
    @PostMapping("/{user}/{project}/wiki/{page}/_edit")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @IsAllowed(Operation.READ)
    @Transactional
    fun edit(
        @PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable page: String,
        @RequestParam(defaultValue = "") title: String, @RequestParam(defaultValue = "") content: String, @RequestParam(defaultValue = "") message: String,
        @RequestParam(required = false) revision: String?,
        request: HttpServletRequest, response: HttpServletResponse
    ): Any {
        val project = wikiProject(owner, name) ?: return ErrorViews.notFound()
        deny(project)?.let { return it }
        return try {
            val updated = wikiService.update(project, requireNotNull(currentUserProvider.get().user), page, title, content, message, revision?.takeIf { it.isNotBlank() })
            RedirectSupport.see(request, response, pageUrl(wikiBase(project), updated.name))
        } catch (e: WikiPageNotFoundException) {
            ErrorViews.notFound("wiki.page.notFound", views.of(project), null)
        } catch (e: WikiException) {
            failure(project, wikiService.pageNameOrNull(page), title, content, message, e, revision)
        }
    }

    @PostMapping("/{user}/{project}/wiki/{page}/_delete")
    @AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
    @IsAllowed(Operation.READ)
    @Transactional
    fun delete(
        @PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable page: String,
        @RequestParam(defaultValue = "") message: String, request: HttpServletRequest, response: HttpServletResponse
    ): Any {
        val project = wikiProject(owner, name) ?: return ErrorViews.notFound()
        deny(project)?.let { return it }
        return try {
            wikiService.delete(project, requireNotNull(currentUserProvider.get().user), page, message)
            RedirectSupport.see(request, response, wikiBase(project))
        } catch (e: WikiPageNotFoundException) {
            ErrorViews.notFound("wiki.page.notFound", views.of(project), null)
        } catch (e: WikiException) {
            ErrorViews.badRequest("wiki.error.conflict", views.of(project), "WIKI")
        }
    }

    // --- 첨부 파일 (D-61) ---

    /**
     * 위키 저장소의 `uploads/`에 첨부 파일을 올린다(편집 화면의 파일 선택이 부른다). 응답은 JSON `{"name", "path", "markdown", "url"}`이고 `markdown`을 본문에 끼워 넣는다.
     * 이미지는 `![이름](uploads/이름)`, 그 밖의 파일은 `[이름](uploads/이름)`이다. 구성원만 올릴 수 있다.
     */
    @PostMapping("/{user}/{project}/wiki/_upload")
    @IsAllowed(Operation.READ)
    @ResponseBody
    @Transactional
    fun upload(
        @PathVariable("user") owner: String, @PathVariable("project") name: String,
        @RequestParam(name = "file", required = false) file: MultipartFile?, @RequestParam(defaultValue = "") message: String
    ): Any {
        val project = wikiProject(owner, name) ?: return ErrorViews.notFound()
        // 편집기 스크립트가 JSON으로 읽으므로 거부도 JSON이다(화면 403이면 스크립트가 읽지 못한다, wiki-F3)
        if (deny(project) != null) return json(HttpStatus.FORBIDDEN, mapOf("message" to "forbidden"))
        if (file == null || file.isEmpty) return json(HttpStatus.BAD_REQUEST, mapOf("message" to "file is required"))
        return try {
            val saved = wikiService.upload(project, requireNotNull(currentUserProvider.get().user), file.originalFilename.orEmpty(), file.bytes, message)
            val destination = markdownDestination(saved.path)
            val image = MediaTypes.detectName(saved.name).startsWith("image/")
            json(HttpStatus.CREATED, linkedMapOf(
                "name" to saved.name, "path" to saved.path,
                "markdown" to (if (image) "![${saved.name}]($destination)" else "[${saved.name}]($destination)"),
                "url" to "${wikiBase(project)}/_uploads/${UrlPaths.encode(saved.name)}"
            ))
        } catch (e: WikiFileInvalidException) {
            json(HttpStatus.BAD_REQUEST, mapOf("message" to "invalid file name"))
        } catch (e: WikiFileTooLargeException) {
            json(HttpStatus.PAYLOAD_TOO_LARGE, mapOf("message" to "file is too large"))
        } catch (e: WikiException) {
            json(HttpStatus.CONFLICT, mapOf("message" to e.message.orEmpty()))
        }
    }

    /**
     * 첨부 파일을 내려 준다. 읽을 수 있는 사람이면 누구나 받는다. 이미지(SVG 제외)만 화면에 바로 보이게(`inline`) 주고 나머지는 내려받기(`attachment`)로 준다.
     * 올린 사람이 만든 파일이 같은 출처에서 스크립트로 실행되지 않게 종류를 추측하지 못하게(`nosniff`) 한다.
     */
    @GetMapping("/{user}/{project}/wiki/_uploads/{file}")
    @IsAllowed(Operation.READ)
    @Transactional(readOnly = true)
    fun download(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable file: String): Any {
        val project = wikiProject(owner, name) ?: return ErrorViews.notFound()
        val found = wikiService.file(project, file) ?: return ErrorViews.notFound("wiki.page.notFound", views.of(project), null)
        val type = MediaTypes.detectName(found.name)
        val inline = type.startsWith("image/") && !type.startsWith("image/svg")
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_TYPE, type)
            .header(HttpHeaders.CONTENT_DISPOSITION, (if (inline) "inline" else "attachment") + "; " + ContentDispositions.encodeFilename(found.name))
            .header("X-Content-Type-Options", "nosniff")
            .header(HttpHeaders.CACHE_CONTROL, "no-cache")
            .body(found.bytes)
    }

    private fun json(status: HttpStatus, body: Map<String, Any?>): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body)

    /** 마크다운 링크의 대상으로 쓰는 경로이다. 링크가 깨지는 공백, 괄호, 퍼센트만 인코딩하고 한글은 그대로 둔다. */
    private fun markdownDestination(path: String): String =
        path.replace("%", "%25").replace(" ", "%20").replace("(", "%28").replace(")", "%29")

    // --- 조립 ---

    /** 프로젝트를 찾고 위키가 켜져 있을 때만 돌려준다. 없거나 꺼져 있으면 `null`이다(404). */
    private fun wikiProject(owner: String, name: String): Project? =
        projectService.findByOwnerAndProjectName(owner, name)?.takeIf { wikiService.enabled(it) }

    private fun wikiBase(project: Project) = siteUrls.path(UrlPaths.projectPath(project.owner, project.name) + "/wiki")

    private fun pageUrl(base: String, name: String) = "$base/${UrlPaths.encode(name)}"

    private fun canWrite(project: Project): Boolean {
        val user = currentUserProvider.get().user ?: return false
        return accessControl.isAllowed(user, ProjectResource(requireNotNull(project.id).toString(), ResourceType.WIKI_PAGE, project), Operation.UPDATE)
    }

    /** 쓸 수 없으면 돌려줄 403 화면이다. 쓸 수 있으면 `null`이다. */
    private fun deny(project: Project): ModelAndView? = if (canWrite(project)) null else ErrorViews.forbidden("error.forbidden", views.of(project))

    /** 모든 위키 화면의 공통 모델이다: 프로젝트 화면 정보, 사이드바 목록, 사이드바와 푸터 페이지. [pageList]는 이미 읽어 둔 페이지 목록이다. */
    /** 보는 사람의 언어로 만든 문서 제목 조각이다(한국어 화면에서도 영어 상수로 나오던 것을 고쳤다, wiki-F5). */
    private fun text(key: String): String = messages.getMessage(key, null, org.springframework.context.i18n.LocaleContextHolder.getLocale())

    private fun shell(project: Project, template: String, title: String, activeName: String?, pageList: List<dev.yona.domain.wiki.WikiPageSummary> = wikiService.pages(project)): ModelAndView {
        val base = wikiBase(project)
        val names = pageList.map { it.name }.toSet()
        return ModelAndView(template)
            .addObject("title", title)
            .addObject("projectView", views.of(project))
            .addObject("base", base)
            .addObject("canWrite", canWrite(project))
            .addObject("activeName", activeName)
            .addObject("cloneUrl", repositoryUrls.wikiUrlFor(project, currentRequest(), currentUserProvider.get().user?.loginId))
            // SSH를 켠 사이트에서만 있다(D-68). 없으면 복제 상자가 이전과 같다
            .addObject("sshCloneUrl", repositoryUrls.sshWikiUrlFor(project, currentRequest()))
            .addObject("pages", pageList.map { WikiPageLink(it.name, it.title, pageUrl(base, it.name), it.name == activeName) })
            .addObject("sidebarHtml", wikiService.sidebar(project)?.let { render(project, it, names) })
            .addObject("footerHtml", wikiService.footer(project)?.let { render(project, it, names) })
    }

    /** 위키 마크다운을 HTML로 만든다: 위키 링크(`[[Page]]`)를 풀고 렌더링한 뒤 상대 링크를 위키 주소로 바꾼다(D-61). */
    private fun render(project: Project, text: String, names: Set<String>): String {
        val base = wikiBase(project)
        return WikiLinks.rewriteHtml(markdown.render(WikiLinks.expand(text, base) { it in names }, project), base)
    }

    private fun pageView(project: Project, page: dev.yona.domain.wiki.WikiPage): ModelAndView {
        val base = wikiBase(project)
        val last = page.lastCommit
        val list = wikiService.pages(project)
        return shell(project, "wiki/view", page.title, page.name, list)
            .addObject("pageTitle", page.title)
            .addObject("pageUrl", pageUrl(base, page.name))
            .addObject("bodyHtml", render(project, page.content, list.map { it.name }.toSet()))
            .addObject("lastAuthor", last?.authorName)
            .addObject("lastDate", last?.let { helper.agoOrDateString(it.authorDate) })
    }

    /** 만들기와 고치기 폼이다. [pageName]이 `null`이면 만들기이다. [error]가 있으면 그 문구 키를 보여 주고 입력은 그대로 둔다. [revision]은 편집을 시작한 커밋이다. */
    private fun form(project: Project, pageName: String?, title: String, content: String, message: String, error: String?, status: HttpStatus, revision: String? = null): ModelAndView {
        val base = wikiBase(project)
        val action = if (pageName == null) base else "${pageUrl(base, pageName)}/_edit"
        return shell(project, "wiki/edit", if (pageName == null) text("wiki.page.new") else "${text("wiki.page.edit")} ${WikiService.titleOf(pageName)}", pageName)
            .addObject("editing", pageName != null)
            .addObject("formAction", action)
            .addObject("deleteAction", pageName?.let { "${pageUrl(base, it)}/_delete" })
            .addObject("uploadAction", "$base/_upload")
            .addObject("cancelUrl", pageName?.let { pageUrl(base, it) } ?: base)
            .addObject("titleValue", title)
            .addObject("contentValue", content)
            .addObject("messageValue", message)
            .addObject("errorKey", error)
            .addObject("revision", revision)
            .apply { setStatus(status) }
    }

    private fun failure(project: Project, pageName: String?, title: String, content: String, message: String, e: WikiException, revision: String? = null): ModelAndView {
        val (key, status) = when (e) {
            is WikiTitleInvalidException -> "wiki.error.title" to HttpStatus.BAD_REQUEST
            is WikiPageExistsException -> "wiki.error.exists" to HttpStatus.CONFLICT
            is WikiUnavailableException -> "wiki.error.unavailable" to HttpStatus.CONFLICT
            is WikiConflictException -> "wiki.error.conflict" to HttpStatus.CONFLICT
            is WikiPageNotFoundException -> "wiki.page.notFound" to HttpStatus.NOT_FOUND
            is WikiFileInvalidException -> "wiki.attach.invalid" to HttpStatus.BAD_REQUEST
            is WikiFileTooLargeException -> "wiki.attach.tooLarge" to HttpStatus.PAYLOAD_TOO_LARGE
        }
        return form(project, pageName, title, content, message, key, status, revision)
    }

    private fun row(commit: CommitInfo, base: String, pageName: String) = WikiRevisionRow(
        id = commit.id, shortId = commit.shortId, message = commit.shortMessage, author = commit.authorName,
        date = helper.agoOrDateString(commit.authorDate), dateTitle = helper.dateString(commit.authorDate),
        compareUrl = "${pageUrl(base, pageName)}/_compare?commit=${commit.id}"
    )

    /** 통합 diff 글에서 파일 머리말(`diff --git`, `index`, `---`, `+++`)을 빼고 줄마다 종류를 붙인다. */
    private fun diffLines(text: String): List<WikiDiffLine> = text.lineSequence()
        .dropWhile { !it.startsWith("@@") }
        .map { line ->
            when {
                line.startsWith("@@") -> WikiDiffLine("hunk", line)
                line.startsWith("+") -> WikiDiffLine("add", line)
                line.startsWith("-") -> WikiDiffLine("del", line)
                else -> WikiDiffLine("ctx", line)
            }
        }.toList().dropLastWhile { it.text.isEmpty() }

    private fun currentRequest(): HttpServletRequest =
        (org.springframework.web.context.request.RequestContextHolder.currentRequestAttributes() as org.springframework.web.context.request.ServletRequestAttributes).request

    private companion object {
        const val HOME = "Home"
        const val HISTORY_SIZE = 30
    }
}
