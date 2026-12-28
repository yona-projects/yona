package dev.yona.repository

import dev.yona.config.YonaProperties
import dev.yona.domain.project.Project
import dev.yona.io.CharsetDetection
import dev.yona.security.AvatarService
import dev.yona.util.SiteUrls
import org.eclipse.jgit.api.ArchiveCommand
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.archive.ZipFormat
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.TreeWalk
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.stereotype.Component
import java.io.OutputStream

/**
 * Git 저장소의 폴더와 파일 정보를 JGit으로 읽는 [CodeReader] 구현이다. v1.6 `GitRepository.getMetaDataFromPath`, `treeAsJson`, `fileAsJson`,
 * `ObjectFinder`, `extendPath`, `isIntermediateFolder`, `getRawFile`, `getArchive`(`app/playRepository/GitRepository.java`)에 해당한다.
 *
 * 결과는 화면과 JSON 응답이 함께 쓰는 맵이다. 항목마다 마지막으로 바꾼 커밋(작성자, 메시지, 시각)을 담는다. 이 커밋은 v1.6의
 * 빠른 경로를 옮긴 [ObjectFinder]가 커밋을 거슬러 오르며 객체가 바뀐 시점으로 찾는다. 병합이 있는 이력에서는 `git log -1`의 결과와 다를 수 있다.
 */
