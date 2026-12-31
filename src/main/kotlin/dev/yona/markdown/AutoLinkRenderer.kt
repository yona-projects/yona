package dev.yona.markdown

import dev.yona.access.asResource
import dev.yona.util.LegacyText
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.notification.MentionNames
import dev.yona.domain.team.TeamDirectory
import dev.yona.util.UrlPaths
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import dev.yona.security.AvatarService
import dev.yona.security.CurrentUserProvider
import dev.yona.util.SiteUrls
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevWalk
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.util.HtmlUtils
import org.springframework.web.util.UriUtils
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * 렌더링한 HTML 속의 참조를 링크로 바꾼다. v1.6 `utils.AutoLinkRenderer`에 해당한다.
 *
 * | 참조 | 변환 |
 * |---|---|
 * | `소유자/프로젝트#번호`, `소유자#번호`, `#번호` | 이슈 링크(`issueLink` 클래스, 상태 배지 포함) |
 * | `소유자/프로젝트@SHA`, `소유자@SHA`, `@SHA`, `SHA` | 짧은 SHA로 보이는 커밋 링크 |
 * | `@사용자`, `@조직` | 사용자 링크(소개 팝오버), 조직 링크 |
 * | `@소유자/프로젝트` | 프로젝트 링크 |
 * | `@조직/팀` | 팀 화면의 링크. 팀을 볼 수 있는 사람에게만 보인다(X-44) |
 *
 * 대상이 실제로 있고 보는 사람이 읽을 수 있을 때만 바꾸고, `code`와 `a` 요소 안의 글, 단어 문자에 붙어 있는 참조는 건드리지 않는다.
 * `@이름`을 읽는 규칙은 알림과 같다([MentionNames], D-171).
 * 변환은 위 표의 순서대로 차례로 수행하며 매번 HTML을 다시 해석한다.
 *
 * 다른 프로젝트의 이슈를 참조하면 링크 문구 앞에 접두어가 한 번 붙는다. v1.6은 두 번 붙였고, 문구에 `$`나 `\`가 있으면 예외가 났다
 * ([refactoring-backlog.md] R-15-1, R-105). 링크와 아바타의 주소에는 서버의 하위 경로([SiteUrls.contextPath])를 붙인다.
 */
@Component
class AutoLinkRenderer(
    private val projectService: ProjectService,
    private val menuSettings: ProjectMenuSettingRepository,
    private val issues: IssueRepository,
    private val users: UserRepository,
    private val organizations: OrganizationRepository,
    private val repositories: RepositoryService,
    private val hgRepositories: dev.yona.repository.hg.HgRepositories,
    private val avatars: AvatarService,
    private val currentUserProvider: CurrentUserProvider,
    private val messages: MessageSource,
    private val accessControl: dev.yona.access.AccessControl,
    private val teams: TeamDirectory,
    private val siteUrls: SiteUrls
) {

    /** 만들 링크이다. [displayName]은 HTML이므로 부르는 쪽이 값을 이스케이프해 넣고, [href]는 여기서 이스케이프한다. [rest]는 참조로 읽었지만 이름이 아니어서 링크 뒤에 그대로 둘 글자이다. */
    private data class Link(val href: String?, val className: String?, val displayName: String?, val rest: String = "") {
        /** v1.6 `Link.toString`: 값이 없으면 빈 문자열로 쓴다. */
        override fun toString(): String = "<a href='${escapeText(href)}' class='${className.orEmpty()}'>${displayName.orEmpty()}</a>$rest"
    }

    private fun interface ToLink {
        /** 일치한 참조를 링크로 바꾼다. 바꿀 수 없으면 `null`이다. */
        fun toLink(matcher: Matcher): Link?
    }

    /**
     * 참조 앞의 경로로 프로젝트를 찾는다. 글 하나를 그리는 동안 결과를 다시 쓴다. 40자 해시의 앞부분도 소유자로 읽히므로(커밋 참조의 `@`는 생략할 수 있다),
     * 이름만 있는 경로는 그 이름의 소유자가 있을 때만 조회한다.
     */
    private inner class ProjectPaths(private val project: Project) {
        private val owners by lazy { projectService.ownersOf(project.name.orEmpty()) }
        private val found = HashMap<String, Project?>()

        fun find(path: String): Project? {
            if (path !in found) found[path] = if ('/' in path || path.lowercase() in owners) projectFromPath(path, project) else null
            return found[path]
        }
    }

    /**
     * 글 하나를 그리는 동안 커밋 조회에 다시 쓰는 것들이다. 빌드 로그처럼 해시로 보이는 글자가 많은 글에서 글자마다 메뉴 설정을 조회하고 저장소를 여는 것을 막는다.
     *
     * @property readable 보는 사람이 프로젝트를 읽을 수 있는지. 코드를 볼 수 있는지는 [Source.available]이 따로 본다
     */
    private inner class CommitLinks(private val readable: (Project) -> Boolean) : AutoCloseable {

        private inner class Source(project: Project) {
            /** 이 프로젝트의 커밋을 링크로 바꿔도 되는지. 프로젝트를 읽을 수 있고 코드 메뉴가 켜져 있어야 하며, 코드를 구성원에게만 연 프로젝트이면 보는 사람이 코드를 볼 수 있어야 한다. */
            val available = readable(project) && codeAccessible(project) && menuSettings.findFirstByProjectId(requireNotNull(project.id)).let { it == null || it.code == true }
            val git by lazy { try { repositories.openGitRepository(project).also { opened += it } } catch (e: java.io.IOException) { null } }
            val hg by lazy { openHg(project)?.also { opened += it } }
            val commits = HashMap<String, Pair<String, String>?>()
        }

        private val opened = mutableListOf<AutoCloseable>()
        private val sources = HashMap<Long, Source>()

        /** 커밋의 링크이다. 읽을 수 없는 프로젝트의 커밋은 있는지도 드러내지 않게 링크로 바꾸지 않는다. */
        fun link(prefix: String, project: Project?, sha: String): Link? {
            if (project == null) return null
            val source = sources.getOrPut(requireNotNull(project.id)) { Source(project) }
            if (!source.available) return null
            // `getOrPut`은 값이 `null`이면 다시 계산하므로 찾지 못한 해시의 결과도 남도록 직접 확인한다
            if (sha !in source.commits) {
                source.commits[sha] = when (project.vcs) {
                    RepositoryService.VCS_GIT -> source.git?.let { gitCommit(it, sha) }
                    "Mercurial" -> source.hg?.let { hgCommit(it, sha) }
                    else -> null
                }
            }
            val (node, shortId) = source.commits[sha] ?: return null
            return Link("${projectUrl(project)}/commit/$node", null, if (prefix.isEmpty()) shortId else "$prefix@$shortId")
        }

        override fun close() = opened.forEach { it.close() }
    }

    /**
     * 글 하나를 그리는 동안 이슈와 `@` 참조의 조회 결과를 다시 쓴다. 자동 링크는 렌더링 캐시에 들지 않아 글을 볼 때마다 만들므로, 같은 참조가 되풀이된 글에서 나온 수만큼 질의하는 것을 막는다.
     * 찾지 못한 것(`null`)도 담는다.
     */
    private inner class References(private val lang: String?, private val readable: (Project) -> Boolean, private val paths: ProjectPaths, private val forMail: Boolean) {
        private val issues = HashMap<Pair<Long, Long>, Issue?>()
        private val names = HashMap<String, Named?>()

        /** [project]의 [number]번 이슈이다. 없거나 보는 사람이 읽을 수 없으면 `null`이다. */
        fun issue(project: Project, number: Long): Issue? {
            val key = requireNotNull(project.id) to number
            if (key !in issues) issues[key] = readableIssue(key.first, number)
            return issues[key]
        }

        /** `@` 뒤에 읽은 [text]가 가리키는 사용자, 조직, 프로젝트, 팀의 링크이다. 이름이 아닌 뒤의 글자는 링크 밖에 둔다. */
        fun mention(text: String): Link? {
            for (name in MentionNames.candidates(text)) named(name)?.let { return it.link?.copy(rest = text.substring(name.length)) }
            return null
        }

        /**
         * [path]가 가리키는 것이다. 그런 이름이 없으면 `null`이고, 있지만 보는 사람에게 보일 수 없으면 링크가 없다. 보일 수 없다고 더 짧은 이름으로 찾으면 엉뚱한 곳을 가리킨다(`@조직/QA팀`이 프로젝트 `QA`의
         * 링크가 된다). 알림([dev.yona.domain.notification.MentionService])과 같은 이름에서 멈춘다(I-705).
         */
        private fun named(path: String): Named? {
            if (path !in names) names[path] = if ('/' in path) owned(path) else userLink(path, lang)?.let { Named(it) }
            return names[path]
        }

        /** 팀은 이름을 바꾼 프로젝트의 옛 이름을 쓸 수 있으므로 팀을 먼저 찾는다. */
        private fun owned(path: String): Named? {
            val team = organizations.findByNameIgnoreCase(path.substringBeforeLast("/"))?.let { teams.find(it, path.substringAfterLast("/")) }
            return if (team != null) Named(teamLink(team, forMail)) else paths.find(path)?.let { Named(projectLink(it, readable)) }
        }
    }

    /** 있는 이름이다. [link]가 `null`이면 보는 사람에게 보일 수 없다. */
    private class Named(val link: Link?)

    /**
     * [body]의 참조를 링크로 바꿔 돌려준다.
     *
     * @param project 글이 속한 프로젝트
     * @param lang 보는 사람의 언어 코드. 비어 있으면 현재 사용자의 언어를 쓴다
     * @param forMail 알림 메일의 본문이면 `true`이다. 메일은 로그인한 사용자 없이 그리므로 읽기 권한을 물을 사람이 없다. 받는 사람은 [project]의 글을 읽을 수 있는 사람들이므로 그 프로젝트와
     *   커밋의 참조는 링크로 바꾸고, 다른 프로젝트의 것은 누구나 읽을 수 있을 때만 바꾼다. 다만 코드를 구성원에게만 연 프로젝트의 커밋은 받는 사람이 구성원인지 알 수 없어 바꾸지 않는다. 이슈는 공유받은 사람도 메일을 받으므로 같은 프로젝트의 것이라도 권한을 따른다
     */
    fun render(body: String, project: Project, lang: String?, forMail: Boolean = false): String {
        val readable = { target: Project -> (forMail && target.id == project.id) || accessControl.isAllowed(currentUserProvider.get().user, target.asResource(), dev.yona.domain.enumeration.Operation.READ) }
        return CommitLinks(readable).use { commits -> render(body, project, lang, readable, commits, forMail) }
    }

    private fun render(body: String, project: Project, lang: String?, readable: (Project) -> Boolean, commits: CommitLinks, forMail: Boolean): String {
        val paths = ProjectPaths(project)
        val references = References(lang, readable, paths, forMail)
        var html = body
        html = parse(html, AutoLinkPatterns.PATH_WITH_ISSUE, AutoLinkPatterns.ISSUE_MARK) { m ->
            val path = m.group(1)
            issueLink(path, paths.find(path), m.group(2), references)
        }
        html = parse(html, AutoLinkPatterns.ISSUE_ONLY, AutoLinkPatterns.ISSUE_MARK) { m -> issueLink("", project, m.group(1), references) }
        html = parse(html, AutoLinkPatterns.PATH_WITH_SHA, AutoLinkPatterns.SHA_MARK) { m ->
            val path = m.group(1)
            commits.link(path, paths.find(path), m.group(2))
        }
        html = parse(html, AutoLinkPatterns.SHA_ONLY, AutoLinkPatterns.SHA_MARK) { m -> commits.link("", project, m.group(1)) }
        html = parse(html, MentionNames.PATTERN) { m -> references.mention(m.group(1)) }
        return html
    }

    /**
     * [pattern]에 맞는 참조를 링크로 바꾼다. [mark]는 일치하려면 글에 꼭 있어야 하는 부분이며, 없으면 비싼 검색을 건너뛴다.
     * 건너뛰어도 HTML을 해석해 다시 쓰는 과정은 그대로 거치므로 결과는 같다.
     */
    private fun parse(body: String, pattern: Pattern, mark: Pattern? = null, toLink: ToLink): String {
        val doc = Jsoup.parse(body)
        doc.outputSettings().prettyPrint(false)
        if (mark != null && !mark.matcher(doc.wholeText()).find()) return doc.body().html()
        // 글자 마디마다 본다. 요소의 글자를 이어 붙여 고르면 `확인`코드`@이름`처럼 사이에 다른 요소가 있는 것을 앞 낱말에 붙은 것으로 읽는다(I-165)
        doc.allElements.filter { element -> !isIgnoreElement(element) && element.textNodes().any { pattern.matcher(it.toString()).find() } }.forEach { element ->
            element.textNodes().forEach { node ->
                val result = convertLink(node.toString(), pattern, toLink)
                node.text("")
                node.after(result)
            }
        }
        return doc.body().html()
    }

    private fun convertLink(text: String, pattern: Pattern, toLink: ToLink): String {
        val matcher = pattern.matcher(text)
        val sb = StringBuffer()
        while (matcher.find()) {
            if (isWrappedNonCharacter(text, matcher)) continue
            val link = toLink.toLink(matcher)
            // v1.6은 링크 HTML을 치환 문자열 규칙 그대로 넘겨 `$`나 `\`가 든 제목에서 예외가 난다(R-105). 오류는 v2가 처리하므로 글자 그대로 넣는다.
            if (link != null) matcher.appendReplacement(sb, Matcher.quoteReplacement(link.toString()))
        }
        matcher.appendTail(sb)
        return sb.toString()
    }

    private fun projectFromPath(path: String, project: Project): Project? {
        val slash = path.indexOf('/')
        // 소유자와 같은 이름의 프로젝트는 이름을 생략할 수 있다 (GitHub의 참조 방식).
        return if (slash > -1) projectService.findByOwnerAndProjectName(path.substring(0, slash), path.substring(slash + 1))
        else projectService.findByOwnerAndProjectName(path, project.name.orEmpty())
    }

    private fun issueLink(prefix: String, project: Project?, issueNumber: String, references: References): Link? {
        project ?: return null
        // 번호가 Long 범위를 넘으면 링크로 바꾸지 않는다. v1.6은 변환 예외가 올라가 그 글을 보는 요청이 500이었다(R-15-4)
        val number = issueNumber.toLongOrNull() ?: return null
        val issue = references.issue(project, number) ?: return null
        var linkText = "#$issueNumber.${org.springframework.web.util.HtmlUtils.htmlEscape(issue.title.orEmpty())}"
        // v1.6는 접두어가 있을 때 링크 문구에 접두어와 문구를 한 번 더 붙여 문구가 두 번 나왔다(R-15-1). 접두어는 반환할 때 한 번만 붙인다
        val state = issue.state
        val label = state?.let { messages.getMessage("issue.state.${it.state}", null, "issue.state.${it.state}", LocaleContextHolder.getLocale()) }
        linkText += "<span class='issue-state ${state?.state?.lowercase()}'>${escapeText(label)}</span>"
        return Link(issueUrl(issue.project ?: project, requireNotNull(issue.number)), "issueLink", prefix + linkText)
    }

    /** 읽을 수 없는 이슈의 번호와 제목, 상태를 링크로 그리지 않는다. v1.6은 읽기 권한을 보지 않아 비로그인도 비공개 이슈의 제목을 볼 수 있었다(C091). */
    private fun readableIssue(projectId: Long, number: Long): Issue? =
        issues.findByProjectIdAndNumber(projectId, number)?.takeIf { accessControl.isAllowed(currentUserProvider.get().user, it.asResource(), dev.yona.domain.enumeration.Operation.READ) }

    /**
     * 보는 사람이 [project]의 코드를 볼 수 있는지이다. 코드를 구성원에게만 연 프로젝트의 커밋은 커밋 화면과 같이 코드를 볼 수 있는 사람에게만 드러낸다. 메일은 로그인한 사용자 없이 그리고 받는 사람이
     * 구성원인지 알 수 없으므로 링크로 바꾸지 않는다.
     */
    private fun codeAccessible(project: Project): Boolean = !accessControl.isCodeHidden(currentUserProvider.get().user, project)

    /** Git 저장소에서 [sha]가 가리키는 커밋의 전체 번호와 짧은 번호이다. 없거나 여럿에 맞으면 `null`이다. */
    private fun gitCommit(repository: Repository, sha: String): Pair<String, String>? = try {
        repository.resolve(sha)?.let { id ->
            RevWalk(repository).use { walk -> walk.parseCommit(id).let { it.name to it.abbreviate(SHORT_ID_LENGTH).name() } }
        }
    } catch (e: java.io.IOException) {
        null
    }

    private fun openHg(project: Project): io.github.search5.hg4j.api.Hg? {
        val owner = project.owner ?: return null; val name = project.name ?: return null
        return try {
            hgRepositories.open(owner, name)
        } catch (e: io.github.search5.hg4j.errors.HgException) {
            null
        } catch (e: java.io.IOException) {
            null
        } catch (e: RuntimeException) {
            null
        }
    }

    /**
     * Mercurial 저장소에서 [sha]로 시작하는 커밋을 찾아 전체 번호와 12자 번호를 돌려준다(Mercurial의 짧은 커밋 번호는 12자이다, `decisions.md` A-378). 북마크나 태그 이름이 아니라
     * 커밋 노드의 접두어만 인정한다(이름이 16진수처럼 읽혀도 링크하지 않는다). 둘 이상에 맞거나 없으면 `null`이다.
     */
    private fun hgCommit(hg: io.github.search5.hg4j.api.Hg, sha: String): Pair<String, String>? = try {
        // 16진 접두어만 푼다. 풀 리퀘스트의 secret head도 링크가 된다
        val node = try {
            hg.includingSecret().resolve().setHexPrefixOnly(sha.lowercase()).call().toHex()
        } catch (e: io.github.search5.hg4j.errors.HgLookupException) {
            // amend나 rebase로 다시 쓴 옛 커밋 번호도 링크한다(D-149)
            dev.yona.repository.hg.HgRewrites.rewritten(hg, sha)?.node
        }
        node?.let { it to it.substring(0, HG_SHORT_ID_LENGTH) }
    } catch (e: io.github.search5.hg4j.errors.HgException) {
        null
    } catch (e: java.io.IOException) {
        null
    } catch (e: RuntimeException) {
        null
    }

    private fun userLink(loginId: String, lang: String?): Link? {
        val org = organizations.findByNameIgnoreCase(loginId)
        if (org != null) return Link(siteUrls.path("/organizations/${segment(org.name)}"), null, "<span class='org-link'>@${escapeText(org.name)}</span>")

        val user = users.findByLoginIdIgnoreCase(loginId) ?: return null
        val avatarUrl = avatars.avatarUrl(user, AVATAR_SIZE)
        val avatarImage = if (avatarUrl == AvatarService.DEFAULT_AVATAR_URL) "" else
            "<img src='${escapeText(if (avatarUrl.startsWith("/")) siteUrls.path(avatarUrl) else avatarUrl)}' class='avatar-wrap smaller no-margin-no-padding vertical-top' alt='@${escapeText(user.name)} ${escapeText(user.loginId)}'> "
        val userName = escapeText(pureName(user, lang))
        // 팝오버의 내용은 HTML이다. 값을 먼저 이스케이프해 HTML을 만들고, 그 HTML을 속성 값으로 한 번 더 이스케이프한다
        val content = escapeHtml(avatarImage + escapeText(user.name) + " " + escapeText(user.loginId))
        return Link(
            siteUrls.path("/${segment(user.loginId)}"), "no-text-decoration user-link",
            "<span data-bs-toggle='popover' data-bs-placement='top' data-bs-trigger='hover' data-bs-html='true' data-bs-content=\"$content\">@$userName</span>"
        )
    }

    /** 팀의 링크이다. 팀을 볼 수 없는 사람에게는 있는지도 알리지 않는다. 메일은 받는 사람마다 볼 수 있는지가 달라 링크로 바꾸지 않는다. */
    private fun teamLink(team: dev.yona.domain.team.Team, forMail: Boolean): Link? {
        val organization = requireNotNull(team.organization)
        if (forMail || !teams.visibleTo(organization, currentUserProvider.get().user)) return null
        return Link(siteUrls.path(UrlPaths.teamPath(organization.name, team.name)), null, "<span class='team-link'>@${escapeText(organization.name)}/${escapeText(team.name)}</span>")
    }

    private fun projectLink(project: Project, readable: (Project) -> Boolean): Link? {
        if (!readable(project)) return null
        return Link(projectUrl(project), null, "<span class='project-link'>@${escapeText(project.owner)}/${escapeText(project.name)}</span>")
    }

    /**
     * 사용자 이름에서 부서 부분을 뗀 이름이다 (v1.6 `User.getPureNameOnly`). [lang]이 비어 있으면 현재 사용자의 언어(없으면 `ko-KR`)로
     * 판단하고 이름을 자른 경우에만 다듬는다(`trim`).
     */
    private fun pureName(user: User, lang: String?): String {
        val english = user.englishName
        if (lang.isNullOrBlank()) {
            val viewerLang = currentUserProvider.get().user?.lang ?: DEFAULT_LANG
            if ((english != null && LegacyText.isNotBlank(english)) && user.lang != null && viewerLang.startsWith("en")) return english
            // v1.6 `getPureNameOnly()`는 이름을 자를 때만 trim한다. 언어를 받는 `getPureNameOnly(lang)`는 trim하지 않는다
            val name = user.name.orEmpty()
            val cut = cutAtDepartment(name)
            return if (cut.length != name.length) cut.trim() else cut
        }
        if ((english != null && LegacyText.isNotBlank(english)) && user.lang != null && lang.startsWith("en")) return english
        return cutAtDepartment(user.name.orEmpty())
    }

    private fun cutAtDepartment(name: String): String {
        var result = name
        for (splitter in listOf("[", "(")) {
            if (result.contains(splitter)) result = name.substring(0, name.indexOf(splitter))
        }
        return result
    }

    private fun issueUrl(project: Project, number: Long) = "${projectUrl(project)}/issue/$number"

    private fun projectUrl(project: Project) = siteUrls.path("/${segment(project.owner)}/${segment(project.name)}")

    private fun segment(value: String?) = UriUtils.encodePathSegment(value.orEmpty(), Charsets.UTF_8)

    private fun escapeHtml(text: String) =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** 코드나 링크이거나 그 안에 든 요소이면 `true`이다. 사이에 강조가 있어도 그 안의 글자는 참조가 아니다(I-203). */
    private fun isIgnoreElement(element: Element) = isInside(element)

    /** 일치한 부분의 앞이나 뒤가 단어 문자(영문, 숫자, 밑줄)이면 참조가 아니라고 본다. */
    private fun isWrappedNonCharacter(body: String, matcher: Matcher): Boolean =
        (matcher.start() != 0 && WORD.matcher(body.substring(matcher.start() - 1, matcher.start())).find()) ||
            (matcher.end() != body.length && WORD.matcher(body.substring(matcher.end(), matcher.end() + 1)).find())

    internal companion object {

        /** Mercurial의 짧은 커밋 번호 길이이다. */
        const val HG_SHORT_ID_LENGTH = 12
        const val SHORT_ID_LENGTH = 7
        const val AVATAR_SIZE = 64
        const val DEFAULT_LANG = "ko-KR"

        val WORD: Pattern = Pattern.compile("\\w")
        val IGNORE_TAG_NAMES = setOf("CODE", "A")

        /** [node]가 참조를 읽지 않는 요소(코드, 링크)이거나 그 안에 있으면 `true`이다. 멘션의 알림([dev.yona.domain.notification.MentionService])도 이것으로 같은 글자를 읽는다. */
        fun isInside(node: Node): Boolean = generateSequence(node) { it.parent() }.any { it.nodeName().uppercase() in IGNORE_TAG_NAMES }

        /**
         * 값을 HTML 글자로 이스케이프한다. 자동 링크의 결과는 다시 정화되지 않으므로 HTML에 넣는 모든 값에 쓴다. 사용자 이름은 정화를 거치며 `&amp;` 같은 엔티티로 저장되어 있을 수 있어,
         * 두 번 이스케이프되지 않도록 되돌린 뒤 이스케이프한다.
         */
        fun escapeText(value: String?): String = HtmlUtils.htmlEscape(HtmlUtils.htmlUnescape(value.orEmpty()))
    }
}
