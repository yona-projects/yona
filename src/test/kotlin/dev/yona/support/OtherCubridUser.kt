package dev.yona.support

import java.sql.DriverManager
import java.sql.Statement
import java.util.UUID

/**
 * Cubrid에서는 사용자마다 자기 테이블을 가지고, 읽을 권한이 있는 다른 사용자의 테이블이 드라이버의 메타데이터에 함께 보인다. 그런 이웃 사용자를 만들어 [tables]의 테이블을 두고
 * [block]을 부른 뒤 모두 지운다.
 *
 * @param url 시험이 접속한 주소이다. 같은 데이터베이스에 관리자(`dba`, 비밀번호 없음)로 접속한다.
 * @param tables 테이블 이름 → 괄호 안에 넣을 열 정의
 */
fun withOtherCubridUser(url: String, tables: Map<String, String>, block: () -> Unit) {
    val other = "it_" + UUID.randomUUID().toString().replace("-", "").take(16)
    val dbaUrl = url.replace(Regex("^(jdbc:cubrid:[^:]+:\\d+:[^:]+):[^:]*:[^:]*:"), "$1:dba::")
    fun asDba(work: (Statement) -> Unit) = DriverManager.getConnection(dbaUrl, "dba", "").use { connection -> connection.createStatement().use(work) }
    asDba { it.execute("create user $other") }
    try {
        asDba { st -> tables.forEach { (name, columns) -> st.execute("create table $other.[$name] ($columns)") } }
        block()
    } finally {
        asDba { st ->
            tables.keys.forEach { st.execute("drop table if exists $other.[$it]") }
            st.execute("drop user $other")
        }
    }
}
