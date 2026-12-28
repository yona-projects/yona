package dev.yona.support

import dev.yona.domain.audit.AuditChainHeadRepository
import dev.yona.domain.audit.AuditLogRepository
import dev.yona.domain.audit.AuditRecorder
import org.aopalliance.intercept.MethodInterceptor
import org.springframework.aop.framework.ProxyFactory
import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.BeanFactoryAware
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.stereotype.Component

/**
 * 감사 기록은 커밋하기 직전에 쓴다([AuditRecorder.record]). 끝에 롤백하는 시험은 커밋하지 않으므로 자기가 남긴 기록을 읽을 수 없다. 감사 저장소를 읽기 전에 같은 트랜잭션의 기록을 먼저 쓰게 해
 * 그런 시험이 기록을 확인할 수 있게 한다. 트랜잭션 밖에서 읽을 때는 아무것도 바꾸지 않는다.
 */
@Component
class AuditRowsInTransaction : BeanPostProcessor, BeanFactoryAware {

    private lateinit var factory: BeanFactory

    override fun setBeanFactory(beanFactory: BeanFactory) { factory = beanFactory }

    override fun postProcessAfterInitialization(bean: Any, beanName: String): Any {
        if (bean !is AuditLogRepository && bean !is AuditChainHeadRepository) return bean
        return ProxyFactory(bean).apply {
            addAdvice(MethodInterceptor { call ->
                if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) factory.getBean(AuditRecorder::class.java).writePending()
                call.proceed()
            })
        }.proxy
    }
}
