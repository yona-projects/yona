package dev.yona.web.error

import dev.yona.domain.project.ProjectChangedException
import dev.yona.domain.project.ProjectNameTakenException
import dev.yona.web.layout.LayoutModelFactory
import jakarta.persistence.PersistenceException
import dev.yona.web.RedirectSupport
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.NoHandlerFoundException
import org.springframework.web.servlet.resource.NoResourceFoundException
import tools.jackson.databind.exc.JsonNodeException

/**
 * 처리하지 못한 예외를 v1.6의 오류 화면으로 바꾼다. `Global.onHandlerNotFound`, `onError`, `onBadRequest`
 * (`app/Global.java:385-411`)에 해당한다.
 *
 * - 일치하는 주소가 없으면 404 화면. 필수 파라미터가 없거나 타입이 맞지 않으면 400 화면.
 * - 그 밖의 처리하지 못한 예외는 500 화면. 쿼리 제한 시간을 넘긴 경우에는 전용 문구(`error.timeout`)를 쓴다.
 *   v1.6은 운영 모드에서만 이 화면을 보여 주고 개발 모드에서는 Play의 개발용 화면을 보여 준다. v2는 항상
 *   이 화면을 보여 주고 원인은 로그에 남긴다.
 *
 * 외부 REST(`/-_-api/`)의 요청에는 화면 대신 같은 상태의 `{"message": 문장}` JSON을 돌려준다. 부르는 쪽이 사람이 아니라 프로그램이라 HTML에서는 이유를 읽을 수 없다.
 */
@ControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
class GlobalErrorHandler(private val layoutModelFactory: LayoutModelFactory, private val siteSecret: dev.yona.web.welcome.SiteSecretInterceptor) {

    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(ViewResultException::class)
    fun viewResult(e: ViewResultException, request: HttpServletRequest): Any =
        if (isApi(request)) apiError(HttpStatus.valueOf(e.view.status?.value() ?: HttpStatus.OK.value())) else withLayout(e.view, request)

    /** 외부 REST의 입력이 틀렸다. 문장은 부르는 쪽에 보여 줄 수 있는 것만 담는다. */
    @ExceptionHandler(ApiBadRequestException::class)
    fun apiBadRequest(e: ApiBadRequestException): ResponseEntity<Map<String, String>> = apiError(HttpStatus.BAD_REQUEST, e.message)

    /** 외부 REST가 가리킨 프로젝트가 없거나 읽을 수 없다. 어느 쪽인지 알리지 않는다. */
    @ExceptionHandler(ApiHiddenProjectException::class)
    fun apiHiddenProject(): ResponseEntity<Map<String, String>> = apiError(HttpStatus.FORBIDDEN)

    /**
     * 확인한 뒤에 다른 요청이 같은 이름의 프로젝트를 만들어 이름을 쓸 수 없다. 외부 REST에는 미리 확인했을 때와 같은 409이고, 화면에는 이름이 겹친다는 400 화면이다. 만들기처럼
     * 폼이나 다른 모양으로 답하는 곳은 직접 처리한다.
     */
    @ExceptionHandler(ProjectNameTakenException::class)
    fun projectNameTaken(e: ProjectNameTakenException, request: HttpServletRequest): Any {
        log.warn("{}", e.message)
        return if (isApi(request)) apiError(HttpStatus.CONFLICT, "a project with the same name exists") else withLayout(ErrorViews.badRequest("project.name.duplicate"), request)
    }

    /** 읽은 뒤에 다른 요청이 프로젝트나 그 주인인 조직을 바꿨거나 지웠거나, 다른 작업이 끝나지 않아 시작하지 못했다. 외부 REST에는 409이고, 화면에는 다시 시도하라는 400 화면이다. */
    @ExceptionHandler(ProjectChangedException::class)
    fun projectChanged(e: ProjectChangedException, request: HttpServletRequest): Any {
        log.warn("{}", e.message)
        return if (isApi(request)) apiError(HttpStatus.CONFLICT, "the project or its organization is being changed or was changed by another request") else withLayout(ErrorViews.badRequest("project.changedMeanwhile"), request)
    }

