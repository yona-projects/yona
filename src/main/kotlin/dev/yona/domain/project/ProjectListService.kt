package dev.yona.domain.project

import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.util.LegacyText
import dev.yona.config.YonaProperties
import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.util.findFirst
import jakarta.persistence.criteria.JoinType
import jakarta.persistence.criteria.Predicate
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.domain.Specification
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 프로젝트 목록과 이름 검색을 담당한다. v1.6 `ProjectApp.createProjectSearchExpressionList`, `getPagingProjects`,
 * `getProjectsToJSON`에 해당한다.
 *
 * ## 검색 조건
 * - 검색어가 있으면 소유자, 이름, 설명 중 하나에 포함되거나(대소문자 무시) 라벨 이름에 포함되는 프로젝트이다.
 * - 보는 사람이 사이트 관리자가 아니고 사이트가 비공개 프로젝트를 목록에 보이지 않게 하면(`displayPrivateRepositories=false`,
 *   기본값) 공개(PUBLIC) 프로젝트만 보인다. 구성원인 비공개 프로젝트도 목록에는 나오지 않는다.
 * - 정렬은 만든 날짜 내림차순이고, 날짜가 같으면 나중에 만든 것(번호가 큰 것)이 앞이다. 날짜만으로 정렬하면 한꺼번에 가져온 프로젝트가 쪽마다 겹치거나 빠진다.
 */
