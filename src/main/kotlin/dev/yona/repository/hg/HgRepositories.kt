package dev.yona.repository.hg

import dev.yona.config.YonaProperties
import dev.yona.repository.DataDirectory
import io.github.search5.hg4j.HgEnvironment
import io.github.search5.hg4j.OpenOptions
import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.transport.AddressPolicy
import io.github.search5.hg4j.transport.Credentials
import org.springframework.stereotype.Component
import java.io.File
import java.io.IOException

/**
 * Mercurial 저장소의 위치를 정하고 hg4j로 만들고 지우고 연다(X-7, D-86). Git의 [dev.yona.repository.GitRepositories], Subversion의
 * [dev.yona.repository.svn.SvnRepositories]에 해당한다.
 *
 * 저장소는 `<데이터 디렉터리>/repo/hg/<소유자>/<이름>` 디렉터리이고 그 안의 `.hg`가 실제 저장소이다. 서버 저장소라 작업 파일은 두지 않는다.
 *
 * Yona는 Mercurial의 이름표(bookmark)를 브랜치로 보인다(D-86 1번): 참조 이름은 이름표가 `refs/heads/<이름>`, 태그가 `refs/tags/<이름>`이다. 이름표가
 * 있어도 기본 브랜치는 이름 붙은 브랜치 `default`이고(D-147) 이것도 `refs/heads/default`로 보인다([HgRevisions]).
 */
@Component
class HgRepositories(private val dataDirectory: DataDirectory, private val properties: YonaProperties = YonaProperties()) {

    /**
     * 모든 저장소 핸들과 wire 서버가 함께 쓰는 hg4j 환경이다. 동시 요청 한도는 환경 객체마다 세므로 응용에 하나만 둔다.
     * 예약 이름표([RESERVED_BOOKMARK_PREFIX])는 HTTP와 SSH의 교환에서 숨긴다.
     */
    private val environment: HgEnvironment = HgEnvironment.builder()
        .bookmarkExclusion { it.startsWith(RESERVED_BOOKMARK_PREFIX) }
        .addressPolicy(addressPolicy(properties.importAllowLocalSources))
        // 받은 체인지셋을 확정하기 전의 검사 자리이다. 서버 요청은 같은 이름의 훅으로 덮어쓰고([HgHooks]), 그 밖의 쓰기는 그대로 통과한다
        // 서버는 non-publishing이다. draft topic을 남기려는 것이며, topic 없는 커밋은 push를 받은 뒤 public으로 바꾼다(D-148, [HgTopics])
        .configOverride("phases", "publish", "false")
        .configOverride("hooks", "pretxnchangegroup.yona", "java:$RECEIVE_HOOK")
        // 받은 내용(phase 변경까지)이 모두 적용된 뒤의 검사 자리이다. 위와 같이 서버 요청이 덮어쓴다
        .configOverride("hooks", "pretxnclose.yona", "java:$CLOSE_HOOK")
        .hooks(io.github.search5.hg4j.hooks.HgHooks.builder().named(RECEIVE_HOOK) { true }.named(CLOSE_HOOK) { true }.build())
        .build()

    private fun options(owner: String, name: String): OpenOptions = OpenOptions.defaults().environment(environment).displayName("$owner/$name").evolutionExchange(true)

    /**
     * 저장소 사이에 옮기는 내용을 잠시 두는 새 폴더이다. 쓴 뒤 호출한 쪽이 지운다. 비공개 저장소의 내용이 담기므로 서버의 다른 계정이 읽는 공용 임시 폴더가 아니라
     * 데이터 디렉터리 아래에 이 프로세스의 계정만 읽을 수 있게 만든다.
     */
    fun temporaryDirectory(): File {
        val parent = File(dataDirectory.root(), "tmp/hg").also { it.mkdirs() }
        return java.nio.file.Files.createTempDirectory(parent.toPath(), "transfer-").toFile()
    }

    /** Mercurial 저장소들이 모여 있는 폴더이다(`repo/hg`). */
    fun rootDirectory(): File = File(dataDirectory.root(), REPO_PREFIX)

    /** 저장소 디렉터리이다. 소유자와 이름은 URL 디코딩이 끝난 값이다. */
    fun directoryOf(owner: String, name: String): File = File(File(dataDirectory.root(), REPO_PREFIX), "$owner/$name")