@Component
class GitCodeReader(
    private val git: GitRepositories,
    private val userLookup: dev.yona.domain.user.UserLookup,
    private val avatars: AvatarService,
    private val messages: MessageSource,
    private val properties: YonaProperties,
    private val siteUrls: SiteUrls
) : CodeReader {

    override val type: dev.yona.domain.vcs.VcsType get() = dev.yona.domain.vcs.VcsType.GIT

    private fun open(project: Project): Repository = git.openForRead(requireNotNull(project.owner), requireNotNull(project.name))

    /** 저장소에 브랜치, 태그, 원격 참조가 하나도 없으면 `true`이다 (v1.6 `GitRepository.isEmpty`). */
    override fun isEmpty(project: Project): Boolean = git.refNames(requireNotNull(project.owner), requireNotNull(project.name)).isEmpty()

    override fun metaData(project: Project, revision: String?, path: String, authors: CodeAuthors): Map<String, Any?>? = open(project).use { repository ->
        val head = resolveCommit(repository, revision ?: Constants.HEAD) ?: return null
        if (path.isEmpty()) return folder(repository, project, "", head.tree, head, authors)
        TreeWalk.forPath(repository, path, head.tree)?.use { walk ->
            if (walk.isSubtree) folder(repository, project, path, walk.getObjectId(0), head, authors) else file(repository, walk, head, authors)
        }
    }

    override fun isIntermediateFolder(project: Project, path: String): Boolean = open(project).use { isIntermediateFolder(it, path) }

    /** Git은 내용마다 정해진 blob 번호가 있어 파일을 읽지 않는다. */
    override fun fileId(project: Project, revision: String, path: String): String? = open(project).use { repository ->
        val id = repository.resolve(revision) ?: return null
        val tree = try { RevWalk(repository).use { it.parseTree(id) } } catch (e: Exception) { return null }
        TreeWalk.forPath(repository, path, tree)?.takeUnless { it.isSubtree }?.getObjectId(0)?.name
    }

    override fun rawFile(project: Project, revision: String, path: String): ByteArray? = open(project).use { repository ->
        val tree = resolveTree(repository, revision) ?: return null
        TreeWalk.forPath(repository, path, tree)?.use { walk -> if (walk.isSubtree) null else repository.openEntry(walk).bytes }
    }

    /**
     * 파일이 JGit의 큰 객체 한도(`core.streamFileThreshold`, 50MB)를 넘으면 메모리에 올리지 않고 흘려보낼 수 있게 크기와 앞부분, 스트림 열기를 돌려준다.
     * 한도 이하이거나 파일이 없으면 `null`이다(그때는 [rawFile]을 쓴다). v1.6은 `getBytes()`가 `LargeObjectException`을 던져 500이었다(R-115).
     */
    override fun largeRawFile(project: Project, revision: String, path: String): LargeRawFile? {
        val repository = open(project)
        try {
            val loader = resolveTree(repository, revision)?.let { TreeWalk.forPath(repository, path, it) }?.use { walk -> if (walk.isSubtree) null else repository.openEntry(walk) }
            if (loader == null || !loader.isLarge) return null.also { repository.close() }
            val prefix = loader.openStream().use { it.readNBytes(MIME_SNIFF_BYTES) }
            return LargeRawFile(loader.size, prefix, repository) { loader.openStream() }
        } catch (e: Exception) {
            repository.close()
            throw e
        }
    }

    override fun archive(project: Project, branch: String, out: OutputStream) {
        open(project).use { repository ->
            val id = repository.resolve(branch) ?: return
            // v1.6 JGit 4.5는 항목의 수정 시각을 내려받는 시각으로 쓴다. 7.x는 커밋 시각을 쓰므로 트리로 지정해 맞춘다
            val tree = repository.resolve("$branch^{tree}") ?: id
            // 형식 등록은 참조 수를 세므로 여러 내려받기가 함께 등록하고 풀어도 된다. 응답으로 쓰는 동안 잠그면 느리게 받는 한 사람이 다른 내려받기를 모두 막는다
            ArchiveCommand.registerFormat("zip", ZIP_FORMAT)
            try {
                Git(repository).archive().setTree(tree).setFormat("zip").setOutputStream(out).call()
            } finally {
                ArchiveCommand.unregisterFormat("zip")
            }
        }
    }

    // --- 폴더 ---

    /** [tree]는 [head] 커밋에서 [basePath] 폴더의 트리이다. */
    private fun folder(repository: Repository, project: Project, basePath: String, tree: ObjectId, head: RevCommit, authors: CodeAuthors): Map<String, Any?>? {
        // v1.6 `ObjectFinder`: git log -1 과 달리 객체 번호를 부모와 비교해 마지막으로 바뀐 커밋을 찾는다
        val found = TreeWalk(repository).use { walk ->
            walk.addTree(tree)
            ObjectFinder(repository, basePath, walk, head.id, { entry, commit -> describe(entry, commit, project, authors) }, { name -> extendPath(repository, basePath, name) })
        }.find()
        if (found.isEmpty()) return null
        return linkedMapOf("type" to "folder", "data" to found)
    }

    /** 폴더 항목에 마지막으로 바꾼 커밋의 정보를 채운다. */
    private fun describe(entry: MutableMap<String, Any?>, commit: RevCommit, project: Project, authors: CodeAuthors) {
        val email = commit.authorIdent.emailAddress
        val user = authors.find(email, userLookup::findByEmail)
        entry["msg"] = commit.shortMessage
        entry["avatar"] = authors.avatar(user, email) { avatar(user, email) }
        entry["userName"] = user?.name ?: messages.getMessage("user.notExists.name", null, LocaleContextHolder.getLocale())
        entry["userLoginId"] = user?.loginId.orEmpty()
        entry["createdDate"] = commit.commitTime * 1000L
        entry["author"] = commit.authorIdent.name
        val shortId = commit.abbreviate(7).name()
        entry["commitId"] = shortId
        entry["commitUrl"] = siteUrls.path(dev.yona.util.UrlPaths.projectPath(project.owner, project.name) + "/commit/$shortId")
    }

    /**
     * 작성자 아바타 주소이다 (v1.6 `GitRepository.getAvatar`). 등록하지 않은 커미터는 **커밋 이메일**의 Gravatar(크기 34)이고, 등록한 사용자는
     * 업로드한 아바타 또는 그 사용자 이메일의 Gravatar(크기 64, `User.avatarUrl()`의 기본값)이다.
     */
    private fun avatar(user: dev.yona.domain.user.User?, commitEmail: String?): String =
        if (user == null) avatars.gravatarUrl(commitEmail, AVATAR_SIZE) else avatars.avatarUrl(user)

    // --- 파일 ---

    private fun file(repository: Repository, walk: TreeWalk, head: RevCommit, authors: CodeAuthors): Map<String, Any?> {
        val commit = Git(repository).use { git -> git.log().add(head).addPath(walk.pathString).call().iterator().next() }
        val user = authors.find(commit.authorIdent.emailAddress, userLookup::findByEmail)
        val time = commit.commitTime * 1000L
        val result = linkedMapOf<String, Any?>("type" to "file", "msg" to commit.shortMessage)
        result["author"] = commit.authorIdent.name
        result["avatar"] = authors.avatar(user, commit.authorIdent.emailAddress) { avatar(user, commit.authorIdent.emailAddress) }
        result["userName"] = user?.name ?: messages.getMessage("user.notExists.name", null, LocaleContextHolder.getLocale())
        result["userLoginId"] = user?.loginId.orEmpty()
        result["createdDate"] = time
        result["commitMessage"] = commit.shortMessage
        result["commiter"] = commit.committerIdent.name
        result["commitDate"] = time
        result["commitId"] = head.name
        val loader = repository.openEntry(walk)
        result["size"] = loader.size
        val binary = loader.openStream().use { dev.yona.io.RawTextBinary.isBinary(it) }
        result["isBinary"] = binary
        if (!binary && loader.size <= properties.codeBrowserMaxFileSize) {
            val bytes = loader.bytes
            result["data"] = String(bytes, charset(CharsetDetection.detect(bytes)))
        }
        // v1.6 getMetaDataFromPath: 이름과 내용으로 종류만 감지한다 (문자 집합 없음)
        // v1.6 `new Tika().detect(file.openStream(), meta)`는 스트림의 앞부분만 읽는다. 전체를 읽으면 큰 파일에서 LargeObjectException이 난다
        result["mimeType"] = dev.yona.io.MediaTypes.detectRaw(loader.openStream().use { it.readNBytes(MIME_SNIFF_BYTES) }, walk.nameString)
        return result
    }

    // --- 경로 도우미 (v1.6은 브랜치가 아니라 HEAD의 트리로 판단한다) ---

    /**
     * 비어 있는 중간 폴더(항목이 폴더 하나뿐)를 건너뛰고 이어 붙인 경로이다. 예: `one`이 `two`만 담고 `two`가 `c.txt`를 담으면 `one/two`
     * ("folder jumping").
     */
    private fun extendPath(repository: Repository, basePath: String, name: String): String {
        var path = name
        try {
            val headId = repository.resolve(Constants.HEAD) ?: return path
            val tree = RevWalk(repository).use { it.parseTree(headId) }
            while (true) {
                val fullPath = if (basePath.isEmpty()) path else "$basePath/$path"
                val only = onlyFolderIn(repository, fullPath, tree) ?: return path
                path = "$path/$only"
            }
        } catch (e: java.io.IOException) {
            return path
        }
    }

    /** [path]가 폴더 하나만 담은 폴더이면 `true`이다. */
    private fun isIntermediateFolder(repository: Repository, path: String): Boolean {
        if (path.isEmpty()) return false
        try {
            val headId = repository.resolve(Constants.HEAD) ?: return false
            val tree = RevWalk(repository).use { it.parseTree(headId) }
            return onlyFolderIn(repository, path, tree) != null
        } catch (e: java.io.IOException) {
            return false
        }
    }

    /** [tree] 안의 [path]가 폴더 하나만 담은 폴더이면 그 폴더의 이름이고, 아니면 `null`이다. */
    private fun onlyFolderIn(repository: Repository, path: String, tree: ObjectId): String? = TreeWalk.forPath(repository, path, tree)?.use { walk ->
        if (!walk.isSubtree) return null
        walk.enterSubtree()
        if (!walk.next() || !walk.isSubtree) return null
        val name = walk.nameString
        if (walk.next()) null else name
    }

    private fun resolveCommit(repository: Repository, revision: String): RevCommit? =
        RevWalk(repository).use { walk -> GitRevisions.commit(repository, walk, revision) }

    /** [revision]이 가리키는 트리이다. 커밋뿐 아니라 트리를 가리켜도 된다. 풀 수 없으면 `null`이다. */
    private fun resolveTree(repository: Repository, revision: String): ObjectId? = GitRevisions.absentIfUnresolvable {
        repository.resolve(revision)?.let { id -> RevWalk(repository).use { it.parseTree(id) } }
    }

    private companion object {
        const val AVATAR_SIZE = 34
        val ZIP_FORMAT = ZipFormat()

        /** 파일 종류를 감지할 때 읽는 앞부분의 바이트 수이다. Tika 1.x의 최소 길이(64KB)와 같다. */
        const val MIME_SNIFF_BYTES = 65536
    }
}
