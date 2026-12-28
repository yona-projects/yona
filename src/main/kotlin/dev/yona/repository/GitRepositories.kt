package dev.yona.repository

import dev.yona.config.YonaProperties
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.RefUpdate
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.storage.file.WindowCacheConfig
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import java.io.File

/**
 * Git 저장소의 위치를 정하고 JGit으로 만들고 지우고 연다. v1.6 `playRepository.GitRepository`의
 * `getGitDirectory`, `create`, `delete`, `buildGitRepository`에 해당한다 (D-15).
 *
 * 저장소는 작업 트리가 없는 bare 저장소이며 위치는 `<데이터 디렉터리>/repo/git/<소유자>/<이름>.git`이다.
 * v1.6의 병합용 저장소(`repo/git-merging/...`)는 만들지 않는다. 병합이 받는 저장소 안에서 일어난다(`PullRequestMerger`).
 */
@Component
class GitRepositories @Autowired constructor(private val dataDirectory: DataDirectory, private val properties: YonaProperties) {

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    /** 단위 시험용이다. 기본 브랜치는 기본 설정(`main`)을 따른다. */
    constructor(dataDirectory: DataDirectory) : this(dataDirectory, YonaProperties())

    /** 저장소 디렉터리이다. 소유자와 이름은 URL 디코딩이 끝난 값이다. */
    fun directoryOf(owner: String, name: String): File = File(File(dataDirectory.root(), REPO_PREFIX), "$owner/$name.git")

    /**
     * 작업 트리가 없는 bare 저장소를 만든다. 이미 있으면 JGit이 예외를 던진다.
     * `HEAD`는 설정 `yona.git-default-branch`(기본 `main`)를 가리킨다. v1.6은 JGit 기본값인 `master`였다 (X-22, `decisions.md` A-187).
     */
    fun create(owner: String, name: String) {
        SafeGitRepository.open(directoryOf(owner, name), mustExist = false, bare = true).use {
            it.create(true)
            it.updateRef(Constants.HEAD).link(Constants.R_HEADS + properties.gitDefaultBranch)
        }
    }

    /**
     * 저장소 디렉터리를 지운다. 없으면 아무 일도 하지 않는다.
     *
     * 이미 열었던 저장소가 pack 파일을 붙들고 있으면 지워지지 않으므로, v1.6처럼 JGit의 창 캐시를 다시 설치해
     * 참조를 비운 뒤 지운다.
     */
    fun delete(owner: String, name: String) {
        WindowCacheConfig().install()
        directoryOf(owner, name).deleteRecursively()
    }

    /** 저장소를 연다. 호출한 쪽이 닫아야 한다. 저장소가 없으면 예외이다. */
    fun open(owner: String, name: String): Repository =
        SafeGitRepository.open(directoryOf(owner, name), mustExist = true)

    /**
     * 화면에서 읽으려고 저장소를 연다. 호출한 쪽이 닫아야 한다. 디렉터리가 없어도 예외 없이 **빈 저장소처럼** 열리고 디렉터리를 만들지도 않는다.
     * v1.6의 읽기 경로는 저장소를 열 때 존재를 요구하지 않아(`GitRepository.buildGitRepository`, `setMustExist` 없음) 이관으로 저장소를 옮기지 않았거나
     * 이슈 트래커로만 쓰는 프로젝트도 코드 화면은 "저장소가 비어 있다"는 안내로, 커밋과 태그는 404로 보여 준다. 쓰기 경로는 [open]을 쓴다.
     */
    fun openForRead(owner: String, name: String): Repository =
        SafeGitRepository.open(directoryOf(owner, name), mustExist = false)

    /**
     * Git 스마트 HTTP용으로 저장소를 연다. 디렉터리가 없어도 예외 없이 저장소를 돌려주고 디렉터리를 만들지도 않는다.
     * v1.6 `GitRepository.buildGitRepository`가 `setMustExist`를 쓰지 않아, 프로젝트 행만 있고 디렉터리가 없을 때도 `info/refs`가
     * 빈 저장소와 같은 광고를 200으로 돌려주기 때문이다.
     */
    fun openForHttp(owner: String, name: String): Repository =
        SafeGitRepository.open(directoryOf(owner, name), mustExist = false)

