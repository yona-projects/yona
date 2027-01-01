package dev.yona.domain.team

import dev.yona.domain.enumeration.EnumNameConverter
import dev.yona.domain.project.Organization
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import jakarta.persistence.Column
import jakarta.persistence.Converter
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.hibernate.annotations.DynamicUpdate
import java.util.Date

/**
 * 팀이 프로젝트에 가진 권한이다(X-44, `decisions.md` D-84). 약한 것부터 적으며 뒤의 것은 앞의 것이 하는 일을 모두 한다.
 *
 * - [READ]: 읽기. 비공개 프로젝트를 보고 이슈와 댓글을 쓴다
 * - [WRITE]: 쓰기. 프로젝트 구성원과 같다
 * - [ADMIN]: 관리. 프로젝트 관리자와 같다
 */
enum class TeamPermission { READ, WRITE, ADMIN }

/** 팀 안의 역할이다. [MAINTAINER]는 팀의 구성원과 설정을 관리하는 담당자이다. 프로젝트에 가진 권한과는 관계가 없다. */
enum class TeamRole { MEMBER, MAINTAINER }

@Converter(autoApply = true) class TeamPermissionConverter : EnumNameConverter<TeamPermission>(TeamPermission::class.java)
@Converter(autoApply = true) class TeamRoleConverter : EnumNameConverter<TeamRole>(TeamRole::class.java)

/**
 * 조직 구성원을 묶은 팀이다(추가 개발 항목 X-44, `decisions.md` D-84). 이름은 같은 조직의 팀과 프로젝트를 통틀어 하나뿐이고 대소문자를 구분하지 않는다([dev.yona.domain.project.OwnedNames]).
 *
 * @property allProjectsPermission 조직의 모든 프로젝트에 가진 권한이다. 비어 있으면 [TeamProject]로 추가한 프로젝트에만 권한이 있다
 * @property notificationsEnabled 팀을 멘션했을 때 구성원에게 알릴지이다
 */
@Entity
@DynamicUpdate // 바뀐 열만 쓴다. 겹친 요청이 바꾼 다른 열을 되돌리지 않는다
@Table(name = "team", uniqueConstraints = [UniqueConstraint(name = "uq_team_organization_name", columnNames = ["organization_id", "name"])])
class Team(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    @ManyToOne @JoinColumn(name = "organization_id")
    var organization: Organization? = null,
    var name: String? = null,
    var description: String? = null,
    @Column(name = "all_projects_permission", length = 10)
    var allProjectsPermission: TeamPermission? = null,
    @Column(name = "notifications_enabled", nullable = false)
    var notificationsEnabled: Boolean = true,
    @Column(name = "created_date")
    var createdDate: Date? = null
) {
    /** 팀을 가리키는 글자 `조직/팀`이다. 멘션과 리뷰 요청의 이력이 쓴다. 로그인 ID에는 `/`가 없어 사람과 섞이지 않는다. */
    val path: String get() = "${organization?.name}/$name"
}

/** 팀 구성원이다. 팀이 속한 조직의 구성원만 들어간다. */
@Entity
@Table(
    name = "team_user",
    indexes = [Index(name = "ix_team_user_user", columnList = "user_id")],
    uniqueConstraints = [UniqueConstraint(name = "uq_team_user_team_user", columnNames = ["team_id", "user_id"])]
)
class TeamUser(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    @ManyToOne @JoinColumn(name = "team_id")
    var team: Team? = null,
    @ManyToOne @JoinColumn(name = "user_id")
    var user: User? = null,
    @Column(length = 10, nullable = false)
    var role: TeamRole = TeamRole.MEMBER,
    @Column(name = "created_date")
    var createdDate: Date? = null
)

/** 팀이 프로젝트 하나에 가진 권한이다. 프로젝트의 조직은 팀의 조직과 같다. */
@Entity
@Table(
    name = "team_project",
    indexes = [Index(name = "ix_team_project_project", columnList = "project_id")],
    uniqueConstraints = [UniqueConstraint(name = "uq_team_project_team_project", columnNames = ["team_id", "project_id"])]
)
class TeamProject(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    @ManyToOne @JoinColumn(name = "team_id")
    var team: Team? = null,
    @ManyToOne @JoinColumn(name = "project_id")
    var project: Project? = null,
    @Column(length = 10, nullable = false)
    var permission: TeamPermission = TeamPermission.READ,
    @Column(name = "created_date")
    var createdDate: Date? = null
)
