package dev.yona.audit

import dev.yona.support.AppSources
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 저장소에 제품 코드가 부르지 않는 함수가 없는지 소스를 훑어 검증한다(I-15, I-78). 시험만 쓰는 조회는 제품과 다른 규칙을 확인하게 만든다. 시험에 필요한 조회는 제품이 쓰는 함수나 `findAll`로 한다.
 *
 * 부르는 곳은 파일마다 그 저장소의 형으로 선언한 이름으로 찾는다. 저장소의 기본 함수와 확장 함수는 이름 없이 부르므로, 저장소를 선언한 파일과 확장 함수가 있는 파일에서는 이름 없는 호출도 센다.
 */
class UnusedRepositoryFunctionTest {

    private val sources = AppSources.files(File("src/main/kotlin"), "kt").map { file -> file.readText().replace(Regex("""^\s*/\*.*?\*/""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.MULTILINE)), "").replace(Regex("""(?m)^\s*//.*$"""), "") }

    @Test
    fun `저장소의 함수는 모두 제품 코드가 부른다`() {
        val declarations = sources.flatMap { source -> Regex("""\binterface (\w+)\s*:[^{\n]*Repository<[^{\n]*\{(.*?)\n}""", RegexOption.DOT_MATCHES_ALL).findAll(source).map { it.groupValues[1] to it.groupValues[2] } }
        assertTrue(declarations.size > 50, "저장소를 찾지 못했다: ${declarations.size}")
        val unused = declarations.flatMap { (repository, body) ->
            val users = sources.filter { it.contains(repository) }
            Regex("""\bfun (\w+)\(""").findAll(body).map { it.groupValues[1] }.distinct().filterNot { function -> users.any { calls(it, repository, function) } }.map { "$repository.$it" }
        }
        // 지울지 정하지 않은 것이다(I-79)
        assertEquals(listOf("OAuthAuthorizationRepository.deleteByUser", "OAuthConsentRepository.deleteByUser"), unused.sorted())
    }

    private fun calls(source: String, repository: String, function: String): Boolean {
        val names = Regex("""\b(\w+)\s*:\s*(?:[\w.]+\.)?$repository\b""").findAll(source).map { it.groupValues[1] }.toSet()
        if (names.isNotEmpty() && Regex("""\b(?:${names.joinToString("|")})\s*(?:\.|::)\s*$function\b""").containsMatchIn(source)) return true
        val unqualified = Regex("""\binterface $repository\b|\bfun (?:<[^>]*> )?$repository\.""").containsMatchIn(source)
        return unqualified && Regex("""(?<!fun )(?<![\w.])$function\(""").containsMatchIn(source)
    }
}
