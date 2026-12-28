package dev.yona.web

import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.servlet.HandlerExecutionChain
import org.springframework.web.servlet.HandlerMapping
import org.springframework.web.util.ServletRequestPathUtils
import java.io.File
import kotlin.test.assertEquals

/**
 * v1.6 `conf/routes`의 306개 항목이 v2에서 처리되는지 하나씩 확인한다. 소스에서 어노테이션 경로를 정규식으로 뽑지 않고, 실제로 뜬 스프링의
 * 핸들러 매핑에 v1.6 요청을 넣어 어떤 핸들러가 받는지 본다. `{*path}`, 선택적 끝 슬래시, 정규식 제약 변수도 같은 방식으로 확인된다.
 *
 * `/{user}`와 `/{user}/{project}`는 한두 구간짜리 주소를 모두 받으므로, 이 포괄 매핑이 받은 라우트는 처리된 것으로 보지 않는다([CATCH_ALL]). 전용 핸들러가 없는
 * 라우트는 서블릿 필터가 받는 것([FILTER_HANDLED]), 의도해서 없앤 것([REMOVED]), 핸들러 매핑으로 확인할 수 없는 것([UNMAPPABLE])뿐이어야 한다. 필터가 실제로 그 요청을 받는지는 각 필터의 시험이 확인한다.
 * 결과 표는 `build/route-coverage.tsv`에 쓴다(v1.6 메서드, 경로, v1.6 액션, v2 핸들러).
 *
 * 원본: `conf/routes` (`src/test/resources/v16/routes.tsv`).
 */
class RouteCoverageTest : AbstractIntegrationTest() {

    @Autowired private lateinit var context: ApplicationContext

    /** v1.6 경로 패턴을 요청 가능한 예시 주소로 바꾼다. 정규식 제약은 첫 번째 선택지, 없으면 `1`을 쓴다. */
    private fun sample(pattern: String): List<String> {
        var path = pattern
        path = Regex("\\$[A-Za-z]+<([^>]*)>").replace(path) { m ->
            val regex = m.groupValues[1]
            if (regex.contains('|')) regex.substringBefore('|') else "1"
        }
        // `/*paths`는 끝 슬래시를 떼는 라우트(`removeTrailer`)이므로 끝 슬래시가 있는 주소를 쓴다
        path = if (path == "/*paths") "/a/b/" else Regex("\\*[A-Za-z]+").replace(path, "a/b.txt")
        path = Regex(":[A-Za-z]+").replace(path, "1")
        return if (path.endsWith("/?")) listOf(path.removeSuffix("/?"), path.removeSuffix("?")) else listOf(path)
    }

    /** 요청 본문 형식에 따라 갈리는 매핑(`consumes`)까지 찾도록 형식을 바꿔 가며 확인한다. */
    private fun lookup(method: String, uri: String): String? {
        for (contentType in listOf(null, "application/x-www-form-urlencoded", "multipart/form-data", "application/json")) {
            lookup(method, uri, contentType)?.let { return it }
        }
        return null
    }

    private fun lookup(method: String, uri: String, contentType: String?): String? {
        val mappings = context.getBeansOfType(HandlerMapping::class.java).values.sortedBy { (it as? org.springframework.core.Ordered)?.order ?: Int.MAX_VALUE }
        for (mapping in mappings) {
            val request = MockHttpServletRequest(method, uri)
            request.requestURI = uri
            contentType?.let { request.contentType = it }
            ServletRequestPathUtils.parseAndCache(request)
            val chain: HandlerExecutionChain? = try { mapping.getHandler(request) } catch (e: Exception) { null }
            val handler = chain?.handler ?: continue
            // 정적 자원 핸들러는 모든 경로에 맞으므로 `/assets/`일 때만 이 라우트를 받는 것으로 본다
            if (handler is org.springframework.web.servlet.resource.ResourceHttpRequestHandler && !uri.startsWith("/assets/")) continue
            return handler.toString().removePrefix("dev.yona.").take(120)
        }
        return null
    }

    @Test
    fun `v1_6 라우트 306개는 전용 핸들러나 필터가 받고 나머지는 의도해서 없앴거나 매핑으로 확인할 수 없는 것뿐이다`() {
        val rows = File(javaClass.getResource("/v16/routes.tsv")!!.toURI()).readLines().filter { it.isNotBlank() }.map { it.split('\t') }
        assertEquals(306, rows.size)
        val unmatched = mutableListOf<String>()
        val table = StringBuilder()
        for ((method, pattern, action) in rows) {
            val results = sample(pattern).map { uri -> uri to lookup(method, uri) }
            val handler = results.firstNotNullOfOrNull { it.second }
            table.append("$method\t$pattern\t$action\t${handler ?: "-"}\n")
            val route = "$method $pattern"
            // 선택적 끝 슬래시(`/?`)는 두 가지 모두 받아야 한다
            if (results.any { (_, found) -> found == null || (route !in CATCH_ALL_ROUTES && CATCH_ALL.any { found.startsWith(it) }) }) unmatched += route
        }
        File("build/route-coverage.tsv").also { it.parentFile.mkdirs() }.writeText(table.toString())
        assertEquals(emptyList<String>(), unmatched - NOT_IMPLEMENTED, "전용 핸들러도 없고 예외 목록에도 없는 v1.6 라우트")
        assertEquals(emptySet<String>(), NOT_IMPLEMENTED - unmatched.toSet(), "예외 목록에 있으나 이제 핸들러가 받는 라우트(목록에서 지운다)")
    }

