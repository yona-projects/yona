package dev.yona.domain.project

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

/** 프로젝트의 저장소가 있는 자리를 정하는 값이다. */
data class ProjectPlace(val id: Long, val owner: String?, val name: String?, val vcs: String?)

/** 프로젝트 저장소이다. */
interface ProjectRepository : JpaRepository<Project, Long>, JpaSpecificationExecutor<Project> {

    /** 이름이 [name]인 프로젝트의 소유자이다. 대소문자를 구별하지 않는다. */
    @Query("select p.owner from Project p where lower(p.name) = lower(:name)")
    fun findOwnersByName(name: String): List<String?>

    /** 이전 이름이 [name]이던 프로젝트의 이전 소유자이다. 대소문자를 구별하지 않는다. */
    @Query("select p.previousOwnerLoginId from Project p where lower(p.previousName) = lower(:name)")
    fun findPreviousOwnersByName(name: String): List<String?>

    /**
     * 프로젝트 행을 잠근다. 값은 바꾸지 않는 갱신문이라 모든 DB에서 커밋이나 롤백까지 같은 행을 갱신하는 다른 트랜잭션이 기다리며,
     * 번호를 매기는 순서를 맞추는 데 쓴다. 엔티티를 읽지 않고 잠그기만 하면 되어 조회 대신 갱신문을 쓴다.
     */
    @Modifying(flushAutomatically = true)
    @Query("update Project p set p.name = p.name where p.id = :id")
    fun lockById(id: Long): Int

    /** 라벨을 붙인 프로젝트의 수이다 (v1.6 `label.projects.size()`). */
    fun countByLabelsId(labelId: Long): Long

    /** 조직에 속한 프로젝트이다 (v1.6 `organization.projects`). */
    fun findByOrganizationId(organizationId: Long): List<Project>

    /** 이 프로젝트를 원본으로 둔 포크를 조회한다 (v1.6 `Project.forkingProjects`). */
    fun findByOriginalProjectId(originalProjectId: Long): List<Project>


    /** 소유자(대소문자 구별)가 [originalProjectId]를 포크한 프로젝트이다 (v1.6 `Project.findByOwnerAndOriginalProject`, `eq`).*/
    fun findByOwnerAndOriginalProjectId(owner: String, originalProjectId: Long): List<Project>

    /** 소유자가 만든 프로젝트 중 공개 범위가 [scope]인 것을 만든 날짜 내림차순으로 조회한다 (v1.6 `Project.findProjectsCreatedByUserAndScope`). */
    fun findByOwnerIgnoreCaseAndProjectScopeOrderByCreatedDateDesc(owner: String, scope: dev.yona.domain.enumeration.ProjectScope): List<Project>

    /** 같은 소유자에 같은 이름의 프로젝트가 있는지 확인한다 (v1.6 `Project.exists`, `ieq` 두 번). */
    fun existsByOwnerIgnoreCaseAndNameIgnoreCase(owner: String, name: String): Boolean

    /** [ids]의 프로젝트가 지금 있는 자리이다. 읽어 둔 엔티티가 아니라 데이터베이스의 값이고, 없는 프로젝트는 빠진다. */
    @Query("select new dev.yona.domain.project.ProjectPlace(p.id, p.owner, p.name, p.vcs) from Project p where p.id in :ids")
    fun findPlaces(ids: Collection<Long>): List<ProjectPlace>

    /** 소유자와 이름이 모두 일치하는 프로젝트를 대소문자 구별 없이 조회한다 (v1.6의 `ieq`). */
    fun findByOwnerIgnoreCaseAndNameIgnoreCase(owner: String, name: String): Project?

    /** 지정한 이전 소유자와 이전 이름이 남아 있는 프로젝트를 최근에 바뀐 순으로 조회한다. */
    fun findByPreviousOwnerLoginIdIgnoreCaseAndPreviousNameIgnoreCaseOrderByPreviousNameChangedTimeDesc(
        previousOwnerLoginId: String, previousName: String
    ): List<Project>

    /** 사용자가 구성원으로 등록된 프로젝트이다 (v1.6 `Project.findProjectsByMember`). 같은 프로젝트가 여러 번 나올 수 있다. */
    @org.springframework.data.jpa.repository.Query("select pu.project from ProjectUser pu where pu.user.id = :userId order by pu.id")
    fun findProjectsByMember(userId: Long): List<Project>
}

/** 프로젝트 구성원 저장소이다. */
interface ProjectUserRepository : JpaRepository<ProjectUser, Long> {

    /** 사용자가 프로젝트에 속해 있는지 확인한다. 역할은 보지 않는다 (v1.6 `ProjectUser.isMember`). */
    fun existsByUserIdAndProjectId(userId: Long, projectId: Long): Boolean

    /** 사용자가 프로젝트에서 지정한 역할인지 확인한다 (v1.6 `ProjectUser.isManager`는 역할 MANAGER). */
    fun existsByUserIdAndProjectIdAndRoleId(userId: Long, projectId: Long, roleId: Long): Boolean

