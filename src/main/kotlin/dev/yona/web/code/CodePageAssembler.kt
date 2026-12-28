package dev.yona.web.code

import dev.yona.domain.project.Project
import dev.yona.io.LineEnding
import dev.yona.markdown.ProjectMarkdownRenderer
import dev.yona.repository.RepositoryService
import dev.yona.util.JavaStrings
import dev.yona.util.SiteUrls
import dev.yona.util.UrlPaths
import dev.yona.web.TemplateHelper
import org.springframework.stereotype.Component
import java.net.URLEncoder
import java.util.Date

/**
 * 코드 브라우저 화면의 값을 만든다. v1.6 `app/views/code/view.scala.html`, `partial_view_folder`, `partial_view_file`과 `TemplateHelper`의
 * `CodeBrowser`, `Branches` 도우미에 해당한다.
 *
 * 주소의 경로 변수(브랜치, 리비전)는 v1.6처럼 두 번 인코딩한다([UrlPaths.routeSegment]). 폴더 목록의 이동 주소에 `#cb-…` 앵커가
 * 붙지 않는 것은 v1.6이 `" folder"`(앞 공백)와 비교해 항상 거짓이 되기 때문이다([refactoring-backlog.md] R-38).
 */
@Component
class CodePageAssembler(
    private val repositories: RepositoryService,
    private val markdown: ProjectMarkdownRenderer,
    private val helper: TemplateHelper,
    private val siteUrls: SiteUrls,
    private val reviewThreads: dev.yona.domain.comment.ReviewThreadService,
    private val lfs: dev.yona.domain.lfs.LfsService,
    private val editableBranches: dev.yona.repository.EditableBranches
) {

    /**
     * @param chain [dev.yona.repository.CodeBrowserService.ancestors]의 결과
     * @param branch 주소의 브랜치 이름(`HEAD`, `master`처럼 접두어 없는 이름)
     * @param path 보고 있는 경로(루트는 빈 값)
     * @param loggedIn 로그인한 사용자이면 `true`(새 파일, 편집 링크)
     * @param siteManager 사이트 관리자이면 `true`(큰 파일 안내에 한도 변경 방법을 덧붙임)
     */
    fun assemble(project: Project, chain: List<Map<String, Any?>>, branch: String, path: String, loggedIn: Boolean, siteManager: Boolean, maxFileSize: Long): CodePage {
        val owner = project.owner.orEmpty()
        val name = project.name.orEmpty()
        val base = siteUrls.path(UrlPaths.projectPath(owner, name))
        val branchSegment = UrlPaths.routeSegment(branch)
        // v1.6 역방향 라우트는 경로가 비어 있으면 `path=""` 고정값을 가진 `/code/:branch` 라우트를 골라 끝에 `/`가 없다.
        // `*path` 자리는 인코딩하지 않고 그대로 찍는다(한글, 공백, `#`, `?`가 든 이름도 그대로 나간다)
        val codeUrl = { segment: String, rest: String -> if (rest.isEmpty()) "$base/code/$segment" else "$base/code/$segment/$rest" }
        val lastType = chain.last()["type"]
        val dir = if (lastType == "folder" && path.isNotEmpty()) "$path/" else path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val branches = selectorRefs(repositories.refNames(project)).map { ref ->
            BranchOption(codeUrl(UrlPaths.routeSegment(branchItemName(ref)), path), ref, branchItemName(ref) == branchItemName(branch), selectorGroup(ref))
        }
        val basePath = codeUrl(branchSegment, "")
        // v1.6 `makeBreadCrumbs`는 `"".split("/")`가 빈 조각 하나를 돌려줘 경로가 비어도 글자 없는 링크 하나를 낸다
        val crumbs = run {
            var partial = ""
            JavaStrings.split(path, "/").map { part ->
                partial = if (partial.isEmpty()) part else "$partial/$part"
                Crumb(UrlPaths.join(basePath, partial), part)
            }
        }
        // 브랜치가 아닌 태그나 커밋을 보는 화면에는 저장할 곳이 없어 새 파일과 편집 링크를 보이지 않는다
        val editBranch = if (loggedIn) editableBranches.of(project, branchItemName(branch)) else null
        val items = chain.map { info ->
            if (info["type"] == "folder") CodeItem(folder(project, info, branchSegment, base), null)
            else CodeItem(null, file(project, info, branch, path, editBranch, siteManager, maxFileSize, base))
        }
        // v1.6 code/view.scala.html은 `project.isGit`일 때만 브랜치 탭, 내려받기, 새 파일 링크를 낸다
        val support = dev.yona.domain.vcs.VcsSupport(project.vcs)
        return CodePage(
            showTabs = chain.first()["type"] == "folder",
            filesTabUrl = codeUrl(branchSegment, path.substringBeforeLast('/', "")),
            commitsTabUrl = "$base/commits/$branchSegment/",
            branchesTabUrl = if (support.branches) "$base/branches" else null,
            branches = branches, rootUrl = basePath, projectName = name, crumbs = crumbs,
            downloadUrl = if (support.archiveDownload) "$base/code/$branchSegment/download" else null,
            newFileUrl = editBranch?.let { "$base/postform?path=${queryPath(dir)}&branch=${queryPath(it)}" },
            items = items, initialPath = path,
            metaInfoUrl = "$base/code/$branchSegment/!", basePathUrl = basePath
        )
    }

    /** 질의 값으로 쓰는 경로나 브랜치 이름이다. 질의에 그대로 둘 수 있는 `/`만 남기고 인코딩한다. */
    private fun queryPath(value: String): String = UrlPaths.encode(value).replace("%2F", "/")

    private fun folder(project: Project, info: Map<String, Any?>, branchSegment: String, base: String): FolderView {
        val listPath = info["path"] as? String ?: ""
        @Suppress("UNCHECKED_CAST") val data = info["data"] as Map<String, Map<String, Any?>>
        // v1.6 `routes.CodeApp.codeBrowserWithBranch(..., listPath)`는 와일드카드를 인코딩하지 않으므로 폴더 경로는 날것이고 파일 이름만 인코딩한다
        val filePath = "$base/code/$branchSegment/" + listPath
        val rows = data.map { (fileName, file) ->
            val folder = file["type"] == "folder"
            val loginId = file["userLoginId"] as? String ?: ""
            FolderEntry(
                id = "cb-$listPath$fileName", name = fileName, folder = folder,
                dataPath = if (listPath.isEmpty()) fileName else "${listPath.removeSuffix("/")}/$fileName",
                href = UrlPaths.join(filePath, fileName), fileClass = if (folder) "dynatree-ico-cf" else "dynatree-ico-c",
                userHref = userLink(loginId), author = file["author"] as? String ?: loginId, avatarUrl = file["avatar"] as? String ?: "", commitUrl = file["commitUrl"] as? String ?: "",
                msg = file["msg"] as? String ?: "", ago = (file["createdDate"] as? Long)?.let { helper.agoOrDateString(Date(it)) }.orEmpty()
            )
        }
        return FolderView(listPath, rows.filter { it.folder } + rows.filter { !it.folder })
    }

    private fun file(project: Project, info: Map<String, Any?>, branch: String, path: String, editBranch: String?, siteManager: Boolean, maxFileSize: Long, base: String): FileView {
        val git = !dev.yona.domain.vcs.VcsSupport(project.vcs).numericRevisions
        // Git은 커밋 ID, Subversion은 리비전 번호가 파일의 리비전이다 (v1.6 `TemplateHelper.CodeBrowser.getFileRev`).
        val revId = (if (git) info["commitId"] else info["revisionNo"]) as? String ?: ""
        // 열기 주소의 리비전은 Git은 브랜치 이름, Subversion은 리비전 번호이다 (v1.6 `partial_view_file`의 `getRevIdString`).
        val revSegment = if (git) UrlPaths.routeSegment(branchItemName(branch)) else UrlPaths.routeSegment(revId)
        val binary = info["isBinary"] == true
        val data = info["data"] as? String
        val size = (info["size"] as? Number)?.toLong() ?: 0L
        val mimeType = info["mimeType"] as? String ?: ""
        val markdownFile = MARKDOWN_EXTENSIONS.contains(path.substringAfterLast('.', "").lowercase())
        val lfsView = if (binary || data == null) null else lfsView(project, data, path, base)
        val mode = when {
            binary -> if (mimeType.startsWith("image/")) "image" else "binary"
            data == null && size > 0 -> "tooBig"
            // LFS 포인터이면 확장자와 상관없이 포인터 글자를 그대로 보인다
            markdownFile && lfsView == null -> "markdown"
            else -> "code"
        }
        return FileView(
            fileName = path.substringAfterLast('/'), path = path, revId = revId,
            // 역방향 라우트의 `*path`는 인코딩하지 않는다(v1.6 `routes.CodeApp.showRawFile` 등)
            rawUrl = "$base/rawcode/${UrlPaths.routeSegment(revId)}/$path",
            openUrl = "$base/files/$revSegment/$path",
            historyUrl = "$base/commits/${UrlPaths.routeSegment(branch)}/$path",
            commitUrl = "$base/commit/${UrlPaths.routeSegment(revId)}" + (if (branch.isNotEmpty()) "?branch=${URLEncoder.encode(branch, Charsets.UTF_8)}" else "") + "#$path",
            userHref = userLink(info["userLoginId"] as? String ?: ""), avatarUrl = info["avatar"] as? String ?: "", author = info["author"] as? String ?: "",
            ago = (info["createdDate"] as? Long)?.let { helper.agoOrDateString(Date(it)) }.orEmpty(), commitMessage = info["commitMessage"] as? String ?: "",
            lineEnding = if (binary) "" else LineEnding.find(data.orEmpty()).name, commentCount = if (dev.yona.domain.vcs.VcsSupport(project.vcs).lineCommentThreads) reviewThreads.countOnCommit(project, revId, path).toLong() else 0L, binary = binary, mode = mode, size = size, mimeType = mimeType,
            data = data, renderedMarkdown = if (mode == "markdown" && data != null) markdown.renderFileInCodeBrowser(data, project) else null,
            editUrl = editBranch?.takeIf { !binary }?.let { "$base/postform?path=${queryPath(path)}&branch=${queryPath(it)}&edit=true" }, maxFileSize = maxFileSize, siteManager = siteManager, git = git,
            lfs = lfsView,
            shortRevId = revId.take(dev.yona.domain.vcs.VcsType.of(project.vcs)?.shortIdLength ?: 7)
        )
    }

    /** Git LFS 포인터 파일이면 안내를 만든다(X-8). LFS를 쓰지 않는 프로젝트이거나 포인터가 아니면 `null`이다. 원래 내용(포인터 텍스트)은 그대로 보인다. */
    private fun lfsView(project: Project, data: String, path: String, base: String): LfsFileView? {
        if (!lfs.available(project)) return null
        val pointer = dev.yona.domain.lfs.LfsPointer.parse(data) ?: return null
        val present = lfs.locate(project, pointer.oid) != null
        val name = URLEncoder.encode(path.substringAfterLast('/'), Charsets.UTF_8).replace("+", "%20")
        return LfsFileView(readableSize(pointer.size), if (present) "$base/lfs/${pointer.oid}?name=$name" else null)
    }

    private fun readableSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble(); var unit = -1
        while (value >= 1024 && unit < units.lastIndex) { value /= 1024; unit++ }
        return String.format(java.util.Locale.ROOT, "%.1f %s", value, units[unit])
    }

    /** 작성자의 주소이다. 계정을 알 수 없으면 `null`이라 화면에서 링크가 되지 않는다. */
    private fun userLink(loginId: String): String? = if (loginId.isNotEmpty()) siteUrls.path("/$loginId") else null

    companion object {
        private val MARKDOWN_EXTENSIONS = setOf("markdown", "mdown", "mkdn", "mkd", "md", "mdwn")

        /** 선택 상자에 올릴 참조만 남긴다. 원격 참조(`refs/remotes/` 아래)는 서버 저장소의 개념이 아니라 뺀다(`decisions.md` D-30). */
        fun selectorRefs(refs: List<String>): List<String> = refs.filterNot { it.startsWith("refs/remotes/") }

        /** 선택 상자에서 참조가 속할 구역 제목의 메시지 키이다. 브랜치도 태그도 아니면(SVN의 `HEAD`) `null`이다. */
        fun selectorGroup(ref: String): String? = when {
            ref.startsWith("refs/heads/") -> "title.branches"
            ref.startsWith("refs/tags/") -> "title.tags"
            else -> null
        }

        /**
         * 참조 이름에서 브랜치나 태그 이름만 뽑는다. `refs/heads/master`는 `master`, 접두어가 없으면 그대로이다 (v1.6 `Branches.itemName`).
         */
        fun branchItemName(branch: String): String {
            val names = branch.split("/", limit = 3)
            return if (names.size >= 3 && names[0] == "refs") names[2] else branch
        }
    }
}
