package dev.yona.config

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.contains
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.mock.env.MockEnvironment
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.ResultSetMetaData
import java.sql.SQLException
import java.sql.Statement
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Cubrid의 정렬 규칙을 조사한 결과를 까닭에 맞는 문구로 한 번만 알리는지 가짜 연결로 검증한다. */
class CubridCollationProbeTest {

    private val before = CubridCaseInsensitiveCollation.enabled

    @AfterEach
    fun restore() { CubridCaseInsensitiveCollation.enabled = before }

    private fun rows(value: Int): ResultSet = mock(ResultSet::class.java).also { result ->
        val meta = mock(ResultSetMetaData::class.java); `when`(meta.columnCount).thenReturn(1)
        `when`(result.metaData).thenReturn(meta); `when`(result.next()).thenReturn(true, false); `when`(result.getInt(1)).thenReturn(value)
    }

    /** 문자 집합 번호가 [charset]이고 정렬 규칙이 [collations]개인 DB를 조사했을 때의 경고이다. [charset]이 `null`이면 조회가 실패한다. */
    private fun warnings(charset: Int?, collations: Int): List<String> {
        val statement = mock(Statement::class.java); val prepared = mock(PreparedStatement::class.java); val connection = mock(Connection::class.java); val source = mock(DataSource::class.java)
        val charsets = rows(charset ?: 0)
        if (charset == null) `when`(statement.executeQuery(anyString())).thenThrow(SQLException("permission denied")) else `when`(statement.executeQuery(contains("db_root"))).thenReturn(charsets)
        val counted = rows(collations); `when`(prepared.executeQuery()).thenReturn(counted)
        `when`(connection.createStatement()).thenReturn(statement); `when`(connection.prepareStatement(anyString())).thenReturn(prepared); `when`(source.connection).thenReturn(connection)
        val logger = org.slf4j.LoggerFactory.getLogger(CubridCollationProbe::class.java) as ch.qos.logback.classic.Logger
        val appender = ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>().also { it.start(); logger.addAppender(it) }
        try {
            CubridCollationProbe(source, MockEnvironment().withProperty("spring.datasource.url", "jdbc:cubrid:localhost:33000:yona:::")).afterPropertiesSet()
        } finally { logger.detachAppender(appender) }
        return appender.list.filter { it.level == ch.qos.logback.classic.Level.WARN }.map { it.formattedMessage }
    }

    @Test
    fun `조회에 실패하면 조회 실패만 알리고 UTF-8이 아니라고 하지 않는다`() {
        val message = warnings(null, 0).single()
        assertTrue("읽지 못해" in message && "UTF-8" !in message, message); assertFalse(CubridCaseInsensitiveCollation.enabled)
    }

    @Test
    fun `UTF-8이 아닌 DB와 정렬 규칙만 없는 DB를 나눠 알린다`() {
        assertTrue("UTF-8이 아니" in warnings(3, 0).single())
        val missing = warnings(CubridCaseInsensitiveCollation.UTF8_CHARSET, 0).single()
        assertTrue(CubridCaseInsensitiveCollation.NAME in missing && "UTF-8이 아니" !in missing, missing)
    }

    @Test
    fun `UTF-8이고 정렬 규칙이 있으면 켜고 경고하지 않는다`() {
        assertEquals(emptyList(), warnings(CubridCaseInsensitiveCollation.UTF8_CHARSET, 1)); assertTrue(CubridCaseInsensitiveCollation.enabled)
    }
}