    /** 사용자가 프로젝트에서 가진 역할(매니저 또는 멤버) 행을 조회한다 (v1.6 `Role.findRoleByIds`). */
    fun findFirstByUserIdAndProjectId(userId: Long, projectId: Long): ProjectUser?

    /**
     * 사용자의 프로젝트 소속 행 중 사이트 관리자 역할이 아닌 것을 찾는다 (v1.6 `ProjectUser.findByIds`).
     * 사이트 관리자는 모든 프로젝트에 별도 행이 있으므로 구성원 처리에서는 제외한다.
     */
    fun findFirstByUserIdAndProjectIdAndRoleIdNot(userId: Long, projectId: Long, excludedRoleId: Long): ProjectUser?

    /**
     * 사용자의 프로젝트 소속 행을 역할과 상관없이 모두 잠그며 읽는다. 잠그는 조회는 트랜잭션이 이미 본 상태가 아니라 마지막으로 커밋된 상태를 보므로, MariaDB의 기본
     * 격리 수준에서도 다른 요청이 방금 넣은 행이 보인다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select pu from ProjectUser pu where pu.user.id = :userId and pu.project.id = :projectId order by pu.id")
    fun findAllForUpdate(userId: Long, projectId: Long): List<ProjectUser>

    /** 프로젝트의 모든 소속 행을 역할과 상관없이 조회한다. */
    @org.springframework.data.jpa.repository.Query("select pu from ProjectUser pu join fetch pu.user where pu.project.id = :projectId")
    fun findMembersIncludingSiteManager(projectId: Long): List<ProjectUser>

    /** 프로젝트 구성원 행을 사이트 관리자 역할을 빼고 사용자 이름 오름차순으로 조회한다 (v1.6 `ProjectUser.findMemberListByProject`). */
    @org.springframework.data.jpa.repository.Query(
        "select pu from ProjectUser pu join fetch pu.user u join fetch pu.role r " +
            "where pu.project.id = :projectId and r.id <> :excludedRoleId order by u.name asc"
    )
    fun findMembers(projectId: Long, excludedRoleId: Long): List<ProjectUser>
}

/** 조직 저장소이다. */
interface OrganizationRepository : JpaRepository<Organization, Long> {

    /** 이름으로 조직을 조회한다 (v1.6 `Organization.findByName`). */
    fun findByNameIgnoreCase(name: String): Organization?

    /** 소문자로 바꾼 이름이 [names]에 있는 조직을 조회한다. */
    @Query("select o from Organization o where lower(o.name) in :names")
    fun findAllByLowerNames(names: Collection<String>): List<Organization>

    /** 조직의 지금 이름이다. 읽어 둔 엔티티가 아니라 데이터베이스의 값이고, 없는 조직이면 `null`이다. */
    @Query("select o.name from Organization o where o.id = :id")
    fun findNameById(id: Long): String?

    /** 대소문자를 가리지 않고 [name]과 같은 조직의 이름을 등록된 표기로 돌려준다. 읽어 둔 엔티티가 아니라 데이터베이스의 값이다. */
    @Query("select o.name from Organization o where lower(o.name) = lower(:name)")
    fun findNamesIgnoreCase(name: String): List<String>

    /** 같은 이름의 조직이 있는지 확인한다 (v1.6 `Organization.isNameExist`). */
    fun existsByNameIgnoreCase(name: String): Boolean

    /** 조직 행을 커밋이나 롤백까지 잠근다. 값은 바꾸지 않는다([ProjectRepository.lockById]와 같다). 구성원을 바꾸는 순서를 맞추는 데 쓴다. */
    @Modifying(flushAutomatically = true)
    @Query("update Organization o set o.name = o.name where o.id = :id")
    fun lockById(id: Long): Int

    /**
     * 이름에 [name]이나 설명에 [descr]이 들어 있는 조직을 최신순으로 쪽 단위로 조회한다 (v1.6 `Organization.findByNameLike`). `_`와 `%`도 글자 그대로 찾는다.
     * v1.6은 이스케이프하지 않아 와일드카드로 동작했다.
     * v1.6의 운영 DB(MariaDB)는 `like`가 대소문자를 구별하지 않으므로 같게 대소문자를 무시한다.
     */
    @org.springframework.data.jpa.repository.Query(
        value = "select o from Organization o where lower(o.name) like lower(concat('%', :#{T(dev.yona.util.LikeEscape).escape(#name)}, '%')) escape '\\' or lower(o.descr) like lower(concat('%', :#{T(dev.yona.util.LikeEscape).escape(#descr)}, '%')) escape '\\' order by o.id desc",
        countQuery = "select count(o) from Organization o where lower(o.name) like lower(concat('%', :#{T(dev.yona.util.LikeEscape).escape(#name)}, '%')) escape '\\' or lower(o.descr) like lower(concat('%', :#{T(dev.yona.util.LikeEscape).escape(#descr)}, '%')) escape '\\'"
    )
    fun findByNameContainingIgnoreCaseOrDescrContainingIgnoreCaseOrderByIdDesc(
        @org.springframework.data.repository.query.Param("name") name: String,
        @org.springframework.data.repository.query.Param("descr") descr: String, pageable: org.springframework.data.domain.Pageable
    ): org.springframework.data.domain.Page<Organization>
}

