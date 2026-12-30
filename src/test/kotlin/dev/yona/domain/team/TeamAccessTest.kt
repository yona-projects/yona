package dev.yona.domain.team

import dev.yona.domain.team.TeamPermission.ADMIN
import dev.yona.domain.team.TeamPermission.READ
import dev.yona.domain.team.TeamPermission.WRITE
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.QueryCounter
import dev.yona.support.TeamTestSupport
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/** 팀으로 얻은 프로젝트 권한([TeamAccess])을 구하는 규칙을 검증한다(`architecture/team-stage-2.md` 2절). */
@Transactional
class TeamAccessTest : AbstractIntegrationTest() {

    @Autowired private lateinit var access: TeamAccess
    @Autowired private lateinit var given: TeamTestSupport
    @Autowired private lateinit var entityManager: EntityManager

    private fun of(user: dev.yona.domain.user.User, project: dev.yona.domain.project.Project) = access.of(user.id!!, project.id!!).let { it.permission to it.direct }

    @Test
    fun `직접 받은 권한과 모든 프로젝트의 권한 가운데 높은 것이 권한이고 직접 추가했는지는 따로 안다`() {
        val organization = given.organization(); val project = given.project(organization); val other = given.project(organization)
        val expected = listOf(
            Triple(READ, null, READ to true), Triple(WRITE, null, WRITE to true), Triple(ADMIN, null, ADMIN to true),
            Triple(null, READ, READ to false), Triple(null, ADMIN, ADMIN to false),
            Triple(READ, WRITE, WRITE to true), Triple(ADMIN, WRITE, ADMIN to true), Triple(null, null, null to false)
        )
        val people = expected.map { (direct, all, _) -> given.teammate(organization, project, direct, all) }
        entityManager.flush()
        assertEquals(expected.map { it.third }, people.map { of(it, project) })
        // 직접 받은 권한은 그 프로젝트에만 있다
        assertEquals(expected.map { (_, all, _) -> all to false }, people.map { of(it, other) })
    }

    @Test
    fun `여러 팀에 있으면 가장 높은 권한이고 팀이 늘어도 질의는 한 번이다`() {
        val organization = given.organization(); val project = given.project(organization); val user = given.orgUser(organization)
        for (permission in listOf(READ, ADMIN, WRITE)) given.team(organization).let { given.put(it, user); given.grant(it, project, permission) }
        given.team(organization, all = WRITE).let { given.put(it, user) }
        entityManager.flush()
        assertEquals(1L, QueryCounter.count { assertEquals(ADMIN to true, of(user, project)) })
    }

    @Test
    fun `팀에 없는 사람과 다른 조직의 팀은 권한이 없다`() {
        val organization = given.organization(); val project = given.project(organization); val personal = given.project()
        val member = given.teammate(organization, project, WRITE, ADMIN); val teamless = given.orgUser(organization)
        val stranger = given.teammate(given.organization(), all = ADMIN)
        // 서비스는 막지만 가져온 데이터가 어긋나 다른 조직의 프로젝트에 권한이 붙은 경우이다
        val astray = given.teammate(given.organization(), project, ADMIN)
        entityManager.flush()
        assertEquals(listOf(ADMIN to true, null to false, null to false, null to false), listOf(member, teamless, stranger, astray).map { of(it, project) })
        assertEquals(null to false, of(member, personal))
    }
}
