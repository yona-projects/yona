package dev.yona.domain.audit

import jakarta.persistence.EntityManager
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 사슬 검증의 결과이다.
 *
 * @property ok 사슬이 온전하면 `true`
 * @property checked 검증한 기록 수
 * @property brokenId 처음 어긋난 기록의 번호(온전하면 `null`)
 * @property reason 어긋난 이유(`content`: 기록의 내용이 저장된 내용 해시와 다르다, `hash`, `prev_hash`, `head`)
 * @property rebuiltId 사슬의 끝 행이 사라져 다시 만든 마지막 기록(`audit.chain_rebuilt`)의 번호(없으면 `null`). 사슬이 이어져 있어도 그 앞의 끝 기록을 지웠을 수 있으므로 관리자가 확인해야 한다
 */
data class AuditVerification(val ok: Boolean, val checked: Long, val brokenId: Long? = null, val reason: String? = null, val rebuiltId: Long? = null)

/**
 * 감사 해시 사슬을 처음부터 다시 계산해 변조나 누락을 찾는다(`decisions.md` D-62). 보존으로 지운 앞부분은 [AuditChainHead]의 `pruned_hash`에서 이어 가며,
 * 마지막 기록이 사슬의 끝(`last_id`, `last_hash`)과 같은지도 본다. 끝 기록을 지우는 변조는 이 비교로 잡는다.
 *
 * 검증하는 동안에도 기록은 계속 더해지고 보존 처리가 앞부분을 지울 수 있다. 그래서 처음에 읽은 끝까지만 검증하고, 어긋났는데 그 사이 앞부분이 지워졌으면 처음부터 다시 한다.
 */
@Service
class AuditVerifier(private val logs: AuditLogRepository, private val heads: AuditChainHeadRepository, private val entityManager: EntityManager) {

    @Transactional(readOnly = true)
    fun verify(): AuditVerification {
        var state = heads.currentState()
        repeat(MAX_RESTARTS) {
            val result = verifyThrough(state)
            if (result.ok) return result
            val now = heads.currentState()
            if (now?.prunedThroughId == state?.prunedThroughId) return result
            state = now
        }
        return verifyThrough(state)
    }

    /** [state]의 끝까지 검증한다. 끝 행이 없으면 있는 기록을 모두 검증하되, 기록이 하나라도 있으면 온전하다고 하지 않는다. 끝 기록과 끝 행을 함께 지운 변조일 수 있기 때문이다. */
    private fun verifyThrough(state: AuditChainState?): AuditVerification {
        var previousHash = state?.prunedHash ?: AuditHash.GENESIS
        var lastId = state?.prunedThroughId ?: 0L
        var checked = 0L
        var rebuiltId: Long? = null
        while (true) {
            val page = logs.findByIdGreaterThanAndIdLessThanEqualOrderByIdAsc(lastId, state?.lastId ?: Long.MAX_VALUE, PageRequest.of(0, PAGE))
            if (page.isEmpty()) break
            for (entry in page) {
                if (entry.prevHash != previousHash) return AuditVerification(false, checked, entry.id, "prev_hash", rebuiltId)
                // 내용 해시가 있는 기록(v2)은 개인정보를 비운 행이 아니면 내용을 다시 계산해 저장된 내용 해시와 맞춘다. 비운 행은 저장된 내용 해시로 사슬만 맞춘다
                if (entry.contentHash != null && entry.redactedAt == null && entry.contentHash != AuditHash.contentOf(entry)) return AuditVerification(false, checked, entry.id, "content", rebuiltId)
                if (entry.hash != AuditHash.of(entry)) return AuditVerification(false, checked, entry.id, "hash", rebuiltId)
                if (entry.action == AuditRecorder.CHAIN_REBUILT) rebuiltId = entry.id
                previousHash = entry.hash
                lastId = entry.id
                checked++
            }
            // 기록이 수백만 건이어도 메모리가 늘지 않게, 다 본 쪽은 영속성 컨텍스트에서 뗀다
            page.forEach(entityManager::detach)
        }
        if (state == null && checked > 0) return AuditVerification(false, checked, lastId, "head", rebuiltId)
        if (state != null && (state.lastId != lastId || state.lastHash != previousHash)) return AuditVerification(false, checked, state.lastId, "head", rebuiltId)
        return AuditVerification(true, checked, rebuiltId = rebuiltId)
    }

    private companion object {
        const val PAGE = 500

        /** 보존 처리와 겹쳤을 때 처음부터 다시 하는 최대 횟수이다. */
        const val MAX_RESTARTS = 3
    }
}
