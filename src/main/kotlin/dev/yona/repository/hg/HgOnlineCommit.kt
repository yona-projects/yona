package dev.yona.repository.hg

import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.io.CharsetDetection
import dev.yona.io.LineEnding
import io.github.search5.hg4j.HgUser
import io.github.search5.hg4j.NodeId
import io.github.search5.hg4j.RepoPath
import io.github.search5.hg4j.FileContent
import io.github.search5.hg4j.api.Hg
import io.github.search5.hg4j.errors.HgException
import io.github.search5.hg4j.model.PathEntry
import io.github.search5.hg4j.write.BookmarkExpectation
import io.github.search5.hg4j.write.FileChange
import io.github.search5.hg4j.write.ParentSpec
import org.springframework.stereotype.Component
import java.time.OffsetDateTime

/**
 * 작업 사본 없이 Mercurial 저장소에 텍스트 파일을 직접 커밋한다. Git의 [dev.yona.repository.OnlineCommit]에 대응하며 같은 화면(README, 이슈 템플릿, 코드 화면의
 * 파일 편집)에서 쓴다. Git과 같게 push 훅과 보호 규칙을 거치지 않으므로, 권한 검사는 호출하는 쪽에서 먼저 한다.
 *
 * Git의 브랜치는 Mercurial의 `default` 브랜치와 이름표(bookmark)에 해당한다. `default`에 올리는 커밋은 이름표를 만들거나 옮기지 않는다.
 */
@Component
class HgOnlineCommit(private val repositories: HgRepositories) {

    /**
     * 기본 위치의 최상위 [fileName] 파일을 [contents]로 바꾸는 커밋을 만들고 커밋 번호를 돌려준다. 내용은 기존 파일의 줄바꿈에 맞추고 끝에 줄바꿈을 붙인다.
     */
    fun commitRootFile(project: Project, actor: User, fileName: String, contents: String, message: String): String = open(project).use { hg ->
        val head = HgRevisions.head(hg)
        val ending = head?.let { read(hg, it, fileName) }?.let { LineEnding.find(String(it, Charsets.UTF_8)) } ?: LineEnding.EndingType.UNDEFINED
        val text = LineEnding.addEol(LineEnding.change(contents, ending))!!
        commit(hg, head, null, actor, fileName, text, message)
    }

    /**
     * [branch]의 [path] 파일을 [text]로 바꾸는 커밋을 만든다. 내용은 가공하지 않는다. [branch]가 이름표이면 그 이름표를 새 커밋으로 옮기고, `default`(또는
     * `HEAD`)이면 기본 위치에 올린다. 빈 저장소에 다른 이름을 주면 그 이름표로 첫 커밋을 만든다.
     *
     * @throws IllegalStateException 비어 있지 않은 저장소에 [branch] 이름표가 없을 때
     */
    fun commitTextFile(project: Project, actor: User, branch: String, path: String, text: String, message: String): String = open(project).use { hg ->
        val bookmarks = HgRevisions.bookmarks(hg)
        val head = HgRevisions.head(hg)
        val isDefault = branch == HgRepositories.DEFAULT_BRANCH || branch == "HEAD"
        val (parent, bookmark) = when {
            branch in bookmarks -> bookmarks.getValue(branch) to branch
            isDefault -> head to null
            head == null -> null to branch
            else -> throw IllegalStateException("이름표 $branch 가 없습니다")
        }
        // topic 커밋 위에 topic 없는 커밋을 만들면 리뷰 전인 topic이 public이 된다(push와 같은 규칙, D-148)
        check(parent == null || HgChangesets.read(hg, parent)?.draftTopic == null) { "리뷰 전인 topic 위에는 커밋할 수 없습니다" }
        commit(hg, parent, bookmark, actor, path, text, message)
    }

