package dev.yona.bootstrap

import dev.yona.domain.enumeration.UserState
import dev.yona.domain.user.Role
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.User
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.util.Calendar
import java.util.GregorianCalendar

/**
 * 애플리케이션 기동 시 v1.6의 `conf/initial-data.yml`과 같은 초기 데이터를 적재한다.
 *
 * 적재 대상은 사이트 관리자 계정(`admin`), 사이트 관리자 등록, 역할 7종이며, 사용자가 한 명도
 * 없을 때에만 적재한다(v1.6 `Global.insertInitialData`와 같은 조건). 라벨 154건은 v1.6도 적재하지 않는다.
 *
 * 관리자 `id = 1`과 역할 `id` 1~7은 v1.6 코드가 상수로 참조하는 계약이므로, 빈 테이블에 순서대로
 * 저장해 자동 증가 값이 이 번호와 일치하게 한다.
 */
@Component
class InitialDataLoader(
    private val entityManager: EntityManager,
    private val properties: dev.yona.config.YonaProperties,
    private val passwords: dev.yona.security.UserPasswordService
) {

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    /** 사용자가 없을 때에만 초기 데이터를 저장한다. 이미 있으면 관리자의 비밀번호가 공개된 초기값인지만 확인한다([replaceDistributedPassword]). */
    @Transactional
    fun load() {
        val userCount = entityManager.createQuery("select count(u) from User u", java.lang.Long::class.java)
            .singleResult.toLong()
        if (userCount > 0) {
            replaceDistributedPassword()
            return
        }

        val admin = User(
            name = "Site Admin",
            loginId = "admin",
            password = "5v4TVjzLo1bqullT1CU4/bENUNOUfX97WpdunGLvJvw=",
            passwordSalt = DISTRIBUTED_SALT,
            state = UserState.ACTIVE,
            email = "project.yona@gmail.com",
            createdDate = GregorianCalendar(2012, Calendar.NOVEMBER, 1, 8, 0, 0).time
        )
        entityManager.persist(admin)
        entityManager.persist(SiteAdmin(admin = admin))

        // 사이트 비밀 키를 미리 준 배포는 설정 화면이 뜨지 않으므로 공개된 초기 비밀번호를 남기지 않는다(보안 점검 H-7)
        plan()?.let { apply(admin, it) }

        ROLE_NAMES.forEachIndexed { index, name ->
            val role = Role(name = name, active = true)
            entityManager.persist(role)
            check(role.id == index + 1L) { "역할 id가 v1.6과 다릅니다: $name = ${role.id}" }
        }
    }

    /** 관리자에게 정할 비밀번호이다. 사이트 비밀 키를 아직 정하지 않았으면 설정 화면이 정하므로 `null`이다. */
    private fun plan(): InitialAdminPassword.Plan? {
        val secretInvalid = properties.secret.isBlank() || properties.secret == dev.yona.config.YonaProperties.DEFAULT_SECRET
        return InitialAdminPassword.plan(secretInvalid, properties.initialAdminPassword)
    }

    private fun apply(admin: User, plan: InitialAdminPassword.Plan) {
        passwords.set(admin, plan.raw)
        if (plan.generated) log.warn("초기 관리자(admin)의 비밀번호를 무작위로 만들었습니다. 이 로그에서만 확인할 수 있으니 로그인한 뒤 바로 바꾸십시오: {}", plan.raw)
    }

    /**
     * 비밀 키를 정한 사이트의 관리자가 아직 공개된 초기 비밀번호를 쓰면 바꾼다. 비밀 키 없이 한 번 기동한 뒤 설정 화면을 쓰지 않고 비밀 키를 설정으로 주면 사용자가 이미 있어
     * 초기 데이터를 넣을 때의 처리가 닿지 않기 때문이다.
     *
     * 솔트가 배포본의 값인 계정만 확인한다. 설정 화면은 솔트까지 바꾸고, 사용자가 비밀번호만 바꾸면 솔트는 남지만 비밀번호가 맞지 않으므로 어느 쪽도 건드리지 않는다.
     */
    private fun replaceDistributedPassword() {
        val plan = plan()?.takeIf { it.raw != DISTRIBUTED_PASSWORD } ?: return
        val admin = entityManager.createQuery("select u from User u where u.loginId = :loginId", User::class.java)
            .setParameter("loginId", dev.yona.security.SiteSecret.DEFAULT_ADMIN_LOGIN_ID).resultList.firstOrNull() ?: return
        if (admin.passwordSalt != DISTRIBUTED_SALT || !passwords.matchesLenient(admin, DISTRIBUTED_PASSWORD)) return
        log.warn("관리자(admin)가 공개된 초기 비밀번호를 쓰고 있어 바꿉니다")
        apply(admin, plan)
    }

    private companion object {
        /** v1.6 `initial-data.yml`에 들어 있어 누구나 아는 초기 비밀번호와 솔트이다. */
        const val DISTRIBUTED_PASSWORD = "admin00"
        const val DISTRIBUTED_SALT = "[B@1032a4"

        /** `RoleType`의 id 순서(1~7)와 같은 역할 이름이다. */
        val ROLE_NAMES = listOf("manager", "member", "sitemanager", "anonymous", "guest", "org_admin", "org_member")
    }
}

/**
 * 기동 직후 [InitialDataLoader]를 호출한다.
 *
 * 트랜잭션 프록시를 거치도록 적재 로직과 별도의 빈으로 분리했다.
 */
@Component
class InitialDataRunner(private val loader: InitialDataLoader) : org.springframework.boot.ApplicationRunner {
    override fun run(args: org.springframework.boot.ApplicationArguments) = loader.load()
}
