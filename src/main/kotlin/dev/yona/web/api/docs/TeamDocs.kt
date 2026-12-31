package dev.yona.web.api.docs

import io.swagger.v3.oas.annotations.media.Schema

@Schema(description = "조직의 팀")
class TeamDetail(
    @get:Schema(description = "팀 이름") val name: String,
    @get:Schema(description = "팀을 가리키는 글자. 멘션(`@조직/팀`)과 리뷰 요청에 쓴다", example = "acme/design") val path: String,
    @get:Schema(description = "설명", nullable = true) val description: String?,
    @get:Schema(description = "조직 이름") val organization: String,
    @get:Schema(description = "구성원 수") val memberCount: Int,
    @get:Schema(description = "직접 추가한 프로젝트 가운데 토큰 주인이 읽을 수 있고 토큰의 범위(`read:repo`, 공개 프로젝트는 `public_repo`)가 닿는 것의 수") val projectCount: Int,
    @get:Schema(description = "조직의 모든 프로젝트에 가진 권한. 없으면 `null`", allowableValues = ["read", "write", "admin"], nullable = true) val allProjectsPermission: String?,
    @get:Schema(description = "팀을 멘션하면 구성원에게 알리는지") val notificationsEnabled: Boolean,
    @get:Schema(description = "만든 시각", nullable = true) val createdAt: String?,
    @get:Schema(description = "토큰 주인의 팀 안의 역할. 팀에 있을 때만 있다", allowableValues = ["member", "maintainer"]) val role: String? = null
)

@Schema(description = "팀 한 건 응답")
class TeamResult(val result: TeamDetail)

@Schema(description = "팀 목록 응답")
class TeamListResult(@get:Schema(description = "이름 순서의 팀") val result: List<TeamDetail>)

@Schema(description = "팀 만들기 요청. 만든 사람이 담당자가 된다")
class TeamCreateRequest(
    @get:Schema(description = "팀 이름. 한글, 영문, 숫자와 `-`, `_`, `.`만 쓰고 공백은 쓸 수 없다. 같은 조직의 다른 팀이나 프로젝트와 겹치면 409", requiredMode = Schema.RequiredMode.REQUIRED) val name: String,
    @get:Schema(description = "설명(255자까지)") val description: String? = null,
    @get:Schema(description = "팀을 멘션하면 구성원에게 알리는지. 생략하면 알린다") val notificationsEnabled: Boolean? = null
)

@Schema(description = "팀 수정 요청. 보낸 항목만 바꾼다")
class TeamPatchRequest(
    @get:Schema(description = "새 이름") val name: String? = null,
    @get:Schema(description = "새 설명. `null`이면 비운다", nullable = true) val description: String? = null,
    @get:Schema(description = "팀을 멘션하면 구성원에게 알리는지") val notificationsEnabled: Boolean? = null,
    @get:Schema(description = "조직의 모든 프로젝트에 가질 권한. `null`이면 거둔다. 조직 관리자만 바꾼다", allowableValues = ["read", "write", "admin"], nullable = true) val allProjectsPermission: String? = null
)

@Schema(description = "팀 구성원")
class TeamMemberDetail(val loginId: String, val name: String?, @get:Schema(description = "팀 안의 역할", allowableValues = ["member", "maintainer"]) val role: String)

@Schema(description = "팀 구성원 한 명 응답")
class TeamMemberResult(val result: TeamMemberDetail)

@Schema(description = "팀 구성원 목록 응답")
class TeamMemberListResult(@get:Schema(description = "담당자가 먼저이고 그다음은 이름 순서이다") val result: List<TeamMemberDetail>)

@Schema(description = "팀 구성원 넣기 요청. 본문을 생략할 수 있다")
class TeamMemberRequest(@get:Schema(description = "팀 안의 역할. 생략하면 새로 넣는 사람은 `member`이고 이미 있는 사람은 그대로 둔다", allowableValues = ["member", "maintainer"]) val role: String? = null)

@Schema(description = "팀이 직접 권한을 가진 프로젝트")
class TeamProjectDetail(
    @get:Schema(description = "프로젝트의 소유자(조직)") val owner: String, @get:Schema(description = "프로젝트 이름") val name: String,
    @get:Schema(description = "권한", allowableValues = ["read", "write", "admin"]) val permission: String
)

@Schema(description = "팀의 프로젝트 권한 한 건 응답")
class TeamProjectResult(val result: TeamProjectDetail)

@Schema(description = "팀의 프로젝트 목록 응답")
class TeamProjectListResult(@get:Schema(description = "토큰 주인이 읽을 수 있는 프로젝트") val result: List<TeamProjectDetail>)

@Schema(description = "팀의 프로젝트 권한 요청")
class TeamProjectRequest(@get:Schema(description = "권한", allowableValues = ["read", "write", "admin"], requiredMode = Schema.RequiredMode.REQUIRED) val permission: String)

@Schema(description = "프로젝트에 들어온 팀")
class ProjectTeamDetail(
    @get:Schema(description = "팀 이름") val name: String, @get:Schema(description = "`조직/팀`") val path: String, @get:Schema(description = "설명", nullable = true) val description: String?, @get:Schema(description = "구성원 수") val memberCount: Int,
    @get:Schema(description = "팀으로 얻는 권한. 아래 둘 가운데 높은 쪽이다. 사람이 조직 구성원 등으로 이미 가진 권한은 이보다 높을 수 있고 줄지 않는다", allowableValues = ["read", "write", "admin"]) val permission: String,
    @get:Schema(description = "이 프로젝트에 직접 추가한 권한. 없으면 `null`", allowableValues = ["read", "write", "admin"], nullable = true) val direct: String?,
    @get:Schema(description = "조직의 모든 프로젝트에 가진 권한. 없으면 `null`", allowableValues = ["read", "write", "admin"], nullable = true) val allProjects: String?
)

@Schema(description = "프로젝트에 들어온 팀 목록 응답")
class ProjectTeamListResult(val result: List<ProjectTeamDetail>)

@Schema(description = "팀을 가리키는 값")
class TeamSummaryDoc(val name: String, @get:Schema(description = "`조직/팀`") val path: String, @get:Schema(description = "조직 이름") val organization: String)

@Schema(description = "리뷰를 요청할 수 있는 사람과 팀")
class ReviewerCandidateList(
    @get:Schema(description = "사람(최대 100명)") val users: List<UserSummary>, @get:Schema(description = "팀. 팀을 볼 수 없는 사람에게는 비어 있다") val teams: List<TeamSummaryDoc>
)
