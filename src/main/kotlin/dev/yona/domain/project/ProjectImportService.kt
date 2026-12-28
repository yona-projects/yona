package dev.yona.domain.project

import dev.yona.domain.vcs.VcsType
import dev.yona.util.LegacyText
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.repository.RepositoryService
import org.eclipse.jgit.api.errors.InvalidRemoteException
import org.eclipse.jgit.api.errors.JGitInternalException
import org.eclipse.jgit.api.errors.TransportException
import org.eclipse.jgit.internal.JGitText
import org.springframework.stereotype.Service
import java.text.MessageFormat
import java.util.Date

/**
 * 가져오기 폼의 값이다.
 *
 * @property url 가져올 Git 저장소 주소
 * @property authId 저장소에 접근할 아이디. 어디에도 저장하지 않는다
 */
data class ProjectImportForm(
    val owner: String?, val name: String?, val overview: String?, val projectScope: String?, val url: String?, val authId: String?, val authPw: String?, val menus: Set<String>,
    /** 가져올 저장소 종류(`GIT`, `Mercurial`). 없으면 v1.6처럼 Git이다. */
    val vcs: String? = null
)

/** 가져오기 결과이다. */
sealed class ImportResult {
    /** 만들었다. */
    data class Created(val project: Project) : ImportResult()

    /** 입력이 올바르지 않거나 저장소를 가져오지 못했다. [errors]를 폼에 되돌려 준다. */
    data class Rejected(val errors: FormErrors) : ImportResult()

    /** 조직의 관리자가 아니라서 만들 수 없다. */
    object Forbidden : ImportResult()
}

/**
 * 다른 Git 저장소를 가져와 새 프로젝트를 만든다. v1.6 `ImportApp.newProject`와 `validateForm`(`app/controllers/ImportApp.java:52-216`)에 해당한다.
 *
 * 검증 순서와 오류는 v1.6과 같다: 소유자가 사용자도 조직도 아니거나 다른 사용자이면 `project.owner.invalidate`, 같은 이름이 있으면 `project.name.duplicate`,
 * 주소가 비면 `project.import.error.empty.url`이다. 앞에서 오류가 하나라도 있으면(이름 규칙을 어긴 경우 포함) 이름에 `project.name.alert`를 더 붙인다.
 * 소유자가 조직이면 그 조직의 관리자여야 한다.
 *
 * 저장소를 먼저 복제하고 나서 프로젝트를 만든다. 주소가 틀렸거나 저장소가 아니면 `project.import.error.wrong.url`, 접근 권한이 없으면
 * (인증 정보가 없으면 인증이 필요하다는 안내와 함께) `…transport.unauthorized`, 인증 정보가 틀렸으면 `…failedToAuth`, 접근이 금지되면 `…forbidden`,
 * 그 밖의 전송 오류는 응답 코드를 담은 `…transport`이다. 실패하면 복제하다 만 저장소를 지운다.
 * 만든 사람은 소유자가 사용자일 때만 매니저가 된다(조직 소유이면 매니저를 두지 않는다, [refactoring-backlog.md] R-46). 구독이나 방문 기록은 남기지 않는다.
 */
