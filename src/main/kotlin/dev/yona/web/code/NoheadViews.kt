package dev.yona.web.code

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.security.CurrentUserProvider
import dev.yona.web.project.ProjectViewFactory
import dev.yona.web.project.RepositoryUrls
import jakarta.servlet.http.HttpServletRequest
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.servlet.ModelAndView

/**
 * 저장소가 비어 있을 때 처음 올리는 방법을 안내하는 화면(`code/nohead`)을 만든다. 코드 화면이 쓴다(빈 저장소의 커밋 이력 화면은 안내 없이 404이다).
 * v1.6 `app/views/code/nohead.scala.html`에 해당한다.
 *
 * 복제 주소는 프로젝트 구성원(관리자, 멤버)에게는 `로그인ID@`를 넣어 인증 정보를 미리 채워 준다. 사이트 관리자는 구성원이어도 넣지 않는다
 * (v1.6 `ProjectUser.roleOf`가 사이트 관리자를 먼저 `sitemanager`로 돌려준다. 이 판정은 새로 읽은 사용자에게 하므로 기억된 값이 아니라 매번 조회한다). 안내 명령은 수정 권한이 있는 사용자에게만 보인다.
 */
@Component
class NoheadViews(
    private val views: ProjectViewFactory,
    private val repositoryUrls: RepositoryUrls,
    private val projectUsers: ProjectUserRepository,
    private val siteAdmins: dev.yona.domain.user.SiteAdminRepository,
    private val accessControl: AccessControl,
    private val currentUserProvider: CurrentUserProvider,
    private val messages: MessageSource
) {

    fun of(project: Project, request: HttpServletRequest): ModelAndView {
        val viewer = currentUserProvider.get().user
        val role = viewer?.id?.let { id -> projectUsers.findFirstByUserIdAndProjectIdAndRoleIdNot(id, requireNotNull(project.id), RoleType.SITEMANAGER.id)?.role?.id }
        val siteManager = viewer?.id?.let { siteAdmins.existsByAdminId(it) } ?: false
        val loginId = if (!siteManager && (role == RoleType.MANAGER.id || role == RoleType.MEMBER.id)) viewer?.loginId else null
        val subversion = project.vcs == "Subversion"
        val mercurial = project.vcs == "Mercurial"
        return ModelAndView(if (subversion) "code/nohead-svn" else if (mercurial) "code/nohead-hg" else "code/nohead")
            // v1.6의 Subversion 안내 화면은 제목에 "커밋 이력"을 쓴다.
            .addObject("title", if (subversion) "title.commitHistory" else "${project.name} - " + messages.getMessage("menu.code", null, LocaleContextHolder.getLocale()))
            .addObject("projectView", views.of(project))
            .addObject("cloneUrl", repositoryUrls.urlFor(project, request, if (subversion) null else loginId))
            // SSH를 켠 사이트의 Git 프로젝트에만 있다(D-68). 없으면 안내가 v1.6과 같다
            .addObject("sshCloneUrl", repositoryUrls.sshUrlFor(project, request))
            .addObject("loginId", viewer?.loginId.orEmpty())
            .addObject("canUpdate", accessControl.isAllowed(viewer, project.asResource(), Operation.UPDATE))
    }
}
