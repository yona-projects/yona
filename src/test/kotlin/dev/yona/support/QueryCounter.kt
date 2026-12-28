package dev.yona.support

import jakarta.persistence.EntityManagerFactory
import org.hibernate.SessionFactory

/** 코드 한 덩어리가 보낸 질의 수를 센다. 자료가 늘어도 질의가 늘지 않는지(N+1이 없는지) 볼 때 쓴다. */
object QueryCounter {

    /** [action]을 실행하는 동안 준비한 SQL 문장 수이다. 통계는 실행하는 동안만 켠다. */
    fun count(factory: EntityManagerFactory, action: () -> Unit): Long {
        val statistics = factory.unwrap(SessionFactory::class.java).statistics
        val enabled = statistics.isStatisticsEnabled
        statistics.isStatisticsEnabled = true
        try {
            val before = statistics.prepareStatementCount
            action()
            return statistics.prepareStatementCount - before
        } finally {
            statistics.isStatisticsEnabled = enabled
        }
    }
}