    /**
     * JSON 값이 읽으려는 형식이 아니다(문자열 자리의 객체, 범위를 넘는 수). 외부 REST는 본문의 값을 읽는 도중에 나므로 400이고, 그 밖에는 서버 오류이다.
     */
    @ExceptionHandler(JsonNodeException::class)
    fun jsonValue(e: JsonNodeException, request: HttpServletRequest, response: HttpServletResponse): Any {
        if (!isApi(request)) return internalServerError(e, request, response)
        log.warn("잘못된 JSON 값: {}", e.message)
        return apiError(HttpStatus.BAD_REQUEST, "a value in the JSON body has the wrong type")
    }

    /**
     * 일치하는 처리기가 없을 때이다. GET이고 경로가 `/`로 끝나면(경로가 `/`뿐인 경우는 제외) 마지막 슬래시를 뗀 경로로 `303` 이동한다.
     * 쿼리 문자열은 넣지 않는다. 그 밖에는 404 화면이다. v1.6 `routes` 맨 아래의 포괄 라우트(`Application.removeTrailer`)와 같다.
     */
    @ExceptionHandler(NoHandlerFoundException::class, NoResourceFoundException::class)
    fun notFound(request: HttpServletRequest, response: HttpServletResponse): Any {
        val path = request.requestURI
        // Play는 HEAD를 GET 라우트로 보내므로 HEAD도 GET처럼 다룬다
        val readOnly = request.method == "GET" || request.method == "HEAD"
        // 비밀 키를 정하기 전에는 포괄 라우트의 액션도 Global.onRequest가 가로채 설정 화면(또는 재시작 안내)을 낸다. 끝 슬래시 이동도 하지 않는다
        if (readOnly) siteSecret.pendingScreen(request)?.let {
            if (!response.isCommitted) response.reset()
            return withLayout(it, request)
        }
        if (readOnly && path.length > 1 && path.endsWith("/")) {
            log.debug("Trailing slash removed and redirected: {} to {}", path, path.dropLast(1))
            return RedirectSupport.see(request, response, path.dropLast(1))
        }
        // v1.6의 `Cache-Control: no-cache`는 맨 아래 포괄 라우트(GET)의 액션이 붙인다. 다른 방식의 라우트 없음은 액션 밖이라 붙지 않는다.
        // 주소는 있으나 방식이 맞지 않는 GET은 매핑 단계에서 예외가 나 인터셉터가 헤더를 붙이지 못하므로 여기서 붙인다
        if (readOnly) response.setHeader("Cache-Control", "no-cache") else if (!response.isCommitted) response.reset()
        if (isApi(request)) return apiError(HttpStatus.NOT_FOUND)
        return withLayout(ErrorViews.notFound(), request)
    }

