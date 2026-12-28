package dev.yona.repository

import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.io.CharsetDetection
import dev.yona.io.LineEnding
import org.eclipse.jgit.dircache.DirCache
import org.eclipse.jgit.dircache.DirCacheBuilder
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.lib.CommitBuilder
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.Ref
import org.eclipse.jgit.lib.RefUpdate
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.lib.TreeFormatter
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import org.eclipse.jgit.treewalk.TreeWalk
import org.springframework.stereotype.Component

/** 편집을 시작한 뒤 다른 사람이 같은 파일을 바꾸었거나, 커밋하는 사이에 브랜치가 움직여 커밋하지 않았다. */
class ConcurrentEditException(message: String) : IllegalStateException(message)

/**
 * 작업 디렉터리 없이 bare 저장소에 텍스트 파일을 직접 커밋한다("온라인 커밋"). v1.6 `playRepository.BareCommit`과
 * `utils.GitUtil`(`app/playRepository/BareCommit.java`, `app/utils/GitUtil.java`)에 해당한다.
 *
 * 두 가지 방식이 있다.
 * - [commitRootFile]: 저장소 `HEAD`의 최상위 파일 하나를 바꾼다(README.md, ISSUE_TEMPLATE.md).
 * - [commitTextFile]: 지정한 브랜치의 임의 경로 파일을 바꾼다(코드 화면의 온라인 편집).
 *
 * 구현 차이: v1.6의 [commitTextFile]은 내용을 저장소 디렉터리에 임시 파일로 써 둔 뒤 읽어 들이는데, 여기서는 메모리에서 바로
 * 블롭으로 만든다. 저장소에 남는 객체는 같고 저장소 디렉터리에 찌꺼기 파일이 남지 않는다.
 */
@Component
class OnlineCommit(private val repositories: RepositoryService) {

    /**
     * 저장소 `HEAD`의 최상위 [fileName] 파일을 [contents]로 바꾸는 커밋을 만들고 커밋 번호를 돌려준다.
     * 같은 이름의 폴더가 있으면 [IllegalStateException]이다. 내용은 기존 파일의 줄바꿈에 맞추고 끝에 줄바꿈을 붙인다. 다른 파일은 그대로 두고, 파일이 없으면 이름 순서에 맞게 끼워 넣는다.
     * 브랜치를 갱신하지 못하면 [IllegalStateException]이고, 그 까닭이 커밋하는 사이 움직인 브랜치이면 [ConcurrentEditException]이다.
     *
     * @param base 편집을 시작할 때의 커밋([baseOf])이다. 그 뒤 이 파일이 바뀌었으면 [ConcurrentEditException]이다. `null`이면 확인하지 않는다
     */
    fun commitRootFile(project: Project, actor: User, fileName: String, contents: String, message: String, base: String? = null): ObjectId {
        val identity = PersonIdent(actor.name.orEmpty(), actor.email.orEmpty())
        return repositories.openGitRepository(project).use { repository ->
            repository.newObjectInserter().use { inserter ->
                val text = LineEnding.addEol(LineEnding.change(contents, fileLineEnding(repository, fileName)))!!
                val head = headObject(repository, Constants.HEAD)
                requireUnchanged(repository, base, head, fileName)
                val blob = inserter.insert(Constants.OBJ_BLOB, text.toByteArray(Charsets.UTF_8))
                val tree = inserter.insert(treeWith(repository, head, fileName, blob))
                val commit = CommitBuilder().apply {
                    setTreeId(tree)
                    if (head != ObjectId.zeroId()) setParentId(head)
                    author = identity
                    committer = identity
                    this.message = message
                }
                val commitId = inserter.insert(commit)
                inserter.flush()
                val update = repository.updateRef(Constants.HEAD).apply {
                    isForceUpdate = false
                    setRefLogIdent(identity)
                    setNewObjectId(commitId)
                    setExpectedOldObjectId(head)
                    setRefLogMessage(message, true)
                }
                // 그사이 브랜치가 움직였거나 잠겨 있으면 커밋이 브랜치에 붙지 않는다. v1.6은 결과를 보지 않아 저장된 것처럼 보였다(A-692)
                when (val result = update.update()) {
                    RefUpdate.Result.NEW, RefUpdate.Result.FAST_FORWARD, RefUpdate.Result.NO_CHANGE -> commitId
                    else -> throw notMoved("$fileName 을 커밋하지 못했습니다", result)
                }
            }
        }
    }