    /**
     * 저장소 디렉터리를 다른 소유자나 이름의 위치로 옮긴다 (v1.6 `GitRepository.move`). 원래 디렉터리가 없으면 옮길 것이 없다고
     * 보고 성공으로 처리한다. 옮기지 못하면 `false`이다.
     *
     * 이미 열었던 저장소가 파일을 붙들고 있을 수 있으므로 JGit의 창 캐시를 다시 설치한 뒤 옮긴다.
     */
    fun move(owner: String, name: String, newOwner: String, newName: String): Boolean {
        WindowCacheConfig().install()
        val source = directoryOf(owner, name)
        val target = directoryOf(newOwner, newName)
        source.setWritable(true)
        return try {
            if (source.exists()) {
                target.parentFile.mkdirs()
                java.nio.file.Files.move(source.toPath(), target.toPath())
            }
            true
        } catch (e: java.io.IOException) {
            false
        }
    }

    /**
     * 원본 저장소를 포크 저장소로 복제한다 (v1.6 `GitRepository.cloneLocalRepository`).
     *
     * v1.6은 먼저 객체 파일을 하드 링크로 거는 방법을 시도하지만, `Repository.create()`(= `create(false)`)가 이름이 `.git`으로 끝나지 않는
     * 디렉터리에서 작업 트리가 없어 항상 `NoWorkTreeException`을 던진다. 그래서 모든 포크는 실제로는 폴백인 복제(`Git.cloneRepository()`,
     * bare, 모든 브랜치)로 만들어진다. 결과는 `remote.origin`(원본의 canonical 절대 경로)과 원본 HEAD 브랜치의 `branch.<이름>` 설정이 붙은
     * bare 저장소이고, `refs/heads/` 아래의 브랜치와 태그만 복사한다. `refs/yona/` 아래의 PR용 ref는 복사하지 않는다 (2026-10-27 P-10 결정 4, S1 명세 8번).
     * 하드 링크 시도는 실행된 적이 없는 코드이므로 옮기지 않는다.
     */
    fun cloneLocal(owner: String, name: String, forkOwner: String, forkName: String) {
        // 같은 이름의 프로젝트가 없는데 디렉터리가 남아 있으면 이전에 실패한 흔적이므로 지우고 시작한다 (`createRepository`와 같다).
        delete(forkOwner, forkName)
        // v1.6 `getGitDirectoryURL`은 file: URI가 아니라 canonical 절대 경로 문자열이다
        cloneFrom(directoryOf(owner, name).canonicalPath, forkOwner, forkName, null, null)
        // 빈 원본을 복제하면 JGit 7.x는 init.defaultBranch를 따를 수 있다. 원본 HEAD가 가리키는 브랜치를 그대로 쓴다.
        open(owner, name).use { origin ->
            val target = origin.exactRef("HEAD")?.takeIf { it.isSymbolic }?.target?.name?.takeIf { SafeGitRepository.isBranch(it) } ?: return
            open(forkOwner, forkName).use { forked ->
                if (forked.exactRef("HEAD")?.target?.name != target) forked.updateRef("HEAD").link(target)
            }
        }
    }

    /**
     * 다른 Git 저장소를 통째로(모든 브랜치) bare 저장소로 복제한다 (v1.6 `GitRepository.cloneRepository(gitUrl, project[, id, pw])`).
     * [authId]나 [authPw]가 있으면 사용자 이름과 비밀번호로 인증한다.
     */
    fun cloneRemote(owner: String, name: String, url: String, authId: String?, authPw: String?) {
        // 같은 이름의 프로젝트가 없는데 디렉터리가 남아 있으면 이전에 실패한 흔적이므로 지우고 시작한다 (`createRepository`와 같다).
        delete(owner, name)
        val credentials = if (authId.isNullOrEmpty() && authPw.isNullOrEmpty()) null
        else org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider(authId.orEmpty(), authPw.orEmpty())
        cloneFrom(url, owner, name, credentials, if (properties.importAllowLocalSources) null else GuardedHttpConnections(properties.importTrustProxyDns).callback)
    }

