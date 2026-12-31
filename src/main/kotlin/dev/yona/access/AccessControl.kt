package dev.yona.access

import dev.yona.security.SessionPermissions
import dev.yona.config.YonaProperties
import dev.yona.domain.comment.IssueCommentRepository
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.issue.IssueRepository
import dev.yona.domain.issue.IssueSharerRepository
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectTransferRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import org.springframework.stereotype.Service

/**
 * 사용자가 리소스에 어떤 연산을 할 수 있는지 판단한다. v1.6 `utils.AccessControl`(`app/utils/AccessControl.java`)이다.
 *
 * 사용자 매개변수가 `null`이면 로그인하지 않은 익명 사용자이다(v1.6의 `User.anonymous`).
 *
 * 평가 순서(`isAllowed`)
 * 1. 익명 접근을 막는 사이트에서 익명이면 거부한다. 남이 쓴 이슈 초안과 거기 딸린 리소스도 거부한다(삭제 제외).
 * 2. 사이트 관리자이면 허용한다.
 * 3. 코드를 구성원에게만 연 프로젝트의 저장소, 풀 리퀘스트, 리뷰, 커밋과 그 첨부는 구성원이나 직접 추가한 팀의 사람이 아니면 조직 관리자라도 거부한다([isCodeHidden]).
 * 4. 프로젝트에 속하지 않는 리소스는 [isGlobalResourceAllowed]로, 그 외에는 [isProjectResourceAllowed]로 판단한다.
 *
 * 규칙 표는 `yona-v2-wiki/subsystems/access-control.md`에 정리했다.
 */