    /**
     * [branch]의 [path] 파일을 [text]로 바꾸는 커밋을 만들고 그 브랜치를 새 커밋으로 옮긴다. 내용은 가공하지 않는다.
     * 빈 저장소이면 부모 없는 첫 커밋으로 그 브랜치를 만든다. 비어 있지 않은 저장소에 브랜치가 없거나, [path]가 이미 있는 폴더와 같거나 파일의 하위 경로이거나, 갱신에 실패하면 [IllegalStateException]이고(커밋하는 사이 브랜치가 움직였으면
     * [ConcurrentEditException]), 브랜치 이름이 올바르지 않으면 [IllegalArgumentException]이다.
     *
     * @param base 편집을 시작할 때의 커밋([baseOf])이다. 그 뒤 이 파일이 바뀌었으면 [ConcurrentEditException]이다. `null`이면 확인하지 않는다
     */
    fun commitTextFile(project: Project, actor: User, branch: String, path: String, text: String, message: String, base: String? = null): ObjectId {
        val identity = PersonIdent(actor.name.orEmpty(), actor.email.orEmpty())
        return repositories.openGitRepository(project).use { repository ->
            repository.newObjectInserter().use { inserter ->
                val ref = branchRef(branch)
                val head = repository.exactRef(ref)?.objectId
                check(head != null || repository.refDatabase.getRefsByPrefix(Constants.R_HEADS).isEmpty()) { "브랜치 $branch 가 없습니다" }
                requireUnchanged(repository, base, head ?: ObjectId.zeroId(), path)
                val index = DirCache.newInCore()
                val builder: DirCacheBuilder = index.builder()
                val entry = DirCacheEntry(path).apply {
                    val bytes = text.toByteArray(Charsets.UTF_8)
                    setLength(bytes.size.toLong())
                    setLastModified(java.time.Instant.now())
                    setObjectId(inserter.insert(Constants.OBJ_BLOB, bytes))
                }
                var modeOf = FileMode.REGULAR_FILE
                if (head != null) {
                    RevWalk(repository).use { walk ->
                        TreeWalk(repository).use { treeWalk ->
                            val index0 = treeWalk.addTree(walk.parseTree(head))
                            treeWalk.isRecursive = true
                            while (treeWalk.next()) {
                                val walkPath = treeWalk.pathString
                                val tree = treeWalk.getTree(index0, CanonicalTreeParser::class.java)
                                if (walkPath == path) { modeOf = keptMode(tree.entryFileMode); continue }
                                builder.add(DirCacheEntry(walkPath).apply { setObjectId(tree.entryObjectId); fileMode = tree.entryFileMode })
                            }
                        }
                    }
                }
                entry.fileMode = modeOf
                builder.add(entry)
                builder.finish()
                val commit = CommitBuilder().apply {
                    author = identity
                    committer = identity
                    setEncoding(Charsets.UTF_8)
                    this.message = message
                    if (head != null) setParentId(head)
                    setTreeId(index.writeTree(inserter))
                }
                val commitId = inserter.insert(commit)
                inserter.flush()
                val update = repository.updateRef(ref).apply {
                    setExpectedOldObjectId(head ?: ObjectId.zeroId())
                    setNewObjectId(commitId)
                    setRefLogMessage("commit: ${message.lineSequence().firstOrNull().orEmpty()}", false)
                }
                when (val result = update.forceUpdate()) {
                    RefUpdate.Result.NEW, RefUpdate.Result.FORCED, RefUpdate.Result.FAST_FORWARD -> commitId
                    else -> throw notMoved("브랜치 $branch 를 갱신하지 못했습니다", result)
                }
            }
        }
    }