    /** 저장소를 만든다. 이미 있으면 hg4j가 예외를 던진다. */
    fun create(owner: String, name: String) {
        val directory = directoryOf(owner, name)
        val existed = directory.exists()
        directory.mkdirs()
        try {
            Hg.init().setDirectory(directory.toPath()).setOptions(options(owner, name)).call().close()
            enableLfs(directory)
        } catch (e: Exception) {
            // hg4j는 이번 호출이 만든 `.hg`만 치우므로 새로 만든 폴더는 여기에서 치운다
            if (!existed) directory.deleteRecursively()
            throw e
        }
    }

    private fun enableLfs(directory: File) {
        File(directory, ".hg/hgrc").appendText("[extensions]\nlfs =\n\n[experimental]\nlfs.disableusercache = true\n\n[lfs]\nurl = null://\n")
    }

    /**
     * 원본 저장소를 포크 저장소로 복제한다(X-7 7a). 빈 저장소를 만들어 원본에서 체인지셋을 가져온다: 이름표는 함께 오고 태그는 `.hgtags`로 오며, 원본의
     * secret 체인지셋은 hg4j가 원본을 읽을 때 숨기므로 오지 않는다(풀 리퀘스트가 가져온 숨은 체인지셋, D-87). `hg init` 뒤 `hg pull`은 작업 파일과 dirstate를 만들지 않는 원본 hg의
     * 서버 저장소 만드는 방식이다(hg4j `PullCommand`는 원본처럼 dirstate를 건드리지 않는다, hg4j 수정 `c583a0c`).
     *
     * 복제하다 실패하면 만들다 만 포크 디렉터리를 지운다.
     *
     * @throws IOException 원본이 없거나 복제하지 못했을 때
     */
    fun cloneLocal(owner: String, name: String, forkOwner: String, forkName: String) {
        val source = directoryOf(owner, name)
        if (!File(source, ".hg").isDirectory) throw IOException("Mercurial 저장소가 없습니다: ${source.path}")
        val target = directoryOf(forkOwner, forkName)
        val existed = target.exists()
        target.parentFile.mkdirs()
        try {
            // fork는 보이는 체인지셋만 옮기므로 비공개(secret)인 풀 리퀘스트 head는 따라가지 않는다. LFS 본문도 함께 옮긴다
            open(owner, name).use { hg -> hg.fork().setDestination(target.toPath()).setDestinationName("$forkOwner/$forkName").call() }
            enableLfs(target)
        } catch (e: Exception) {
            if (!existed) delete(forkOwner, forkName)
            throw if (e is IOException) e else IOException("포크하지 못했습니다: ${e.message}", e)
        }
    }

    /**
     * 다른 Mercurial 저장소를 [url]에서 가져온다. [authId]나 [authPw]가 있으면 그것으로 인증한다. 실패하거나 제한 시간([YonaProperties.importTimeout])을 넘기면
     * 만들다 만 저장소를 지우고 예외를 던진다. 응답이 멈춘 원격은 hg4j의 읽기 제한 시간이 먼저 끊고, 이 제한은 아주 느리게 계속 보내는 원격을 막는다.
     */
    fun cloneRemote(owner: String, name: String, url: String, authId: String?, authPw: String?) {
        delete(owner, name)
        create(owner, name)
        try {
            open(owner, name).use { hg ->
                val pull = hg.pull().setSource(url).setTimeout(properties.importTimeout)
                if (!authId.isNullOrEmpty() || !authPw.isNullOrEmpty()) {
                    pull.setCredentials(Credentials.password(authId.orEmpty(), authPw.orEmpty().toCharArray()))
                }
                pull.call()
                // 원격이 non-publishing이면 topic 없는 커밋도 draft로 온다. 이 서버에 draft로 남는 것은 topic뿐이어야 한다(D-148)
                HgTopics.publishAllPlain(hg)
            }
        } catch (e: Exception) {
            delete(owner, name)
            throw e
        }
    }

    /** 저장소 디렉터리를 지운다. 없으면 아무 일도 하지 않는다. */
    fun delete(owner: String, name: String) {
        directoryOf(owner, name).deleteRecursively()
    }

    /** 저장소 디렉터리를 다른 소유자나 이름의 위치로 옮긴다. 원래 디렉터리가 없으면 성공이고, 옮기지 못하면 `false`이다. */
    fun move(owner: String, name: String, newOwner: String, newName: String): Boolean {
        val source = directoryOf(owner, name)
        val target = directoryOf(newOwner, newName)
        source.setWritable(true)
        return try {
            if (source.exists()) {
                target.parentFile.mkdirs()
                java.nio.file.Files.move(source.toPath(), target.toPath())
            }
            true
        } catch (e: IOException) {
            false
        }
    }