    /** [ref](`refs/heads/이름`) 이름표가 있거나, `default`이면 커밋이 하나라도 있으면 `true`이다. */
    fun branchExists(project: Project, ref: String): Boolean = open(project).use { hg ->
        val name = ref.removePrefix("refs/heads/")
        name in HgRevisions.bookmarks(hg) || (name == HgRepositories.DEFAULT_BRANCH && HgRevisions.head(hg) != null)
    }

    /**
     * [ref]에 웹에서 커밋하면 움직이는 브랜치이다. 이름표에 커밋해도 부모가 이름 붙은 브랜치 `default`의 것이면 새 커밋이 `default`의 끝이 되므로 `default`의 규칙도
     * 따져야 한다([HgMovedRefs]).
     */
    fun movedRefs(project: Project, ref: String): List<dev.yona.domain.vcs.MovedRef> {
        val own = dev.yona.domain.vcs.MovedRef(ref, if (branchExists(project, ref)) dev.yona.domain.vcs.RefUpdateType.UPDATE else dev.yona.domain.vcs.RefUpdateType.CREATE)
        return open(project).use { hg ->
            val parent = HgRevisions.bookmarks(hg)[ref.removePrefix("refs/heads/")]
            // 빈 저장소의 첫 커밋은 이름표에 올려도 `default`의 첫 커밋이다
            val default = HgPushUpdates.refOf(HgRepositories.DEFAULT_BRANCH)
            if (HgRevisions.head(hg) == null && ref != default) return@use listOf(own, dev.yona.domain.vcs.MovedRef(default, dev.yona.domain.vcs.RefUpdateType.CREATE))
            if (parent != null && HgChangesets.read(hg, parent)?.branch == HgRepositories.DEFAULT_BRANCH) listOf(own, HgMovedRefs.default(hg, parent)) else listOf(own)
        }
    }

    /** [branch](이름표, 태그, 커밋 번호)의 [path] 파일을 문자열로 읽는다. 읽을 수 없으면 `null`이다(Git과 같이 모든 오류를 `null`로 돌려준다). */
    fun readTextFile(project: Project, branch: String, path: String): String? = try {
        open(project).use { hg ->
            val node = HgRevisions.resolve(hg, branch) ?: return@use null
            read(hg, node, path)?.let { String(it, java.nio.charset.Charset.forName(CharsetDetection.detect(it))) }
        }
    } catch (e: Exception) {
        null
    }

    private fun open(project: Project): Hg = repositories.open(requireNotNull(project.owner), requireNotNull(project.name))

    private fun read(hg: Hg, node: String, path: String): ByteArray? {
        val revision = HgRevisions.nodeId(node) ?: return null
        val all = hg.includingSecret()
        if (all.manifest().setRevision(revision).setPath(path).findOne() !is PathEntry.File) return null
        return all.cat().setRevision(revision).setPath(path).call()
    }

    private fun commit(hg: Hg, parent: String?, bookmark: String?, actor: User, path: String, text: String, message: String): String {
        val parentNode = parent?.let { NodeId.fromHex(it) }
        val command = hg.commit()
            .setParent(parentNode?.let { ParentSpec.Node(it) } ?: ParentSpec.Root())
            .setUser(HgUser("${actor.name.orEmpty()} <${actor.email.orEmpty()}>"))
            .setMessage(message)
            .setDate(OffsetDateTime.now())
        // 읽은 뒤 이름표가 움직였으면 거절한다(동시에 고친 사람의 커밋을 덮지 않는다)
        if (bookmark != null) command.setBookmark(bookmark, parentNode?.let { BookmarkExpectation.At(it) } ?: BookmarkExpectation.Absent())
        command.addChange(FileChange.Put(RepoPath.of(path), FileContent.of(text.toByteArray(Charsets.UTF_8)), null))
        val node = command.setAllowEmpty(true).call().node().toHex()
        // 화면에서 만든 커밋은 topic이 없으므로 바로 public이다(push로 받은 것과 같다, D-148)
        HgTopics.publish(hg, listOf(node))
        return node
    }
}
