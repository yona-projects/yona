package dev.yona.web.access

import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 코드를 구성원에게만 연 프로젝트에서는 프로젝트 아래의 코드와 풀 리퀘스트 주소가 모두 비구성원을 막아야 한다. 프로젝트가 주소에 없는 `/threads`와 `/comments`는 [dev.yona.access.AccessControl]이 막는다. 새 처리기를 더할 때 검사를 빠뜨리지 않도록 등록된 주소를 모두 확인한다.
 */
class CodeAccessCoverageTest : AbstractIntegrationTest() {

    @Autowired @Qualifier("requestMappingHandlerMapping") private lateinit var mapping: RequestMappingHandlerMapping

    @Test
    fun `코드와 풀 리퀘스트의 처리기는 모두 코드 접근을 확인한다`() {
        val handlers = mapping.handlerMethods.filterKeys { info -> info.patternValues.any { PATH.containsMatchIn(it) } }.values.distinct()
            .filterNot { "Test" in it.beanType.name } // 시험이 등록한 컨트롤러는 뺀다
        assertTrue(handlers.size > 40, "${handlers.size}")
        val missing = handlers.filterNot { AnnotatedElementUtils.hasAnnotation(it.method, CodeAccessCheck::class.java) || AnnotatedElementUtils.hasAnnotation(it.beanType, CodeAccessCheck::class.java) }
            .map { "${it.beanType.simpleName}.${it.method.name}" }.toSet()
        assertEquals(CHECKED_INSIDE, missing)
    }

    private companion object {
        val PATH = Regex("^/\\{(user|owner)}/\\{project}/(code|rawcode|commit|commits|compare|branches|tags|files|image|pullRequest|pullRequests|closedPullRequests|sentPullRequests|newPullRequest|newPullRequestForm|newFork|fork|clone|lfs|reviews|pushedBranch|mentionListAtCommitDiff|mentionListAtPullRequest)(/|$)")

        /** 안내 화면을 따로 보이거나, 경로가 아니라 고른 두 프로젝트의 코드를 볼 수 있는지 확인하므로 안에서 검사하는 처리기이다. */
        val CHECKED_INSIDE = setOf(
            "CodeBrowserController.codeBrowser", "PullRequestListController.open", "PullRequestListController.closed", "PullRequestListController.sent",
            "PullRequestCreateController.form", "PullRequestCreateController.mergeResult", "PullRequestCreateController.create"
        )
    }
}