/** 프로젝트 이전 요청 저장소이다. */
interface ProjectTransferRepository : JpaRepository<ProjectTransfer, Long> {

    /** 같은 프로젝트, 보낸 사람, 받는 곳의 이전 요청을 찾는다 (v1.6 `ProjectTransfer.deleteExisting`, `requestNewTransfer`). */
    fun findByProjectIdAndSenderIdAndDestination(projectId: Long, senderId: Long, destination: String): List<ProjectTransfer>

    /** 프로젝트의 이전 요청을 보낸 사람과 받는 곳에 관계없이 모두 찾는다. */
    fun findByProjectId(projectId: Long): List<ProjectTransfer>

    /** [confirmKey]가 아직 이 요청의 열쇠이면 `true`이다. 읽어 둔 엔티티가 아니라 데이터베이스를 본다. */
    fun existsByIdAndConfirmKey(id: Long, confirmKey: String): Boolean
}

/** 프로젝트 메뉴 설정 저장소이다. */
interface ProjectMenuSettingRepository : JpaRepository<ProjectMenuSetting, Long> {

    /** 프로젝트의 메뉴 설정을 조회한다. 프로젝트마다 하나가 있다. */
    fun findFirstByProjectId(projectId: Long): ProjectMenuSetting?

    /** 여러 프로젝트의 메뉴 설정을 한 번에 조회한다. */
    fun findByProjectIdIn(projectIds: Collection<Long>): List<ProjectMenuSetting>
}

/** 최근 방문한 프로젝트 저장소이다. */
interface RecentProjectRepository : JpaRepository<RecentProject, Long> {

    /** 사용자의 방문 기록을 최근 순으로 조회한다 (v1.6 `RecentProject.getRecentProjects`). */
    fun findByUserIdOrderByIdDesc(userId: Long): List<RecentProject>

    /** 사용자가 같은 프로젝트를 방문한 기록을 조회한다. */
    fun findByUserIdAndProjectId(userId: Long, projectId: Long): List<RecentProject>

    /** 사용자의 방문 기록 개수이다. */
    fun countByUserId(userId: Long): Long

    /** 사용자의 최근 방문 기록을 모두 지운다 (v1.6 `RecentProject.deleteAll`). */
    fun deleteByUserId(userId: Long)
}

/** 제목 머리말 키워드 저장소이다. */
interface TitleHeadRepository : JpaRepository<TitleHead, Long> {

    /** 프로젝트의 키워드를 찾는다 (v1.6 `TitleHead.findByHeadKeyword`). */
    fun findFirstByProjectIdAndHeadKeyword(projectId: Long, headKeyword: String): TitleHead?

    /** 프로젝트에서 키워드에 [query]가 들어 있는(대소문자 무시) 것을 찾는다 (v1.6 `TitleHead.findByProject`). */
    @org.springframework.data.jpa.repository.Query(
        "select t from TitleHead t where t.project.id = :projectId and lower(t.headKeyword) like lower(concat('%', :#{T(dev.yona.util.LikeEscape).escape(#query)}, '%')) escape '\\' order by t.id"
    )
    fun search(projectId: Long, query: String): List<TitleHead>
}

/** 최근 푸시된 브랜치 저장소이다. */
interface PushedBranchRepository : JpaRepository<PushedBranch, Long> {

    /** 프로젝트에서 이름이 [name]인 푸시 기록이다 (v1.6 `PushedBranch.find.where().eq("project").eq("name")`). 데이터베이스의 정렬 규칙이 대소문자를 무시해도 이름이 그대로 같은 것만 돌려준다. */
    fun findFirstByProjectIdAndName(projectId: Long, name: String): PushedBranch? = findByProjectIdAndNameOrderById(projectId, name).firstOrNull { it.name == name }

    /** [findFirstByProjectIdAndName]의 질의이다. 이름의 대소문자까지 같은지는 확인하지 않는다. */
    fun findByProjectIdAndNameOrderById(projectId: Long, name: String): List<PushedBranch>

    /** 프로젝트에서 [since] 이후에 푸시한 기록이다 (v1.6 `Project.getRecentlyPushedBranches`). */
    fun findByProjectIdAndPushedDateAfter(projectId: Long, since: java.util.Date): List<PushedBranch>

    /** 프로젝트의 푸시 기록을 최근 순으로 조회한다. */
    fun findByProjectIdOrderByPushedDateDesc(projectId: Long): List<PushedBranch>
}
