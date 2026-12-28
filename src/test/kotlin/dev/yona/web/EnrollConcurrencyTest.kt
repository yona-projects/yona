package dev.yona.web

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.project.Organization
import dev.yona.domain.project.OrganizationRepository
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectMenuSetting
import dev.yona.domain.project.ProjectMenuSettingRepository
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import java.util.Date
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 가입 신청 단추를 빠르게 두 번 눌러 두 요청이 모두 신청 전 상태를 보았을 때를 확인한다. 실제 커밋이 필요하므로 바깥 트랜잭션을 두지 않는다. */
@AutoConfigureMockMvc
@org.springframework.context.annotation.Import(EnrollConcurrencyTest.MeetBeforeSaving::class)
class EnrollConcurrencyTest : AbstractIntegrationTest() {

    /** 사용자를 저장하기 직전에 두 요청을 만나게 하는 저장소 감싸개이다. */
    class MeetBeforeSaving : org.springframework.beans.factory.config.BeanPostProcessor {
        override fun postProcessAfterInitialization(bean: Any, beanName: String): Any {
            if (bean !is UserRepository) return bean
            return java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(UserRepository::class.java)) { _, method, args ->
                if (method.name == "save") barrier?.await(20, TimeUnit.SECONDS)
                try { method.invoke(bean, *(args ?: emptyArray())) } catch (e: java.lang.reflect.InvocationTargetException) { throw e.targetException }
            }
        }
    }

    private companion object { @Volatile var barrier: CyclicBarrier? = null }

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var menuSettings: ProjectMenuSettingRepository
    @Autowired private lateinit var organizations: OrganizationRepository

    private val cleanups = mutableListOf<() -> Unit>()

    @AfterEach
    fun cleanUp() { barrier = null; cleanups.asReversed().forEach { it() } }

    private fun login(): Pair<User, MockHttpSession> {
        val salt = LegacyPasswordHasher.generateSalt()
        val user = users.save(User(loginId = "entwice", name = "entwice", email = "entwice@example.com", state = UserState.ACTIVE, passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        cleanups += { users.deleteById(user.id!!) }
        return user to MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", "entwice").param("password", "1234")) }
    }

    /** 두 요청이 모두 신청을 담은 뒤에 저장하게 맞추고 두 응답의 상태 코드를 돌려준다. */
    private fun twice(path: String, session: MockHttpSession): List<Int> {
        barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            return (1..2).map { pool.submit<Int> { runCatching { mockMvc.perform(post(path).session(session)).andReturn().response.status }.getOrDefault(500) } }.map { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `프로젝트 가입을 동시에 두 번 신청해도 모두 성공이다`() {
        val (user, session) = login()
        val project = projects.save(Project(owner = "entwiceo", name = "entwicep", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        val menu = menuSettings.save(ProjectMenuSetting(project = project, code = true, issue = true, pullRequest = true, review = true, milestone = true, board = true))
        cleanups.add(0) { menuSettings.deleteById(menu.id!!); projects.deleteById(project.id!!) }
        assertEquals(listOf(200, 200), twice("/entwiceo/entwicep/enroll", session))
        assertTrue(users.hasEnrolled(user.id!!, project.id!!))
    }

    @Test
    fun `조직 가입을 동시에 두 번 신청해도 모두 성공이다`() {
        val (user, session) = login()
        val organization = organizations.save(Organization(name = "entwiceorg", created = Date()))
        cleanups.add(0) { organizations.deleteById(organization.id!!) }
        assertEquals(listOf(202, 202), twice("/organizations/entwiceorg/enroll", session))
        assertTrue(users.hasEnrolledOrganization(user.id!!, organization.id!!))
    }
}
