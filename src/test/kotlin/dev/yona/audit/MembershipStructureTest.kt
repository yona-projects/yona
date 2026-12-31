package dev.yona.audit

import dev.yona.support.AppSources
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals

/**
 * 구성원인지와 이름이 쓰이고 있는지를 정해진 곳에서만 묻는지 소스를 훑어 검증한다(X-44, `yona-v2-wiki/architecture/team-stage-0.md`). 접근 판정이 `project_user`와 `organization_user`를 직접
 * 읽으면 팀이나 상위 조직으로 얻은 권한이 그곳에서만 빠진다.
 *
 * 등록된 구성원을 다루는 파일은 직접 읽어도 된다. 한 파일에 판정과 등록이 섞일 수 있으므로 파일마다 부르는 함수와 질의의 수까지 적고, 적어 두고 쓰지 않는 것도 틀린 것으로 본다. 새 파일이
 * 걸리면 접근을 판정하는 것인지 먼저 보고, 그렇다면 [dev.yona.security.SessionPermissions], [dev.yona.access.MembershipConditions], [dev.yona.access.MembershipReader]를 쓴다.
 */
class MembershipStructureTest {

    private val sources = AppSources.files(File("src/main/kotlin"), "kt")

    /** 파일마다 [calls]의 첫 묶음(함수 이름)과 [queries]의 수를 모은다. */
    private fun uses(calls: Regex, queries: Regex): Map<String, Set<String>> = sources.associate { file ->
        val text = file.readLines().filterNot { line -> line.trimStart().let { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") || it.startsWith("import ") } }.joinToString("\n")
        val count = queries.findAll(text).count()
        file.nameWithoutExtension to calls.findAll(text).map { it.groupValues[1] }.toSet() + if (count > 0) setOf("질의 $count") else emptySet()
    }.filterValues { it.isNotEmpty() }.toSortedMap()

    @Test
    fun `프로젝트의 구성원 표는 등록된 구성원을 다루는 곳과 판정하는 한곳만 읽는다`() {
        assertEquals(
            sortedMapOf(
                "ExternalProjectMemberApiController" to setOf("findFirstByUserIdAndProjectIdAndRoleIdNot"),
                "ExternalProjectService" to setOf("save"),
                "ForkService" to setOf("save"),
                "IssueSharerService" to setOf("findMembers"),
                "MembershipConditions" to setOf("질의 4"),
                "MembershipReader" to setOf("질의 2"),
                "MentionService" to setOf("findMembers"),
                "MigrationService" to setOf("findMembers"),
                "NotificationReceivers" to setOf("findMembers"),
                "ProjectCreateService" to setOf("save"),
                "ProjectImportService" to setOf("save"),
                "ProjectMemberService" to setOf("deleteAll", "findAllForUpdate", "findFirstByUserIdAndProjectIdAndRoleIdNot", "findMembers", "findMembersIncludingSiteManager", "save"),
                "ProjectRepositories" to setOf("질의 3"),
                "SearchService" to setOf("질의 1"),
                "SessionPermissions" to setOf("existsByUserIdAndProjectId", "existsByUserIdAndProjectIdAndRoleId"),
                "SiteMailService" to setOf("findMembers"),
                "SiteUserService" to setOf("질의 3"),
                "UserPageAssembler" to setOf("findMembers"),
                "UserRepository" to setOf("질의 3")
            ),
            uses(Regex("""\bprojectUsers\.(\w+)\("""), Regex("""\bfrom ProjectUser\b|\bProjectUser::class"""))
        )
    }

    @Test
    fun `조직의 구성원 표는 등록된 구성원을 다루는 곳과 판정하는 한곳만 읽는다`() {
        assertEquals(
            sortedMapOf(
                "ExternalOrganizationApiController" to setOf("findByUserId", "findFirstByOrganizationIdAndUserId"),
                "MembershipConditions" to setOf("질의 3"),
                "MembershipReader" to setOf("질의 3"),
                "MentionService" to setOf("findMembers"),
                "OAuthAuthorization" to setOf("질의 2"),
                "OAuthOrgPolicy" to setOf("findByUserId"),
                "OrganizationManagementService" to setOf("deleteAll", "existsByOrganizationIdAndUserId", "findByRoleForUpdate", "findByUserForUpdate", "findMembers", "save"),
                "OrganizationService" to setOf("save"),
                "OrganizationUserRepository" to setOf("질의 4"),
                "OrganizationViewContext" to setOf("countByOrganizationIdAndRoleId", "findMembers"),
                "SearchService" to setOf("질의 1"),
                "SessionPermissions" to setOf("existsByOrganizationIdAndUserId", "existsByOrganizationIdAndUserIdAndRoleId", "findByUserIdAndRoleId"),
                "SiteUserService" to setOf("질의 2"),
                "UserRepository" to setOf("질의 1")
            ),
            uses(Regex("""\borganizationUsers\.(\w+)\("""), Regex("""\bfrom OrganizationUser\b|\bOrganizationUser::class"""))
        )
    }

    @Test
    fun `팀의 구성원 표를 질의로 읽는 곳은 저장소와 판정하는 곳과 멘션과 리뷰 요청뿐이다`() {
        assertEquals(
            // 멘션과 리뷰 요청은 부른 팀의 명단을 읽는다. 권한을 정하는 것이 아니다
            setOf("MembershipConditions", "MembershipReader", "MentionService", "PullRequestReviewRequestService", "TeamAccess", "TeamRepositories"),
            uses(Regex("""\bteamUsers\.(\w+)\("""), Regex("""\bfrom TeamUser\b|\bTeamUser::class""")).keys.toSet()
        )
    }

    @Test
    fun `구성원과 팀의 저장소에 제품이 부르지 않는 함수가 없다`() {
        val repositories = mapOf("ProjectUserRepository" to "projectUsers", "OrganizationUserRepository" to "organizationUsers", "TeamRepository" to "teams", "TeamUserRepository" to "teamUsers|members", "TeamProjectRepository" to "teamProjects|grants|projects")
        val product = sources.joinToString("\n") { it.readText() }
        val unused = repositories.flatMap { (repository, names) ->
            val body = Regex("""interface $repository\b[^{]*\{(.*?)\n}""", RegexOption.DOT_MATCHES_ALL).find(product)!!.groupValues[1]
            Regex("""\bfun (\w+)\(""").findAll(body).map { it.groupValues[1] }.filterNot { Regex("""\b(?:$names)\.$it\(""").containsMatchIn(product) }.map { "$repository.$it" }
        }
        assertEquals(emptyList(), unused)
    }

    @Test
    fun `이름이 쓰이고 있는지는 한곳에서만 확인한다`() {
        assertEquals(
            // 뒤의 둘은 확인이 아니라 찾기이다: 주소로 프로젝트를 찾는 것과 이름이 `.wiki`로 끝나는 옛 프로젝트를 찾는 것
            sortedMapOf("OwnedNames" to setOf("existsByOwnerIgnoreCaseAndNameIgnoreCase", "findByOwnerIgnoreCaseAndNameIgnoreCase"), "ProjectService" to setOf("findByOwnerIgnoreCaseAndNameIgnoreCase"), "WikiService" to setOf("findByOwnerIgnoreCaseAndNameIgnoreCase")),
            uses(Regex("""\bprojects\.((?:exists|find)ByOwnerIgnoreCaseAndNameIgnoreCase)\("""), Regex("""(?!)"""))
        )
    }
}