@Service
class AccessControl(
    private val properties: YonaProperties,
    private val users: UserRepository,
    private val projects: ProjectRepository,
    private val organizations: OrganizationRepository,
    private val transfers: ProjectTransferRepository,
    private val issues: IssueRepository,
    private val issueComments: IssueCommentRepository,
    private val issueSharers: IssueSharerRepository,
    private val siteAdmins: dev.yona.domain.user.SiteAdminRepository,
    private val permissions: SessionPermissions,
    private val memberships: MembershipReader,
    private val orgPolicy: dev.yona.security.OAuthOrgPolicyGuard
) {

    // --- 생성 권한 ---

    /** 전역 리소스(프로젝트, 조직, 첨부 등)는 로그인한 사용자라면 누구나 만들 수 있다. */
    fun isGlobalResourceCreatable(user: User?): Boolean = user != null

    /**
     * 프로젝트 안에 [resourceType] 리소스를 만들 권한이 있는지 판단한다.
     * 작성자 권한은 보지 않는다(만들기 전에는 작성자가 없다).
     *
     * 사이트 관리자, 조직 관리자, 프로젝트 멤버, 조직 구성원(공개/보호 프로젝트)은 무엇이든 만들 수 있다.
     * 코드를 구성원에게만 연 프로젝트의 리뷰, 댓글, 온라인 커밋은 코드를 볼 수 있는 사람만 만든다([isCodeHidden]). 읽기 팀으로만 코드를 보는 사람은 댓글만 만든다(D-178).
     * 비공개 프로젝트의 비멤버는 만들 수 없고, 공개 프로젝트의 로그인 사용자와 읽기 팀은 이슈, 게시글, 댓글, 포크,
     * 코드 댓글, 리뷰 댓글만 만들 수 있다.
     */
    fun isProjectResourceCreatable(user: User?, project: Project, resourceType: ResourceType): Boolean {
        if (user == null || orgPolicy.masks(project)) return false
        if (resourceType in CODE_CONTENT_TYPES && isCodeHidden(user, project)) return false
        if (resourceType in CODE_CONTENT_TYPES && isCodeViewer(user, project)) return resourceType in PUBLIC_CREATABLE_TYPES

        if (isSiteManager(user) || isOrganizationAdmin(project.organization, user) ||
            isProjectMember(user, project) || isAllowedIfGroupMember(project, user)
        ) {
            return true
        }

        // 읽기 팀은 비공개 프로젝트에서 공개 프로젝트의 로그인 사용자와 같은 것을 만든다(X-44 T3)
        if (!project.isPublic() && !isProjectReader(user, project)) return false

        return resourceType in PUBLIC_CREATABLE_TYPES
    }

    /** [container] 아래에 [resourceType] 리소스를 만들 권한이 있는지 판단한다. */
    fun isResourceCreatable(user: User?, container: Resource, resourceType: ResourceType): Boolean {
        if (isAnonymousNotAllowed() && user == null) return false
        if (container.isHiddenDraftFrom(user) || isHiddenCodeContent(user, container)) return false

        if (isAllowedIfSharer(user, container)) return true

        // 전역 리소스(사용자 등)는 프로젝트가 없다. v1.6은 `getProject()`의 예외로 실패했다(R-08)
        val project = if (container.type == ResourceType.PROJECT) {
            projects.findById(container.id.toLong()).orElse(null)
        } else if (container is GlobalResource) {
            null
        } else {
            container.project
        }

        if (project == null) return isGlobalResourceCreatable(user)
        // v1.6은 작성자와 담당자를 프로젝트 접근 여부와 무관하게 먼저 허용해, 비공개 프로젝트에서 빠진 옛 구성원이 읽지 못하는 이슈에 댓글을 달 수 있었다
        if (hasProjectAccess(user, project) && (isAllowedIfAuthor(user, container) || isAllowedIfAssignee(user, container))) return true
        return isProjectResourceCreatable(user, project, resourceType)
    }

    // --- 접근 권한 ---

    /**
     * [user]가 [resource]에 [operation]을 할 수 있는지 판단한다.
     *
     * @throws IllegalStateException 프로젝트 리소스가 프로젝트를 잃었을 때
     */
    fun isAllowed(requester: User?, resource: Resource, operation: Operation): Boolean {
        // 조직의 OAuth 앱 정책(X-39, D-78): 제한한 조직이 승인하지 않은 앱의 요청이면 그 조직의 자원에서는 익명과 같게 본다
        val user = if (orgPolicy.masks(resource)) null else requester
        if (isAnonymousNotAllowed() && user == null) return false
        // 초안은 사이트 관리자에게도 보이지 않는다(보안 점검 M-15). 화면마다 따로 검사하면 빠지는 곳이 생기므로 여기서 막는다(A-688). 삭제는 내용을 드러내지 않아 그대로 둔다
        if (operation != Operation.DELETE && resource.isHiddenDraftFrom(user)) return false

        if (isSiteManager(user)) return true

        if (resource is GlobalResource) return isGlobalResourceAllowed(user, resource, operation)
        if (isHiddenCodeContent(user, resource)) return false

        val project = resource.project ?: throw IllegalStateException("A project resource lost its project")
        return isProjectResourceAllowed(user, project, resource, operation)
    }

    /**
     * [users] 가운데 [resource]를 읽을 수 있는 사용자이다. 결과는 사용자마다 [isAllowed]를 부른 것과 같다. 공개 프로젝트의 리소스는 (코드를 구성원에게만 연 경우의 풀 리퀘스트와 리뷰를 빼면) 게스트가 아닌 로그인 사용자 모두가 읽으므로
     * 사용자마다 역할을 조회하지 않는다. 구독자처럼 많은 사용자를 거를 때 쓴다.
     */
    fun readersAmong(users: Collection<User>, resource: Resource): List<User> = users.filter(readerOf(resource))

    /**
     * [resource]를 읽을 수 있는지 사용자마다 답하는 함수이다. 답은 [isAllowed]와 같다. 여러 사람에게 공통인 것은 한 번만 읽는다. 몇 사람만 찾으면 되는 곳은 이것으로 앞에서부터 확인하다 멈춘다.
     */
    fun readerOf(resource: Resource): (User) -> Boolean {
        // 코드를 구성원에게만 연 프로젝트이면 코드를 볼 수 있는 사람과 사이트 관리자를 한 번에 읽어 나머지를 뺀다
        val membersOnly = resource !is GlobalResource && resource.type in CODE_CONTENT_TYPES && resource.project?.isCodeAccessibleMemberOnly == true
        if (membersOnly) {
            val insiders = memberships.codeMemberIds(requireNotNull(resource.project?.id)).toHashSet().also { it += siteAdmins.findAllAdminIds() }
            return { it.id in insiders && isAllowed(it, resource, Operation.READ) }
        }
        val open = resource !is GlobalResource && resource.type != ResourceType.PROJECT_TRANSFER && resource.type !in CONTAINER_DEPENDENT_TYPES &&
            resource.project?.isPublic() == true && !orgPolicy.masks(resource)
        return { (open && it.isGuest != true && !resource.isHiddenDraftFrom(it)) || isAllowed(it, resource, Operation.READ) }
    }

    /**
     * [project]가 코드를 구성원에게만 열었고 [user]가 구성원, 직접 추가한 팀의 사람([SessionPermissions.codeMember]), 사이트 관리자가 아니면 `true`이다. 조직의 구성원과 관리자도 코드, 풀 리퀘스트,
     * 리뷰를 보지 못하고 Git, Mercurial, Subversion, SSH로 받거나 올리지도 못한다(D-168. v1.6은 수정 권한이 있으면 받을 수 있었다). 조직이 승인하지 않은 앱의 요청이면 구성원의 토큰이어도
     * `true`이다(D-78).
     */
    fun isCodeHidden(user: User?, project: Project): Boolean =
        project.isCodeAccessibleMemberOnly == true && (orgPolicy.masks(project) || !(isCodeMember(user, project) || isSiteManager(user)))

    /**
     * [user]가 [project]의 브랜치와 태그를 관리해도 되는지이다. 이 일의 권한은 프로젝트의 권한으로 따지므로, 그 권한이 있어도 코드를 볼 수 없거나 읽기 팀으로만 보는 사람(조직 관리자 등)은 따로 막는다(`decisions.md` D-178,
     * I-564). 저장소의 종류를 바꾸거나 다시 만드는 위험 구역은 프로젝트를 지우는 것과 같은 일이라 여기에 들지 않는다(A-785).
     */
    fun canManageRefs(user: User?, project: Project, operation: Operation): Boolean = isAllowed(user, project.asResource(), operation) && managesCode(user, project)

    /**
     * [user]가 병합된 [pullRequest]의 보내는 브랜치를 지우거나 되살릴 수 있는지이다. 요청을 보낸 사람이나 받는 프로젝트에서 요청을 고칠 수 있는 사람이고, 그 사람이나 보낸 사람이 보내는 프로젝트의 코드에 올릴
     * 수 있어야 한다. 읽기만 할 수 있는 남의 저장소의 브랜치를 자기 프로젝트로 보내 병합한 뒤 지우지 못하게 한다(I-618). 받는 쪽의 관리자는 자기 브랜치를 보낸 사람의 요청이면 v1.6처럼 지운다. 화면의 단추, 화면의
     * 요청, REST가 같은 규칙을 쓴다(I-544, I-602, I-603). 단추는 그 가운데 요청을 보낸 사람에게만 보인다(v1.6과 같다). v1.6은 받는 쪽만 허용해, 받는 프로젝트의 구성원이 아닌 보낸 사람에게는 단추가 보이는데도 눌러 보면 403이었다(pullrequest-F5).
     */
    fun canManageFromBranch(user: User?, pullRequest: dev.yona.domain.pullrequest.PullRequest): Boolean {
        val from = pullRequest.fromProject ?: return false; val sender = pullRequest.contributor
        if (user == null || (user.id != sender?.id && !isAllowed(user, pullRequest.asResource(), Operation.UPDATE))) return false
        return canPush(user, from) || canPush(sender, from)
    }

    /**
     * [user]가 [project]의 저장소에 올릴 수 있는지이다. 풀 리퀘스트가 보내는 브랜치를 바꾸는 것도 이 권한이 있어야 한다. 받는 쪽의 사람이 보낸 사람이 내놓지 않은 브랜치로 바꾸어 병합하면 [canManageFromBranch]로 그
     * 브랜치를 지울 수 있기 때문이다(I-633).
     */
    fun canPush(user: User?, project: Project): Boolean = user != null && isAllowed(user, ProjectResource(project.id.toString(), ResourceType.CODE, project), Operation.UPDATE)

    /**
     * [resource]가 [user]에게 숨긴 저장소이거나 거기서 나온 풀 리퀘스트, 리뷰, 커밋이나 그 첨부이면 `true`이다. 본문과 알림에 소스 코드가 들어 있다. 화면마다 따로 검사하면 프로젝트가 주소에 없는
     * 요청과 알림에서 빠지므로 여기서 막는다(A-764).
     */
    private fun isHiddenCodeContent(user: User?, resource: Resource): Boolean = codeSubject(resource)?.project?.let { isCodeHidden(user, it) } == true

    /** [resource]나 그것을 담은 것이 코드에서 나온 내용이면 그것이고, 아니면 `null`이다. */
    private fun codeSubject(resource: Resource): Resource? =
        (if (resource.type == ResourceType.ATTACHMENT) resource.container else resource)?.takeIf { it !is GlobalResource && it.type in CODE_CONTENT_TYPES }

    /**
     * [project]가 코드를 구성원에게만 열었고 [user]가 읽기 팀으로만 코드를 볼 수 있으면 `true`이다. 이런 사람은 보고 의견을 쓰기만 한다(`decisions.md` D-178). 조직의 구성원이나 관리자로서, 또는 "조직의 모든 프로젝트"에 권한이 있는 다른 팀에서 가진 권한은 이
     * 프로젝트의 코드에는 닿지 않는데, 읽기 팀이 코드를 보여 준다고 그 권한까지 살아나면 안 된다. 코드가 숨겨지지 않은 사람에게 묻는다.
     */
    private fun isCodeViewer(user: User?, project: Project): Boolean = project.isCodeAccessibleMemberOnly == true && !isSiteManager(user) && !isCodeWriter(user, project)

    /**
     * 프로젝트를 관리하는 [user]의 권한이 [project]의 저장소에도 닿으면 `true`이다. 코드를 구성원에게만 연 프로젝트에서는 매니저로 등록되었거나, 직접 추가한 팀에서 관리 권한을 받았거나, 코드에 올릴 수 있는 조직
     * 관리자이거나, 사이트 관리자여야 한다. "조직의 모든 프로젝트"로만 관리 권한을 받은 다른 팀의 권한은 섞이지 않는다(I-632). 그 밖의 프로젝트에서는 언제나 닿는다.
     */
    private fun managesCode(user: User?, project: Project): Boolean {
        if (project.isCodeAccessibleMemberOnly != true) return true
        if (isCodeHidden(user, project) || isCodeViewer(user, project)) return false
        return isSiteManager(user) || permissions.codeManager(user?.id, project.id) || (user != null && project.isOwner(user)) || isOrganizationAdmin(project.organization, user)
    }

    /** 사이트가 익명 접근을 막고 있으면 `true`이다 (v1.6 `isAnonymousNotAllowed`). */
    fun isAnonymousNotAllowed(): Boolean = !properties.allowsAnonymousAccess

    // --- 전역 리소스 ---

    private fun isGlobalResourceAllowed(user: User?, resource: GlobalResource, operation: Operation): Boolean {
        if (operation == Operation.ASSIGN_ISSUE && resource.type == ResourceType.PROJECT) {
            val project = findProject(resource) ?: return false
            return isProjectReader(user, project) || (!project.isPrivate() && isOrganizationMember(project.organization, user))
        }

        // 임시 첨부는 올린 사람만 쓸 수 있다.
        if (resource.type == ResourceType.ATTACHMENT && resource.container?.type == ResourceType.USER) {
            return user?.id?.toString() == resource.container.id
        }

        if (operation == Operation.READ) {
            if (resource.type == ResourceType.PROJECT) {
                val project = findProject(resource) ?: return false
                return (project.isPublic() && user?.isGuest != true) ||
                    isProjectReader(user, project) ||
                    isOrganizationAdmin(project.organization, user) ||
                    isAllowedIfGroupMember(project, user)
            }
            // 프로젝트가 아닌 전역 리소스는 누구나 읽을 수 있다.
            return true
        }

        if (operation == Operation.WATCH && resource.type == ResourceType.PROJECT) {
            val project = findProject(resource) ?: return false
            return (project.isPublic() && user != null) ||
                isProjectReader(user, project) || isOrganizationAdmin(project.organization, user) ||
                isAllowedIfGroupMember(project, user)
        }

        if (operation == Operation.LEAVE && resource.type == ResourceType.PROJECT) {
            val project = findProject(resource) ?: return false
            // 접근할 수 있는지가 아니라 지울 등록이 있는지를 본다
            return user != null && !project.isOwner(user) && permissions.registeredInProject(user.id, project.id)
        }

        // UPDATE, DELETE
        return when (resource.type) {
            ResourceType.USER, ResourceType.USER_AVATAR -> user?.id?.toString() == resource.id
            ResourceType.PROJECT -> {
                val projectId = resource.id.toLong()
                if (isProjectManager(user, projectId)) return true
                val project = projects.findById(projectId).orElse(null) ?: return false
                isOrganizationAdmin(project.organization, user)
            }
            ResourceType.ORGANIZATION -> isOrganizationAdmin(resource.id.toLong(), user)
            else -> false
        }
    }

    // --- 프로젝트 리소스 ---

    /** 사이트 관리자는 [isAllowed]가 이미 허용했으므로 여기서는 보지 않는다. */
    private fun isProjectResourceAllowed(user: User?, project: Project, resource: Resource, operation: Operation): Boolean {
        // 프로젝트 이전 요청은 새 소유자만 수락할 수 있다.
        if (resource.type == ResourceType.PROJECT_TRANSFER) {
            if (operation != Operation.ACCEPT) return false
            val transfer = transfers.findById(resource.id.toLong()).orElse(null) ?: return false
            val destination = transfer.destination ?: return false
            val toUser = users.findByLoginId(destination)
            if (toUser != null) return user?.loginId == destination
            val receivingOrganization = organizations.findByNameIgnoreCase(destination)
            return receivingOrganization != null && isOrganizationAdmin(receivingOrganization.id, user)
        }

        if (operation != Operation.READ && operation != Operation.WATCH) {
            codeSubject(resource)?.takeIf { isCodeViewer(user, project) }?.let { return isAllowedIfAuthor(user, it) }
        }

        if (isOrganizationAdmin(project.organization, user)) return true

        // 이슈, 게시글, 댓글의 삭제는 작성자와 관리자만 한다(추가 개발 항목 X-36, `decisions.md` D-48). 담당자나 일반 구성원은 지우지 못한다. 수정(`UPDATE`)은
        // GitHub처럼 구성원에게 그대로 열어 둔다(이슈 본문 변경 이력이 남는다).
        // 코드(저장소)는 매니저도 지울 수 없다. v1.6은 매니저 판정이 이 규칙보다 먼저 평가되어 매니저는 코드도 지울 수 있었다(R-09)
        if (resource.type == ResourceType.CODE && operation == Operation.DELETE) return false
        // 작성자와 담당자의 권한은 그 프로젝트를 볼 수 있을 때만 준다. v1.6은 이 규칙이 먼저라 비공개 프로젝트에서 구성원이 아니게 된 작성자가 자기 글을
        // 계속 고칠 수 있었고(읽기와 삭제는 막히는데 수정만 열림, board-F14), 담당자는 이슈를 계속 읽고 고칠 수 있었다.
        // 이슈를 공유받은 동안에는 프로젝트를 볼 수 없어도 그 이슈를 읽고 댓글을 쓰므로, 자기가 쓴 이슈와 댓글을 고치고 지울 수 있다.
        val hasAccess = hasProjectAccess(user, project)
        // 코드에서 나온 남의 의견은 저장소까지 관리하는 사람만 고치고 지운다. 다른 팀이 모든 프로젝트에 가진 관리 권한은 섞이지 않는다(I-657)
        val manages = isProjectManager(user, project) && (codeSubject(resource) == null || managesCode(user, project))
        val privileged = manages || (isAllowedIfAuthor(user, resource) && (hasAccess || isAllowedIfSharer(user, resource)))
        if (resource.type in CONTENT_TYPES && operation == Operation.DELETE) return privileged
        if (privileged || (hasAccess && isAllowedIfAssignee(user, resource))) {
            return true
        }

        // 일부 리소스의 권한은 컨테이너를 따른다.
        if (resource.type in CONTAINER_DEPENDENT_TYPES) {
            val container = resource.container
            when (operation) {
                Operation.READ -> return container != null &&
                    (isAllowed(user, container, Operation.READ) || isAllowedIfSharer(user, container))
                Operation.UPDATE, Operation.DELETE -> return container != null && isAllowed(user, container, Operation.UPDATE)
                else -> Unit
            }
        }

        // 멤버, 조직 구성원, 비멤버, 익명에 대한 기본 규칙
        return when (operation) {
            Operation.READ ->
                (project.isPublic() && user?.isGuest != true) || isProjectReader(user, project) ||
                    isAllowedIfSharer(user, resource) || isAllowedIfGroupMember(project, user)
            Operation.UPDATE -> isProjectMember(user, project) || isAllowedIfGroupMember(project, user)
            Operation.DELETE -> resource.type != ResourceType.CODE && isProjectMember(user, project)
            Operation.ACCEPT, Operation.CLOSE, Operation.REOPEN -> isProjectMember(user, project) || isAllowedIfGroupMember(project, user)
            Operation.WATCH -> (project.isPublic() && user != null) || isProjectReader(user, project) || isAllowedIfGroupMember(project, user)
            else -> false
        }
    }

    // --- 보조 규칙 ---

    /**
     * 작성자와 담당자의 권한이 살아 있으려면 갖춰야 하는 접근 조건이다. 공개 프로젝트이거나 구성원이나 읽기 팀이거나, 조직의 공개 또는 보호 프로젝트를 보는 조직 구성원이면 `true`이다.
     * 이 조건을 바꾸면 [ReadConditions.issue]도 함께 바꿔야 한다.
     */
    private fun hasProjectAccess(user: User?, project: Project): Boolean =
        project.isPublic() || isProjectReader(user, project) || isAllowedIfGroupMember(project, user)

    /** 조직에 속한 공개 또는 보호 프로젝트는 그 조직의 구성원에게 열린다. */
    private fun isAllowedIfGroupMember(project: Project, user: User?): Boolean =
        project.hasGroup() && (project.isPublic() || project.isProtected()) && isOrganizationMember(project.organization, user)

    /** 작성자에게 권한을 주는 종류의 리소스이고 [user]가 작성자이면 `true`이다. */
    private fun isAllowedIfAuthor(user: User?, resource: Resource): Boolean =
        resource.type in AUTHOR_TYPES && resource.isAuthoredBy(user)

    /** 이슈의 공유자(부모 이슈의 공유자 포함)이거나 공유된 이슈의 댓글이면 `true`이다. */
    private fun isAllowedIfSharer(user: User?, resource: Resource): Boolean {
        val userId = user?.id
        return when (resource.type) {
            ResourceType.ISSUE_POST -> {
                val issue = issues.findById(resource.id.toLong()).orElse(null)
                val parentId = issue?.parent?.id
                (parentId != null && userId != null && issueSharers.existsByIssueIdAndUserId(parentId, userId)) ||
                    (issue?.id != null && userId != null && issueSharers.existsByIssueIdAndUserId(issue.id!!, userId))
            }
            ResourceType.ISSUE_COMMENT -> {
                val issueId = issueComments.findById(resource.id.toLong()).orElse(null)?.issue?.id
                issueId != null && isAllowedIfSharer(user, ProjectResource(issueId.toString(), ResourceType.ISSUE_POST, null))
            }
            else -> false
        }
    }

    /** 이슈의 담당자이면 `true`이다. */
    private fun isAllowedIfAssignee(user: User?, resource: Resource): Boolean {
        if (resource.type != ResourceType.ISSUE_POST) return false
        // v1.6은 없는 이슈 번호이면 널 참조로 500이었다(C151, R-10). 이슈가 없으면 담당자도 없다
        val assignee = issues.findById(resource.id.toLong()).orElse(null)?.assignee
        return assignee?.user?.id != null && assignee.user?.id == user?.id
    }

    private fun findProject(resource: Resource): Project? {
        val id = resource.id.toLong()
        // 한 요청에서 접근 검사가 여러 번 불려도 프로젝트와 규칙은 한 번만 읽는다(A-628)
        return dev.yona.util.RequestMemo.entity("project:$id") { projects.findById(id).orElse(null) }
    }

    /** 사용자가 사이트 관리자이면 `true`이다. 한 요청 안에서는 한 번만 읽는다([SessionPermissions]). */
    fun isSiteManager(user: User?): Boolean = permissions.siteManager(user?.id)

    /**
     * 프로젝트 관리자나 사이트 관리자는 [rulesets]를 우회할 수 있다(추가 개발 항목 X-12, X-34, `decisions.md` D-35 11번, D-46). 막고 있는 규칙 묶음이 모두 바이패스를 허용해야 하고
     * 바이패스를 허용하지 않은 규칙 묶음이 하나라도 있으면 우회하지 못한다. 규칙 묶음 목록이 비어 있으면 관리자 여부만 본다.
     */
    fun canBypass(user: User?, project: Project, rulesets: List<dev.yona.domain.project.Ruleset> = emptyList()): Boolean =
        user != null && rulesets.all { it.bypassAdmins == true } && (isSiteManager(user) || isProjectManager(user, project) && managesCode(user, project))

    /**
     * 저장소의 `ISSUE_TEMPLATE.md`를 바꿀 수 있는지이다(추가 보안 정책 A-565, R-167). 프로젝트 관리자와 사이트 관리자만 바꾼다.
     * 프로젝트 관리자는 프로젝트 소유자 역할을 하는 사람이고 몇 명이든 둘 수 있다. 주소의 소유자 아이디와 일치하는 사용자와 조직 프로젝트의
     * 조직 관리자도 포함한다. 구성원과 외부인은 바꾸지 못하고, 저장소에 커밋하는 일이므로 코드를 볼 수 없거나 읽기 팀으로만 보는 사람도 바꾸지 못한다(D-168, I-122, D-178). 온라인 편집과 Git 푸시가 같은 기준을 쓴다.
     */
    fun canChangeIssueTemplate(user: User?, project: Project): Boolean =
        user != null && (isSiteManager(user) || isProjectManager(user, project) || project.isOwner(user) || isOrganizationAdmin(project.organization, user)) && managesCode(user, project)

    /** 프로젝트에 속해 있거나(역할 무관) 쓰기 이상의 팀에 있으면 `true`이다 (v1.6 `User.isMemberOf(Project)`). */
    private fun isProjectMember(user: User?, project: Project): Boolean {
        val userId = user?.id ?: return false
        val projectId = requireNotNull(project.id)
        // 댓글마다 고치고 지울 권한을 묻는 화면이 같은 질의를 되풀이하지 않게 읽기 요청 안에서 한 번만 조회한다
        return dev.yona.util.RequestMemo.value("projectMember:$userId:$projectId") { permissions.projectMember(userId, projectId) } == true
    }

    /** 프로젝트에 속해 있거나 읽기 이상의 팀에 있으면 `true`이다. */
    private fun isProjectReader(user: User?, project: Project): Boolean {
        val userId = user?.id ?: return false
        val projectId = requireNotNull(project.id)
        return dev.yona.util.RequestMemo.value("projectReader:$userId:$projectId") { permissions.projectReader(userId, projectId) } == true
    }

    /** 코드를 구성원에게만 연 프로젝트의 코드를 볼 수 있으면 `true`이다. */
    private fun isCodeMember(user: User?, project: Project): Boolean {
        val userId = user?.id ?: return false
        val projectId = requireNotNull(project.id)
        return dev.yona.util.RequestMemo.value("codeMember:$userId:$projectId") { permissions.codeMember(userId, projectId) } == true
    }

    /** 코드를 구성원에게만 연 프로젝트의 코드를 쓸 수 있으면 `true`이다. */
    private fun isCodeWriter(user: User?, project: Project): Boolean {
        val userId = user?.id ?: return false
        val projectId = requireNotNull(project.id)
        return dev.yona.util.RequestMemo.value("codeWriter:$userId:$projectId") { permissions.codeWriter(userId, projectId) } == true
    }

    /** v1.6 `user.isManagerOf(project)`: 한 요청 안에서는 현재 사용자의 값을 한 번만 읽는다. 프로젝트 번호로 묻는 아래 중복 정의는 정적 `ProjectUser.isManager`에 해당해 기억하지 않는다. */
    private fun isProjectManager(user: User?, project: Project): Boolean = permissions.projectManager(user?.id, project.id)

    private fun isProjectManager(user: User?, projectId: Long?): Boolean = permissions.projectManagerNow(user?.id, projectId)

    private fun isOrganizationAdmin(organization: Organization?, user: User?): Boolean =
        isOrganizationAdmin(organization?.id, user)

    private fun isOrganizationAdmin(organizationId: Long?, user: User?): Boolean =
        hasOrganizationRole(organizationId, user, RoleType.ORG_ADMIN)

    private fun isOrganizationMember(organization: Organization?, user: User?): Boolean =
        hasOrganizationRole(organization?.id, user, RoleType.ORG_MEMBER)

    private fun hasOrganizationRole(organizationId: Long?, user: User?, roleType: RoleType): Boolean = permissions.organizationRole(user?.id, organizationId, roleType)

    private companion object {
        /** 공개 프로젝트에서 로그인한 비멤버도 만들 수 있는 리소스 종류이다. */
        val PUBLIC_CREATABLE_TYPES = setOf(
            ResourceType.ISSUE_POST, ResourceType.BOARD_POST, ResourceType.ISSUE_COMMENT, ResourceType.NONISSUE_COMMENT,
            ResourceType.FORK, ResourceType.COMMIT_COMMENT, ResourceType.REVIEW_COMMENT
        )

        /** 저장소와 코드에서 나온 내용이라 코드를 볼 수 있는 사람만 다루는 리소스 종류이다. */
        val CODE_CONTENT_TYPES = setOf(ResourceType.CODE, ResourceType.PULL_REQUEST, ResourceType.REVIEW_COMMENT, ResourceType.COMMENT_THREAD, ResourceType.COMMIT, ResourceType.COMMIT_COMMENT)

        /** 작성자에게 읽기, 수정, 삭제 권한을 주는 리소스 종류이다. */
        val AUTHOR_TYPES = setOf(
            ResourceType.ISSUE_POST, ResourceType.ISSUE_COMMENT, ResourceType.NONISSUE_COMMENT, ResourceType.BOARD_POST,
            ResourceType.COMMIT_COMMENT, ResourceType.COMMENT_THREAD, ResourceType.REVIEW_COMMENT
        )

        /**
         * 삭제를 작성자와 관리자만 하는 리소스 종류이다(D-48, GitHub 방식): 이슈, 게시글, 이슈 댓글, 게시판 댓글, 그리고 코드 리뷰 댓글, 풀 리퀘스트 댓글(스레드), 커밋 댓글.
         * 스레드 열기와 닫기 같은 수정(`UPDATE`)은 구성원에게 그대로 열려 있다.
         */
        val CONTENT_TYPES = setOf(
            ResourceType.ISSUE_POST, ResourceType.BOARD_POST, ResourceType.ISSUE_COMMENT, ResourceType.NONISSUE_COMMENT,
            ResourceType.REVIEW_COMMENT, ResourceType.COMMENT_THREAD, ResourceType.COMMIT_COMMENT
        )

        /** 권한이 컨테이너를 따르는 리소스 종류이다. */
        val CONTAINER_DEPENDENT_TYPES = setOf(
            ResourceType.ISSUE_STATE, ResourceType.ISSUE_ASSIGNEE, ResourceType.ISSUE_MILESTONE, ResourceType.ATTACHMENT
        )
    }
}
