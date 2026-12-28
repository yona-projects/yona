package dev.yona.repository

import dev.yona.domain.user.User

/**
 * 폴더 목록의 줄마다 붙이는 작성자를 기억해 같은 사람과 그 아바타를 한 번만 찾게 한다. 목록 하나나 상위 폴더 모으기 한 번([CodeBrowserService.ancestors])에만 쓰고 버린다.
 * 찾지 못한 것도 기억한다. 등록하지 않은 커미터는 찾는 데 질의가 여러 번 들고, 폴더의 줄 대부분이 같은 사람의 것이기 때문이다.
 */
class CodeAuthors {

    private val found = HashMap<String, User?>()

    private val avatars = HashMap<Any?, String>()

    /** [key](이메일이나 로그인 아이디)의 사용자이다. 처음 묻는 것만 [find]로 찾는다. [key]가 없으면 `null`이다. */
    fun find(key: String?, find: (String) -> User?): User? {
        if (key.isNullOrEmpty()) return null
        if (key !in found) found[key] = find(key)
        return found[key]
    }

    /** 등록한 사용자이면 [user], 아니면 [email]의 아바타 주소이다. 업로드한 아바타를 찾는 것도 질의이므로 처음 묻는 것만 [make]로 만든다. */
    fun avatar(user: User?, email: String?, make: () -> String): String = avatars.getOrPut(user?.id ?: email, make)
}
