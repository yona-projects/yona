package dev.yona.web.access

import dev.yona.access.AccessControl
import dev.yona.access.ProjectResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectService
import dev.yona.domain.user.User
import org.springframework.stereotype.Component

/**
 * 저장소를 HTTP로 여는 요청(Git, Mercurial, Subversion, Git LFS)을 허락할지 정하는 한 벌의 규칙이다. 응답의 모양은 프로토콜마다 다르므로 부르는 쪽이 만든다.
 *
 * 토큰으로 인증했으면 범위가 이 저장소를 허용해야 하고, 읽기는 읽기 권한, 쓰기는 수정 권한이 있어야 한다. 코드를 구성원에게만 여는 프로젝트는 구성원이 아니면 읽기도 수정 권한을
 * 요구한다. 위키 저장소는 위키 페이지 권한을 보고 그 설정은 적용하지 않는다.
 */
@Component
class RepositoryAccess(private val basicAuth: BasicAuthResolver, private val accessControl: AccessControl, private val projectService: ProjectService) {

    /** 판정이다. */
    enum class Decision {
        ALLOWED,

        /** 토큰의 범위가 이 저장소를 허용하지 않는다. */
        TOKEN_SCOPE,

        /** 인증하지 않았고 익명에게는 권한이 없다. 인증을 요구한다. */
        AUTHENTICATION_REQUIRED,

        /** 인증한 사용자에게 권한이 없다. */
        FORBIDDEN
    }

    /** [identity]가 [project]의 저장소를 읽거나([write]가 `false`) 고칠 수 있는지 정한다. [wiki]이면 프로젝트의 위키 저장소이다. */
    fun decide(identity: BasicIdentity, project: Project, write: Boolean, wiki: Boolean = false): Decision = when {
        !basicAuth.allowsRepository(identity, project, write) -> Decision.TOKEN_SCOPE
        isAllowed(identity.user, project, write, wiki) -> Decision.ALLOWED
        identity.user == null -> Decision.AUTHENTICATION_REQUIRED
        else -> Decision.FORBIDDEN
    }

    private fun isAllowed(user: User?, project: Project, write: Boolean, wiki: Boolean): Boolean {
        val membersOnly = !wiki && project.isCodeAccessibleMemberOnly == true && !projectService.hasMember(project, user)
        val operation = if (write || membersOnly) Operation.UPDATE else Operation.READ
        return accessControl.isAllowed(user, ProjectResource(requireNotNull(project.id).toString(), if (wiki) ResourceType.WIKI_PAGE else ResourceType.CODE, project), operation)
    }
}
