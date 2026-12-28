package dev.yona.domain.project

import dev.yona.security.SessionPermissions
import dev.yona.config.YonaProperties
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.user.LoginIdRules
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.domain.user.SiteAdminRepository
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * 조직의 생성과 조회이다. v1.6 `models.Organization`, `OrganizationApp`의 생성, 목록에 해당한다.
 */
@Service
@Transactional
class OrganizationService(
    private val organizations: OrganizationRepository,
    private val organizationUsers: OrganizationUserRepository,
    private val projects: ProjectRepository,
    private val projectUsers: ProjectUserRepository,
    private val users: UserRepository,
    private val roles: RoleRepository,
    private val permissions: SessionPermissions,
    private val properties: YonaProperties,
    private val audit: dev.yona.domain.audit.AuditRecorder,
    private val entityManager: jakarta.persistence.EntityManager
) {

    /** 조직 이름 검증에서 걸린 이유이다. [messageKey]는 사용자에게 보여 줄 메시지 키이다. */
    enum class NameError(val messageKey: String) {
        REQUIRED("error.required"),
        FORMAT("user.wrongloginId.alert"),
        RESERVED("validation.reservedWord"),
        DUPLICATE("organization.name.duplicate")
    }

    /** 이름으로 조직을 찾는다. 대소문자를 구별하지 않는다 (v1.6 `Organization.findByName`). */
    @Transactional(readOnly = true)
    fun findByName(name: String): Organization? = organizations.findByNameIgnoreCase(name)

    /**
     * 새 조직 이름을 검증한다. 형식 -> 예약어 -> 중복(사용자 로그인 ID 또는 다른 조직) 순서이다.
     * 첫 번째로 걸린 이유를 돌려주고, 통과하면 `null`이다. 오류 안내는 첫 번째 이유 하나만 보여 준다.
     */
    @Transactional(readOnly = true)
    fun validateNewName(name: String?): NameError? {
        if (name.isNullOrEmpty()) return NameError.REQUIRED
        if (!LoginIdRules.isValidFormat(name)) return NameError.FORMAT
        if (LoginIdRules.isReserved(name)) return NameError.RESERVED
        if (users.existsByLoginIdIgnoreCase(name) || organizations.existsByNameIgnoreCase(name)) return NameError.DUPLICATE
        return null
    }

    /** 조직을 만들고 만든 사람을 조직 관리자로 등록한다 (v1.6 `newOrganization`, `User.createOrganization`). */
    fun create(name: String, descr: String?, creator: User): Organization {
        val organization = organizations.save(Organization(name = name, descr = descr, created = Date()))
        organizationUsers.save(
            OrganizationUser(user = creator, organization = organization, role = roles.getReferenceById(RoleType.ORG_ADMIN.id))
        )
        audit.record(dev.yona.domain.audit.auditOrganization("org.created", organization))
        return organization
    }

    /** 이름이나 설명에 [query]가 들어 있는 조직을 최신순으로 한 쪽(30개) 조회한다. [pageNum]은 1부터이다. */
    @Transactional(readOnly = true)
    fun search(query: String, pageNum: Int): Page<Organization> =
        organizations.findByNameContainingIgnoreCaseOrDescrContainingIgnoreCaseOrderByIdDesc(query, query, PageRequest.of(dev.yona.util.PageOffsets.index(pageNum - 1, PAGE_SIZE), PAGE_SIZE))

    /**
     * 프로젝트마다 붙은 라벨을 돌려준다. 라벨은 지연 로딩 연관이라 `open-in-view`가 꺼진 운영에서는 트랜잭션 밖(템플릿)에서
     * `project.labels`를 읽을 수 없으므로, 화면은 이 메서드의 결과를 쓴다. 키는 프로젝트 번호이다.
     */
    @Transactional(readOnly = true)
    fun labelsOf(list: List<Project>): Map<Long, List<ProjectListItem.LabelView>> =
        projects.findAllById(list.mapNotNull { it.id }).associate { project ->
            requireNotNull(project.id) to project.labels.map { ProjectListItem.LabelView(it.id, it.category.orEmpty(), it.name.orEmpty()) }
        }

    /**
     * [viewer]가 볼 수 있는 조직 프로젝트를 이름순으로 돌려준다 (v1.6 `Organization.getVisibleProjects`).
     *
     * - 조직 관리자와 사이트 관리자는 모두 본다.
     * - 조직 구성원은 비공개가 아닌 프로젝트와 자신이 구성원인 프로젝트를 본다.
     * - 그 밖의 사람은 사이트가 목록을 숨기지 않을 때만, 공개 프로젝트(게스트 제외)와 자신이 구성원인 프로젝트를 본다.
     */
    @Transactional(readOnly = true)
    fun visibleProjects(organization: Organization, viewer: User?): List<Project> {
        val (where, parameters) = visible(organization, viewer) ?: return emptyList()
        return entityManager.createQuery("select p from Project p where $where", Project::class.java)
            .also { query -> parameters.forEach { (name, value) -> query.setParameter(name, value) } }.resultList.sortedBy { it.name.orEmpty().lowercase() }
    }

    /** [visibleProjects]가 돌려줄 프로젝트의 수이다. 프로젝트를 읽지 않고 센다. */
    @Transactional(readOnly = true)
    fun countVisibleProjects(organization: Organization, viewer: User?): Long {
        val (where, parameters) = visible(organization, viewer) ?: return 0
        return entityManager.createQuery("select count(p) from Project p where $where", java.lang.Long::class.java)
            .also { query -> parameters.forEach { (name, value) -> query.setParameter(name, value) } }.singleResult.toLong()
    }

    /** [visibleProjects]의 조건절과 매개변수이다. 아무것도 보이지 않으면 `null`이다. */
    private fun visible(organization: Organization, viewer: User?): Pair<String, Map<String, Any>>? {
        val orgId = requireNotNull(organization.id)
        val userId = viewer?.id
        val parameters = linkedMapOf<String, Any>("org" to orgId)
        fun projectMember(): String { parameters["user"] = requireNotNull(userId); return "exists (select 1 from ProjectUser pu where pu.project.id = p.id and pu.user.id = :user)" }
        val condition = when {
            userId != null && (organizationUsers.existsByOrganizationIdAndUserIdAndRoleId(orgId, userId, RoleType.ORG_ADMIN.id) || permissions.siteManager(userId)) -> null
            userId != null && organizationUsers.existsByOrganizationIdAndUserIdAndRoleId(orgId, userId, RoleType.ORG_MEMBER.id) ->
                "p.projectScope is null or p.projectScope <> :scope or ${projectMember()}".also { parameters["scope"] = ProjectScope.PRIVATE }
            properties.hideProjectListing -> return null
            userId == null -> "p.projectScope = :scope".also { parameters["scope"] = ProjectScope.PUBLIC }
            viewer.isGuest == true -> projectMember()
            else -> "p.projectScope = :scope or ${projectMember()}".also { parameters["scope"] = ProjectScope.PUBLIC }
        }
        return ("p.organization.id = :org" + condition?.let { " and ($it)" }.orEmpty()) to parameters
    }

    companion object {
        /** 조직 목록의 쪽 크기이다 (v1.6 `findPagingList(30)`). */
        const val PAGE_SIZE = 30
    }
}
