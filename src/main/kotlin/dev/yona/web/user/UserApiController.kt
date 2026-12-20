package dev.yona.web.user

import dev.yona.domain.user.UserRepository
import dev.yona.security.AvatarService
import dev.yona.web.access.AnonymousCheck
import jakarta.servlet.http.HttpServletRequest
import org.springframework.data.domain.PageRequest
import org.springframework.http.HttpHeaders
import org.springframework.web.util.HtmlUtils
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam

/**
 * 사용자 검색이다. v1.6 `UserApp.users`(`app/controllers/UserApp.java:86-123`)에 해당한다.
 * 기본 로그인 페이지 지정(`setDefaultLoginPage`)은 홈 컨트롤러가 가진다.
 */
@Controller
// v1.6은 익명도 허용하고 Referer 문자열만 권한처럼 보았다. 사용자 목록은 구성원 추가 화면을 쓰는 로그인 사용자에게만 준다(보안 점검 M-7)
@AnonymousCheck(requiresLogin = true)
class UserApiController(
    private val users: UserRepository,
    private val avatars: AvatarService,
    private val currentUserProvider: dev.yona.security.CurrentUserProvider
) {

    /**
     * 구성원 추가 입력란의 자동 완성에 쓰는 검색이다. 구성원 화면(`.../members`)에서 JSON을 받겠다고 부른 요청에만 답한다.
     * 이름과 아이디는 HTML 이스케이프해서 담는다(organization-F12, v1.6은 그대로 담았다).
     * 최대 10명이고 더 있으면 `Content-Range: items 10/전체`를 붙인다. 항목은 아바타, 이름, 아이디를 담은 HTML 조각(`info`)과 `loginId`이다.
     */
    @GetMapping("/users")
    fun search(@RequestParam(name = "query", defaultValue = "") query: String, request: HttpServletRequest): ResponseEntity<*> {
        // 게스트는 구성원 추가 화면을 쓰지 못하므로 사용자 목록도 받지 않는다
        if (currentUserProvider.get().user?.isGuest == true) return ResponseEntity.status(HttpStatus.FORBIDDEN).build<Void>()
        val referer = request.getHeader(HttpHeaders.REFERER).orEmpty()
        val acceptsJson = request.getHeader(HttpHeaders.ACCEPT)?.let { it.contains("application/json") || it.contains("*/*") || it.contains("application/*") } ?: true
        // organization-F3: v1.6은 Referer 전체가 members로 끝나야 해서 구성원 화면 주소에 쿼리가 붙으면 자동 완성이 406이었다.
        // 고쳤다: 쿼리와 해시를 뗀 경로로 판정한다.
        if (!referer.substringBefore('#').substringBefore('?').endsWith("members") || !acceptsJson) return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build<Void>()
        if (query.isEmpty()) return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(emptyList<Map<String, String>>())

        val page = users.search(query, PageRequest.of(0, MAX_FETCH_USERS))
        val items = page.content.map { user ->
            mapOf(
                "info" to "<img class='mention_image' src='${avatars.avatarUrl(user, MENTION_AVATAR_SIZE)}'>" +
                    // v1.6은 이름을 이스케이프 없이 담아 이름에 든 태그가 입력란 목록에 요소로 삽입되었다(project-F22). 이름과 아이디를 이스케이프한다.
                    "<b class='mention_name'>${HtmlUtils.htmlEscape(user.name.orEmpty())}</b><span class='mention_username'> @${HtmlUtils.htmlEscape(user.loginId.orEmpty())}</span>",
                "loginId" to user.loginId.orEmpty()
            )
        }
        val builder = ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
        if (page.totalElements > MAX_FETCH_USERS) builder.header(HttpHeaders.CONTENT_RANGE, "items $MAX_FETCH_USERS/${page.totalElements}")
        return builder.body(items)
    }

    private companion object {
        /** 자동 완성 입력란이 한 번에 보여 주는 개수와 같다 (`yona.ui.Typeaheds.js`). */
        const val MAX_FETCH_USERS = 10
        const val MENTION_AVATAR_SIZE = 64
    }
}