    /**
     * [url]의 브랜치와 태그를 새 bare 저장소로 가져온다. JGit의 `CloneCommand`와 결과(원격 설정, 기본 브랜치)가 같다.
     *
     * `CloneCommand`는 원격이 알린 참조 이름과 `HEAD`의 대상을 검사 없이 파일 경로로 써서, 악의적인 서버가 이 서버의 다른 저장소를 고칠 수 있다(A-709). 그래서 이름을 먼저 받아
     * 올바른 것만 고르고, 쓸 이름을 하나씩 정해 가져온다. 원격이 두 번째에 다른 이름을 보내도 정한 이름에만 쓴다.
     */
    private fun cloneFrom(url: String, owner: String, name: String, credentials: org.eclipse.jgit.transport.CredentialsProvider?, guard: org.eclipse.jgit.api.TransportConfigCallback?) {
        val advertised = try {
            org.eclipse.jgit.api.Git.lsRemoteRepository().setRemote(url).setTimeout(REMOTE_TIMEOUT_SECONDS).setCredentialsProvider(credentials).setTransportConfigCallback(guard).call()
        } catch (e: org.eclipse.jgit.api.errors.TransportException) {
            // 저장소가 없는 주소를 `CloneCommand`는 잘못된 주소로 알리는데 `LsRemoteCommand`는 전송 오류로 알린다. 안내 문구가 갈리므로 맞춘다
            if (generateSequence<Throwable>(e) { it.cause }.any { it is org.eclipse.jgit.errors.NoRemoteRepositoryException }) throw org.eclipse.jgit.api.errors.InvalidRemoteException(e.message, e)
            throw e
        }
        val refs = advertised.filter { (SafeGitRepository.isBranch(it.name) || SafeGitRepository.isTag(it.name)) && it.objectId != null }
        SafeGitRepository.open(directoryOf(owner, name), mustExist = false, bare = true).use { repository ->
            repository.create(true)
            repository.config.setString("remote", "origin", "url", withoutCredentials(url))
            repository.config.setString("remote", "origin", "fetch", "+refs/heads/*:refs/heads/*")
            repository.config.save()
            if (refs.isNotEmpty()) {
                org.eclipse.jgit.api.Git(repository).fetch().setRemote(url).setTimeout(REMOTE_TIMEOUT_SECONDS).setCredentialsProvider(credentials).setTransportConfigCallback(guard)
                    .setTagOpt(org.eclipse.jgit.transport.TagOpt.NO_TAGS)
                    .setRefSpecs(refs.map { org.eclipse.jgit.transport.RefSpec().setSourceDestination(it.name, it.name).setForceUpdate(true) }).call()
                // 가져온 주소가 적히는 파일이다. 서버의 저장소에서는 쓰지 않는다
                File(repository.directory, Constants.FETCH_HEAD).delete()
            }
            val branches = refs.map { it.name }.filter { it.startsWith(Constants.R_HEADS) }
            val head = advertised.firstOrNull { it.name == Constants.HEAD }
            val target = head?.takeIf { it.isSymbolic }?.target?.name?.takeIf { it in branches }
                // 옛 서버는 `HEAD`의 대상을 알리지 않는다. 같은 커밋을 가리키는 브랜치를 찾는다
                ?: head?.objectId?.let { id -> refs.filter { it.name in branches && it.objectId == id }.map { it.name }.sortedBy { it != Constants.R_HEADS + Constants.MASTER }.firstOrNull() }
                ?: (Constants.R_HEADS + properties.gitDefaultBranch)
            repository.updateRef(Constants.HEAD).link(target)
            if (target in branches) {
                repository.config.setString("branch", target.removePrefix(Constants.R_HEADS), "remote", "origin")
                repository.config.setString("branch", target.removePrefix(Constants.R_HEADS), "merge", target)
                repository.config.save()
            }
        }
    }

    /** 저장소 설정에 적을 주소이다. 주소에 사용자 이름과 비밀번호(토큰)를 적었으면 뺀다. 그대로 적으면 저장소 폴더를 읽을 수 있는 사람과 백업에 남는다(A-716). */
    private fun withoutCredentials(url: String): String = try {
        val uri = org.eclipse.jgit.transport.URIish(url)
        // ssh의 사용자 이름은 비밀이 아니고 주소의 일부이다
        if (uri.scheme == "http" || uri.scheme == "https") uri.setUser(null).setPass(null).toPrivateString() else if (uri.pass != null) uri.setPass(null).toPrivateString() else url
    } catch (e: java.net.URISyntaxException) {
        url
    }

