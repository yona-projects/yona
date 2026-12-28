package dev.yona.repository

import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.stereotype.Component

/** 서버를 시작할 때 예전에 가져온 저장소의 설정에 남은 비밀번호를 지운다(A-716, [GitRepositories.removeStoredCredentials]). 멱등하다. */
@Component
class StoredCredentialCleanup(private val repositories: GitRepositories) : ApplicationRunner {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun run(args: ApplicationArguments) {
        val cleaned = repositories.removeStoredCredentials()
        if (cleaned > 0) log.info("가져온 저장소 {}개의 설정에서 주소에 든 비밀번호를 지웠다. 그 비밀번호나 토큰은 바꾸는 것이 좋다", cleaned)
    }
}