    @Test
    fun `가짜 서브버전 경로는 404이다 (v1_6은 프로젝트 이름이 비어 404)`() {
        val mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(context as org.springframework.web.context.WebApplicationContext).build()
        val response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/!svn-fake/sevice/"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound).andReturn().response
        // v1.6 `notFound()`는 본문이 없다
        assertEquals(0, response.contentAsByteArray.size)
    }

    companion object {
        /** 한두 구간짜리 주소를 모두 받는 포괄 매핑의 핸들러이다. */
        private val CATCH_ALL = listOf("web.user.UserPageController#userInfo(", "web.project.ProjectHomeController#home(")

        /** v1.6에서도 포괄 라우트라 [CATCH_ALL]이 받는 것이 맞는 라우트이다. */
        private val CATCH_ALL_ROUTES = setOf("GET /:user", "GET /:user/:project")

        /** 스프링 핸들러 매핑보다 앞에서 서블릿 필터가 받는 v1.6 라우트이다. */
        private val FILTER_HANDLED: Set<String> = setOf(
            // `AssetFilter`가 받는다(`StaticAssetsTest`)
            "GET /favicon.ico"
        )

        /** 의도해서 없애거나 다른 주소로 옮긴 v1.6 라우트이다. 한두 구간짜리 주소는 포괄 매핑이 받아 없는 사용자나 프로젝트로 답한다. */
        private val REMOVED: Set<String> = setOf(
            // R-51-4: 개발자용 UI 견본 페이지는 로그인 검사가 없어 선생님이 페이지를 없애기로 하셨다
            "GET /_UIKit",
            // X-48(D-127): 개인 소셜 로그인을 일체 제거했다. `/logout`은 소셜 세션의 로그아웃이고 `/restricted`는 소셜 세션으로만 열리던 견본 페이지이다
            "GET /authenticate/:provider", "GET /authenticate/:provider/denied", "GET /logout", "GET /restricted",
            // X-5(D-36): 비밀번호로 토큰과 세션 쿠키를 발급하던 주소를 삭제했다(토큰은 설정 화면에서 만든다)
            "POST /-_-api/v1/users/token",
            // R-48-2: 프로젝트 탈퇴는 링크 한 번(GET)으로 상태가 바뀌어 요청 위조에 약해 POST로 옮겼다(의도해서 바꾼 v1.6 주소)
            "GET /info/leave/:user/:project",
            // 추가 항목 X-5(D-36): `/-_-api/v1`을 토큰 전용 외부 API로 만들면서 웹 화면이 세션으로 부르던 AJAX 24개를 일반 웹 경로 이름으로 옮겼다(의도해서 없앤 v1.6 주소).
            "PATCH /-_-api/v1/owners/:owner/projects/:projectName/posts/:number/content",
            "POST /-_-api/v1/owners/:owner/projects/:projectName/postlabel/:number",
            "POST /-_-api/v1/owners/:owner/projects/:projectName/issues/:number/commentNotiReceivers",
            "PUT /-_-api/v1/owners/:owner/projects/:projectName/issues/:number/comments/:commentId",
            "GET /-_-api/v1/favoriteProjects",
            "POST /-_-api/v1/favoriteProjects/:projectId",
            "GET /-_-api/v1/favoriteOrganizations",
            "POST /-_-api/v1/favoriteOrganizations/:organizationId",
            "GET /-_-api/v1/favoriteIssues",
            "POST /-_-api/v1/favoriteIssues/:issueId",
            "GET /-_-api/v1/owners/:owner/projects/:projectName/issues/:number/assignableUsers",
            "GET /-_-api/v1/owners/:owner/projects/:projectName/assignableUsers",
            "GET /-_-api/v1/owners/:owner/projects/:projectName/issues/:number/findSharer",
            "GET /-_-api/v1/owners/:owner/projects/:projectName/issues/:number/sharableUsers",
            "POST /-_-api/v1/owners/:owner/projects/:projectName/issues/:number/share",
            "POST /-_-api/v1/owners/:owner/projects/:projectName/issues/:number/upvoteWeight",
            "POST /-_-api/v1/owners/:owner/projects/:projectName/issues/:number/downvoteWeight",
            "POST /-_-api/v1/owners/:owner/projects/:projectName/issues/:number/detectChange",
            "PATCH /-_-api/v1/owners/:owner/projects/:projectName/issues/:number/content",
            "GET /-_-api/v1/users",
            "GET /-_-api/v1/owners/:owner/projects/:projectName/titleHeads",
            "POST /-_-api/v1/user/defultLoginPage",
            "POST /-_-api/v1/translation",
            // 추가 개발 항목 X-12(D-35 14번)가 GitHub 방식의 리뷰 경로로 대체했다
            "POST /:user/:project/pullRequest/:number/review", "POST /:user/:project/pullRequest/:number/unreview"
        )

        /** 핸들러 매핑으로는 확인할 수 없는 v1.6 라우트이다. 없앤 것이 아니다. */
        private val UNMAPPABLE: Set<String> = setOf(
            // 매핑이 없는 주소는 `GlobalErrorHandler.notFound`가 끝 슬래시를 떼어 이동하거나 404를 낸다(`TrailingSlashRedirectTest`)
            "GET /*paths",
            // Play 2.3 라우트의 `/?`는 물음표 글자 그대로라 요청으로는 닿지 않는다. `/files/N`은 핸들러가 받지만 `GET /files/N/`은 끝 슬래시 제거 이동(303), `POST /files/N/`은 404이다
            "GET /files/:id/?", "POST /files/:id/?"
        )

        private val NOT_IMPLEMENTED = FILTER_HANDLED + REMOVED + UNMAPPABLE
    }
}
