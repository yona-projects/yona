package dev.yona.web.project

import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectChangedException
import dev.yona.domain.project.ProjectService
import dev.yona.domain.project.ProjectVcsService
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import kotlin.test.assertEquals

/** 저장소 종류를 바꾸는 서비스의 예외를 응답으로 바꾸는 규칙이다. 화면을 거치는 흐름은 `ProjectChangeVcsTest`가 검증한다. */
class ProjectVcsControllerTest {

    private val projects = mock(ProjectService::class.java)
    private val service = mock(ProjectVcsService::class.java)
    private val project = Project(id = 1L, owner = "o", name = "p", vcs = "GIT")

    private fun responseTo(failure: Exception): ResponseEntity<*> {
        `when`(projects.findByOwnerAndProjectName("o", "p")).thenReturn(project)
        doThrow(failure).`when`(service).change(project, null)
        return ProjectVcsController(projects, service).change("o", "p", null) as ResponseEntity<*>
    }

    @Test
    fun `다른 요청이 먼저 바꿨으면 본문 없는 400이고 그 밖의 실패는 본문 없는 500이다`() {
        responseTo(ProjectChangedException("o", "p")).let { assertEquals(HttpStatus.BAD_REQUEST, it.statusCode); assertEquals(null, it.body) }
        responseTo(IllegalStateException("디스크 오류")).let { assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, it.statusCode); assertEquals(null, it.body) }
    }
}
