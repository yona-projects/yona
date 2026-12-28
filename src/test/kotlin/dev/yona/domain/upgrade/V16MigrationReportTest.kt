package dev.yona.domain.upgrade

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.ConfigurableApplicationContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 이관 명령과 이관 안내가 운영자에게 알리는 문구를 검증한다. */
@ExtendWith(OutputCaptureExtension::class)
class V16MigrationReportTest {

    private val migration = mock(V16DataMigration::class.java)
    private val importFile = mock(V16ImportFile::class.java)
    private val none = V16DataMigration.Pending(0, 0, 0, 0)

    private fun command(path: String) = V16MigrationCommand(migration, importFile, mock(ConfigurableApplicationContext::class.java), path)

    @Test
    fun `가져오기 뒤에 보정이 실패하면 데이터가 이미 바뀌었다고 알린다`(output: CapturedOutput) {
        `when`(importFile.import("x.json")).thenReturn(V16ImportReport(listOf("ISSUE"), emptyMap()))
        `when`(migration.pending()).thenReturn(none)
        `when`(migration.migrate()).thenThrow(IllegalStateException("보정 실패"))
        assertEquals(1, command("x.json").execute())
        assertFalse("아무것도 바꾸지 않았습니다" in output.all, output.all)
        assertTrue("가져오기 파일은 이미 넣었습니다" in output.err, output.err)
    }

    @Test
    fun `가져오는 도중에 알 수 없는 오류가 나면 일부 테이블이 바뀌었을 수 있다고 알린다`(output: CapturedOutput) {
        `when`(importFile.import("x.json")).thenThrow(IllegalStateException("읽기 실패"))
        assertEquals(1, command("x.json").execute())
        assertFalse("아무것도 바꾸지 않았습니다" in output.all, output.all)
        assertTrue("일부 테이블이 이미 바뀌었을 수 있습니다" in output.err, output.err)
    }

    @Test
    fun `가져오기 없이 보정만 실패하면 아무것도 바꾸지 않았다고 알린다`(output: CapturedOutput) {
        `when`(migration.pending()).thenReturn(none)
        `when`(migration.migrate()).thenThrow(IllegalStateException("보정 실패"))
        assertEquals(1, command("").execute())
        assertTrue("아무것도 바꾸지 않았습니다" in output.err, output.err)
    }

    @Test
    fun `옮기지 않은 것이 LDAP 설정뿐이어도 경고에 건수가 나온다`(output: CapturedOutput) {
        `when`(migration.pending()).thenReturn(none.copy(ldapSettings = 1))
        V16MigrationNotice(migration, "").run(DefaultApplicationArguments())
        assertTrue("ldapSettings=1" in output.all, output.all)
    }
}
