package dev.yona.domain.audit

import dev.yona.security.YonaAuthentication
import jakarta.persistence.EntityManager
import org.slf4j.LoggerFactory
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.boot.context.event.ApplicationStartedEvent
import org.springframework.context.event.EventListener
import org.springframework.core.Ordered
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.request.RequestAttributes
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import java.util.UUID

/**
 * 감사 기록을 남기는 곳이다(추가 개발 항목 X-9, `decisions.md` D-62). 호출하는 쪽은 조치와 대상만 주고, 행위자(사용자, 토큰, 시스템, 익명)와 요청 정보(IP, 사용자 에이전트, 요청 번호)는
 * 요청 문맥에서 채운다. 비밀 값은 상세에서 가린다([AuditDetails]).
 *
 * 두 가지 방식이 있다.
 * - [record]: 호출한 트랜잭션에 참여한다. 커밋하기 직전에 모아서 쓰며 상태 변경과 함께 커밋되거나 롤백되고, 기록하지 못하면 예외로 변경도 실패한다(fail-closed).
 * - [recordIndependent]: 별도 트랜잭션이다. 로그인 실패나 접근 거부처럼 바깥 요청이 실패해도 남아야 하는 경계 이벤트에 쓴다. 기록하지 못해도 예외를 던지지 않고 오류만 남긴다.
 *
 * 기록하는 동안 [AuditChainHead]를 비관적 잠금으로 잡아 해시 사슬을 한 줄로 만든다. 잠금은 커밋까지 이어지므로 사슬 순서가 커밋 순서이다.
 */
