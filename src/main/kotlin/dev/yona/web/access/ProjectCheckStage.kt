package dev.yona.web.access

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.security.CurrentUserProvider
import dev.yona.web.RedirectSupport
import dev.yona.web.error.ErrorViews
import dev.yona.web.error.ViewResultException
import dev.yona.web.project.ProjectViewFactory
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Component
import org.springframework.web.servlet.ModelAndView

/**
 * 프로젝트 화면의 검사 애너테이션 한 개를 실행한다. v1.6의 `actions` 패키지(`AbstractProjectCheckAction`과
 * 하위 액션, `NullProjectCheckAction`, `GuestProhibitAction`)에 해당한다.
 *
 * ## 어노테이션 하나가 하는 일
 * - [GuestProhibit]: 게스트이면 홈으로 보낸다.
 * - [NullProjectCheck]: 프로젝트가 있는지 확인한다. 프로젝트와 주소가 가리키는 글을 모두 읽을 수 없으면 없는 프로젝트로 답한다. 그 밖의 권한은 컨트롤러가 본다.
 * - [IsAllowed], [IsCreatable], [RequiresVcs], [DefaultProjectCheck], [CodeAccessCheck]: 프로젝트를 찾고 읽기 권한을 확인한 뒤
 *   자기 검사를 한다. v1.6의 `AbstractProjectCheckAction.call`이 하위 액션마다 공통으로 하는 일이다. 같은 요청에서 여러 개가 붙으면
 *   읽기 확인은 한 번만 계산한다(결과가 같다).
 *
 * 어노테이션을 어떤 순서로 실행하는지는 [AccessChainInterceptor]가 정한다(v1.6의 Play 2.3 규칙).
 *
 * ## 프로젝트를 찾는 규칙
 * 경로의 첫 두 구간이 소유자와 프로젝트 이름이다. API 경로(`/-_-api/v1/`)는 `owners`와 `projects` 다음 구간이다.
 * [ProjectService.findByOwnerAndProjectName]이 이전 이름까지 찾으므로 v1.6의 "이전 위치로 리다이렉트" 분기는
 * 실제로 실행되지 않았고, v2도 리다이렉트하지 않는다.
 *
 * 검사에 실패하면 [ViewResultException]으로 오류 화면을 전달한다.
 */
