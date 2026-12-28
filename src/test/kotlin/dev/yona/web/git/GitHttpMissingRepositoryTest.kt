package dev.yona.web.git

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional

/**
 * 저장소 디렉터리가 없는 프로젝트(만들다 만 프로젝트 등)를 복제하려 하면 v1.6처럼 빈 저장소와 같은 200을 돌려주는지 검증한다.
 */
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-code-browser"])
class GitHttpMissingRepositoryTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var projects: ProjectRepository

    @Test
    fun `저장소 디렉터리가 없어도 광고 요청은 빈 저장소처럼 200이다`() {
        // v1.6 GitApp은 저장소 존재를 확인하지 않는다(buildGitRepository가 mustExist를 쓰지 않는다). 이전에는 404였다.
        val p = projects.save(Project(owner = "gnorepo", name = "norepo", vcs = "GIT", projectScope = ProjectScope.PUBLIC))
        mockMvc.perform(get("/${p.owner}/${p.name}/info/refs").param("service", "git-upload-pack")).andExpect(status().isOk)
    }
}
