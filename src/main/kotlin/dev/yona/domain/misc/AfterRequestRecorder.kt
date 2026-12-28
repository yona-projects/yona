package dev.yona.domain.misc

import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.TransientDataAccessException
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.request.RequestAttributes
import org.springframework.web.context.request.RequestContextHolder

/**
 * 화면을 본 기록처럼 실패해도 되는 쓰기를 웹 요청의 처리가 끝난 뒤에 실행한다(A-676).
 *
 * 요청의 트랜잭션이 쥔 연결을 돌려준 다음 같은 스레드에서 실행하므로 요청 하나가 연결을 두 개 쥐지 않는다. 같은 사용자의 요청이 겹쳐 유일 제약을 어겨도 화면은 실패하지 않는다.
 * 이름이 같은 기록은 이 서버 안에서 하나씩 실행한다. 널이 들 수 있는 유일 키를 두지 않는 CUBRID에는 제약이 없어 겹치면 같은 기록이 둘 남기 때문이다.
 */
@Component
class AfterRequestRecorder(private val transactionManager: PlatformTransactionManager) {

    private val log = LoggerFactory.getLogger(javaClass)

    private val locks = Array(LOCKS) { Any() }

    /**
     * 지금 웹 요청을 처리하고 있으면 끝난 뒤에 [write]를 트랜잭션에서 실행하도록 맡기고 `true`를 돌려준다. 웹 요청이 아니면 아무것도 하지 않고 `false`이다.
     * 한 요청에서 [name]이 같으면 마지막 것만 실행한다. [write]는 세션이 닫힌 뒤에 실행되므로 지연 로딩하는 값은 미리 읽어 둔다.
     */
    fun afterRequest(name: String, write: () -> Unit): Boolean {
        val request = RequestContextHolder.getRequestAttributes() ?: return false
        request.registerDestructionCallback(name, { quietly(name, write) }, RequestAttributes.SCOPE_REQUEST)
        return true
    }

    /** 겹쳐서 실패하면 다른 요청이 이미 기록한 것이므로 넘어간다. */
    private fun quietly(name: String, write: () -> Unit) {
        try {
            synchronized(locks[Math.floorMod(name.hashCode(), LOCKS)]) { TransactionTemplate(transactionManager).executeWithoutResult { write() } }
        } catch (e: Exception) {
            if (e is DataIntegrityViolationException || e is TransientDataAccessException) log.debug("다른 요청의 기록과 겹쳤다: {}", name, e)
            else log.warn("요청이 끝난 뒤의 기록에 실패했다: {}", name, e)
        }
    }

    private companion object {
        /** 이름을 나누어 맡는 잠금의 수이다. */
        const val LOCKS = 64
    }
}
