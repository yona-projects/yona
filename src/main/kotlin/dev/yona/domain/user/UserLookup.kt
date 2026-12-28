package dev.yona.domain.user

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * 이메일 주소로 사용자를 찾는다. v1.6 `User.findByEmail`(`app/models/User.java:337-355`)에 해당한다.
 *
 * 먼저 대표 이메일이 정확히 같은 사용자를, 없으면 인증이 끝난 보조 이메일의 사용자를, 그래도 없으면 대소문자를 무시하고 대표 이메일이
 * 같은 사용자를 찾는다. 커밋 작성자를 사용자로 연결할 때 쓴다. 찾지 못하면 `null`이며 v1.6의 "이메일만 가진 익명 사용자"에 해당한다.
 */
@Component
class UserLookup(private val users: UserRepository, private val emails: EmailRepository) {

    @Transactional(readOnly = true)
    fun findByEmail(email: String?): User? {
        if (email.isNullOrEmpty()) return null
        users.findByEmail(email)?.let { return it }
        emails.findByEmailIgnoreCaseAndValid(email, true).firstOrNull { it.email == email }?.user?.let { return it }
        return users.findFirstByEmailIgnoreCaseOrderById(email)
    }

    /** 이메일 여러 개를 [findByEmail]과 같은 순서로 한꺼번에 찾는다. 찾지 못한 이메일은 담지 않는다. */
    @Transactional(readOnly = true)
    fun findAllByEmail(addresses: Collection<String?>): Map<String, User> {
        val found = HashMap<String, User>()
        for (chunk in addresses.filterNot { it.isNullOrEmpty() }.filterNotNull().distinct().chunked(1000)) {
            val lowered = chunk.map { it.lowercase() }.distinct()
            val candidates = users.findAllByLowerEmailIn(lowered)
            val exact = candidates.associateBy { it.email }
            val valid = emails.findValidByLowerEmailIn(lowered).filter { it.user != null }.groupBy { it.email }.mapValues { it.value.first().user }
            val ignoringCase = candidates.groupBy { it.email.orEmpty().lowercase() }.mapValues { it.value.first() }
            for (address in chunk) (exact[address] ?: valid[address] ?: ignoringCase[address.lowercase()])?.let { found[address] = it }
        }
        return found
    }
}