@Service
class AuditRecorder(
    private val logs: AuditLogRepository,
    private val heads: AuditChainHeadRepository,
    private val entityManager: EntityManager,
    private val sink: AuditFileSink,
    private val transactionManager: PlatformTransactionManager
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 기록 시각의 시계이다(에폭 밀리초). 보존 시험이 옛 시각의 기록을 만들려고 바꾼다. 운영에서는 시스템 시계이다. */
    internal var clock: () -> Long = System::currentTimeMillis

    /** 웹 요청이 아닌 접속(SSH)에서 일하는 스레드의 문맥이다. 행위자, 접속 주소, 접속 종류를 요청 문맥 대신 쓴다. */
    private class Remote(val actor: AuditActor, val ip: String?, val client: String, val requestId: String = java.util.UUID.randomUUID().toString())

    private val remote = ThreadLocal<Remote?>()

    /**
     * 웹 요청 밖의 접속(SSH 서버)이 [block]을 실행하는 동안 기록하는 이벤트에 [actor], 접속 주소 [ip], 접속 종류 [client](사용자 에이전트 열에 남는다)를 쓴다(추가 개발 항목 X-3).
     * 이벤트가 행위자를 직접 주면 그쪽이 우선한다. 블록이 끝나면 이전 문맥으로 돌아간다. 같은 스레드에서만 유효하다.
     */
    fun <T> withRemote(actor: AuditActor, ip: String?, client: String, block: () -> T): T {
        val previous = remote.get()
        remote.set(Remote(actor, ip?.take(64), client))
        try {
            return block()
        } finally {
            remote.set(previous)
        }
    }

    /** 이 트랜잭션이 커밋할 때 사슬에 이을 이벤트들이다. 트랜잭션마다 하나이고, 중단된 바깥 트랜잭션의 것과 섞이지 않게 동기화 객체로 등록해 찾는다. */
    private inner class Pending : TransactionSynchronization {
        private val events = mutableListOf<Pair<AuditEvent, RequestInfo?>>()

        fun add(event: AuditEvent, request: RequestInfo?) { events += event to request }

        /** 모은 이벤트를 부른 순서대로 사슬에 잇는다. 바꾼 행을 모두 쓴 뒤에 사슬의 끝을 잠그므로, 잠그는 순서가 어느 요청에서나 같다. */
        fun write() {
            if (events.isEmpty()) return
            val batch = events.toList()
            events.clear()
            // 저장소로 불러야 제약 위반이 커밋할 때와 같은 스프링 예외로 바뀐다
            logs.flush()
            val head = lockedHead()
            batch.forEach { (event, request) -> append(head, event, request) }
        }

        /** 다른 동기화가 행을 더 바꿀 수 있으므로 맨 나중에 쓴다. */
        override fun getOrder() = Ordered.LOWEST_PRECEDENCE

        override fun beforeCommit(readOnly: Boolean) = write()
    }

    private fun pending(): Pending? =
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.getSynchronizations().firstNotNullOfOrNull { it as? Pending } else null

    /**
     * 호출한 트랜잭션에 [event]를 더한다. 트랜잭션이 없으면 새로 만든다. **실제로는 커밋하기 직전에 모아서 쓴다.** 바로 쓰면 사슬의 끝을 쥔 채 나머지 변경을 하게 되어, 같은 행을 먼저
     * 바꾸고 기록하는 요청과 서로 기다리다 교착되고 그동안 다른 기록도 모두 멈춘다. 그래서 변경의 앞에서 불러도 뒤에서 불러도 된다. 쓰지 못하면 커밋이 실패한다.
     * 행위자와 접속 정보, 상세의 값은 부른 때의 것이고 기록 시각은 쓰는 때의 것이다(번호와 시각의 순서가 같다).
     */
    @Transactional
    fun record(event: AuditEvent) {
        val request = requestInfo()
        val pending = pending() ?: Pending().also { TransactionSynchronizationManager.registerSynchronization(it) }
        pending.add(event.copy(actor = actorOf(event, request)), request)
    }

    /** 이 트랜잭션에서 아직 쓰지 않은 기록을 지금 쓴다. 커밋하지 않는 시험이 자기 기록을 읽을 때 쓴다. */
    internal fun writePending() { pending()?.write() }

    private fun actorOf(event: AuditEvent, request: RequestInfo?): AuditActor = event.actor ?: remote.get()?.actor ?: currentActor(request != null)

    /** 잠근 사슬의 끝 [head] 뒤에 [event]를 잇는다. */
    private fun append(head: AuditChainHead, event: AuditEvent, request: RequestInfo? = requestInfo()): AuditLog {
        val actor = actorOf(event, request)
        val entry = AuditLog(
            id = head.lastId + 1, createdMillis = clock(), actorType = actor.type, actorId = actor.id, actorLogin = actor.login?.take(255),
            action = event.action, outcome = event.outcome, targetType = event.targetType, targetId = event.targetId?.take(255), targetLabel = event.targetLabel?.take(255),
            organizationId = event.organizationId, projectId = event.projectId, ip = request?.ip, userAgent = request?.userAgent, requestId = request?.requestId,
            tokenId = actor.tokenId, tokenScopes = actor.tokenScopes, details = AuditDetails.toJson(event.details), prevHash = head.lastHash
        )
        entry.contentHash = AuditHash.contentOf(entry)
        entry.hash = AuditHash.of(entry)
        entityManager.persist(entry)
        head.lastId = entry.id
        head.lastHash = entry.hash
        afterCommit { sink.append(entry) }
        return entry
    }

    /**
     * 별도 트랜잭션에서 [event]를 기록한다. 기록하지 못해도 예외를 던지지 않는다(경계 이벤트는 요청을 막지 않는다).
     *
     * **웹 요청의 트랜잭션 안에서 부르면 요청 처리가 끝난 뒤** 같은 스레드에서 기록한다. 바로 쓰면 요청 하나가 연결을 두 개 쥐어, 연결 풀의 크기만큼 동시에 오면 서로 기다리며
     * 연결 제한 시간(30초)까지 멈춘다. 트랜잭션이 끝난 직후(`afterCompletion`)에도 연결은 아직 돌려주지 않은 상태이다. 행위자와 접속 정보는 부른 때의 것을 쓴다.
     *
     * 웹 요청이 아니고 바깥 트랜잭션에 [record]가 모은 기록이 있으면, 이미 사슬의 끝을 쥐었을 수 있어 별도 트랜잭션이 그것을 기다리며 멈추므로 바깥 트랜잭션이 끝난 뒤(커밋이든
     * 롤백이든)에 기록한다. 어느 쪽이든 바깥이 롤백해도 이 이벤트는 남는다.
     */
    fun recordIndependent(event: AuditEvent) {
        val attributes = RequestContextHolder.getRequestAttributes()
        if (TransactionSynchronizationManager.isSynchronizationActive() && remote.get() == null && attributes != null) {
            val request = requestInfo()
            val resolved = event.copy(actor = event.actor ?: currentActor(request != null))
            attributes.registerDestructionCallback("${javaClass.name}.${UUID.randomUUID()}", { writeOrDefer(resolved, request) }, RequestAttributes.SCOPE_REQUEST)
            return
        }
        writeOrDefer(event, requestInfo())
    }

    /** 바로 기록한다. 이 스레드의 트랜잭션에 모은 기록이 있으면 그 트랜잭션이 끝난 뒤로 미룬다. */
    private fun writeOrDefer(event: AuditEvent, request: RequestInfo?) {
        if (pending() != null) {
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                override fun afterCompletion(status: Int) = writeIndependent(event, request)
            })
            return
        }
        writeIndependent(event, request)
    }

    private fun writeIndependent(event: AuditEvent, request: RequestInfo?) {
        try {
            TransactionTemplate(transactionManager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }.executeWithoutResult { append(lockedHead(), event, request) }
        } catch (e: Exception) {
            log.error("감사 로그를 기록하지 못했습니다: action={}", event.action, e)
        }
    }

    /**
     * 사슬의 끝 행을 잠가 읽는다. 행이 없으면 먼저 별도 트랜잭션에서 만든다(동시에 만들려는 쪽이 있어도 하나만 남는다).
     *
     * 행이 없는 테이블을 이 트랜잭션에서 잠가 읽으면 MariaDB(간격 잠금)와 MSSQL(범위 잠금)이 그 자리를 잠가, 새 트랜잭션의 생성이 그 잠금에 막혀
     * 서로 영원히 기다린다. 그래서 잠가 읽기 전에 별도 트랜잭션에서 행이 있는지 보고 없으면 만든다. 이 트랜잭션에서는 일반 조회를 하지 않는다
     * (MariaDB의 반복 읽기가 그 시점의 스냅샷에 고정되어, 뒤이어 다른 트랜잭션이 확정한 기록이 이 트랜잭션에서 보이지 않게 되기 때문이다).
     */
    private fun lockedHead(): AuditChainHead {
        if (!headReady) ensureHead()
        // 행이 있던 서버에서 행이 사라진 경우(사이트 데이터 가져오기 등)는 이 트랜잭션에서 만든다. 이미 이 자리를 잠갔으므로 별도 트랜잭션에서는 만들 수 없다
        return heads.lockHead() ?: rebuildHead()
    }

    /**
     * 사슬의 끝 행이 있음을 확인했는지이다. 확인한 뒤에는 별도 트랜잭션을 열지 않는다. 기록할 때마다 열면 이미 연결을 쥔 요청이 연결을 하나 더 기다리므로,
     * 감사 기록을 남기는 요청이 연결 풀의 크기만큼 동시에 오면 서로 기다리며 연결 제한 시간(30초)까지 멈춘다.
     */
    @Volatile
    private var headReady = false

    /** 서버가 요청을 받기 시작할 때 사슬의 끝 행을 미리 준비한다. 시작 직후 몰린 요청도 연결을 두 개씩 쥐지 않는다. */
    @EventListener(ApplicationStartedEvent::class)
    fun prepareHead() = ensureHead()

    private fun ensureHead() {
        try {
            TransactionTemplate(transactionManager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }.executeWithoutResult {
                if (heads.count() == 0L) rebuildHead()
            }
            headReady = true
        } catch (e: Exception) {
            log.debug("감사 사슬의 끝은 다른 쪽이 먼저 만들었다", e)
        }
    }

    /**
     * 끝 행이 없을 때 새로 만든다. 남아 있는 기록이 있으면 그 마지막 번호와 해시에서 잇는다. 0에서 시작하면 다음 기록의 번호가 남은 기록과 겹쳐 저장할 수 없고,
     * 기록하지 못하면 함께 실패하는 설정과 구성원 변경이 모두 막힌다. 첫 기록이 1번이 아니면 보존 처리가 앞부분을 지운 것이므로 지운 끝도 첫 기록의 이전 해시로 되살린다.
     *
     * 남은 기록에서 이었으면 그 일을 사슬에 `audit.chain_rebuilt`로 남긴다. 끝 기록과 끝 행을 함께 지운 변조도 다시 만든 뒤에는 사슬이 이어져 보이므로, 남기지 않으면 지운 흔적이 어디에도 없다.
     * 검증 결과([AuditVerification.rebuiltId])도 이 기록을 알린다.
     */
    private fun rebuildHead(): AuditChainHead {
        val last = logs.findFirstByOrderByIdDesc() ?: return AuditChainHead().also { entityManager.persist(it) }
        val first = requireNotNull(logs.findFirstByOrderByIdAsc())
        log.warn("감사 사슬의 끝 행이 없어 남은 기록(번호 {}~{})에서 다시 만듭니다", first.id, last.id)
        val head = AuditChainHead(lastId = last.id, lastHash = last.hash, prunedThroughId = first.id - 1, prunedHash = first.prevHash)
        entityManager.persist(head)
        append(head, AuditEvent(CHAIN_REBUILT, targetType = "audit", details = mapOf("fromId" to first.id, "toId" to last.id), actor = AuditActor(AuditActorType.SYSTEM, null, null)))
        return head
    }

    private fun afterCommit(action: () -> Unit) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                override fun afterCommit() = action()
            })
        } else {
            action()
        }
    }

    /** 요청 문맥에서 읽은 접속 정보이다. 요청 밖(스케줄러 등)이면 `null`이다. */
    private class RequestInfo(val ip: String?, val userAgent: String?, val requestId: String)

    private fun requestInfo(): RequestInfo? {
        // 원격 접속 문맥(SSH)을 명시했으면 그것이 먼저이다
        remote.get()?.let { return RequestInfo(it.ip, it.client, it.requestId) }
        val attributes = RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes ?: return null
        val request = attributes.request
        // 요청 번호는 로그(MDC)와 같은 값이다(`RequestIdFilter`). 필터를 거치지 않은 요청이면 여기서 정한다
        val requestId = dev.yona.observability.RequestIds.of(request)
        return RequestInfo(request.remoteAddr?.take(64), request.getHeader("User-Agent")?.take(500), requestId)
    }

    /** 인증 객체로 행위자를 정한다. 인증이 없으면 요청 안에서는 익명, 밖에서는 시스템이다. */
    private fun currentActor(inRequest: Boolean): AuditActor =
        authenticatedActor() ?: AuditActor(if (inRequest) AuditActorType.ANONYMOUS else AuditActorType.SYSTEM, null, null)

    /** 지금 인증한 행위자이다. 토큰으로 인증했으면 토큰의 번호와 범위를 담는다. 인증하지 않았으면 `null`이다. 기록을 나중에 남겨 요청 문맥이 사라질 수 있을 때 미리 정하는 데 쓴다. */
    fun authenticatedActor(): AuditActor? {
        val authentication = SecurityContextHolder.getContext().authentication as? YonaAuthentication ?: return null
        val principal = authentication.principal
        return if (authentication.viaToken) {
            AuditActor(AuditActorType.TOKEN, principal.userId, principal.loginId, authentication.tokenId, authentication.scopes?.sorted()?.joinToString(","))
        } else {
            AuditActor(AuditActorType.USER, principal.userId, principal.loginId)
        }
    }

    companion object {
        /** 사슬의 끝 행이 사라져 남은 기록에서 다시 만든 일의 조치 이름이다. */
        const val CHAIN_REBUILT = "audit.chain_rebuilt"
    }
}
