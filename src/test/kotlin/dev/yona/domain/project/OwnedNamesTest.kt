package dev.yona.domain.project

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/** 소유자 아래의 이름이 쓰이고 있는지를 [OwnedNames]가 옳게 답하는지 검증한다. */
@Transactional
class OwnedNamesTest : AbstractIntegrationTest() {

    @Autowired private lateinit var names: OwnedNames
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var given: dev.yona.support.TeamTestSupport

    private fun project(owner: String, name: String) = projects.save(Project(owner = owner, name = name, vcs = "GIT", projectScope = ProjectScope.PRIVATE))

    @Test
    fun `대소문자만 다른 이름도 쓰이고 있고 다른 소유자의 같은 이름은 쓰이지 않는다`() {
        project("on-owner", "Api")
        assertEquals(
            mapOf("그대로" to true, "이름의 대소문자" to true, "소유자의 대소문자" to true, "다른 이름" to false, "다른 소유자" to false),
            mapOf("그대로" to names.taken("on-owner", "Api"), "이름의 대소문자" to names.taken("on-owner", "aPI"), "소유자의 대소문자" to names.taken("ON-Owner", "Api"), "다른 이름" to names.taken("on-owner", "Api2"), "다른 소유자" to names.taken("on-other", "Api"))
        )
    }

    @Test
    fun `이름을 바꿀 때 자기 자신이 쓰는 이름은 세지 않는다`() {
        val mine = project("on-owner", "mine"); val other = project("on-owner", "other")
        assertEquals(
            mapOf("내 이름" to false, "내 이름의 대소문자" to false, "남의 이름" to true, "남이 본 내 이름" to true, "번호 없음" to true),
            mapOf("내 이름" to (names.holder("on-owner", "mine", mine.id) != null), "내 이름의 대소문자" to (names.holder("on-owner", "MINE", mine.id) != null), "남의 이름" to (names.holder("on-owner", "Other", mine.id) != null),
                "남이 본 내 이름" to (names.holder("on-owner", "mine", other.id) != null), "번호 없음" to (names.holder("on-owner", "mine", null) != null))
        )
    }

    @Test
    fun `조직의 팀이 쓰는 이름도 쓰이고 있고 누가 쓰는지 구분한다 (X-44)`() {
        val organization = given.organization(); val owner = organization.name!!
        given.team(organization, "Design"); val project = given.project(organization, "api"); given.team(given.organization(), "elsewhere")
        assertEquals(
            mapOf("design" to NameHolder.TEAM, "API" to NameHolder.PROJECT, "elsewhere" to null, "none" to null),
            listOf("design", "API", "elsewhere", "none").associateWith { names.holder(owner.uppercase(), it) }
        )
        assertEquals(listOf(true, true, false), listOf(names.taken(owner, "DESIGN"), (names.holder(owner, "design", project.id) != null), (names.holder(owner, "API", project.id) != null)))
        assertEquals(listOf(null, NameHolder.TEAM), listOf(names.holder(owner, "api", project.id), names.holder(owner, "design", project.id)))
    }
}
