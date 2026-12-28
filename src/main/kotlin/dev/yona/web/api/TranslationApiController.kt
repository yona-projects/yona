package dev.yona.web.api

import dev.yona.access.Resource
import dev.yona.access.asResource
import dev.yona.config.YonaProperties
import dev.yona.domain.board.PostingCommentRepository
import dev.yona.domain.board.PostingRepository
import dev.yona.domain.comment.IssueCommentRepository
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.project.ProjectService
import dev.yona.markdown.ProjectMarkdownRenderer
import dev.yona.security.CurrentUserProvider
import dev.yona.translation.TranslationClient
import dev.yona.web.access.AnonymousCheck
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.ResponseBody
import tools.jackson.databind.json.JsonMapper

/**
 * 이슈, 글, 댓글을 영어로 번역한다. v1.6 `IssueApi.translate`(`app/controllers/api/IssueApi.java:977-1004`)에 해당한다.
 *
 * 본문 `{owner, projectName, type, number}`의 `type`은 `issue`, `posting`(번호는 글 번호), `issue-comment`, `post-comment`(번호는 댓글 번호)이다.
 * 번역 API를 설정하지 않았으면 `412`이다. 응답은 `{"translated": 마크다운으로 그린 HTML}`이다. 로그인이 필요하다.
 */
@Controller
@AnonymousCheck(requiresLogin = true, displaysFlashMessage = true)
@ResponseBody
class TranslationApiController(
    private val properties: YonaProperties,
    private val client: TranslationClient,
    private val projectService: ProjectService,
    private val issues: IssueRepository,
    private val postings: PostingRepository,
    private val issueComments: IssueCommentRepository,
    private val postingComments: PostingCommentRepository,
    private val markdown: ProjectMarkdownRenderer,
    private val currentUserProvider: CurrentUserProvider,
    private val accessControl: dev.yona.access.AccessControl
) {
    private val mapper = JsonMapper.builder().build()

    @PostMapping("/translation")
    @Transactional(readOnly = true)
    fun translate(request: HttpServletRequest): ResponseEntity<Any> {
        if (!properties.translationApiConfigured) return ResponseEntity.status(HttpStatus.PRECONDITION_FAILED).body("Precondition Failed")
        val json = try { mapper.readTree(request.inputStream) } catch (e: Exception) { null } ?: return ResponseEntity.badRequest().build()
        val project = projectService.findByOwnerAndProjectName(json.path("owner").asString(""), json.path("projectName").asString("")) ?: return ResponseEntity.notFound().build()
        val viewer = currentUserProvider.get().user
        val number = json.path("number").asLong(0)
        val nl = TranslationClient.NEWLINE
        val type = json.path("type").asString("")
        // 읽을 수 없는 글은 번역 서비스로 보내지 않는다. v1.6은 읽기 권한을 보지 않아 구성원이 아니어도 번역문으로 본문을 읽을 수 있었다(C092, R-80).
        // 프로젝트가 아니라 글의 권한을 본다. 비공개 프로젝트의 이슈도 공유받은 사람은 읽는다. 남의 초안은 이 판정이 거부한다(A-688)
        val found: Pair<Resource, String>? = when (type) {
            "issue" -> issues.findByProjectIdAndNumber(requireNotNull(project.id), number)?.let { it.asResource() to "Title: ${it.title}$nl$nl${it.body}" }
            "posting" -> postings.findByProjectIdAndNumber(requireNotNull(project.id), number)?.let { it.asResource() to "Title: ${it.title}$nl$nl${it.body}" }
            // 댓글은 번호만으로 찾으므로 경로의 프로젝트에 속한 것만 쓴다. v1.6은 다른 프로젝트의 댓글도 번역했다(C092)
            "issue-comment" -> issueComments.findById(number).orElse(null)?.takeIf { it.projectId == project.id }?.let { it.asResource() to it.contents.orEmpty() }
            "post-comment" -> postingComments.findById(number).orElse(null)?.takeIf { it.posting?.project?.id == project.id }?.let { it.asResource() to it.contents.orEmpty() }
            else -> project.asResource() to ""
        }
        if (found == null || !accessControl.isAllowed(viewer, found.first, Operation.READ)) {
            // 읽을 수 없는 프로젝트에서는 글이 없는 것과 읽을 수 없는 것을 구분하지 않고, 읽을 수 있는 프로젝트의 남의 초안은 없는 글과 같다
            return ResponseEntity.status(if (accessControl.isAllowed(viewer, project.asResource(), Operation.READ)) HttpStatus.NOT_FOUND else HttpStatus.FORBIDDEN).build()
        }
        val text = found.second
        // v1.6 Java split은 끝의 빈 줄을 버린다
        val translated = client.translateLines(dev.yona.util.JavaStrings.split(text.replace("&", "%26"), nl))
        val lang = viewer?.lang
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(mapOf("translated" to markdown.render(translated, project, lang)))
    }
}
