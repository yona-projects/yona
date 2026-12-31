package dev.yona.domain.pullrequest

import dev.yona.security.SessionPermissions
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.project.ProjectService
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * 포크의 대상 선택, 이름 제안, 생성을 담당한다. v1.6 `PullRequestApp.newFork`, `fork`, `doClone`, `findDestination`
 * (`app/controllers/PullRequestApp.java:74-153`)과 `Project.copy`, `addFork`에 해당한다.
 *
 * 권한(포크 만들기)은 호출하는 쪽이 확인한다.
 */
@Service
class ForkService(
    private val nameLocks: dev.yona.domain.project.ProjectNameLocks,
    private val projects: ProjectRepository,
    private val projectService: ProjectService,
    private val projectUsers: ProjectUserRepository,
    private val menuSettings: ProjectMenuSettingRepository,
    private val organizations: OrganizationRepository,
    private val names: dev.yona.domain.project.OwnedNames,
    private val teams: dev.yona.domain.team.TeamCleanup,
    private val users: UserRepository,
    private val roles: RoleRepository,
    private val repositories: RepositoryService,
    private val permissions: SessionPermissions,
    private val audit: dev.yona.domain.audit.AuditRecorder
) {

    /**
     * 포크가 놓일 소유자 이름이다. [forkOwner]가 사용자가 관리하는 조직 이름이면(대소문자 무시) 등록된 조직 이름이고, 아니면 사용자 자신의 로그인 ID이다
     * (v1.6 `findDestination`).
     */
    @Transactional(readOnly = true)
    fun destination(forkOwner: String?, user: User): String {
        val organization = forkOwner?.let { organizations.findByNameIgnoreCase(it) }
        val admin = organization != null && permissions.organizationRole(user.id, organization.id, RoleType.ORG_ADMIN)
        return if (admin) requireNotNull(organization?.name) else requireNotNull(user.loginId)
    }

    /** 사용자가 관리자(ORG_ADMIN)인 조직의 이름이다. 포크 폼의 소유자 선택지이다 (v1.6 `OrganizationUser.findByAdmin`). */
    @Transactional(readOnly = true)
    fun adminOrganizationNames(user: User): List<String> =
        permissions.administeredOrganizations(user.id).mapNotNull { it.name }

    /** 포크 폼이 처음 보여 줄 프로젝트 이름이다. 소유자에게 같은 이름이 있으면 `이름-1`, `이름-2` 순으로 비어 있는 번호를 붙인다 (v1.6 `Project.copy`). */
    @Transactional(readOnly = true)
    fun suggestName(original: Project, destination: String): String = projectService.newProjectName(destination, requireNotNull(original.name))

    /** [destination] 소유자가 [original]을 이미 포크한 프로젝트이다. */
    @Transactional(readOnly = true)
    fun existingForks(original: Project, destination: String): List<Project> = projects.findByOwnerAndOriginalProjectId(destination, requireNotNull(original.id))

    /** [destination] 소유자 아래에서 [name](대소문자 무시)을 쓰고 있는 것이다. 쓰이지 않으면 `null`이다 (v1.6 `Project.exists`). */
    @Transactional(readOnly = true)
    fun nameHolder(destination: String, name: String): dev.yona.domain.project.NameHolder? = names.holder(destination, name)

    /**
     * [original]을 [destination] 소유자 아래로 포크할 때 고를 수 있는 공개 범위이다. 넓은 것부터이고 비어 있지 않다. 원본보다 넓은 것은 고를 수 없다(`decisions.md` D-169. v1.6은 비공개 프로젝트도
     * 공개로 포크했다). 범위가 비어 있는 원본은 접근 판정에서 공개가 아니므로 비공개로만 포크한다. 그룹 공개는 조직만 쓴다.
     */
    @Transactional(readOnly = true)
    fun allowedScopes(original: Project, destination: String): List<ProjectScope> =
        WIDEST_FIRST.dropWhile { it != (original.projectScope ?: ProjectScope.PRIVATE) }.filter { it != ProjectScope.PROTECTED || isOrganization(destination) }

    /** 소유자 이름이 조직 이름이면 `true`이다. 포크 폼이 조직에는 "그룹 내 공개"를 더 보여 준다. */
    @Transactional(readOnly = true)
    fun isOrganization(owner: String): Boolean = organizations.existsByNameIgnoreCase(owner)

    /**
     * 원본을 복제해 포크 프로젝트를 만든다. 원본의 설명, VCS, 메뉴 설정을 물려받고 공개 범위와 이름은 입력을 따른다.
     * 소유자가 조직이면 조직에 연결한다. 만든 사람은 매니저, 사이트 관리자는 SITEMANAGER 역할을 받는다 (v1.6 `Project.create`).
     * v1.6처럼 구독과 방문 기록은 남기지 않는다. 원본과 같은 조직으로 포크하면 원본에 직접 추가한 팀의 권한도 물려받는다(X-44).
     *
     * 코드를 구성원에게만 여는 설정도 물려받는다(D-169).
     *
     * 저장소 복제가 실패하면 예외가 나가고 트랜잭션이 취소되어 프로젝트가 남지 않는다. v1.6은 복제 뒤에 프로젝트를 저장했으므로
     * 같은 결과이다. 복제한 저장소는 트랜잭션이 취소될 때 [RepositoryService.cloneRepository]가 지운다.
     *
     * @throws IllegalArgumentException [scope]가 [allowedScopes]에 없다. 부르는 쪽이 먼저 확인한다
     * @throws dev.yona.domain.project.ProjectNameTakenException 확인한 뒤에 다른 요청이 같은 이름을 차지했다
     * @throws dev.yona.domain.project.ProjectChangedException 그 사이 다른 요청이 받는 조직의 이름을 바꿨다. 또는 다른 작업이 끝나지 않아 시작하지 못했다
     */
    @Transactional
    fun fork(original: Project, destination: String, name: String, scope: ProjectScope, creator: User): Project {
        require(scope in allowedScopes(original, destination)) { "A fork cannot be more visible than the original: $scope" }
        val organization = organizations.findByNameIgnoreCase(destination)
        // 조직은 대소문자를 가리지 않고 찾으므로 등록된 표기로 둔다
        val owner = organization?.name ?: destination
        nameLocks.holdUntilCompletion(owner, name, organization)
        names.holder(owner, name)?.let { throw dev.yona.domain.project.ProjectNameTakenException(owner, name, it) }
        val fork = Project(
            owner = owner, name = name, overview = original.overview, vcs = original.vcs, projectScope = scope,
            organization = organization, originalProject = original, isCodeAccessibleMemberOnly = original.isCodeAccessibleMemberOnly == true
        )
        repositories.cloneRepository(original, fork)
        fork.siteurl = "http://localhost:9000/${fork.name}"
        fork.createdDate = Date()
        // 팀을 지우는 요청과 차례를 맞춘다. 그러지 않으면 없어진 팀의 권한을 복사하거나, 복사한 권한 때문에 팀을 지우지 못한다(I-162). 오래 걸리는 복제가 끝난 뒤, 조직을 가리키는 행을 넣기 전에 잠근다
        // 원본도 포크의 행이 가리키므로 함께 잠기는데, 다른 요청처럼 프로젝트, 조직의 순서여야 한다(I-366)
        projects.lockById(requireNotNull(original.id))
        organization?.id?.let { organizations.lockById(it) }
        projects.save(fork)
        copyMenuSetting(original, fork)
        assignRole(SITE_MANAGER_ID, fork, RoleType.SITEMANAGER)
        assignRole(requireNotNull(creator.id), fork, RoleType.MANAGER)
        teams.forked(original, fork)
        audit.record(dev.yona.domain.audit.auditProject("project.forked", fork, mapOf("original" to "${original.owner}/${original.name}", "originalId" to original.id)))
        return fork
    }

    /** 원본의 메뉴 설정을 복사한다. 원본에 설정이 없으면 모두 켜고, 설정은 있는데 값이 비었으면 화면처럼 꺼진 것으로 본다. */
    private fun copyMenuSetting(original: Project, fork: Project) {
        val source = menuSettings.findFirstByProjectId(requireNotNull(original.id))
        fun on(value: (ProjectMenuSetting) -> Boolean?) = source == null || value(source) == true
        menuSettings.save(
            ProjectMenuSetting(
                project = fork, code = on { it.code }, issue = on { it.issue }, pullRequest = on { it.pullRequest }, review = on { it.review }, milestone = on { it.milestone }, board = on { it.board },
                // 포크는 새 프로젝트이므로 위키를 켠다(원본의 설정을 따르지 않는다, D-61)
                wiki = true
            )
        )
    }

    private fun assignRole(userId: Long, project: Project, roleType: RoleType) {
        projectUsers.save(ProjectUser(user = users.getReferenceById(userId), project = project, role = roles.getReferenceById(roleType.id)))
    }

    private companion object {
        /** 공개 범위를 넓은 것부터 늘어놓은 것이다. */
        val WIDEST_FIRST = listOf(ProjectScope.PUBLIC, ProjectScope.PROTECTED, ProjectScope.PRIVATE)

        /** 사이트 관리자의 사용자 번호이다 (v1.6 `User.SITE_MANAGER_ID`). */
        const val SITE_MANAGER_ID = 1L
    }
}