    /**
     * 주소는 있으나 요청 방식이 맞지 않을 때이다. Play는 방식이 맞는 라우트만 보므로 같은 주소의 다른 방식 라우트(예: `DELETE code/:branch/`)는 GET에
     * 영향을 주지 않는다. 그래서 GET이면 일치하는 처리기가 없을 때와 똑같이 끝 슬래시를 떼어 이동하거나 404 화면이다.
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException::class)
    fun methodNotSupported(e: HttpRequestMethodNotSupportedException, request: HttpServletRequest, response: HttpServletResponse): Any {
        log.warn("지원하지 않는 요청 방식: {}", e.message)
        return notFound(request, response)
    }

    /** 요청이 받겠다고 한 형식(`Accept`)으로 답할 수 없다. 오류 화면도 그 형식이 아니므로 본문 없이 답한다. */
    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotAcceptableException::class)
    fun notAcceptable(): ResponseEntity<Void> = ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build()

    /** 필수 요청 파라미터가 없거나 경로 변수, 파라미터의 타입이 맞지 않거나 본문을 JSON으로 읽을 수 없거나 JSON이 아니면 400 화면이다 (v1.6 `Global.onBadRequest`). */
    @ExceptionHandler(MissingServletRequestParameterException::class, MethodArgumentTypeMismatchException::class, BindFailureException::class, org.springframework.http.converter.HttpMessageNotReadableException::class, org.springframework.web.HttpMediaTypeNotSupportedException::class)
    fun badRequest(e: Exception, request: HttpServletRequest, response: HttpServletResponse): Any {
        log.warn("잘못된 요청: {}", e.message)
        // Play는 라우트 바인더 실패를 기본 액션 밖(`Global.onBadRequest`)에서 처리하므로 `Cache-Control: no-cache`가 붙지 않는다
        if (!response.isCommitted) response.reset()
        if (isApi(request)) {
            val name = when (e) { is MethodArgumentTypeMismatchException -> e.name; is MissingServletRequestParameterException -> e.parameterName; else -> null }
            return apiError(HttpStatus.BAD_REQUEST, name?.let { "$it is missing or has the wrong type" })
        }
        return withLayout(ErrorViews.badRequest(), request)
    }

    /**
     * 처리하지 못한 예외의 500 응답이다. 본문을 이미 보내기 시작했으면 상태를 바꿀 수 없으므로 예외를 그대로 넘긴다. 서블릿 컨테이너가 응답을 끝맺지 않고 연결을 끊어, 받는 쪽이 일부만 담긴
     * 본문을 온전한 것으로 알지 않게 한다.
     */
    @ExceptionHandler(Exception::class)
    fun internalServerError(e: Exception, request: HttpServletRequest, response: HttpServletResponse): Any {
        if (response.isCommitted) throw e
        log.error("요청을 처리하지 못했습니다.", e)
        // v1.6 `Global.onError`는 기본 액션(Cache-Control: no-cache를 붙인다) 밖에서 오류 화면을 만든다. 이미 붙은 헤더를 없앤다.
        response.reset()
        if (isApi(request)) return apiError(HttpStatus.INTERNAL_SERVER_ERROR)
        // v1.6는 예외 자체의 메시지만 봤다. Play가 원인의 메시지를 감싸 전달했기 때문에, 여기서는 원인의 메시지도 함께 본다.
        val cause = e.cause
        val timedOut = cause is PersistenceException &&
            (e.message?.contains("timed out") == true || cause.message?.contains("timed out") == true)
        return withLayout(
            ErrorViews.internalServerError(if (timedOut) "error.timeout" else "error.internalServerError"), request
        )
    }

    /** 외부 REST의 요청인지이다. */
    private fun isApi(request: HttpServletRequest): Boolean = dev.yona.util.RequestPaths.withinApplication(request).startsWith("/-_-api/")

    /** 외부 REST의 오류 응답이다. [text]가 없으면 상태에 맞는 문장을 쓴다. */
    private fun apiError(status: HttpStatus, text: String? = null): ResponseEntity<Map<String, String>> {
        val message = text ?: when (status) {
            HttpStatus.FORBIDDEN -> "forbidden or not found"
            HttpStatus.NOT_FOUND -> "not found"
            else -> status.reasonPhrase.lowercase()
        }
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(mapOf("message" to message))
    }

    /** 예외 처리기가 그린 화면에는 컨트롤러 어드바이스가 적용되지 않으므로 공통 모델 값을 직접 채운다. */
    private fun withLayout(view: ModelAndView, request: HttpServletRequest): ModelAndView = view.also { mav ->
        // 화면이 직접 채운 값(예: 같은 응답에서 바로 보여 줄 flashMessages)은 덮어쓰지 않는다.
        layoutModelFactory.attributes(request).forEach { (name, value) -> if (!mav.model.containsKey(name)) mav.addObject(name, value) }
    }
}
