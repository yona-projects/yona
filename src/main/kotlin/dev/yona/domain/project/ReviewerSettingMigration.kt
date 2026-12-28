package dev.yona.domain.project

import jakarta.persistence.EntityManager
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import dev.yona.domain.apitoken.TokenHasher
import java.util.Date

/**
 * v1.6의 프로젝트 전체 리뷰어 설정(`project.is_using_reviewer_count`, `default_reviewer_count`)을 규칙 묶음으로 옮긴다(추가 개발 항목 X-33, X-34, `decisions.md` D-45 4번, D-46, A-257).
 * 서버를 시작할 때 자동으로 돌지 않고 이관 명령([dev.yona.domain.upgrade.V16DataMigration])과 데이터를 가져온 뒤에 돈다.
 *
 * 리뷰어 사용이 켜진 Git 프로젝트마다 **지금 있는 브랜치 하나당 규칙 묶음 하나**를 명시적으로 만든다. 이름은 [MIGRATED_NAME] 뒤에 괄호로 브랜치 이름을 붙이고
 * (`이전된 리뷰어 설정 (master)`), 대상은 그 브랜치 이름 그대로이다(와일드카드를 쓰지 않는다). 리뷰어 수만큼의 승인만 요구한다. v1.6에는 변경 요청이라는 개념이 없어 승인 수만 병합을 막았으므로 변경 요청 해결과 대화 해결은 켜지 않는다(리뷰어가 변경을 요청해도
 * 승인 수를 채우면 병합된다). v1.6 동작을 그대로 보존하려고 바이패스는 비우고(v1.6에는 관리자 우회가 없었다), 직접 푸시 차단은 끄고, 삭제 제한과 강제 푸시 차단도 끈다. 저장소를 읽을 수 없거나 브랜치가 없으면
 * 기본 브랜치 이름([YonaProperties.gitDefaultBranch]) 하나를 만든다. 옮긴 뒤 `is_using_reviewer_count`를 꺼서 이전한 표시로 쓰고 `default_reviewer_count`는 기록으로
 * 남긴다. 두 컬럼은 이 버전에서 읽지도 쓰지도 않으며 차기 버전에서 제거한다. Git이 아닌 프로젝트는 규칙 묶음 없이 사용 여부만 끈다.
 *
 * 이전 뒤에 만든 브랜치에는 규칙 묶음이 없다(v1.6은 모든 브랜치에 적용했다). 필요하면 규칙 묶음 화면에서 대상 패턴을 넓히거나 더한다.
 *
 * 멱등하다. 이전한 프로젝트는 사용 여부가 꺼지므로 다시 돌려도 건너뛴다. 같은 이름의 규칙 묶음이 이미 있으면 그것은 건드리지 않는다.
 *
 * 이름이 열의 길이([MAX_LENGTH])를 넘거나, 대소문자를 무시하는 데이터베이스에서 대소문자만 다른 브랜치의 이름과 겹치면 이름만 줄이고 해시를 붙인다([nameFor]). 대상은 브랜치 이름 그대로이다.
 * 브랜치 이름이 [MAX_LENGTH]자를 넘으면 대상에 담을 수 없으므로 그 브랜치만 건너뛰고 경고를 남긴다. 풀 리퀘스트의 받는 브랜치 열도 255자라 그런 브랜치로는 풀 리퀘스트를 만들 수 없어 잃는 승인 조건은 없다.
 */
@Component
class ReviewerSettingMigration(
    private val entityManager: EntityManager,
    private val repositories: dev.yona.repository.RepositoryService,
    private val properties: dev.yona.config.YonaProperties
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 옮긴 프로젝트 수를 돌려준다. Git이 아니라 사용 여부만 끈 프로젝트는 세지 않는다. */
    @Transactional
    fun migrate(): Int {
        val projects = entityManager.createQuery("select p from Project p where p.isUsingReviewerCount = true", Project::class.java).resultList
        var migrated = 0
        for (project in projects) {
            if (dev.yona.domain.vcs.VcsCapabilities.supports(project.vcs, dev.yona.domain.vcs.VcsCapability.PROTECTED_REFS)) {
                val approvals = maxOf(project.defaultReviewerCount ?: 1, 1)
                for (branch in branchesOf(project)) {
                    if (branch.length > MAX_LENGTH) {
                        log.warn("Skipped a branch of {}/{} whose name is too long for a ruleset pattern: {}", project.owner, project.name, branch)
                        continue
                    }
                    val name = nameFor(project, branch) ?: continue
                    entityManager.persist(
                        Ruleset(
                            project = project, name = name, pattern = branch, requiredApprovals = approvals, requireNoChangesRequested = false,
                            restrictDeletions = false, blockForcePushes = false, bypassAdmins = false, createdDate = Date()
                        )
                    )
                }
                migrated++
            }
            project.isUsingReviewerCount = false
        }
        if (migrated > 0) log.info("Moved the reviewer settings of {} projects to rulesets (one per existing branch)", migrated)
        return migrated
    }

    /**
     * [branch]의 규칙 묶음에 붙일 이름이다. 같은 이름이 이미 있으면 `null`이다. 이름은 프로젝트 안에서 유일해야 하는데 데이터베이스에 따라 대소문자만 다른 이름도 같다고 보므로,
     * 저장된 이름을 읽어 글자까지 같은지 확인하고 다르면 해시를 붙인 이름을 쓴다.
     */
    private fun nameFor(project: Project, branch: String): String? {
        for (name in listOf("$MIGRATED_NAME ($branch)", hashedName(branch))) {
            if (name.length > MAX_LENGTH) continue
            val stored = entityManager.createQuery("select r.name from Ruleset r where r.project.id = :id and r.name = :name", String::class.java)
                .setParameter("id", project.id).setParameter("name", name).resultList
            if (stored.isEmpty()) return name
            if (name in stored) return null
        }
        return null
    }

    /** 브랜치 이름의 앞부분과 해시로 만든 이름이다. 길이를 넘지 않게 앞부분을 자르며, 짝을 이룬 글자(이모지 등)의 반쪽은 남기지 않는다. */
    private fun hashedName(branch: String): String {
        val tail = "… ${TokenHasher.sha256Hex(branch).take(HASH_LENGTH)})"
        val head = "$MIGRATED_NAME ("
        return head + branch.take(MAX_LENGTH - head.length - tail.length).dropLastWhile { it.isHighSurrogate() } + tail
    }

    /** 지금 있는 브랜치 이름(짧은 이름)이다. 저장소를 읽을 수 없거나 브랜치가 없으면 기본 브랜치 이름 하나이다. */
    private fun branchesOf(project: Project): List<String> {
        val names = try {
            repositories.refNames(project).filter { it.startsWith(HEADS) }.map { it.removePrefix(HEADS) }
        } catch (e: Exception) {
            log.warn("Could not read the branches of {}/{} while moving the reviewer settings", project.owner, project.name, e)
            emptyList()
        }
        return names.ifEmpty { listOf(properties.gitDefaultBranch) }
    }

    companion object {
        /** 이전한 규칙 묶음 이름의 앞부분이다. 목록 화면이 이전했다는 안내를 보일 때도 이 이름으로 시작하는지 본다. */
        const val MIGRATED_NAME = "이전된 리뷰어 설정"
        private const val HEADS = "refs/heads/"

        /** 규칙 묶음의 이름과 대상 열의 길이이다. */
        private const val MAX_LENGTH = 255
        private const val HASH_LENGTH = 12
    }
}
