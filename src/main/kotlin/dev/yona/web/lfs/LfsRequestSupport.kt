package dev.yona.web.lfs

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.lfs.LfsService
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.web.access.BasicAuthResolver
import dev.yona.web.access.BasicCredentials
import dev.yona.web.access.BasicIdentity
import dev.yona.web.access.RepositoryAccess
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * LFS 경로들이 함께 쓰는 요청 처리이다(추가 개발 항목 X-8, `decisions.md` D-79). 신원 확인, 프로젝트 찾기, 권한 판단, LFS 규격의 응답(미디어 타입
 * `application/vnd.git-lfs+json`, 오류는 `{"message": …}`), 지표를 한 곳에 둔다. 권한은 git HTTP와 같다: 개인용 토큰만 받고(비밀번호는 거부),
 * 토큰 범위는 읽기 `repo`나 `read:repo`와 쓰기 `repo`, 프로젝트 권한은 코드 읽기와 푸시 권한이며 공개 프로젝트는 익명도 읽는다.
 */
@Component
class LfsRequestSupport(
    private val projectService: ProjectService,
    private val accessControl: AccessControl,
    private val basicAuth: BasicAuthResolver,
    private val lfs: LfsService,
    private val metrics: dev.yona.observability.VcsMetrics,
    private val tokens: dev.yona.domain.lfs.LfsTokens,
    private val users: dev.yona.domain.user.UserRepository,
    private val repositoryAccess: RepositoryAccess
) {

    private val mapper = JsonMapper.builder().build()

    /** 요청의 JSON 본문이다. 한도([MAX_JSON_BYTES])를 넘었으면 [tooLarge]이고, JSON 객체가 아니면 [node]가 `null`이다. */
    class JsonBody(val node: JsonNode?, val tooLarge: Boolean)

    /** 요청의 JSON 본문을 한도까지만 읽는다. 익명도 부르는 주소라 크기를 정하지 않으면 서버의 메모리를 다 쓰게 할 수 있다. */
    fun jsonBody(request: HttpServletRequest): JsonBody {
        if (request.contentLengthLong > MAX_JSON_BYTES) return JsonBody(null, tooLarge = true)
        val bytes = request.inputStream.readNBytes(MAX_JSON_BYTES + 1)
        if (bytes.size > MAX_JSON_BYTES) return JsonBody(null, tooLarge = true)
        return JsonBody(runCatching { mapper.readTree(bytes) }.getOrNull()?.takeIf { it.isObject }, tooLarge = false)
    }

    /** 본문이나 객체 수가 한도를 넘었을 때의 413 응답이다. */
    fun tooLarge(): ResponseEntity<Any> = error(HttpStatus.PAYLOAD_TOO_LARGE, "The request is too large")

    /** 요청이 가리키는 프로젝트와 신원이다. 실패하면 [failure]에 응답이 있다. */
    class Context(val project: Project?, val identity: BasicIdentity, val failure: ResponseEntity<*>?)

    /**
     * 신원을 확인하고 프로젝트를 찾고 [write] 권한을 확인한다. 프로젝트가 없거나 LFS를 지원하지 않거나 사이트 설정이 꺼져 있으면 404이다.
     * 주소 끝의 `.git`은 뗀다.
     */
    fun resolve(owner: String, rawProject: String, request: HttpServletRequest, response: HttpServletResponse, write: Boolean): Context {
        // SSH의 git-lfs-authenticate가 준 짧은 수명 토큰(`Bearer yona_lfs_…`)이다. 그 프로젝트와 동작에만 통하고, 사용자의 프로젝트 권한 검사는 그대로 한다
        request.getHeader(HttpHeaders.AUTHORIZATION)?.takeIf { it.startsWith("Bearer ${dev.yona.domain.lfs.LfsTokens.PREFIX}") }?.let { return resolveBearer(owner, rawProject, it.removePrefix("Bearer "), write) }
        val credentials = BasicCredentials.parse(request)
        if (credentials === BasicCredentials.MALFORMED) return Context(null, BasicIdentity(null), error(HttpStatus.BAD_REQUEST, "Malformed credentials"))
        val identity = metrics.span("vcs.authenticate", "vcs" to "git_lfs") { basicAuth.identify(request, response, credentials) }
        if (identity.blocked) return Context(null, identity, error(HttpStatus.TOO_MANY_REQUESTS, "Too many failed authentication attempts"))
        val project = projectService.findByOwnerAndProjectName(owner, rawProject.removeSuffix(".git"))?.takeIf { lfs.available(it) }
            ?: return Context(null, identity, error(HttpStatus.NOT_FOUND, "Repository or object not found"))
        return Context(project, identity, authorize(identity, project, write))
    }

    private fun resolveBearer(owner: String, rawProject: String, token: String, write: Boolean): Context {
        val claims = tokens.verify(token) ?: return Context(null, BasicIdentity(null), error(HttpStatus.UNAUTHORIZED, "Invalid or expired LFS token", "WWW-Authenticate" to "Basic realm=\"Yona\""))
        val project = projectService.findByOwnerAndProjectName(owner, rawProject.removeSuffix(".git"))?.takeIf { lfs.available(it) }
            ?: return Context(null, BasicIdentity(null), error(HttpStatus.NOT_FOUND, "Repository or object not found"))
        val user = users.findById(claims.userId).orElse(null)
        // 토큰을 준 뒤에 잠기거나 삭제된 사용자이다. 개인용 토큰과 같이 인증 실패로 답한다
        if (user?.state == UserState.LOCKED || user?.state == UserState.DELETED) return Context(null, BasicIdentity(null), error(HttpStatus.UNAUTHORIZED, "Invalid or expired LFS token", "WWW-Authenticate" to "Basic realm=\"Yona\""))
        if (project.id != claims.projectId || user == null || (write && !claims.write)) return Context(null, BasicIdentity(user), error(HttpStatus.FORBIDDEN, "The LFS token does not allow this request"))
        val identity = BasicIdentity(user)
        return Context(project, identity, authorize(identity, project, write))
    }

    /** 권한이 없으면 응답을 돌려준다. 인증이 없으면 401과 인증 요청, 로그인했는데 권한이 없으면 403이다. 규칙은 [RepositoryAccess]이다. */
    fun authorize(identity: BasicIdentity, project: Project, write: Boolean): ResponseEntity<*>? = when (repositoryAccess.decide(identity, project, write)) {
        RepositoryAccess.Decision.ALLOWED -> null
        RepositoryAccess.Decision.TOKEN_SCOPE -> error(HttpStatus.FORBIDDEN, "The token scope does not allow repository access")
        RepositoryAccess.Decision.AUTHENTICATION_REQUIRED ->
            error(HttpStatus.UNAUTHORIZED, if (identity.passwordRefused) BasicIdentity.PASSWORD_REFUSED_MESSAGE else "Invalid username or password", "WWW-Authenticate" to "Basic realm=\"Yona\"")
        RepositoryAccess.Decision.FORBIDDEN -> error(HttpStatus.FORBIDDEN, "You do not have permission for this repository")
    }

    /** [user]가 프로젝트 설정을 고칠 수 있는 관리자이면 `true`이다(잠금 강제 풀기의 조건). */
    fun isManager(user: dev.yona.domain.user.User?, project: Project): Boolean =
        user != null && accessControl.isAllowed(user, project.asResource(), Operation.UPDATE)

    fun lfsJson(status: HttpStatus, body: Any): ResponseEntity<Any> = ResponseEntity.status(status).contentType(LFS_JSON).body(body)

    fun error(status: HttpStatus, message: String, vararg headers: Pair<String, String>): ResponseEntity<Any> =
        ResponseEntity.status(status).contentType(LFS_JSON).headers(HttpHeaders().also { h -> headers.forEach { h.add(it.first, it.second) } }).body(mapOf("message" to message))

    /** 요청의 시간과 결과를 지표로 남긴다(`vcs=git_lfs`). */
    fun measured(service: String, block: () -> ResponseEntity<*>): ResponseEntity<*> {
        var out: ResponseEntity<*>? = null
        metrics.request("git_lfs", service, "lfs") { req ->
            out = block()
            req.result = dev.yona.observability.VcsMetrics.resultOf(out?.statusCode?.value() ?: 200)
        }
        return requireNotNull(out)
    }

    companion object {
        /** JSON 본문의 최대 바이트이다. 클라이언트가 한 번에 묻는 객체는 기본 100개라 수십 KB면 충분하다. */
        const val MAX_JSON_BYTES = 4 * 1024 * 1024

        /** 한 요청이 물을 수 있는 객체의 최대 개수이다. 객체마다 저장소를 확인하므로 제한한다. */
        const val MAX_OBJECTS = 1_000

        /** LFS 규격의 미디어 타입이다. */
        val LFS_JSON: MediaType = MediaType.parseMediaType("application/vnd.git-lfs+json")
    }
}