@Service
class ProjectImportService(
    private val users: UserRepository,
    private val projects: ProjectRepository,
    private val organizations: OrganizationRepository,
    private val organizationUsers: OrganizationUserRepository,
    private val projectUsers: ProjectUserRepository,
    private val menuSettings: ProjectMenuSettingRepository,
    private val roles: RoleRepository,
    private val repositories: RepositoryService,
    private val messages: org.springframework.context.MessageSource,
    private val audit: dev.yona.domain.audit.AuditRecorder,
    private val properties: dev.yona.config.YonaProperties,
    private val nameLocks: ProjectNameLocks,
    transactionManager: org.springframework.transaction.PlatformTransactionManager
) {

    private val transactions = org.springframework.transaction.support.TransactionTemplate(transactionManager)

    /** 지금 가져오고 있는 프로젝트(`소유자/이름`, 소문자)이다. */
    private val importing = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * 입력을 검증하고, 저장소를 임시 위치에 복제하고, 프로젝트를 만들며 저장소를 제자리로 옮긴다.
     *
     * 복제는 오래 걸릴 수 있어 트랜잭션 밖에서 한다. 안에서 하면 응답하지 않는 서버를 가리킨 가져오기 몇 개가 데이터베이스 연결을 모두 붙들어 사이트가 멈춘다(A-699).
     * 이 메서드를 부르는 쪽도 트랜잭션을 열지 않아야 한다. 같은 이름을 동시에 가져오면 나중 요청은 이름 중복으로 거절한다. 임시 위치를 쓰므로 실패해도 다른 요청이 만든
     * 저장소를 지우지 않는다.
     */
    fun import(form: ProjectImportForm, creator: User): ImportResult {
        val project = when (val checked = requireNotNull(transactions.execute { check(form, creator) })) {
            is Checked.Failed -> return checked.result
            is Checked.Passed -> checked.project
        }
        val key = "${project.owner}/${project.name}".lowercase()
        if (!importing.add(key)) return duplicated()
        val temporary = repositories.importing(project)
        try {
            fetch(form, temporary)?.let { return ImportResult.Rejected(it) }
            return requireNotNull(transactions.execute { save(form, creator, project, temporary) })
        } finally {
            repositories.deleteRepository(temporary)
            importing.remove(key)
        }
    }

    private sealed interface Checked {
        data class Passed(val project: Project) : Checked
        data class Failed(val result: ImportResult) : Checked
    }

    private fun duplicated() = ImportResult.Rejected(FormErrors().apply { reject("name", "project.name.duplicate") })

    /** 입력을 검증한다. 통과하면 아직 저장하지 않은 프로젝트를 돌려준다. */
    private fun check(form: ProjectImportForm, creator: User): Checked {
        val errors = FormErrors()
        val owner = form.owner
        val name = form.name
        val ownerUser = owner?.let { users.findByLoginId(it) }
        val organization = owner?.let { organizations.findByNameIgnoreCase(it) }
        val ownerIsUser = owner?.let { users.existsByLoginIdIgnoreCase(it) } == true

        // 입력 묶기 단계의 오류: 이름 규칙과 공개 범위
        ProjectNameRules.violations(name).forEach { errors.reject("name", it) }
        val scope = form.projectScope?.let { value -> dev.yona.domain.enumeration.ProjectScope.entries.firstOrNull { it.name == value } }
        if (scope == null) errors.reject("projectScope", "error.invalid")
        if (DescriptionRules.isTooLong(form.overview)) errors.reject("overview", DescriptionRules.TOO_LONG)

        // v1.6은 종류를 Git으로 고정했다. 종류가 없으면 Git이고, 가져올 수 있는 종류(Git, Mercurial)가 아니면 오류이다(X-7)
        val vcs = if (form.vcs.isNullOrEmpty()) VcsType.GIT.columnValue else IMPORTABLE.firstOrNull { it == form.vcs }
        if (vcs == null) errors.reject("vcs", "error.invalid")

        if (!ownerIsUser && organization == null) errors.reject("owner", "project.owner.invalidate")
        if (ownerIsUser && ownerUser?.id != creator.id) errors.reject("owner", "project.owner.invalidate")
        if (organization != null && !organizationUsers.existsByOrganizationIdAndUserIdAndRoleId(requireNotNull(organization.id), requireNotNull(creator.id), RoleType.ORG_ADMIN.id)) {
            return Checked.Failed(ImportResult.Forbidden)
        }
        if (owner != null && name != null && projects.existsByOwnerIgnoreCaseAndNameIgnoreCase(owner, name)) errors.reject("name", "project.name.duplicate")
        if (LegacyText.isBlank(form.url)) errors.reject("url", key("project.import.error.empty.url", vcs))
        else if (!isAllowedSource(form.url.orEmpty())) errors.reject("url", key("project.import.error.wrong.url", vcs))
        if (errors.hasErrors()) {
            // v1.6은 어떤 오류가 있어도 이름 규칙 안내를 더 붙였다(R-46-5). 이름 규칙을 어긴 경우에만 붙인다
            if (ProjectNameRules.violations(name).any { it != ProjectNameRules.TOO_LONG }) errors.reject("name", "project.name.alert")
            return Checked.Failed(ImportResult.Rejected(errors))
        }

        return Checked.Passed(Project(
            owner = organization?.name ?: ownerUser?.loginId, name = name, overview = form.overview, vcs = vcs, projectScope = scope, organization = organization,
            siteurl = "http://localhost:9000/$name", createdDate = Date()
        ))
    }

    /** 복제한 [temporary] 저장소를 [project]의 자리로 옮기고 프로젝트를 저장한다. 복제하는 사이에 같은 이름의 프로젝트가 생겼으면 거절한다. */
    private fun save(form: ProjectImportForm, creator: User, project: Project, temporary: Project): ImportResult {
        val owner = requireNotNull(project.owner)
        val name = requireNotNull(project.name)
        nameLocks.holdUntilCompletion(owner, name, project.organization)
        if (projects.existsByOwnerIgnoreCaseAndNameIgnoreCase(owner, name)) return duplicated()
        // 같은 이름의 프로젝트가 없는데 디렉터리가 남아 있으면 이전에 실패한 흔적이므로 지운다(새 프로젝트를 만들 때와 같다)
        repositories.deleteRepository(project)
        check(repositories.moveRepository(temporary, owner, name)) { "가져온 저장소를 $owner/$name 으로 옮기지 못했습니다" }
        projects.save(project)
        projectUsers.save(ProjectUser(user = users.getReferenceById(SITE_MANAGER_ID), project = project, role = roles.getReferenceById(RoleType.SITEMANAGER.id)))
        menuSettings.save(
            ProjectMenuSetting(
                project = project, code = "code" in form.menus, issue = "issue" in form.menus, pullRequest = "pullRequest" in form.menus,
                review = "review" in form.menus, milestone = "milestone" in form.menus, board = "board" in form.menus, wiki = "wiki" in form.menus
            )
        )
        if (users.existsByLoginIdIgnoreCase(owner)) {
            projectUsers.save(ProjectUser(user = users.getReferenceById(requireNotNull(creator.id)), project = project, role = roles.getReferenceById(RoleType.MANAGER.id)))
        }
        audit.record(dev.yona.domain.audit.auditProject("project.created", project, mapOf("via" to "import", "source" to dev.yona.domain.audit.AuditDetails.safeUrl(form.url), "scope" to project.projectScope?.name)))
        return ImportResult.Created(project)
    }

    /** [form]의 주소를 [temporary] 저장소로 복제한다. 가져오지 못하면 폼에 되돌려 줄 오류이다. */
    private fun fetch(form: ProjectImportForm, temporary: Project): FormErrors? {
        val errors = FormErrors()
        val vcs = temporary.vcs
        try {
            // 검증에 쓴 것과 같게 앞뒤 공백을 뗀 주소로 복제한다. v1.6은 검증만 trim하고 원문을 복제에 넘겼다(C072)
            repositories.importRepository(temporary, requireNotNull(form.url).trim(), form.authId, form.authPw)
            return null
        } catch (e: InvalidRemoteException) {
            errors.reject("url", key("project.import.error.wrong.url", vcs))
        } catch (e: JGitInternalException) {
            errors.reject("url", key("project.import.error.wrong.url", vcs))
        } catch (e: TransportException) {
            transportError(errors, e, form.authId.isNullOrEmpty() && form.authPw.isNullOrEmpty())
        } catch (e: io.github.search5.hg4j.errors.HgAuthException) {
            // Mercurial: 인증이 필요하거나 틀렸다. Git의 안내와 같은 문구를 쓴다
            if (form.authId.isNullOrEmpty() && form.authPw.isNullOrEmpty()) {
                errors.reject("repoAuth", "required")
                errors.reject("url", key("project.import.error.transport.unauthorized", vcs))
            } else {
                errors.reject("authId", "project.import.error.transport.failedToAuth")
            }
        } catch (e: io.github.search5.hg4j.errors.HgException) {
            // Mercurial: 주소를 읽을 수 없거나 거절되었거나 저장소가 아니거나 전송에 실패했다
            errors.reject("url", key("project.import.error.wrong.url", vcs))
        } catch (e: java.io.IOException) {
            errors.reject("url", key("project.import.error.wrong.url", vcs))
        } catch (e: IllegalArgumentException) {
            errors.reject("url", key("project.import.error.wrong.url", vcs))
        }
        return errors
    }

    /**
     * 가져올 주소가 허용하는 원격 저장소인지 본다. 판정은 [ImportSourcePolicy]이다. v1.6은 주소를 그대로 JGit에 넘겨 로그인한 누구나 서버 안의 다른 저장소(비공개 포함)를
     * 복제해 읽을 수 있었다(R-46-3). 설정 `yona.import-allow-local-sources`가 켜져 있으면 판정하지 않는다.
     */
    private fun isAllowedSource(url: String): Boolean = properties.importAllowLocalSources || ImportSourcePolicy.isAllowed(url)

    /** 전송 오류를 응답 코드에 맞는 안내로 바꾼다 (v1.6 `addDetailedTransportErrorMessage`). */
    private fun transportError(errors: FormErrors, e: TransportException, hasNoCredentials: Boolean) {
        val message = e.message.orEmpty()
        if (message.contains(JGitText.get().notAuthorized)) {
            if (hasNoCredentials) {
                errors.reject("repoAuth", "required")
                errors.reject("url", "project.import.error.transport.unauthorized")
            } else {
                errors.reject("authId", "project.import.error.transport.failedToAuth")
            }
        } else if (message.contains(MessageFormat.format(JGitText.get().serviceNotPermitted, ""))) {
            errors.reject("url", "project.import.error.transport.forbidden")
        } else {
            // 메시지는 `주소: 응답 코드 응답 메시지` 형식이다.
            val parts = message.split(" ")
            errors.reject("url", messages.getMessage("project.import.error.transport", arrayOf<Any>(parts.getOrElse(1) { message }), org.springframework.context.i18n.LocaleContextHolder.getLocale()))
        }
    }

    /** Mercurial이면 문구에 Mercurial이 들어가는 `.hg` 키를, 아니면 [base] 그대로(v1.6의 Git 문구)를 쓴다. */
    private fun key(base: String, vcs: String?) = if (vcs == VcsType.MERCURIAL.columnValue) "$base.hg" else base

    private companion object {
        /** 가져올 수 있는 저장소 종류이다. Subversion은 가져오지 못한다. */
        val IMPORTABLE = listOf(VcsType.GIT.columnValue, VcsType.MERCURIAL.columnValue)

        /** 사이트 관리자의 사용자 번호이다 (v1.6 `User.SITE_MANAGER_ID`). */
        const val SITE_MANAGER_ID = 1L
    }
}
