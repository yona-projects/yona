package dev.yona.web.site

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.site.SiteUserService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.AvatarService
import dev.yona.web.RedirectSupport
import dev.yona.web.TemplateHelper
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.SiteManagerOnly
import dev.yona.web.error.ErrorViews
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.ModelAndView
import java.net.URLEncoder

/**
 * 사이트 관리의 사용자 관리이다. v1.6 `SiteApp.userList`, `deleteUser`, `toggleSiteAdminRole`, `toggleAccountLock`, `toggleGuestMode`
 * (`app/controllers/SiteApp.java:131-136, 163-205, 238-275`)와 `UserApp.resetUserPasswordBySiteManager`에 해당한다.
 *
 * 모든 요청은 사이트 관리자만 쓴다([SiteManagerOnly]). 쪽 번호는 1부터이다.
 */
@Controller
// v1.6 SiteApp: @With(SiteManagerAuthAction) 다음 @AnonymousCheck 순서라 익명은 관리자 검사의 403을 먼저 받는다
@SiteManagerOnly
@AnonymousCheck
class SiteUserController(
    private val service: SiteUserService,
    private val users: UserRepository,
    private val avatars: AvatarService,
    private val helper: TemplateHelper,
    private val twoFactor: dev.yona.domain.twofactor.TwoFactorService,
    private val linkedAccounts: dev.yona.domain.sso.LinkedAccountService,
    private val currentUserProvider: dev.yona.security.CurrentUserProvider
) {

    /** 목록의 한 줄이다. */
    data class UserRow(
        val id: Long, val loginId: String, val name: String, val email: String, val avatarUrl: String, val createdText: String,
        val guest: Boolean, val state: String, val siteManager: Boolean, val lastStateModified: String,
        val guestUrl: String, val lockUrl: String, val siteAdminUrl: String, val resetPasswordUrl: String, val deleteUrl: String,
        val twoFactorEnabled: Boolean = false, val twoFactorResetUrl: String = "", val ssoLinked: Boolean = false, val ssoUnlinkUrl: String = ""
    ) {
        /** 기본 아바타이면 `true`이다. v1.6은 이때 `alt`, `width`, `height` 없이 그림만 낸다. */
        val defaultAvatar: Boolean get() = avatarUrl == dev.yona.security.AvatarService.DEFAULT_AVATAR_URL
    }

    @GetMapping("/sites/userList")
    @Transactional(readOnly = true)
    fun userList(
        @RequestParam(defaultValue = "1") pageNum: Int,
        @RequestParam(required = false) query: String?,
        @RequestParam(required = false) state: String?
    ): Any {
        val userState = parseState(state) ?: return ErrorViews.badRequest()
        return listView(maxOf(pageNum - 1, 0), query, userState)
    }

    @DeleteMapping("/sites/user/delete{userId}")
    @Transactional
    fun deleteUser(@PathVariable userId: Long, request: HttpServletRequest, response: HttpServletResponse): Any {
        // 자기 자신과 기본 admin은 지울 수 없다. 사이트를 관리할 사람이 사라지는 사고를 막는다(site-F4, v1.6은 보호가 없었다)
        if (service.isProtectedFromLoss(currentUserProvider.get().user, userId)) {
            RedirectSupport.saveFlash(request, response, mapOf(RedirectSupport.WARNING to "site.userList.selfProtect"))
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build<Void>()
        }
        if (service.isOnlyManager(userId)) {
            RedirectSupport.saveFlash(request, response, mapOf(RedirectSupport.WARNING to "site.userList.deleteAlert"))
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build<Void>()
        }
        // 조직의 탈퇴와 내보내기가 마지막 관리자를 막는 것과 같게 한다. 막지 않으면 조직을 관리할 사람이 없어진다
        if (service.isOnlyOrganizationAdmin(userId)) {
            RedirectSupport.saveFlash(request, response, mapOf(RedirectSupport.WARNING to "organization.member.atLeastOneAdmin"))
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build<Void>()
        }
        // v1.6은 없는 번호이면 널 참조로 500이었다(R-52-1)
        val user = users.findById(userId).orElse(null) ?: return ErrorViews.notFound()
        service.deleteUser(user)
        return RedirectSupport.see(request, response, "/sites/userList")
    }

    @PostMapping("/sites/toggleSiteAdminRole/{loginId}")
    @Transactional
    fun toggleSiteAdminRole(@PathVariable loginId: String, request: HttpServletRequest, response: HttpServletResponse): Any {
        val user = users.findByLoginIdIgnoreCase(loginId) ?: return ErrorViews.badRequest()
        // 자기 자신, 기본 admin, 마지막 사이트 관리자의 권한은 거둘 수 없다(R-52-2, v1.6은 보호가 없었다)
        if (service.isSiteManager(user) && !service.mayRevokeSiteAdmin(currentUserProvider.get().user, user)) {
            RedirectSupport.saveFlash(request, response, mapOf(RedirectSupport.WARNING to "site.userList.adminProtect"))
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build<Void>()
        }
        service.toggleSiteAdmin(user)
        return RedirectSupport.see(request, response, "/sites/userList")
    }

    @PostMapping("/sites/toggleAccountLock")
    @Transactional
    fun toggleAccountLock(
        @RequestParam loginId: String, @RequestParam(required = false) state: String?, @RequestParam(required = false) query: String?,
        request: HttpServletRequest, response: HttpServletResponse
    ): Any {
        val userState = parseState(state) ?: return ErrorViews.badRequest()
        val target = users.findByLoginIdIgnoreCase(loginId)
            ?: return RedirectSupport.see(request, response, "/sites/userList?pageNum=0", mapOf(RedirectSupport.WARNING to "user.notExists.name"))
        // 자기 자신과 기본 admin은 잠글 수 없다(site-F4). 목록을 안내와 함께 다시 보여 주고 상태는 바꾸지 않는다
        if (service.isProtectedFromLoss(currentUserProvider.get().user, target.id)) {
            RedirectSupport.flashNow(mapOf(RedirectSupport.WARNING to "site.userList.selfProtect"))
            return listView(0, query, userState)
        }
        // v1.6은 삭제된 사용자도 활성으로 되돌려, 지운 이름과 이메일이 복구되지 않은 빈 비밀번호의 활성 계정이 되었다. 삭제된 사용자는 전환하지 않고 안내한다(R-52-3)
        if (target.state == UserState.DELETED) {
            RedirectSupport.flashNow(mapOf(RedirectSupport.WARNING to "site.userList.deletedLock"))
            return listView(0, query, userState)
        }
        service.changeState(target, if (target.state == UserState.ACTIVE) UserState.LOCKED else UserState.ACTIVE)
        return listView(0, query, userState)
    }

    /** 사용자의 2단계 인증을 해제한다(추가 개발 항목 X-2, `decisions.md` D-69. 기기를 잃어버린 사용자를 돕는다). 잠금 전환과 같은 모양으로 목록을 다시 그린다. */
    @PostMapping("/sites/resetTwoFactor")
    @Transactional
    fun resetTwoFactor(
        @RequestParam loginId: String, @RequestParam(required = false) state: String?, @RequestParam(required = false) query: String?,
        request: HttpServletRequest, response: HttpServletResponse
    ): Any {
        val userState = parseState(state) ?: return ErrorViews.badRequest()
        val target = users.findByLoginIdIgnoreCase(loginId)
            ?: return RedirectSupport.see(request, response, "/sites/userList?pageNum=0", mapOf(RedirectSupport.WARNING to "user.notExists.name"))
        twoFactor.resetByAdmin(target)
        return listView(0, query, userState)
    }

    /** 사용자의 SSO 연결을 모두 해제한다(추가 개발 항목 X-16, `decisions.md` D-80 22번. 퇴사자 처리, 잘못 연결된 계정 정정). 소셜 로그인 연결은 두고, 목록을 다시 그린다. */
    @PostMapping("/sites/unlinkSso")
    @Transactional
    fun unlinkSso(
        @RequestParam loginId: String, @RequestParam(required = false) state: String?, @RequestParam(required = false) query: String?,
        request: HttpServletRequest, response: HttpServletResponse
    ): Any {
        val userState = parseState(state) ?: return ErrorViews.badRequest()
        val target = users.findByLoginIdIgnoreCase(loginId)
            ?: return RedirectSupport.see(request, response, "/sites/userList?pageNum=0", mapOf(RedirectSupport.WARNING to "user.notExists.name"))
        val admin = users.findById(requireNotNull(currentUserProvider.get().user?.id)).get()
        linkedAccounts.unlinkAllSso(target, admin)
        return listView(0, query, userState)
    }

    @PostMapping("/sites/toggleGuestMode")
    @Transactional
    fun toggleGuestMode(
        @RequestParam loginId: String, @RequestParam(required = false) state: String?, @RequestParam(required = false) query: String?,
        request: HttpServletRequest, response: HttpServletResponse
    ): Any {
        val userState = parseState(state) ?: return ErrorViews.badRequest()
        val target = users.findByLoginIdIgnoreCase(loginId)
            ?: return RedirectSupport.see(request, response, "/sites/userList?pageNum=0", mapOf(RedirectSupport.WARNING to "user.notExists.name"))
        service.toggleGuest(target)
        return listView(0, query, userState)
    }

    /** 상태 이름을 읽는다. 없으면 `ACTIVE`이고, 모르는 값이면 `null`이다(v1.6은 500, A-24). */
    private fun parseState(state: String?): UserState? =
        if (state.isNullOrBlank()) UserState.ACTIVE else UserState.entries.firstOrNull { it.name == state }

    private fun listView(pageIndex: Int, query: String?, state: UserState): ModelAndView {
        val page = service.findUsers(pageIndex, query, state)
        val ids = page.items.mapNotNull { it.id }
        val marks = Marks(linkedAccounts.ssoUserIds(ids), twoFactor.enabledUserIds(ids), service.siteManagerIds(ids), avatars.avatarUrls(page.items, AVATAR_SIZE))
        val rows = page.items.map { row(it, query, marks) }
        return ModelAndView("site/user-list")
            .addObject("title", "title.siteSetting")
            .addObject("rows", rows)
            .addObject("userState", state.name)
            .addObject("query", query)
            .addObject("totalPageCount", page.totalPageCount)
            .addObject("siteAdminCount", service.siteAdminBadgeCount())
    }

    /** 목록에 나온 사용자들에게 붙는 값이다. 줄마다 질의하지 않도록 한 번에 읽는다. */
    private class Marks(val sso: Set<Long>, val twoFactor: Set<Long>, val siteManagers: Set<Long>, val avatarUrls: Map<Long, String>)

    /**
     * 목록 한 줄이다. 조작 주소는 v1.6 역방향 라우터가 만들던 모양이다: 쿼리가 없으면 `query`를 뺀다.
     */
    private fun row(user: User, query: String?, marks: Marks): UserRow {
        val id = requireNotNull(user.id)
        val loginId = user.loginId.orEmpty()
        val state = user.state?.name.orEmpty()
        fun toggle(path: String): String {
            val suffix = query?.let { "&query=" + URLEncoder.encode(it, Charsets.UTF_8).replace("+", "%20") }.orEmpty()
            return "$path?loginId=${URLEncoder.encode(loginId, Charsets.UTF_8)}&state=$state$suffix"
        }
        return UserRow(
            id = id, loginId = loginId, name = user.name.orEmpty(), email = user.email.orEmpty(),
            avatarUrl = marks.avatarUrls.getValue(id), createdText = helper.socialDate(user.createdDate),
            guest = user.isGuest == true, state = state, siteManager = id in marks.siteManagers,
            lastStateModified = dev.yona.util.JavaDates.toString(user.lastStateModifiedDate).orEmpty(),
            guestUrl = toggle("/sites/toggleGuestMode"), lockUrl = toggle("/sites/toggleAccountLock"),
            siteAdminUrl = "/sites/toggleSiteAdminRole/$loginId", resetPasswordUrl = "/$loginId?action=resetPassword",
            deleteUrl = "/sites/user/delete${user.id}",
            twoFactorEnabled = id in marks.twoFactor, twoFactorResetUrl = toggle("/sites/resetTwoFactor"), ssoLinked = id in marks.sso, ssoUnlinkUrl = toggle("/sites/unlinkSso")
        )
    }

    private companion object {
        const val AVATAR_SIZE = 64
    }
}