    /**
     * 저장소를 연다. 호출한 쪽이 닫아야 한다.
     *
     * @throws IOException 저장소가 없거나 열 수 없을 때
     */
    fun open(owner: String, name: String): Hg {
        val directory = directoryOf(owner, name)
        if (!File(directory, ".hg").isDirectory) throw IOException("Mercurial 저장소가 없습니다: ${directory.path}")
        return Hg.open(directory.toPath(), options(owner, name))
    }

    /**
     * 커밋을 확정하기 직전에 [unchanged]를 확인하는 훅이다. 저장소 잠금 안에서 확정된 상태를 새로 읽어 넘기므로, 기준을 읽은 뒤 다른 push가 끝났으면 알 수 있다.
     * 거짓이면 커밋을 만들지 않고 [io.github.search5.hg4j.errors.HgErrorKind.HOOK]으로 거절한다. 이름표는 hg4j가 기대 값을 견주지만 이름 붙은 브랜치에는 그런
     * 검사가 없어 쓴다.
     */
    fun committingIf(owner: String, name: String, unchanged: (Hg) -> Boolean): io.github.search5.hg4j.hooks.HgHooks =
        io.github.search5.hg4j.hooks.HgHooks.builder().onPreCommitChangeset { open(owner, name).use(unchanged) }.build()

    /** [committingIf]와 같되 커밋이 아니라 phase를 바꾸는 명령처럼 트랜잭션을 확정하는 명령에 쓴다. */
    fun closingIf(owner: String, name: String, unchanged: (Hg) -> Boolean): io.github.search5.hg4j.hooks.HgHooks =
        io.github.search5.hg4j.hooks.HgHooks.builder().named(RECEIVE_HOOK) { true }.named(CLOSE_HOOK) { open(owner, name).use(unchanged) }.build()

    /** 브랜치(`default`와 이름표, `refs/heads/<이름>`)와 태그(`refs/tags/<이름>`)를 이름순으로 모은다. 가상 태그 `tip`은 뺀다. */
    fun refNames(owner: String, name: String): List<String> = open(owner, name).use { hg ->
        (HgRevisions.branchNames(hg).map { HEADS + it } + HgRevisions.tags(hg).keys.map { TAGS + it }).sorted()
    }

    /** 기본 브랜치이다. Mercurial은 이름 붙은 브랜치 `default`로 고정하며 저장소마다 바꾸지 않는다. */
    fun defaultBranch(owner: String, name: String): String = HEADS + DEFAULT_BRANCH

    companion object {
        /**
         * hg4j의 원격 주소 정책이다. 기본 정책은 루프백, 링크 로컬, 메타데이터 주소와 서버 안의 경로를 거절한다. 설정([YonaProperties.importAllowLocalSources])으로
         * 허용한 때에만 서버 안의 경로와 루프백을 받는다(가져오기 시험과 사내 이전용).
         */
        private fun addressPolicy(allowLocal: Boolean): AddressPolicy =
            if (allowLocal) AddressPolicy.builder().allowLocalSources(true).allow("127.0.0.0/8").allow("::1").build() else AddressPolicy.defaults()

        /** 받은 체인지셋을 확정하기 전에 부르는 hg4j 훅 이름이다. */
        const val RECEIVE_HOOK = "yona-receive"

        /** 받은 내용을 모두 적용하고 트랜잭션을 닫기 전에 부르는 hg4j 훅 이름이다. */
        const val CLOSE_HOOK = "yona-close"

        /** 데이터 디렉터리 아래의 Mercurial 저장소 위치이다. */
        const val REPO_PREFIX = "repo/hg"

        /** 이름표를 브랜치로 나타내는 접두어이다. */
        const val HEADS = "refs/heads/"

        /** 태그의 접두어이다. */
        const val TAGS = "refs/tags/"

        /** 풀 리퀘스트의 숨은 참조로 예약한 이름표 접두어이다(D-87). 브랜치 목록과 이름 풀이에서 빼고 푸시를 거부한다. Git의 `refs/yona/`에 해당한다. */
        const val RESERVED_BOOKMARK_PREFIX = "yona/"

        /** 아무것도 지정하지 않은 커밋이 속하는 이름 붙은 브랜치이며 Yona의 기본 브랜치이다. */
        const val DEFAULT_BRANCH = "default"
    }
}
