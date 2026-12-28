package dev.yona.support

import org.hibernate.resource.jdbc.spi.StatementInspector

/**
 * 코드 한 덩어리가 보낸 질의를 센다. 자료가 늘어도 질의가 늘지 않는지(N+1이 없는지) 볼 때 쓴다.
 *
 * 부른 스레드의 질의만 센다. 예약 작업이나 다른 요청의 질의는 섞이지 않는다. 시험의 `application.properties`가 [Recorder]를 모든 컨텍스트에 건다.
 */
object QueryCounter {

    private val recording = ThreadLocal<MutableList<String>?>()

    /** [action]을 실행하는 동안 이 스레드가 준비한 SQL 문장의 수이다. */
    fun count(action: () -> Unit): Long = record(action).size.toLong()

    /** [action]을 실행하는 동안 이 스레드가 준비한 SQL 문장이다. 수가 달라진 까닭을 볼 때 쓴다. */
    fun record(action: () -> Unit): List<String> {
        val statements = mutableListOf<String>()
        val outer = recording.get()
        recording.set(statements)
        try { action() } finally { recording.set(outer) }
        return statements
    }

    /** Hibernate가 문장을 준비할 때마다 부르는 기록기이다. 문장은 바꾸지 않는다. */
    class Recorder : StatementInspector {
        override fun inspect(sql: String): String { recording.get()?.add(sql); return sql }
    }
}