    /**
     * [branch]의 [path] 파일을 문자열로 읽는다. 브랜치나 파일이 없거나 읽을 수 없으면 `null`이다
     * (v1.6 `GitUtil.getReadTextFile`은 모든 오류를 `null`로 돌려준다).
     */
    fun readTextFile(project: Project, branch: String, path: String): String? = try {
        repositories.openGitRepository(project).use { repository ->
            // 같은 이름의 태그가 있으면 `resolve`는 태그를 고른다. 저장은 브랜치에 하므로 브랜치를 먼저 찾는다
            val head = repository.exactRef(Constants.R_HEADS + branch)?.objectId ?: repository.resolve("$branch^{commit}") ?: return@use null
            RevWalk(repository).use { walk ->
                val treeWalk = TreeWalk.forPath(repository, path, walk.parseTree(head)) ?: return@use null
                treeWalk.use {
                    if (it.isSubtree) return@use null
                    val bytes = repository.open(it.getObjectId(0)).bytes
                    String(bytes, java.nio.charset.Charset.forName(CharsetDetection.detect(bytes)))
                }
            }
        }
    } catch (e: Exception) {
        null
    }

    /**
     * 지금 편집을 시작하면 기준이 되는 [branch](`null`이면 `HEAD`)의 커밋 번호이다. 커밋이 없으면 영 번호이다. 편집할 내용보다 먼저 읽어야 그사이의 변경을
     * 놓치지 않는다. 브랜치 이름이 올바르지 않으면 [IllegalArgumentException]이다.
     */
    fun baseOf(project: Project, branch: String? = null): String = repositories.openGitRepository(project).use { repository ->
        (if (branch == null) headObject(repository, Constants.HEAD) else repository.exactRef(branchRef(branch))?.objectId ?: ObjectId.zeroId()).name
    }

    /** [base]에서 [head]까지 [path] 파일이 그대로인지 확인한다. 다른 파일만 바뀐 것은 막지 않는다. */
    private fun requireUnchanged(repository: Repository, base: String?, head: ObjectId, path: String) {
        if (base == null || base == head.name) return
        val same = try {
            fileAt(repository, ObjectId.fromString(base), path) == fileAt(repository, head, path)
        } catch (e: org.eclipse.jgit.errors.MissingObjectException) {
            false
        }
        if (!same) throw ConcurrentEditException("편집하는 동안 $path 파일이 바뀌었습니다")
    }

    /** 참조를 옮기지 못한 [result]의 예외이다. 읽은 뒤 다른 쪽이 옮겼거나 옮기는 중이면(잠금 실패와 거절) 정상적인 충돌이다. */
    private fun notMoved(message: String, result: RefUpdate.Result): IllegalStateException =
        if (result == RefUpdate.Result.LOCK_FAILURE || result == RefUpdate.Result.REJECTED) ConcurrentEditException("$message: $result") else IllegalStateException("$message: $result")

    private fun fileAt(repository: Repository, commit: ObjectId, path: String): ObjectId? {
        if (commit == ObjectId.zeroId()) return null
        return RevWalk(repository).use { walk -> TreeWalk.forPath(repository, path, walk.parseCommit(commit).tree)?.use { it.getObjectId(0) } }
    }

    /** [ref] 브랜치(`refs/heads/…`)가 이미 있으면 `true`이다. 이름이 올바르지 않으면 [IllegalArgumentException]이다. */
    fun branchExists(project: Project, ref: String): Boolean {
        val checked = branchRef(ref.removePrefix(Constants.R_HEADS))
        return repositories.openGitRepository(project).use { it.exactRef(checked) != null }
    }

    /**
     * 브랜치 이름의 참조 이름이다. JGit은 참조를 쓸 때 이름을 검사하지 않고 파일 경로로 쓴다. 그래서 `./main`은 보호 규칙에는 다른 이름으로 보이면서 `main`을 덮어쓰고,
     * `../`는 다른 프로젝트의 저장소에 쓴다. 푸시와 같이 올바른 이름만 받는다(A-709).
     */
    private fun branchRef(branch: String): String {
        val ref = Constants.R_HEADS + branch
        require(Repository.isValidRefName(ref)) { "올바른 브랜치 이름이 아닙니다: $branch" }
        return ref
    }

