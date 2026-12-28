package dev.yona.web.user

import dev.yona.web.access.AnonymousCheck
import dev.yona.domain.user.UserSettingRepository
import dev.yona.security.CurrentUserProvider
import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.servlet.ModelAndView

/**
 * 사용자 메뉴(사이드바)이다. v1.6 `UserApp.usermenuTabContentList`, `Application.sidebar`
 * (`app/controllers/UserApp.java:1383`, `app/controllers/Application.java:56`)에 해당한다.
 *
 * - `GET /user/usermenuTabContentList`: 화면 오른쪽 사용자 메뉴가 Ajax로 불러 넣는 세 탭(즐겨찾기, 프로젝트, 최근 본 이슈)의 내용이다.
 * - `GET /user/sidebar`: 사이드바를 왼쪽에 고정한 화면이다. `path`(와 `hash`)로 지정한 주소를 오른쪽 프레임에 보여 준다.
 */
@Controller
class UserMenuController(
    private val assembler: UserMenuAssembler,
    private val userSettings: UserSettingRepository,
    private val currentUserProvider: CurrentUserProvider,
    private val properties: dev.yona.config.YonaProperties
) {

    @GetMapping("/user/usermenuTabContentList")
    @Transactional(readOnly = true)
    fun tabContentList(): ModelAndView =
        ModelAndView("index/usermenu-tab-content-list").addObject("menu", assembler.assemble(currentUserProvider.get().user))

    @GetMapping("/user/sidebar")
    @AnonymousCheck
    @Transactional(readOnly = true)
    fun sidebar(request: HttpServletRequest): ModelAndView {
        val viewer = currentUserProvider.get().user
        // 경로를 주지 않으면 로그인 기본 화면(지정하지 않았으면 알림 화면)이다. v1.6 `layout_framed`는 `request.getQueryString("hash").get`이라
        // `hash`가 없으면 `NoSuchElementException`으로 `500`이다(빈 값 `hash=`은 괜찮다). 같게 재현한다([refactoring-backlog.md] R-123, 공식 v1.16.0으로 확인).
        if (request.getParameter("hash") == null) throw NoSuchElementException("None.get")
        // iframe의 주소가 되므로 이 사이트의 경로만 받는다. `javascript:` 주소는 이 사이트의 권한으로 스크립트를 실행하고, 다른 사이트의 주소는 이 사이트인 것처럼 보인다
        fun local(path: String?) = dev.yona.web.RedirectSupport.localTarget(path, request)
        val default = local(viewer?.id?.let { userSettings.findByUserId(it)?.loginDefaultPage }?.let { if (it.startsWith("/")) it else "/$it" }) ?: "/notifications"
        // 저장한 기본 화면은 컨텍스트 경로가 없고, 주소 표시줄에서 옮겨 온 `path`에는 있을 수 있다. 없을 때만 붙인다
        val context = request.contextPath.orEmpty()
        val path = (local(request.getParameter("path")) ?: default).let { if (it == context || it.startsWith("$context/")) it else context + it }
        val hash = request.getParameter("hash").orEmpty()
        return ModelAndView("layout/layout-framed")
            .addObject("title", properties.siteName)
            .addObject("menu", assembler.assemble(viewer))
            .addObject("iframePath", if (hash.isNotEmpty()) "$path#$hash" else path)
    }
}