    /**
     * 예전에 가져온 저장소의 설정과 `FETCH_HEAD`에 남은 비밀번호를 지우고, 고친 저장소 수를 돌려준다(A-716). 전에는 주소에 적은 비밀번호를 그대로 저장했다. 멱등하다.
     * 한 저장소를 고치지 못해도 나머지는 계속한다.
     */
    fun removeStoredCredentials(): Int = File(dataDirectory.root(), REPO_PREFIX).listFiles().orEmpty().filter { it.isDirectory }
        .flatMap { owner -> owner.listFiles().orEmpty().filter { it.isDirectory && it.name.endsWith(".git") } }
        .count { directory ->
            try {
                removeStoredCredentials(directory)
            } catch (e: Exception) {
                log.warn("저장소 설정에 남은 비밀번호를 지우지 못했다: {}", directory, e)
                false
            }
        }

    /** 두 파일은 따로 고친다. `FETCH_HEAD`를 읽거나 지우지 못해도 설정에 남은 비밀번호는 지운다. */
    private fun removeStoredCredentials(directory: File): Boolean {
        val configured = cleanConfig(File(directory, "config"))
        val fetchHead = File(directory, Constants.FETCH_HEAD)
        if (!fetchHead.isFile || !URL_WITH_USER.containsMatchIn(fetchHead.readText())) return configured
        java.nio.file.Files.delete(fetchHead.toPath())
        return true
    }

    private fun cleanConfig(file: File): Boolean {
        if (!file.isFile || !URL_WITH_USER.containsMatchIn(file.readText())) return false
        val config = org.eclipse.jgit.storage.file.FileBasedConfig(file, org.eclipse.jgit.util.FS.DETECTED).apply { load() }
        var changed = false
        for (remote in config.getSubsections("remote")) {
            val url = config.getString("remote", remote, "url") ?: continue
            val clean = withoutCredentials(url)
            if (clean != url) { config.setString("remote", remote, "url", clean); changed = true }
        }
        if (changed) config.save()
        return changed
    }

    /** 저장소의 브랜치, 태그, 원격 참조 이름을 이름순으로 돌려준다 (v1.6 `GitRepository.getRefNames`). */
    fun refNames(owner: String, name: String): List<String> = openForRead(owner, name).use { repository ->
        repository.refDatabase.refs.map { it.name }.filter { ref -> WELL_KNOWN_PREFIXES.any { ref.startsWith(it) } }.sorted()
    }

    /**
     * 저장소의 기본 브랜치(`HEAD`가 가리키는 참조) 이름이다. 예: `refs/heads/master`. 저장소 디렉터리가 없으면 빈 저장소를 만들 때 `HEAD`가 가리킬
     * 브랜치(`yona.git-default-branch`)를 돌려준다([openForRead]).
     */
    fun defaultBranch(owner: String, name: String): String =
        openForRead(owner, name).use { it.findRef(Constants.HEAD)?.target?.name ?: (Constants.R_HEADS + properties.gitDefaultBranch) }

    /** 저장소의 기본 브랜치를 [target]으로 바꾼다. 바꾸지 못하면 [java.io.IOException]이다. */
    fun setDefaultBranch(owner: String, name: String, target: String) {
        // JGit은 이름을 검사하지 않고 `HEAD`에 적는다. 다른 저장소의 파일을 가리키지 못하게 브랜치 이름만 받는다(A-709)
        require(SafeGitRepository.isBranch(target)) { "올바른 브랜치 이름이 아닙니다: $target" }
        open(owner, name).use { repository ->
            val result = repository.updateRef(Constants.HEAD).link(target)
            if (result != RefUpdate.Result.NEW && result != RefUpdate.Result.FORCED && result != RefUpdate.Result.NO_CHANGE) {
                throw java.io.IOException("Failed to update symbolic ref, got: $result")
            }
        }
    }

    private companion object {
        /** 사용자 이름이나 비밀번호가 든 주소이다. */
        val URL_WITH_USER = Regex("://[^/\\s]*@")

        /** 브랜치, 태그, 원격 참조의 접두어이다. */
        val WELL_KNOWN_PREFIXES = listOf(Constants.R_HEADS, Constants.R_TAGS, Constants.R_REMOTES)

        /** 데이터 디렉터리 아래의 Git 저장소 위치이다 (v1.6 `GitRepository.repoPrefix`). */
        const val REPO_PREFIX = "repo/git"

        /** 다른 서버에서 복제할 때 응답을 기다리는 시간(초)이다. 데이터가 이만큼 오지 않으면 실패로 끝낸다. v1.6은 끝없이 기다렸다(A-699). */
        const val REMOTE_TIMEOUT_SECONDS = 60
    }
}