@Service
class ProjectListService(
    private val projects: ProjectRepository,
    private val users: UserRepository,
    private val properties: YonaProperties,
    private val favorites: dev.yona.domain.misc.FavoriteProjectRepository,
    private val accessControl: dev.yona.access.AccessControl,
    private val readConditions: dev.yona.access.ReadConditions,
    private val entityManager: jakarta.persistence.EntityManager
) {

    /** [owner](대소문자 무시)가 소유한 프로젝트 가운데 [viewer]가 읽을 수 있고 목록에 보일 수 있는 것을 최근에 만든 순서로 돌려준다. */
    @Transactional(readOnly = true)
    fun listedByOwner(owner: String, viewer: dev.yona.domain.user.User): List<Project> {
        val readable = readConditions.project(viewer, "p")
        val listed = readConditions.listedProject(viewer, "p")
        return entityManager.createQuery(
            "select p from Project p left join fetch p.organization left join fetch p.originalProject where lower(p.owner) = lower(:owner) and ${readable.clause} and ${listed.clause} order by p.createdDate desc, p.id desc", Project::class.java
        ).setParameter("owner", owner).also { readable.bind(it); listed.bind(it) }.resultList
    }

    /** 쪽 번호는 1부터이다. 한 쪽에 [PAGE_SIZE]개씩 돌려준다. [mine]이 있으면 그 사용자의 [ProjectListTab] 목록이고 비공개 프로젝트도 나온다. */
    @Transactional(readOnly = true)
    fun page(query: String?, labelIds: Set<Long>, pageNum: Int, canSeeAll: Boolean, mine: MyProjects? = null): Page<ProjectListItem> {
        val page = projects.findAll(
            if (mine == null) specification(query, labelIds, canSeeAll) else specification(query, labelIds, true).and(belongsTo(mine)),
            PageRequest.of(dev.yona.util.PageOffsets.index(pageNum - 1, PAGE_SIZE), PAGE_SIZE, NEWEST)
        )
        return page.map { toItem(it) }
    }

    /** 사용자의 [mine] 목록에 든 프로젝트 수이다. */
    @Transactional(readOnly = true)
    fun count(mine: MyProjects): Long = projects.count(belongsTo(mine))

    /**
     * 개인은 소유자가 나인 것, 참여 중은 소유자가 아닌 구성원인 것(사이트 관리자 역할로 들어간 것은 뺀다), 즐겨찾기는 별표한 것 중 지금 읽을 수 있는 것이다. 앞의 둘은 사용자 페이지의
     * 프로젝트 탭과 사이드바의 프로젝트 목록과 기준이 같다.
     * `in (하위 질의)`는 괄호가 두 겹인 SQL이 되어 CUBRID가 값 하나로 읽고 실패하므로 `exists`를 쓴다.
     */
    private fun belongsTo(mine: MyProjects): Specification<Project> = Specification { root, criteriaQuery, cb ->
        val owner = cb.lower(root.get("owner"))
        val login = mine.user.loginId.orEmpty().lowercase()
        val userId = requireNotNull(mine.user.id)
        when (mine.tab) {
            ProjectListTab.PERSONAL -> cb.equal(owner, login)
            ProjectListTab.JOINED -> {
                val sub = requireNotNull(criteriaQuery).subquery(Long::class.java)
                val member = sub.from(ProjectUser::class.java)
                sub.select(cb.literal(1L)).where(
                    cb.equal(member.get<Any>("project"), root), cb.equal(member.get<User>("user").get<Long>("id"), userId),
                    cb.notEqual(member.get<dev.yona.domain.user.Role>("role").get<Long>("id"), RoleType.SITEMANAGER.id)
                )
                cb.and(cb.exists(sub), cb.or(cb.isNull(root.get<String>("owner")), cb.notEqual(owner, login)))
            }
            ProjectListTab.FAVORITES -> {
                // 구성원에서 빠져 읽을 수 없게 된 프로젝트는 개수와 검색에서도 뺀다. 넣으면 검색어를 바꿔 가며 지금의 이름과 설명을 짐작할 수 있다(A-707)
                val readable = favorites.findByUserIdOrderByIdAsc(userId).mapNotNull { it.project }.filter { accessControl.isAllowed(mine.user, it.asResource(), Operation.READ) }.mapNotNull { it.id }
                if (readable.isEmpty()) cb.disjunction() else root.get<Long>("id").`in`(readable)
            }
        }
    }

    /** JSON 응답용 `소유자/이름` 목록이다. 최대 [MAX_FETCH_PROJECTS]개이며, 전체 개수를 함께 돌려준다. */
    @Transactional(readOnly = true)
    fun names(query: String?, canSeeAll: Boolean): Pair<List<String>, Long> {
        val specification = specification(query, emptySet(), canSeeAll)
        val total = projects.count(specification)
        val found = projects.findFirst(specification, NEWEST, MAX_FETCH_PROJECTS)
        return found.map { "${it.owner}/${it.name}" } to total
    }

    private fun specification(query: String?, labelIds: Set<Long>, canSeeAll: Boolean): Specification<Project> =
        Specification { root, criteriaQuery, cb ->
            criteriaQuery?.distinct(true)
            val predicates = mutableListOf<Predicate>()

            if ((query != null && LegacyText.isNotBlank(query))) {
                val pattern = dev.yona.util.LikeEscape.contains(query)
                val labelJoin = root.join<Project, dev.yona.domain.issue.Label>("labels", JoinType.LEFT)
                predicates += cb.or(
                    cb.like(cb.lower(root.get("owner")), pattern, '\\'),
                    cb.like(cb.lower(root.get("name")), pattern, '\\'),
                    cb.like(cb.lower(root.get("overview")), pattern, '\\'),
                    cb.like(cb.lower(labelJoin.get("name")), pattern, '\\')
                )
            }
            if (labelIds.isNotEmpty()) {
                predicates += root.join<Project, dev.yona.domain.issue.Label>("labels", JoinType.INNER).get<Long>("id").`in`(labelIds)
            }
            if (!canSeeAll && !properties.displayPrivateRepositories) {
                predicates += cb.equal(root.get<ProjectScope>("projectScope"), ProjectScope.PUBLIC)
            }
            cb.and(*predicates.toTypedArray())
        }

    private fun toItem(project: Project): ProjectListItem {
        val members = if (project.isPublic()) {
            users.findMembersOfProject(requireNotNull(project.id), RoleType.SITEMANAGER.id)
        } else {
            emptyList()
        }
        return ProjectListItem(
            project = project,
            labels = project.labels.map { ProjectListItem.LabelView(it.id, it.category.orEmpty(), it.name.orEmpty()) },
            members = members
        )
    }

    companion object {
        /** 목록의 쪽 크기이다 (v1.6 `PROJECT_COUNT_PER_PAGE`). */
        const val PAGE_SIZE = 10

        /** JSON 목록에 담는 최대 개수이다 (v1.6 `MAX_FETCH_PROJECTS`). */
        const val MAX_FETCH_PROJECTS = 1000

        private val NEWEST: Sort = Sort.by(Sort.Order.desc("createdDate"), Sort.Order.desc("id"))
    }
}

/** 내 프로젝트 목록의 종류이다(A-685). [param]은 주소의 `tab` 값이다. */
enum class ProjectListTab(val param: String) {
    PERSONAL("personal"), JOINED("joined"), FAVORITES("favorites")
}

/** [user]의 [tab] 목록이다. */
data class MyProjects(val user: User, val tab: ProjectListTab)

/**
 * 목록의 한 항목이다. 템플릿은 트랜잭션 밖에서 그려지므로 지연 로딩이 필요한 값(라벨, 구성원)은 미리 읽어 담는다.
 *
 * @property members 공개 프로젝트의 구성원(이름 순). 공개가 아니면 비어 있다
 */
data class ProjectListItem(val project: Project, val labels: List<LabelView>, val members: List<User>) {

    /** 목록에 보이는 라벨이다. */
    data class LabelView(val id: Long?, val category: String, val name: String)
}