@Component
class ProjectCheckStage(
    private val currentUserProvider: CurrentUserProvider,
    private val projectService: ProjectService,
    private val accessControl: AccessControl,
    private val locator: ProjectResourceLocator,
    private val projectViews: ProjectViewFactory,
    private val messages: MessageSource
) {

    /** 통과하면 `true`, 응답을 이미 썼으면(리다이렉트) `false`이다. 실패하면 [ViewResultException]을 던진다. 프로젝트 검사가 아닌 어노테이션은 무시한다. */
    fun run(annotation: Annotation, request: HttpServletRequest, response: HttpServletResponse): Boolean {
        when (annotation) {
            is GuestProhibit -> return guestPassed(annotation, request, response)
            is NullProjectCheck -> {
                val segments = pathSegments(request)
                val project = findProject(segments, request) ?: throw ViewResultException(projectNotFound(request))
                // 프로젝트도 대상도 읽을 수 없으면 없는 프로젝트와 같게 답한다. 메뉴 설정이나 글 번호에 따라 다르게 답하면 비공개 프로젝트의 이름과 있는 글을 알 수 있다
                if (!canRead(project, segments)) throw ViewResultException(projectNotFound(request))
                // 읽기 권한을 따로 보지 않는 경로(이슈 보기, 수정, 삭제, 댓글, 일괄 변경 등)도 메뉴를 끈 기능이면 막는다(issue-F24, issue-F26)
                checkMenuEnabled(project, segments)
            }
            is IsAllowed, is IsCreatable, is RequiresVcs, is DefaultProjectCheck, is CodeAccessCheck -> {
                val segments = pathSegments(request)
                val project = readableProject(request, segments)
                when (annotation) {
                    is IsAllowed -> checkAllowed(annotation, project, segments)
                    is IsCreatable -> checkCreatable(annotation, project)
                    is RequiresVcs -> if (!dev.yona.domain.vcs.VcsCapabilities.supports(project.vcs, annotation.value)) {
                        throw ViewResultException(ErrorViews.badRequest("error.badrequest.only.available.for.git"))
                    }
                    is CodeAccessCheck -> if (project.isCodeAccessibleMemberOnly == true &&
                        !projectService.hasMember(project, currentUserProvider.get().user)
                    ) {
                        throw ViewResultException(forbiddenOrLogin(request))
                    }
                    else -> Unit
                }
            }
            else -> Unit
        }
        return true
    }

    /** 프로젝트를 찾고 읽을 수 있는지 한 번만 확인한다. 같은 요청의 다음 검사는 결과를 다시 쓴다. */
    private fun readableProject(request: HttpServletRequest, segments: List<String>): Project {
        (request.getAttribute(READABLE_PROJECT) as? Project)?.let { return it }
        return checkProjectReadable(request, segments).also {
            checkMenuEnabled(it, segments)
            request.setAttribute(READABLE_PROJECT, it)
        }
    }

    /**
     * 프로젝트 설정에서 꺼 둔 이슈, 마일스톤 메뉴의 주소는 404로 막는다. v1.6은 메뉴만 숨기고 주소로는 계속 열려 있었다(issue-F24).
     * 데이터는 지우지 않으므로 메뉴를 다시 켜면 그대로 열린다. 라벨 관리(`issue/label...`)는 프로젝트 설정 화면이 쓰므로 막지 않는다.
     */
    private fun checkMenuEnabled(project: Project, segments: List<String>) {
        if (isApi(segments) || segments.size < 3) return
        val head = segments[2]
        val feature = when {
            head == "issue" && segments.getOrNull(3)?.startsWith("label") == true -> return
            head == "issues" || head == "issue" || head == "issueform" || head == "copyLabels" -> true
            head == "milestones" || head == "milestone" || head == "newMilestoneForm" -> false
            else -> return
        }
        // 관련 없는 경로에서는 메뉴 설정을 읽지 않는다(설정 행이 없는 프로젝트도 다른 화면은 그대로 열려야 한다)
        val menu = projectViews.of(project).menuSetting
        val off = if (feature) menu.issue != true else menu.milestone != true
        if (off) throw ViewResultException(ErrorViews.notFound("error.notfound", projectViews.of(project), null))
    }

    // --- 게스트 ---

    private fun guestPassed(annotation: GuestProhibit, request: HttpServletRequest, response: HttpServletResponse): Boolean {
        if (currentUserProvider.get().user?.isGuest != true) return true
        val flash = if (annotation.displaysFlashMessage) mapOf(RedirectSupport.WARNING to "error.forbidden.or.not.allowed") else emptyMap()
        val redirect = RedirectSupport.see(request, response, "/", flash)
        response.status = redirect.statusCode.value()
        response.setHeader(HttpHeaders.LOCATION, redirect.headers.getFirst(HttpHeaders.LOCATION))
        return false
    }

    // --- 프로젝트 존재와 읽기 권한 ---

    /** 프로젝트를 찾고 읽을 수 있는지 확인한다. 실패하면 화면을 전달하는 예외를 던진다. */
    private fun checkProjectReadable(request: HttpServletRequest, segments: List<String>): Project {
        val project = findProject(segments, request) ?: throw ViewResultException(projectNotFound(request))
        if (!accessControl.isAllowed(currentUserProvider.get().user, project.asResource(), Operation.READ)) {
            // 외부 REST에는 안내를 심지 않는다. 화면이 없어 쓰이지 않고, 심으면 세션 쿠키가 생겨 없는 프로젝트의 응답과 구분된다
            throw ViewResultException(forbiddenOrLogin(request, withFailedFlash = !isApi(segments)))
        }
        return project
    }

    /** 프로젝트를 읽을 수 있거나, 공유받은 이슈처럼 주소가 가리키는 이슈나 게시글 하나를 읽을 수 있으면 `true`이다. */
    private fun canRead(project: Project, segments: List<String>): Boolean {
        val user = currentUserProvider.get().user
        if (accessControl.isAllowed(user, project.asResource(), Operation.READ)) return true
        val type = when (segments.getOrNull(2)) {
            "issue" -> ResourceType.ISSUE_POST
            "post" -> ResourceType.BOARD_POST
            else -> return false
        }
        if (segments.size < 4) return false
        return locator.locate(segments, project, type)?.let { accessControl.isAllowed(user, it, Operation.READ) } == true
    }

    private fun findProject(segments: List<String>, request: HttpServletRequest): Project? {
        val (owner, name) = ownerAndName(segments)
        return projectService.findByOwnerAndProjectName(owner, name)
    }

    /** 프로젝트가 없거나 읽을 수 없을 때의 응답: 익명에게는 로그인 화면, 로그인한 사용자에게는 오류 화면이다. */
    private fun projectNotFound(request: HttpServletRequest): ModelAndView =
        if (currentUserProvider.get().isAnonymous) {
            loginRequired(request)
        } else {
            ErrorViews.notFound("error.forbidden.or.notfound").also { it.status = org.springframework.http.HttpStatus.FORBIDDEN }
        }

    /**
     * 읽기 권한이 없을 때의 응답: 익명에게는 로그인 화면, 로그인한 사용자에게는 오류 화면이다.
     * [withFailedFlash]이면 어느 쪽에도 `failed` 안내를 붙인다 (v1.6 `AbstractProjectCheckAction`은 로그인 여부와 관계없이 flash를 심는다).
     */
    private fun forbiddenOrLogin(request: HttpServletRequest, withFailedFlash: Boolean = false): ModelAndView =
        if (currentUserProvider.get().isAnonymous) {
            loginRequired(request, withFailedFlash)
        } else {
            ErrorViews.forbidden("error.forbidden.or.notfound").also { if (withFailedFlash) addFailedFlash(it, request) }
        }

    /**
     * `failed` 안내를 같은 응답에 보인다. v1.6는 앞 요청이 남긴 flash 위에 `failed`를 더해 응답에 다시 심으므로,
     * 앞의 안내가 함께 보이고 다음 응답에도 남는다.
     */
    private fun addFailedFlash(view: ModelAndView, request: HttpServletRequest) {
        val message = messages.getMessage("error.auth.unauthorized.waringMessage", null, LocaleContextHolder.getLocale())
        dev.yona.web.RedirectSupport.flashNow(mapOf("failed" to message))
    }

    /** 로그인 화면을 403으로 보여 준다. 안내(`failed`)는 같은 응답에서 바로 보인다. */
    private fun loginRequired(request: HttpServletRequest, withFailedFlash: Boolean = true): ModelAndView {
        val view = ErrorViews.loginRequired(request.requestURI)
        if (withFailedFlash) addFailedFlash(view, request)
        return view
    }

    // --- 개별 검사 ---

    private fun checkAllowed(annotation: IsAllowed, project: Project, segments: List<String>) {
        val resource = locator.locate(segments, project, annotation.resourceType)
        val view = projectViews.of(project)
        if (resource == null) {
            throw ViewResultException(ErrorViews.notFound("error.notfound", view, annotation.resourceType.resource))
        }
        if (!accessControl.isAllowed(currentUserProvider.get().user, resource, annotation.value)) {
            throw ViewResultException(ErrorViews.forbidden("error.forbidden", view))
        }
    }

    private fun checkCreatable(annotation: IsCreatable, project: Project) {
        if (!accessControl.isProjectResourceCreatable(currentUserProvider.get().user, project, annotation.value)) {
            throw ViewResultException(ErrorViews.forbidden("error.forbidden", projectViews.of(project)))
        }
    }

    // --- 경로 ---

    private fun pathSegments(request: HttpServletRequest): List<String> =
        request.requestURI.removePrefix(request.contextPath.orEmpty()).split('/').filter { it.isNotEmpty() }

    /** 문맥 경로를 뗀 주소가 `/-_-api/v1/`로 시작하는지이다. 주소 중간에 든 것까지 API로 보면 검사하는 프로젝트와 컨트롤러가 여는 프로젝트가 달라진다. */
    private fun isApi(segments: List<String>): Boolean = segments.getOrNull(0) == "-_-api" && segments.getOrNull(1) == "v1"

    /**
     * 소유자와 프로젝트 이름을 경로에서 읽는다. API 경로는 `/-_-api/v1/owners/<소유자>/projects/<이름>/...` 형태로,
     * `이름/값` 쌍을 짝으로 읽는다 (v1.6 `PathVariable`).
     */
    private fun ownerAndName(segments: List<String>): Pair<String, String> {
        if (isApi(segments)) {
            val pairs = segments.drop(2).chunked(2).associate { it[0] to (it.getOrNull(1) ?: "") }
            return (pairs["owners"] ?: "") to (pairs["projects"] ?: "")
        }
        return segments[0] to segments[1]
    }

    private companion object {
        const val READABLE_PROJECT = "dev.yona.web.access.ReadableProject"
    }
}