    /** 고치는 파일에 남길 모드이다. 실행 권한은 유지하고, 심볼릭 링크처럼 일반 파일이 아니던 것은 일반 파일이 된다(A-692). */
    private fun keptMode(current: FileMode): FileMode = if (current == FileMode.EXECUTABLE_FILE) FileMode.EXECUTABLE_FILE else FileMode.REGULAR_FILE

    /** [ref]가 가리키는 커밋이다. 아직 커밋이 없으면 영 번호이다. */
    private fun headObject(repository: Repository, ref: String): ObjectId {
        val found: Ref? = repository.findRef(ref)
        return found?.objectId ?: ObjectId.zeroId()
    }

    /**
     * 최상위 [fileName] 파일의 기존 줄바꿈 종류이다. 파일이 없거나 일반 파일이 아니거나 커밋이 없으면 UNDEFINED이다.
     *
     * v1.6 `BareRepository.findFileLineEnding`은 `TreeWalk`에 경로 필터만 걸고 `next()`를 부르지 않은 채 `getObjectId(0)`을 읽어, 요청한 파일이 아니라
     * `HEAD` 최상위 트리의 첫 엔트리(깃 정렬 순서의 첫째)를 기준으로 삼았다. 예를 들어 `ISSUE_TEMPLATE.md`가 CRLF이면 LF인 `README.md`를 고칠 때도
     * CRLF로 맞췄고, 첫 엔트리가 디렉터리나 서브모듈이거나 트리가 비어 있으면 500이 났다(R-91). 편집하는 파일 자신의 내용으로 판정한다.
     */
    private fun fileLineEnding(repository: Repository, fileName: String): LineEnding.EndingType {
        val head = headObject(repository, Constants.HEAD)
        if (head == ObjectId.zeroId()) return LineEnding.EndingType.UNDEFINED
        val entry: ObjectId = RevWalk(repository).use { walk ->
            val found: TreeWalk? = TreeWalk.forPath(repository, fileName, walk.parseCommit(head).tree)
            found?.use { w ->
                val mode = w.getFileMode(0).bits and FileMode.TYPE_MASK
                if (mode == FileMode.TYPE_FILE) w.getObjectId(0) else null
            }
        } ?: return LineEnding.EndingType.UNDEFINED
        return LineEnding.find(String(repository.open(entry).bytes, Charsets.UTF_8))
    }

    /** 기존 최상위 트리의 [fileName] 항목을 [blob]으로 바꾼(없으면 이름 순서에 맞게 끼워 넣은) 트리이다 (v1.6 `rebuildExistingTreeWith`). */
    private fun treeWith(repository: Repository, head: ObjectId, fileName: String, blob: ObjectId): TreeFormatter {
        val formatter = TreeFormatter()
        if (head == ObjectId.zeroId()) {
            formatter.append(fileName, FileMode.REGULAR_FILE, blob)
            return formatter
        }
        val parser = RevWalk(repository).use { walk -> CanonicalTreeParser(byteArrayOf(), walk.objectReader, walk.parseCommit(head).tree.id) }
        var inserted = false
        while (!parser.eof()) {
            val entryName = String(parser.entryPathBuffer, 0, parser.entryPathLength, Charsets.UTF_8)
            // 한 트리에 같은 이름의 파일과 폴더가 함께 있으면 깨진 저장소가 된다
            check(entryName != fileName || parser.entryFileMode.objectType == Constants.OBJ_BLOB) { "$fileName 은 폴더나 서브모듈이라 파일로 바꿀 수 없습니다" }
            val comparison = if (parser.entryFileMode == FileMode.TREE) "$entryName/" else entryName
            when {
                comparison == fileName && !inserted -> { formatter.append(fileName, keptMode(parser.entryFileMode), blob); inserted = true }
                comparison > fileName && !inserted -> {
                    formatter.append(fileName, FileMode.REGULAR_FILE, blob)
                    formatter.append(entryName.toByteArray(Charsets.UTF_8), parser.entryFileMode, parser.entryObjectId)
                    inserted = true
                }
                else -> formatter.append(entryName.toByteArray(Charsets.UTF_8), parser.entryFileMode, parser.entryObjectId)
            }
            parser.next()
        }
        if (!inserted) formatter.append(fileName, FileMode.REGULAR_FILE, blob)
        return formatter
    }
}
